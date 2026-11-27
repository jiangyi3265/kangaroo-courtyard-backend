package com.ruoyi.kangaroo.ext.pet;

import com.alibaba.fastjson2.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.controller.app.AppTravelPetController.Action;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.user.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.pet.PetRules.*;

@Service
public class TravelPetService {
    private final KgJdbc db;
    private final KgMemberService members;
    private final KgPointLedger ledger;
    private final PetJourney journey;
    private final PetCompanions peers;
    public TravelPetService(KgJdbc db,KgMemberService members,KgPointLedger ledger,PetJourney journey,PetCompanions peers){
        this.db=db;this.members=members;this.ledger=ledger;this.journey=journey;this.peers=peers;
    }
    private JSONObject load(long uid,long now){
        JSONObject fresh=new JSONObject();
        fresh.put("stock",p("shield",1,"speed",1));fresh.put("cities",new JSONArray());
        fresh.put("grass",20);fresh.put("born",now);fresh.put("lastOut",now);fresh.put("visits",new JSONObject());
        db.update("insert into kg_travel_pet(user_id,payload) values(:u,:body) on duplicate key update user_id=user_id",p("u",uid,"body",fresh.toJSONString()));
        Map<String,Object> row=db.one("select nickname,revision,payload from kg_travel_pet where user_id=:u for update",p("u",uid));
        JSONObject pet=JSON.parseObject((String)row.get("payload"));pet.put("name",row.get("nickname"));pet.put("revision",row.get("revision"));return pet;
    }
    private void store(long uid,JSONObject pet){
        long revision=pet.getLongValue("revision")+1;pet.put("revision",revision);
        db.update("update kg_travel_pet set nickname=:name,revision=:r,payload=:body where user_id=:u",p("u",uid,"name",pet.getString("name"),"r",revision,"body",pet.toJSONString()));
    }
    private int level(long uid){
        Map<String,Object> m=members.summaryFor(uid,db.count(KgPointLedger.EARNED_SQL,p("u",uid)));
        return Boolean.TRUE.equals(m.get("memberFrozen"))?0:Math.min(5,Math.max(0,((Number)m.get("level")).intValue()));
    }
    private List<String> earned(JSONObject pet,long now){return titles(days(pet.getLongValue("born"),now)+1,pet.getIntValue("trips"),pet.getJSONArray("cities").size());}
    private JSONObject view(long uid,JSONObject pet,int level,long now){
        JSONObject out=new JSONObject(pet); out.put("userId",uid);out.put("serverTime",now);out.put("level",level);out.put("levelName",LEVELS[level]);out.put("slots",SLOTS[level]);
        out.put("titles",earned(pet,now));out.put("peers",peers.list(uid));
        long idle=days(Math.max(pet.getLongValue("lastOut"),pet.getLongValue("soothed")),now);
        out.put("mood",idle>=7?"没精神":idle>=5?"气鼓鼓":idle>=3?"好想出去看看":"心情很好");
        out.put("personality",personality(pet));out.put("wishKind",wish(uid,now));out.put("wishDone",day(now).equals(pet.getString("wishDay")));
        return out;
    }
    @Transactional
    public JSONObject home(long uid){
        long now=System.currentTimeMillis();JSONObject pet=load(uid,now);
        if(!day(now).equals(pet.getString("seenDay"))){
            long last=pet.getLongValue("seen"); JSONObject stock=pet.getJSONObject("stock");
            if(last>0 && days(last,now)>=3 && stock.getIntValue("shield")>0){
                add(stock,"shield",-1);pet.put("soothed",now);pet.put("diary","主人最近忙，我先乖乖等他。");
            }
            pet.put("seen",now);pet.put("seenDay",day(now));store(uid,pet);
        }
        return view(uid,pet,level(uid),now);
    }
    public List<Map<String,Object>> album(long uid,long before){
        return db.list("select id,kind,title,city,photo,target_id,rare,redeemed,created_at from kg_pet_find where user_id=:u and (:b=0 or id<:b) order by id desc limit 30",p("u",uid,"b",before));
    }
    @Transactional
    public JSONObject act(long uid,String action,Action req){
        long now=System.currentTimeMillis();JSONObject pet=load(uid,now);int level=level(uid);
        require(req.revision!=null && req.revision==pet.getLongValue("revision"),"小窝状态已更新，请刷新后再试");
        String val=req.value==null?"":req.value;
        int balanceBefore=pet.getIntValue("grass");
        if("adopt".equals(action)){
            require(pet.getString("name").isEmpty(),"这只袋鼠已经有名字了");pet.put("name",petName(val));pet.put("born",now);pet.put("lastOut",now);
        }else{
            require(!pet.getString("name").isEmpty(),"先为袋鼠起个名字");
            boolean away=pet.getJSONObject("trip")!=null;
            switch(action){
                case "depart":require(!away && pet.get("batch")==null,"请先收好上次旅行的行囊");journey.depart(uid,pet,req.items,level,now);break;
                case "speed":require(away && pet.getJSONObject("trip").getLongValue("due")>now,"袋鼠已经到家了");consume(pet,"speed");pet.getJSONObject("trip").put("due",now);
                    db.update("update kg_travel_pet set notify_due=null where user_id=:u",p("u",uid));break;
                case "unpack":journey.open(uid,pet,now);break;
                case "collect":require(pet.remove("batch")!=null,"行囊已经收好了");break;
                case "buy":buy(pet,val);break;
                case "wear":
                    require(DECOR.contains(val)&&pet.getJSONObject("stock").getIntValue(val)>0,"还没有这件装扮");
                    JSONObject looks=pet.getJSONObject("looks");
                    if(looks==null){looks=new JSONObject();pet.put("looks",looks);}
                    String slot=Arrays.asList("stars","sea").contains(val)?"room":val;
                    if(val.equals(looks.getString(slot)))looks.remove(slot);else looks.put(slot,val);
                    break;
                case "title":require(val.isEmpty()||earned(pet,now).contains(val),"称号还未解锁");pet.put("title",val);break;
                case "harvest":once(pet,"harvestDay",now);add(pet,"grass",roll(1,3));break;
                case "checkin":once(pet,"checkinDay",now);add(pet,"grass",3);break;
                case "feed":case "bath":case "touch":case "shake":
                    require(!away,"等袋鼠回来再互动");care(pet,action,now);
                    if(action.equals(wish(uid,now)) && !day(now).equals(pet.getString("wishDay")))completeWish(pet,now);
                    break;
                case "wish":case "redeem":redeem(uid,pet,req.target,now,"wish".equals(action));break;
                case "greet":case "accept":case "decline":case "visit":case "water":case "note":
                    require(req.target!=null,"请选择旅伴");if("visit".equals(action))require(!away,"等袋鼠回家再串门");
                    peers.respond(uid,req.target,pet,action,val,now);break;
                case "lead":verifyLead(uid,req.target);break;
                case "openLead":
                    require(req.target!=null && db.count("select count(*) from kg_pet_find where id=:id and user_id=:u and kind in ('job','activity','stay')",p("id",req.target,"u",uid))>0,"找不到这条线索");
                    db.update("update kg_pet_find set opened_at=coalesce(opened_at,now()) where id=:id and user_id=:u",p("id",req.target,"u",uid));break;
                case "business":business(uid,pet,now);break;
                default:throw new ServiceException("未知的小窝操作");
            }
        }
        int delta=pet.getIntValue("grass")-balanceBefore;
        if(delta!=0){
            JSONArray entries=pet.getJSONArray("ledger");
            if(entries==null){entries=new JSONArray();pet.put("ledger",entries);}
            Map<String,Object> labels=p("harvest","小窝采摘","unpack","旅行带回","checkin","签到","buy","购买物品","greet","赠送礼物","note","串门留信","shake","摇摇树","business","业务奖励","water","友谊树回礼","feed","喂零食","bath","洗澡");
            entries.add(0,p("day",day(now),"delta",delta,"label",labels.getOrDefault(action,"小窝生活")));
            if(entries.size()>60)entries.remove(entries.size()-1);
        }
        store(uid,pet);return view(uid,pet,level,now);
    }
    private void once(JSONObject pet,String key,long now){
        require(!day(now).equals(pet.getString(key)),"今天已经完成了");pet.put(key,day(now));
    }
    private void consume(JSONObject pet,String key){
        JSONObject stock=pet.getJSONObject("stock");require(stock.getIntValue(key)>0,"请先在商店购买");add(stock,key,-1);
    }
    private void buy(JSONObject pet,String key){
        int price=price(key);JSONObject stock=pet.getJSONObject("stock");
        require(!DECOR.contains(key)||stock.getIntValue(key)==0,"已经永久拥有");cost(pet,price);add(stock,key,1);
    }
    private void care(JSONObject pet,String action,long now){
        if("touch".equals(action)||"shake".equals(action)){
            once(pet,"playDay",now);if("shake".equals(action))add(pet,"grass",roll(2,5));
        }else{
            cost(pet,2);if("feed".equals(action))add(pet,"feedCount",1);
        }
        add(pet,"bond",1);pet.put("soothed",now);
        pet.put("diary","bath".equals(action)?"今天洗了个泡泡澡。":"feed".equals(action)?"今天的苹果片真甜。":"今天有人陪我玩。");
    }
    private void redeem(long uid,JSONObject pet,Long id,long now,boolean wish){
        require(id!=null,"请选择一件特产");
        if(wish){require("specialty".equals(PetRules.wish(uid,now)) && !day(now).equals(pet.getString("wishDay")),"今天的愿望不需要特产");}else{
            String month=day(now).substring(0,7);
            if(!month.equals(pet.getString("month"))){pet.put("month",month);pet.put("monthPoints",0);}
            require(pet.getIntValue("monthPoints")<=15,"本月特产兑换已达20分");
        }
        require(db.update("update kg_pet_find set redeemed=1 where user_id=:u and id=:id and kind='specialty' and redeemed=0",p("u",uid,"id",id))==1,"这件特产已经使用或不存在");
        JSONArray current=pet.getJSONArray("batch");
        if(current!=null)for(int i=0;i<current.size();i++){
            JSONObject found=current.getJSONObject(i);
            if(id.equals(found.getLong("id")))found.put("redeemed",1);
        }
        if(wish){completeWish(pet,now);}
        else{ledger.award(uid,5,"旅行袋鼠特产兑换","pet_specialty",id);add(pet,"monthPoints",5);}
    }
    private void completeWish(JSONObject pet,long now){
        pet.put("wishDay",day(now));add(pet,"bond",5);pet.getJSONObject("stock").put("bouquet",1);
        pet.put("diary","你记得我的愿望，真开心！");
    }
    private void verifyLead(long uid,Long id){
        require(id!=null,"请选择旅行线索");
        Map<String,Object> args=p("id",id,"u",uid);
        Map<String,Object> find=db.one("select kind from kg_pet_find where id=:id and user_id=:u and opened_at is not null",args);
        require(find!=null,"请先打开这条线索");
        String kind=String.valueOf(find.get("kind"));
        String match;
        if("job".equals(kind))match="select a.app_id event_id from kg_application a join kg_pet_find f on a.job_id=f.target_id where a.submit_time>=f.opened_at and a.status not in ('withdrawn','rejected','cancelled')";
        else if("stay".equals(kind))match="select a.order_id event_id from kg_stay_order a join kg_pet_find f on a.stay_id=f.target_id where a.create_time>=f.opened_at and a.status='completed'";
        else if("activity".equals(kind))match="select a.signup_id event_id from kg_activity_signup a join kg_pet_find f on a.activity_id=f.target_id where a.create_time>=f.opened_at and a.checkin_time is not null and a.status='confirmed'";
        else throw new ServiceException("这不是业务线索");
        Map<String,Object> result=db.one(match+" and f.id=:id and f.user_id=:u and a.app_user_id=:u order by event_id limit 1",args);
        require(result!=null,"完成这条线索对应的业务后可领取");
        require(ledger.award(uid,5,"旅行袋鼠线索奖励","pet_"+kind,((Number)result.get("eventId")).longValue()),"这笔业务已经领取过了");
    }
    private void business(long uid,JSONObject pet,long now){
        once(pet,"businessDay",now);
        long n=db.count("select count(*) from kg_application where app_user_id=:u and date(submit_time)=:day",p("u",uid,"day",day(now)));
        n+=db.count("select count(*) from kg_activity where app_user_id=:u and date(create_time)=:day and status in ('open','ended') and del_flag='0'",p("u",uid,"day",day(now)));
        require(n>0,"今天发布活动或报名换工后可领取");add(pet,"grass",5);
    }
}
