package com.ruoyi.kangaroo.ext.pet;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.kangaroo.ext.KgJdbc;
import org.springframework.stereotype.Component;
import java.util.*;
import java.sql.Timestamp;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.pet.PetRules.*;

@Component
class PetCompanions {
    private final KgJdbc db;
    private final com.ruoyi.kangaroo.ext.community.KgCommunityFeature features;
    private static final String PAIR=" user_low=:lo and user_high=:hi";
    private static final String VISIBLE=" and not exists(select 1 from kg_user_block b where (b.user_id=:u and b.blocked_id=p.user_id) or (b.user_id=p.user_id and b.blocked_id=:u))";
    PetCompanions(KgJdbc db,com.ruoyi.kangaroo.ext.community.KgCommunityFeature features){this.db=db;this.features=features;}
    List<Map<String,Object>> list(long uid) {
        if(!features.privateChatEnabled())return Collections.emptyList();
        return db.list("select p.user_id peer,p.nickname,r.sender,r.state,r.gift,r.message,r.affinity,r.watered_at from kg_pet_companion r join kg_travel_pet p on p.user_id=case when r.user_low=:u then r.user_high else r.user_low end join kg_app_user a on a.user_id=p.user_id and a.status='0' and a.del_flag='0' where (r.user_low=:u or r.user_high=:u) and r.state<>'declined'"+VISIBLE+" order by r.updated_at desc",p("u",uid));
    }
    void respond(long uid,long peer,JSONObject pet,String action,String gift,long now) {
        require(features.privateChatEnabled(),"旅伴互动暂未开放");
        require(peer>0&&uid!=peer,"旅伴不存在");
        Map<String,Object> args=p("u",uid,"other",peer,"lo",Math.min(uid,peer),"hi",Math.max(uid,peer),"now",now);
        require(db.count("select count(*) from kg_travel_pet p join kg_app_user a on a.user_id=p.user_id where p.user_id=:other and a.status='0' and a.del_flag='0'"+VISIBLE,args)>0,"当前无法互动");
        Map<String,Object> row=db.one("select * from kg_pet_companion where"+PAIR+" for update",args);
        if("greet".equals(action)){
            JSONObject met=pet.getJSONObject("met");
            require(met!=null && met.getLongValue("userId")==peer,"请从偶遇明信片发起邀请");
            require(row==null || ("declined".equals(row.get("state")) && ((Number)row.get("refused")).intValue()<3 && now-((Number)row.get("updatedAt")).longValue()>7*86400000L),"目前不能重复打招呼");
            cost(pet,2);args.put("gift","糖果".equals(gift)?"糖果":"鲜花");
            db.update("insert into kg_pet_companion(user_low,user_high,sender,state,gift,updated_at) values(:lo,:hi,:u,'pending',:gift,:now) on duplicate key update sender=:u,state='pending',gift=:gift,updated_at=:now",args);
            pet.remove("met");return;
        }
        require(row!=null,"没有这封来信");
        if("accept".equals(action)||"decline".equals(action)) {
            require("pending".equals(row.get("state")) && ((Number)row.get("sender")).longValue()!=uid,"只能回应发给自己的来信");
            boolean accepted="accept".equals(action);
            args.put("state",accepted?"friends":"declined");args.put("delta",accepted?0:1);
            db.update("update kg_pet_companion set state=:state,refused=refused+:delta,updated_at=:now where"+PAIR,args);
            if(accepted)db.update("insert ignore into kg_user_follow(follower_id,followee_id,create_time) values(:u,:other,now()),(:other,:u,now())",args);
            return;
        }
        require("friends".equals(row.get("state")) && db.count("select count(*) from kg_user_follow where (follower_id=:u and followee_id=:other) or (follower_id=:other and followee_id=:u)",args)==2,"需要保持互关才能串门");
        if("water".equals(action)){
            int bit=uid==Math.min(uid,peer)?1:2;
            int mask=day(now).equals(row.get("waterDay"))?((Number)row.get("wateredBy")).intValue():0;
            require((mask&bit)==0,"今天已经浇过水了");
            long last=((Number)row.get("wateredAt")).longValue();
            if(last>0 && days(last,now)>=7)add(pet,"grass",3);
            args.put("day",day(now));args.put("mask",mask|bit);
            db.update("update kg_pet_companion set watered_at=:now,water_day=:day,watered_by=:mask,affinity=affinity+10,updated_at=:now where"+PAIR,args);
        }else if("note".equals(action)){
            require(Arrays.asList("来蹭饭啦","一起去散步","下次见").contains(gift),"请选择一句暗号");
            cost(pet,5);args.put("msg",gift);
            db.update("update kg_pet_companion set message=:msg,updated_at=:now where"+PAIR,args);
        }else{
            require("visit".equals(action),"未知互动");
            String key=String.valueOf(peer); JSONObject visits=pet.getJSONObject("visits");
            if(!day(now).equals(visits.getString(key))){
                visits.put(key,day(now));
                db.insert("kg_pet_find",p("user_id",uid,"kind","photo","title","串门合影","city","好友小窝","photo","","created_at",new Timestamp(now)));
                db.insert("kg_pet_find",p("user_id",uid,"kind","specialty","title","朋友的鲜花饼","city","好友小窝","photo","","created_at",new Timestamp(now)));
            }
        }
    }
}
