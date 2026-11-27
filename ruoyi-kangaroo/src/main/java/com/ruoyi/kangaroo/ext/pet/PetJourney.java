package com.ruoyi.kangaroo.ext.pet;

import com.alibaba.fastjson2.*;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgCommunityFeature;
import com.ruoyi.kangaroo.ext.user.KgCityService;
import org.springframework.stereotype.Component;
import java.util.*;
import java.sql.Timestamp;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.pet.PetRules.*;

@Component
class PetJourney {
    private final KgJdbc db;
    private final KgCommunityFeature features;
    private final KgCityService cities;
    PetJourney(KgJdbc db,KgCommunityFeature features,KgCityService cities) {
        this.db=db; this.features=features; this.cities=cities;
    }

    private Map<String,Object> chooseDestination(long uid, boolean provincial, boolean map, boolean jobs) {
        Map<String,Object> profile=db.must("select city from kg_app_user where user_id=:u",p("u",uid),"账号不存在");
        String savedCity=Objects.toString(profile.get("city"),"").trim();
        String stores="select s.store_id,s.store_name,s.city,s.cover from kg_store s"
                +" where s.status='0' and s.del_flag='0' and trim(s.city)<>''";
        if(jobs) stores+=" and exists(select 1 from kg_job j where j.store_id=s.store_id"
                +" and j.status='published' and j.del_flag='0' and j.job_type='volunteer')";
        String jobMessage="可到达的小院暂无换工岗位，请取下兼职小书包再出发";
        if(!provincial) {
            String order=map?" order by rand()":" order by case when trim(s.city)=:home then 0 else 1 end,rand()";
            return db.must(stores+order+" limit 1",p("home",savedCity),jobs?jobMessage:"目前暂无营业的小院可供探访");
        }

        require(!savedCity.isEmpty(),"请先在个人资料里设置常驻城市，再送幼崽出发");
        String home=cities.jobCity(savedCity);
        Map<String,Object> origin=db.one("select province from kg_city where name=:home",p("home",home));
        String province=origin==null?"":Objects.toString(origin.get("province"),"").trim();
        Set<String> localNames=new HashSet<>();
        localNames.add(home);
        if(!province.isEmpty()){
            for(Map<String,Object> r:db.list("select name from kg_city where province=:p",p("p",province))) {
                localNames.add((String)r.get("name"));
            }
        }
        // 门店城市是自由文本。按城市选择器的同一套字典归一简称、全称和带省名前缀的写法。
        List<String> reachable=new ArrayList<>(), sameCity=new ArrayList<>();
        for(Map<String,Object> row:db.list("select distinct city from kg_store where status='0' and del_flag='0' and trim(city)<>''",p())){
            String stored=(String)row.get("city");
            String canonical=cities.jobCity(stored);
            if(localNames.contains(canonical))reachable.add(stored);
            if(home.equals(canonical))sameCity.add(stored);
        }
        if(!reachable.isEmpty()){
            String order=map || sameCity.isEmpty()?" order by rand()"
                    :" order by case when s.city in (:sameCity) then 0 else 1 end,rand()";
            Map<String,Object> stop=db.one(stores+" and s.city in (:reachable)"+order+" limit 1",
                    p("reachable",reachable,"sameCity",sameCity));
            if(stop!=null)return stop;
        }
        require(!province.isEmpty(),"未能识别常驻城市“"+home+"”所属的省份，请在个人资料的城市列表中重新选择");
        require(!jobs,jobMessage);
        Map<String,Object> city=db.one("select name as city from kg_city where province=:p and status='0'"
                +" and level in ('city','destination') and trim(name)<>''"
                +" order by case when name=:home then 1 else 0 end,rand() limit 1",p("p",province,"home",home));
        require(city!=null,province+"目前暂无开放的观光城市");
        city.put("sightseeing",true);
        return city;
    }

    void depart(long uid,JSONObject pet,String[] items,int level,long now) {
        List<String> pack=items==null?Collections.emptyList():Arrays.asList(items);
        require(pack.size()<=SLOTS[level] && TOOLS.containsAll(pack) && new HashSet<>(pack).size()==pack.size(),"行囊超过容量或物品重复");
        JSONObject stock=pet.getJSONObject("stock");
        for(String k:pack)require(stock.getIntValue(k)>0,"请先在商店购买行囊");
        String today=day(now);
        int used=today.equals(pet.getString("departDay"))?pet.getIntValue("departCount"):0;
        require(used<(level==5?2:1),"今天的出行次数已用完");
        boolean jobs=pack.contains("satchel");
        require(!jobs||features.recruitmentEnabled(),"换工暂未开放，请换一件行囊");
        Map<String,Object> stop=chooseDestination(uid,level==0,pack.contains("map"),jobs);
        JSONObject trip=new JSONObject();trip.putAll(stop);
        boolean atStore=stop.get("storeId")!=null;
        if(atStore && features.recruitmentEnabled()) {
            Map<String,Object> job=db.one("select job_id,title from kg_job where store_id=:s and status='published' and del_flag='0' and job_type='volunteer' order by rand() limit 1",p("s",stop.get("storeId")));
            if(job!=null)trip.putAll(job);
        }
        if(atStore && features.stayBookingEnabled()){
            Map<String,Object> stay=db.one("select stay_id,stay_name from kg_stay where store_id=:s and status='online' and del_flag='0' order by stay_id limit 1",p("s",stop.get("storeId")));
            if(stay!=null)trip.putAll(stay);
        }
        if(atStore && features.enabled()){
            Map<String,Object> activity=db.one("select activity_id,title activity_title from kg_activity where store_id=:s and status='open' and del_flag='0' and end_time>now() order by start_time limit 1",p("s",stop.get("storeId")));
            if(activity!=null)trip.putAll(activity);
        }
        for(String k:pack)add(stock,k,-1);
        trip.put("pack",new JSONArray(pack));trip.put("level",level);
        trip.put("due",now+(long)(HOURS[roll(0,3)]*3600000L*(level>=2?.9:1)));
        pet.put("trip",trip);pet.put("lastOut",now);pet.put("departDay",today);pet.put("departCount",used+1);
        db.update("update kg_travel_pet set destination=:c,notify_due=:due where user_id=:u",p("c",trip.getString("city"),"due",trip.get("due"),"u",uid));
    }

