package com.ruoyi.kangaroo.ext.pet;

import com.alibaba.fastjson2.JSONObject;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.controller.app.AppTravelPetController.Action;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgCommunityFeature;
import com.ruoyi.kangaroo.ext.user.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

class TravelPetServiceTest {
    JdbcTemplate sql;
    TransactionTemplate tx;
    TravelPetService pets;
    KgPointLedger ledger;
    KgMemberService members;
    KgCommunityFeature flags;
    @BeforeEach void init(){
        DriverManagerDataSource source=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        sql=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));KgJdbc db=new KgJdbc(source);
        sql.execute("create table kg_travel_pet(user_id bigint primary key,nickname varchar default '',revision bigint default 0,destination varchar default '',notify_due bigint,payload varchar not null)");
        sql.execute("create table kg_pet_find(id bigint auto_increment primary key,user_id bigint,kind varchar,title varchar,city varchar,photo varchar,target_id bigint,rare int,redeemed int default 0,opened_at timestamp,created_at timestamp)");
        sql.execute("create table kg_point_entry(app_user_id bigint,delta int,biz_type varchar)");
        sql.execute("create table kg_app_user(user_id bigint primary key,city varchar)");
        sql.execute("insert into kg_app_user values(1,'大理')");
        sql.execute("create table kg_store(store_id bigint primary key,store_name varchar,city varchar,cover varchar,status varchar,del_flag varchar)");
        sql.execute("insert into kg_store values(10,'测试小院','大理','','0','0')");
        sql.execute("create table kg_city(city_id bigint auto_increment primary key,name varchar,full_name varchar,province varchar,level varchar,parent_name varchar,create_by varchar,search_aliases varchar,status varchar)");
        sql.execute("insert into kg_city(name,full_name,province,level,status) values"
                +"('大连','大连市','辽宁省','city','0'),('沈阳','沈阳市','辽宁省','city','0'),"
                +"('鞍山','鞍山市','辽宁省','city','1'),('大理','大理市','云南省','city','0')");
        members=mock(KgMemberService.class);when(members.summaryFor(anyLong(),anyLong())).thenReturn(p("level",1));
        flags=mock(KgCommunityFeature.class);ledger=mock(KgPointLedger.class);
        KgCityService cities=new KgCityService();
        ReflectionTestUtils.setField(cities,"db",db);
        pets=new TravelPetService(db,members,ledger,new PetJourney(db,flags,cities),new PetCompanions(db,flags));
    }
    JSONObject state(){return tx.execute(s->pets.home(1));}
    JSONObject act(JSONObject prev,String cmd,String value,Long target,String... items){
        Action r=new Action();r.revision=prev.getLongValue("revision");r.value=value;r.target=target;r.items=items;
        return tx.execute(s->pets.act(1,cmd,r));
    }
    JSONObject adopt(){return act(state(),"adopt","栗栗",null);}
    @Test void savedDalianEnablesProvincialSightseeingAndPostcardCollection(){
        when(members.summaryFor(anyLong(),anyLong())).thenReturn(p("level",0));
        when(flags.recruitmentEnabled()).thenReturn(true);
        when(flags.stayBookingEnabled()).thenReturn(true);
        when(flags.enabled()).thenReturn(true);
        sql.update("update kg_app_user set city=null where user_id=1");
        sql.execute("insert into kg_store values(11,'停业小院','沈阳','','1','0'),(12,'已删除小院','大连','','0','2')");
        JSONObject pet=adopt();
        assertTrue(assertThrows(ServiceException.class,()->act(pet,"depart","",null)).getMessage().contains("设置常驻城市"));
        sql.update("update kg_app_user set city=? where user_id=1"," 辽宁省大连市 ");
        JSONObject away=act(pet,"depart","",null);
        JSONObject trip=away.getJSONObject("trip");
        assertTrue(trip.getBooleanValue("sightseeing"));assertEquals("沈阳",trip.getString("city"));
        assertEquals(1,away.getIntValue("departCount"));assertNull(trip.get("storeId"));
        assertNull(trip.get("stayId"));assertNull(trip.get("jobId"));assertNull(trip.get("activityId"));
        JSONObject returned=act(away,"speed","",null);
        JSONObject opened=act(returned,"unpack","",null);
        assertEquals(2,opened.getJSONArray("batch").size());
        assertEquals("grass",opened.getJSONArray("batch").getJSONObject(0).getString("kind"));
        JSONObject card=opened.getJSONArray("batch").getJSONObject(1);
        assertEquals("postcard",card.getString("kind"));assertEquals("沈阳旅行明信片",card.getString("title"));
        assertNull(card.get("targetId"));
        assertThrows(ServiceException.class,()->act(opened,"redeem","",card.getLong("id")));
        JSONObject collected=act(opened,"collect","",null);
        assertNull(collected.get("batch"));assertTrue(collected.getJSONArray("cities").contains("沈阳"));
        assertEquals(1,pets.album(1,0).size());assertEquals("postcard",pets.album(1,0).get(0).get("kind"));
        verifyNoInteractions(ledger);
    }
    @Test void provincialStoreWithPrefixedCityTakesPriority(){
        when(members.summaryFor(anyLong(),anyLong())).thenReturn(p("level",0));
        sql.update("update kg_app_user set city='大连市' where user_id=1");
        sql.execute("insert into kg_store values(11,'沈阳小院','辽宁省沈阳市','','0','0')");
        JSONObject trip=act(adopt(),"depart","",null).getJSONObject("trip");
        assertEquals(11L,trip.getLongValue("storeId"));assertFalse(trip.getBooleanValue("sightseeing"));
    }
    @Test void failedTripPreservesPackAndDailyDeparture(){
        when(members.summaryFor(anyLong(),anyLong())).thenReturn(p("level",0));
        when(flags.recruitmentEnabled()).thenReturn(true);
        sql.update("update kg_app_user set city='未知地区' where user_id=1");
        JSONObject pet=adopt();
        assertTrue(assertThrows(ServiceException.class,()->act(pet,"depart","",null)).getMessage().contains("未能识别"));
        sql.update("update kg_app_user set city='大连' where user_id=1");
        JSONObject data=JSONObject.parseObject(sql.queryForObject("select payload from kg_travel_pet where user_id=1",String.class));
        data.getJSONObject("stock").put("satchel",1);
        sql.update("update kg_travel_pet set payload=? where user_id=1",data.toJSONString());
        assertTrue(assertThrows(ServiceException.class,()->act(pet,"depart","",null,"satchel")).getMessage().contains("暂无换工岗位"));
        JSONObject after=state();
        assertEquals(pet.getLong("revision"),after.getLong("revision"));
        assertNull(after.get("trip"));assertEquals(0,after.getIntValue("departCount"));
        assertEquals(1,after.getJSONObject("stock").getIntValue("satchel"));
        assertTrue(act(after,"depart","",null).getJSONObject("trip").getBooleanValue("sightseeing"));
    }
    @Test void hatchOnceAndRejectStaleConcurrentActions() throws Exception{
        JSONObject pet=adopt();assertThrows(ServiceException.class,()->act(pet,"adopt","改名",null));
        ExecutorService workers=Executors.newFixedThreadPool(2);
        try{
            Callable<Boolean> click=()->{try{act(pet,"checkin","",null);return true;}catch(ServiceException expected){return false;}};
            Future<Boolean> a=workers.submit(click),b=workers.submit(click);
            assertNotEquals(a.get(),b.get());assertEquals(23,state().getIntValue("grass"));
        }finally{workers.shutdownNow();}
    }
    @Test void returnAndUnpackOnlyOnce(){
        JSONObject departing=act(adopt(),"depart","",null);
        assertThrows(ServiceException.class,()->act(departing,"unpack","",null));
        JSONObject home=act(departing,"speed","",null);JSONObject open=act(home,"unpack","",null);
        assertEquals(3,open.getJSONArray("batch").size());
        assertTrue(open.getIntValue("grass")>=25 && open.getIntValue("grass")<=35);
        assertThrows(ServiceException.class,()->act(home,"unpack","",null));
        assertThrows(ServiceException.class,()->act(open,"unpack","",null));
        assertEquals(2,pets.album(1,0).size());assertTrue(pets.album(2,0).isEmpty());
        assertNull(act(open,"collect","",null).get("batch"));verifyNoInteractions(ledger);
    }
    @Test void monthlySpecialtyCapAndOwnership(){
        JSONObject pet=adopt();
        for(long i=1;i<=6;i++)sql.update("insert into kg_pet_find(id,user_id,kind) values(?,?,?)",i,i==6?2:1,"specialty");
        for(long i=1;i<=4;i++)pet=act(pet,"redeem","",i);
        JSONObject capped=pet;
        assertThrows(ServiceException.class,()->act(capped,"redeem","",5L));
        assertThrows(ServiceException.class,()->act(capped,"wish","",6L));
        assertEquals(20,capped.getIntValue("monthPoints"));
        assertEquals(0,sql.queryForObject("select redeemed from kg_pet_find where id=5",Integer.class));
        verify(ledger,times(4)).award(eq(1L),eq(5),anyString(),eq("pet_specialty"),anyLong());
    }
    @Test void greetingsRequireEncounterAndConsentAndWaterIsDaily(){
        JSONObject first=adopt();
        sql.execute("alter table kg_app_user add status varchar default '0'");
        sql.execute("alter table kg_app_user add del_flag varchar default '0'");
        sql.execute("insert into kg_app_user(user_id,city) values(2,'大理')");
        sql.execute("create table kg_user_follow(follower_id bigint,followee_id bigint,create_time timestamp,primary key(follower_id,followee_id))");
        sql.execute("create table kg_user_block(user_id bigint,blocked_id bigint)");
        sql.execute("create table kg_pet_companion(user_low bigint,user_high bigint,sender bigint,state varchar,gift varchar,refused int default 0,updated_at bigint,watered_at bigint default 0,water_day varchar default '',watered_by bigint default 0,affinity int default 0,message varchar default '',primary key(user_low,user_high))");
        when(flags.privateChatEnabled()).thenReturn(true);
        JSONObject other=tx.execute(s->pets.home(2));
        Action r=new Action();r.revision=other.getLong("revision");r.value="小满";
        JSONObject peer=tx.execute(s->pets.act(2,"adopt",r));
        assertThrows(ServiceException.class,()->act(first,"greet","鲜花",2L));
        JSONObject raw=JSONObject.parseObject(sql.queryForObject("select payload from kg_travel_pet where user_id=1",String.class));
        raw.put("met",p("userId",2,"nickname","小满"));sql.update("update kg_travel_pet set payload=? where user_id=1",raw.toJSONString());
        JSONObject sent=act(first,"greet","鲜花",2L);
        assertThrows(ServiceException.class,()->act(sent,"accept","",2L));
        assertThrows(ServiceException.class,()->act(sent,"visit","",2L));
        r.revision=peer.getLong("revision");r.target=1L;
        tx.execute(s->pets.act(2,"accept",r));
        JSONObject watered=act(sent,"water","",2L);
        assertThrows(ServiceException.class,()->act(watered,"water","",2L));
        sql.update("insert into kg_user_block values(2,1)");
        assertThrows(ServiceException.class,()->act(watered,"note","来蹭饭啦",2L));
        assertTrue(state().getJSONArray("peers").isEmpty());
    }
}
