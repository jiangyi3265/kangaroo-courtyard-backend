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
        KgMemberService members=mock(KgMemberService.class);when(members.summaryFor(anyLong(),anyLong())).thenReturn(p("level",1));
        flags=mock(KgCommunityFeature.class);ledger=mock(KgPointLedger.class);
        pets=new TravelPetService(db,members,ledger,new PetJourney(db,flags),new PetCompanions(db,flags));
    }
    JSONObject state(){return tx.execute(s->pets.home(1));}
    JSONObject act(JSONObject prev,String cmd,String value,Long target,String... items){
        Action r=new Action();r.revision=prev.getLongValue("revision");r.value=value;r.target=target;r.items=items;
        return tx.execute(s->pets.act(1,cmd,r));
    }
    JSONObject adopt(){return act(state(),"adopt","栗栗",null);}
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