    void open(long uid,JSONObject pet,long now) {
        JSONObject trip=pet.getJSONObject("trip");
        require(trip!=null && now>=trip.getLongValue("due"),"袋鼠还没有到家");
        int level=trip.getIntValue("level");JSONArray pack=trip.getJSONArray("pack");
        List<String> kinds=new ArrayList<>();
        if(pack.contains("camera"))kinds.add("postcard");
        if(pack.contains("satchel"))kinds.add("job");
        int factor=level==5?2:1;
        while(kinds.size()<SLOTS[level]){
            if(trip.getBooleanValue("sightseeing")){
                kinds.add("postcard");
                continue;
            }
            int n=roll(1,100);
            if(n<=factor*(level>=1?20:10))kinds.add("coupon");
            else if(trip.containsKey("jobId") && roll(1,100)<=factor*(level>=3?35:5)+("社牛型".equals(personality(pet))?10:0))kinds.add("job");
            else if(trip.containsKey("activityId") && roll(1,100)<=12)kinds.add("activity");
            else if(trip.containsKey("stayId") && roll(1,100)<=12)kinds.add("stay");
            else if("路痴型".equals(personality(pet)) && roll(1,100)<=15)kinds.add("photo");
            else kinds.add(roll(0,99)<(level>=2?65:45)-("吃货型".equals(personality(pet))?15:0)?"postcard":"specialty");
        }
        JSONArray batch=new JSONArray();
        int grass=roll(5,15);add(pet,"grass",grass);
        batch.add(p("kind","grass","title","幸运草 ×"+grass,"city",trip.getString("city")));
        for(int i=0;i<kinds.size();i++){
            String kind=kinds.get(i),city=trip.getString("city");
            String title="job".equals(kind)?trip.getString("title"):"coupon".equals(kind)?"小院住宿体验券":"specialty".equals(kind)?city+"旅行特产":city+"旅行明信片";
            Object target=trip.get("storeId");
            if("photo".equals(kind))title=city+"探路合影";
            if("job".equals(kind))target=trip.get("jobId");
            if("stay".equals(kind)){title=trip.getString("stayName");target=trip.get("stayId");}
            if("activity".equals(kind)){title=trip.getString("activityTitle");target=trip.get("activityId");}
            Map<String,Object> fields=p("user_id",uid,"kind",kind,"title",title,"city",city,"photo",Objects.toString(trip.get("cover"),""),
                "target_id",target,"rare",(level>=4&&i==0)||roll(1,100)<=level*4?1:0,"created_at",new Timestamp(now));
            long id=db.insert("kg_pet_find",fields);
            fields.remove("user_id");fields.remove("created_at");fields.put("targetId",fields.remove("target_id"));fields.put("id",id);batch.add(fields);
        }
        pet.put("batch",batch);pet.remove("trip");add(pet,"trips",1);
        db.update("update kg_travel_pet set notify_due=null where user_id=:u",p("u",uid));
        JSONArray cities=pet.getJSONArray("cities");if(!cities.contains(trip.getString("city")))cities.add(trip.getString("city"));
        pet.remove("met");
        if(features.privateChatEnabled() && (pack.contains("horn") || roll(1,100)<=35)){
            Map<String,Object> peer=db.one("select p.user_id,p.nickname,a.intro from kg_travel_pet p join kg_app_user a on a.user_id=p.user_id join kg_app_user me on me.user_id=:u where p.user_id<>:u and p.nickname<>'' and a.status='0' and a.del_flag='0' and (p.destination=:c or a.city=me.city or exists(select 1 from kg_user_follow f where f.follower_id=:u and f.followee_id=p.user_id)) and not exists(select 1 from kg_user_block b where (b.user_id=:u and b.blocked_id=p.user_id) or (b.user_id=p.user_id and b.blocked_id=:u)) order by rand() limit 1",p("u",uid,"c",trip.getString("city")));
            if(peer!=null)pet.put("met",peer);
        }
    }
}
