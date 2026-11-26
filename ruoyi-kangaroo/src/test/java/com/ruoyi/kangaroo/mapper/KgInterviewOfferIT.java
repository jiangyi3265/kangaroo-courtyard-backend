package com.ruoyi.kangaroo.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.domain.*;
import com.ruoyi.kangaroo.dto.OperatorDTO;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.staff.StaffSupport;
import com.ruoyi.kangaroo.ext.staff.KgStaffSlotService;
import com.ruoyi.kangaroo.security.StaffGrantView;
import com.ruoyi.kangaroo.service.*;
import com.ruoyi.kangaroo.service.impl.KgApplicationServiceImpl;

@EnabledIfEnvironmentVariable(named="KG_TEST_DB_PASSWORD",matches=".+")
class KgInterviewOfferIT {
    final OperatorDTO user=OperatorDTO.user(11L,"义工"), merchant=OperatorDTO.staff(22L,"商家",3L), manager=OperatorDTO.staff(33L,"主理人",3L);
    final KgApplicationServiceImpl service=new KgApplicationServiceImpl();
    final StaffSupport staff=mock(StaffSupport.class);
    final String schema="kg_offer_it_"+UUID.randomUUID().toString().replace("-","");
    JdbcTemplate root,sql;
    KgJdbc db;
    TransactionTemplate tx;
    KgInterviewSlotMapper slots;
    StaffSupport.Ctx context=new StaffSupport.Ctx();

    @BeforeEach void setup() throws Exception {
        root=new JdbcTemplate(KgInboxMysqlIT.source(""));
        root.execute("create database "+schema+" character set utf8mb4");
        DataSource ds=KgInboxMysqlIT.source(schema);
        sql=new JdbcTemplate(ds);
        tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        sql.execute("create table kg_store(store_id bigint primary key,store_name varchar(100),del_flag char default '0')");
        sql.execute("insert into kg_store(store_id) values(3)");
        sql.execute("create table kg_job(job_id bigint primary key,job_type varchar(20))");
        sql.execute("insert into kg_job values(4,'volunteer')");
        sql.execute("create table kg_application(app_id bigint primary key,app_user_id bigint,store_id bigint,job_id bigint,status varchar(32),del_flag char default '0')");
        sql.execute("insert into kg_application(app_id,app_user_id,store_id,job_id,status) values(1,11,3,4,'review_passed')");
        Path migrationFile = Paths.get("sql/kangaroo/V123__interview_offers.sql");
        if (!Files.exists(migrationFile)) migrationFile = Paths.get("..").resolve(migrationFile);
        String migration=new String(Files.readAllBytes(migrationFile), StandardCharsets.UTF_8);
        sql.execute(migration.substring(migration.indexOf("create table if not exists kg_interview_offer"),migration.indexOf("call kg_add_col_if_absent('kg_interview_slot'")).trim().replace(";",""));
        sql.execute("create table kg_interview_slot(slot_id bigint primary key auto_increment,store_id bigint,job_id bigint,start_time datetime,end_time datetime,status varchar(16),booked_app_id bigint,offer_only tinyint default 0,del_flag char default '0',meeting_info varchar(500),create_by varchar(64),update_by varchar(64),create_time datetime,update_time datetime,remark varchar(500))");
        sql.execute("alter table kg_interview_slot add seat_no smallint default 1, add capacity smallint default 1, add seat_closed tinyint default 0, add unique(store_id,start_time,end_time,seat_no,del_flag), add unique(booked_app_id)");
        sql.execute("alter table kg_interview_offer add capacity smallint default 1");
        sql.execute("create table kg_interview(interview_id bigint primary key auto_increment,app_id bigint unique,slot_id bigint,start_time datetime,end_time datetime,status varchar(16),remark varchar(500),create_by varchar(64),create_time datetime)");
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();
        factory.setDataSource(ds);
        factory.setTypeAliases(KgInterview.class,KgInterviewSlot.class);
        factory.setMapperLocations(new ClassPathResource("mapper/kangaroo/KgInterviewSlotMapper.xml"), new ClassPathResource("mapper/kangaroo/KgInterviewMapper.xml"));
        SqlSessionTemplate session=new SqlSessionTemplate(factory.getObject());
        slots=session.getMapper(KgInterviewSlotMapper.class);
        KgApplicationMapper apps=mock(KgApplicationMapper.class);
        KgApplication app=new KgApplication();
        app.setAppId(1L); app.setAppUserId(11L); app.setStoreId(3L); app.setJobId(4L); app.setJobType("volunteer");app.setStatus("review_passed");
        when(apps.activePosition(anyLong(),anyLong())).thenReturn(null);
        when(apps.selectKgApplicationByAppId(1L)).thenReturn(app);
        when(apps.selectStatusForUpdate(1L)).thenAnswer(i->app.getStatus());
        when(apps.updateStatusWithCas(eq(1L),eq("review_passed"),eq("interview_booked"),anyString())).thenReturn(1);
        IKgStaffGrantService grants=mock(IKgStaffGrantService.class);
        StaffGrantView grant=new StaffGrantView();grant.setActive(true);grant.setStoreId(3L);grant.setRoleCode("merchant");
        when(grants.loadActiveGrantViews(22L)).thenReturn(Collections.singletonList(grant));
        StaffGrantView mg=new StaffGrantView();mg.setActive(true);mg.setStoreId(3L);mg.setRoleCode("manager");
        when(grants.loadActiveGrantViews(33L)).thenReturn(Collections.singletonList(mg));
        when(staff.ctxForStore(3L)).thenReturn(context);
        db = new KgJdbc(ds);
        ReflectionTestUtils.setField(service,"kgJdbcForQuota",db);
        ReflectionTestUtils.setField(service,"staffSupport",staff);
        ReflectionTestUtils.setField(service,"kgStaffGrantService",grants);
        ReflectionTestUtils.setField(service,"kgApplicationMapper",apps);
        ReflectionTestUtils.setField(service,"kgApplicationLogMapper",mock(KgApplicationLogMapper.class));
        ReflectionTestUtils.setField(service,"kgInterviewMapper",session.getMapper(KgInterviewMapper.class));
        ReflectionTestUtils.setField(service,"kgInterviewSlotMapper",slots);
        ReflectionTestUtils.setField(service,"kgMessageService",mock(IKgMessageService.class));
        ReflectionTestUtils.setField(service,"kgJobMapper",mock(KgJobMapper.class));
    }

    @AfterEach void cleanup() {
        if(root!=null && schema.matches("kg_offer_it_[a-f0-9]{32}")) root.execute("drop database if exists "+schema);
    }

    long add(OperatorDTO actor,String code) {
        tx.execute(s->{service.offerInterview(1L,actor,p("startTime","2099-06-03 10:00:00","endTime","2099-06-03 10:30:00","meetingInfo",code));return null;});
        return sql.queryForObject("select offer_id from kg_interview_offer",Long.class);
    }

    @Test void candidateOfferOnlyMerchantCanBookAndReleaseNeverExposesPrivateSlot() {
        long id=add(user,"腾讯会议号：123 456 789");
        assertEquals(0,sql.queryForObject("select count(*) from kg_interview_slot",Integer.class));
        assertEquals(1,service.interviewOffers(1L,user).size());
        assertTrue(assertThrows(ServiceException.class,()->tx.execute(s->service.bookInterview(1L,22L,user))).getMessage().contains("商家确认"));
        context.role="manager";
        assertThrows(ServiceException.class,()->service.chooseInterviewOffer(1L,id,manager));
        context.role="merchant";
        assertThrows(ServiceException.class,()->service.removeInterviewOffer(1L,id,merchant));
        assertThrows(ServiceException.class,()->service.interviewOffers(1L,OperatorDTO.user(77L,"他人")));
        assertThrows(ServiceException.class,()->service.chooseInterviewOffer(1L,id,OperatorDTO.staff(99L,"其他门店",8L)));
        assertThrows(ServiceException.class,()->tx.execute(s->service.chooseInterviewOffer(1L,id+23,merchant)));
        KgInterview booked=tx.execute(s->service.chooseInterviewOffer(1L,id,merchant));
        assertEquals("腾讯会议号：123 456 789",sql.queryForObject("select remark from kg_interview",String.class));
        assertEquals("booked",sql.queryForObject("select status from kg_interview_slot",String.class));
        assertThrows(ServiceException.class,()->service.chooseInterviewOffer(1L,id,merchant));
        slots.releaseSlot(booked.getSlotId(),1L);
        assertEquals("2",sql.queryForObject("select del_flag from kg_interview_slot",String.class));
    }

    @Test void managerOfferCanBeWithdrawnAndIdenticalPublicSlotRetainsOriginalMeeting() {
        context.role="manager";
        long withdrawn=add(manager,"临时邀请");
        assertThrows(ServiceException.class,()->service.removeInterviewOffer(1L,withdrawn,user));
        service.removeInterviewOffer(1L,withdrawn,manager);
        long id=add(manager,"腾讯会议号：222 333 444");
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status,meeting_info) values(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','open','门店原会议')");
        context.role="merchant";
        KgInterview booked=tx.execute(s->service.chooseInterviewOffer(1L,id,merchant));
        assertEquals("腾讯会议号：222 333 444",booked.getRemark());
        slots.releaseSlot(booked.getSlotId(),1L);
        assertEquals("0",sql.queryForObject("select del_flag from kg_interview_slot",String.class));
        assertEquals("门店原会议",sql.queryForObject("select meeting_info from kg_interview_slot",String.class));
    }

    @Test void onlyCandidatesStillAbleToBookReceiveTheNewPublicSlotReminder() {
        sql.execute("alter table kg_job add title varchar(64) default '换工'");
        sql.execute("insert into kg_application(app_id,app_user_id,store_id,job_id,status) values (2,12,3,4,'review_passed')");
        long offer = add(user,"");
        KgStaffSlotService publicSlots = new KgStaffSlotService(db,staff);
        publicSlots.notifyWaiting(3L,null,5L);
        verify(staff,never()).notifyUser(eq(11L), anyString(), anyString(), anyString(), anyString(), anyLong(), anyString());
        verify(staff).notifyUser(eq(12L), anyString(), anyString(), anyString(), eq("application"), eq(2L), anyString());
        service.removeInterviewOffer(1L,offer,user);
        publicSlots.notifyWaiting(3L,null,6L);
        verify(staff).notifyUser(eq(11L), anyString(), anyString(), anyString(), eq("application"), eq(1L), anyString());
    }

    @Test void conflictingTimeRefusedWithoutCreatingAnInterview() {
        long id=add(user,"");
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status) values(3,'2099-06-03 10:15:00','2099-06-03 11:00:00','booked')");
        context.role="merchant";
        assertThrows(ServiceException.class,()->tx.execute(s->service.chooseInterviewOffer(1L,id,merchant)));
        assertEquals(0,sql.queryForObject("select count(*) from kg_interview",Integer.class));
    }

    @Test void multiplePrivateOffersShareOneMeetingAndRefuseAnotherWhenFull() {
        tx.execute(s->{service.offerInterview(1L,user,p("startTime","2099-06-03 10:00:00","endTime","2099-06-03 10:30:00","capacity",3,"meetingInfo","第二份邀请"));return null;});
        long id=sql.queryForObject("select offer_id from kg_interview_offer",Long.class);
        sql.execute("insert into kg_interview_slot(store_id,job_id,start_time,end_time,status,booked_app_id,capacity,offer_only,meeting_info) values(3,4,'2099-06-03 10:00:00','2099-06-03 10:30:00','booked',7,2,1,'同一场会议')");
        context.role="merchant";
        assertThrows(ServiceException.class,()->tx.execute(s->service.chooseInterviewOffer(1L,id,merchant,1)));
        KgInterview booked=tx.execute(s->service.chooseInterviewOffer(1L,id,merchant,2));
        assertEquals("同一场会议",booked.getRemark());
        assertEquals(2,sql.queryForObject("select seat_no from kg_interview_slot where booked_app_id=1",Integer.class));
        assertEquals(0,slots.selectOpenSlots(3L,4L).size());
        assertThrows(ServiceException.class,()->tx.execute(s->service.chooseInterviewOffer(1L,id,merchant,2)));
        assertEquals(2,sql.queryForObject("select count(*) from kg_interview_slot where status='booked'",Integer.class));
    }

    @Test void stalePublicSelectionCanReserveAnotherSeatAndClosingPreservesTheBookedInterview() {
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status,booked_app_id,capacity,seat_no) values(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','booked',7,3,1),(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','open',null,3,2),(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','open',null,3,3)");
        assertEquals(1,slots.selectOpenSlots(3L,4L).size());
        KgInterview booked=tx.execute(s->service.bookInterview(1L,1L,user));
        assertEquals(2L,booked.getSlotId());
        assertEquals(1,slots.selectOpenSlots(3L,4L).size());
        StaffSupport.Ctx ctx=mock(StaffSupport.Ctx.class);
        ctx.storeId=3L;
        when(staff.ctx(3L)).thenReturn(ctx);
        KgStaffSlotService staffSlots=new KgStaffSlotService(db,staff);
        assertEquals(2L,((Number)staffSlots.list(3L).get(0).get("bookedCount")).longValue());
        tx.execute(s->{staffSlots.close(3L,1L);return null;});
        assertEquals(0,slots.selectOpenSlots(3L,4L).size());
        assertEquals("booked",sql.queryForObject("select status from kg_interview_slot where slot_id=2",String.class));
        slots.releaseSlot(2L,1L);
        assertEquals("closed",sql.queryForObject("select status from kg_interview_slot where slot_id=2",String.class));
    }

    @Test void threeSimultaneousBookingsCanClaimExactlyTwoSeats() throws Exception {
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status,capacity,seat_no) values(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','open',2,1),(3,'2099-06-03 10:00:00','2099-06-03 10:30:00','open',2,2)");
        java.util.concurrent.ExecutorService workers=java.util.concurrent.Executors.newFixedThreadPool(3);
        java.util.concurrent.CyclicBarrier start=new java.util.concurrent.CyclicBarrier(3);
        List<java.util.concurrent.Future<Integer>> results=new ArrayList<>();
        try {
            for (long id=1;id<=3;id++) {
                final long applicant=id;
                results.add(workers.submit(()->{
                    start.await(5,java.util.concurrent.TimeUnit.SECONDS);
                    try {
                        return tx.execute(s->slots.bookSlotWithCas(KgStaffSlotService.availableSeat(db,1L,3L,4L,false),applicant));
                    } catch (ServiceException ex) {
                        assertEquals(409,ex.getCode());
                        return 0;
                    }
                }));
            }
            int bookings=0;
            for (java.util.concurrent.Future<Integer> result:results) bookings+=result.get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2,bookings);
            assertEquals(2,sql.queryForObject("select count(distinct booked_app_id) from kg_interview_slot",Integer.class));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test void changingAGroupInvitationUpdatesBothBookingsAndTheNextCandidate() {
        sql.execute("insert into kg_application(app_id,app_user_id,store_id,job_id,status) values "
                + "(7,77,3,4,'interview_booked'),(8,88,3,4,'interview_booked')");
        sql.execute("insert into kg_interview_slot(store_id,job_id,start_time,end_time,status,booked_app_id,capacity,seat_no,offer_only,meeting_info) values"
                + "(3,4,'2099-06-03 10:00','2099-06-03 10:30','booked',7,3,1,1,'初始会议'),"
                + "(3,4,'2099-06-03 10:00','2099-06-03 10:30','booked',8,3,2,1,'初始会议'),"
                + "(3,4,'2099-06-04 10:00','2099-06-04 10:30','open',null,3,1,0,'次日会议')");
        sql.execute("insert into kg_interview(app_id,slot_id,status,remark) values(7,1,'booked','旧邀请'),(8,2,'booked','旧邀请')");
        Class<?> meetings=com.ruoyi.kangaroo.ext.staff.KgStaffInterviewService.class;
        assertThrows(ServiceException.class,()->tx.execute(s->ReflectionTestUtils.invokeMethod(meetings,"updateMeetingForBooking",db,1L,1L,7L,9L,"外店","staff:99")));
        tx.execute(s->ReflectionTestUtils.invokeMethod(meetings,"updateMeetingForBooking",db,1L,1L,7L,3L,"更新后的会议","staff:22"));
        assertEquals(2,sql.queryForObject("select count(*) from kg_interview_slot where meeting_info='更新后的会议'",Integer.class));
        assertEquals("次日会议",sql.queryForObject("select meeting_info from kg_interview_slot where slot_id=3",String.class));
        tx.execute(s->{service.offerInterview(1L,user,p("startTime","2099-06-03 10:00:00","endTime","2099-06-03 10:30:00","capacity",3,"meetingInfo","自己的候选会议"));return null;});
        context.role="merchant";
        long offer=sql.queryForObject("select offer_id from kg_interview_offer",Long.class);
        assertEquals("更新后的会议",tx.execute(s->service.chooseInterviewOffer(1L,offer,merchant)).getRemark());
    }

    @Test void merchantAcceptingAnOfferSetsTheInvitationForAnEmptyPublicGroup() {
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status,capacity,seat_no) values"
                + "(3,'2099-06-03 10:00','2099-06-03 10:30','open',2,1),"
                + "(3,'2099-06-03 10:00','2099-06-03 10:30','open',2,2)");
        tx.execute(s->{service.offerInterview(1L,user,p("startTime","2099-06-03 10:00:00","endTime","2099-06-03 10:30:00","capacity",2,"meetingInfo","商家确认的邀请"));return null;});
        context.role="merchant";
        long offer=sql.queryForObject("select offer_id from kg_interview_offer",Long.class);
        assertEquals("商家确认的邀请",tx.execute(s->service.chooseInterviewOffer(1L,offer,merchant)).getRemark());
        assertEquals(2,sql.queryForObject("select count(*) from kg_interview_slot where meeting_info='商家确认的邀请'",Integer.class));
    }

    @Test void aFullPublicSessionCanCloseWithoutCancellingEitherBooking() {
        sql.execute("insert into kg_interview_slot(store_id,start_time,end_time,status,booked_app_id,capacity,seat_no) values "
                + "(3,'2099-06-03 10:00','2099-06-03 10:30','booked',7,2,1),(3,'2099-06-03 10:00','2099-06-03 10:30','booked',8,2,2)");
        StaffSupport.Ctx ctx=mock(StaffSupport.Ctx.class); ctx.storeId=3L;
        when(staff.ctx(3L)).thenReturn(ctx);
        KgStaffSlotService staffSlots=new KgStaffSlotService(db,staff);
        assertEquals(1L,KgJdbc.asLong(staffSlots.list(3L).get(0).get("canClose")));
        tx.execute(s->{staffSlots.close(3L,1L);return null;});
        assertEquals(2,sql.queryForObject("select count(*) from kg_interview_slot where status='booked' and seat_closed=1",Integer.class));
        assertEquals("closed",staffSlots.list(3L).get(0).get("status"));
        assertEquals(0L,KgJdbc.asLong(staffSlots.list(3L).get(0).get("canClose")));
        slots.releaseSlot(2L,8L);
        assertTrue(slots.selectOpenSlots(3L,4L).isEmpty());
    }

    @Test void offerActionsMustRefreshAfterApplicationMovesEvenWhenStageStaysTheSame() {
        context.role="manager";
        long offer=add(manager,"");
        TransactionTemplate move=new TransactionTemplate(tx.getTransactionManager());
        move.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        tx.execute(action->{
            assertEquals(3,sql.queryForObject("select store_id from kg_application where app_id=1",Integer.class));
            move.execute(s->sql.update("update kg_application set store_id=8 where app_id=1"));
            // The older transaction still reads the original store until it issues the locking read.
            assertEquals(3,sql.queryForObject("select store_id from kg_application where app_id=1",Integer.class));
            ServiceException conflict=assertThrows(ServiceException.class,()->service.removeInterviewOffer(1L,offer,manager));
            assertEquals(409,conflict.getCode());
            return null;
        });
        assertThrows(ServiceException.class,()->tx.execute(s->{service.offerInterview(1L,user,p("startTime","2099-06-03 12:00:00","endTime","2099-06-03 12:30:00"));return null;}));
        context.role="merchant";
        assertThrows(ServiceException.class,()->tx.execute(s->service.chooseInterviewOffer(1L,offer,merchant)));
        assertEquals(1,sql.queryForObject("select count(*) from kg_interview_offer",Integer.class));
        assertEquals(0,sql.queryForObject("select count(*) from kg_interview_slot",Integer.class));
    }

    @Test void offersKeepTheEndDateWhenAnInterviewCrossesMidnight() {
        tx.execute(s->{service.offerInterview(1L,user,p("startTime","2099-12-31 23:45:00","endTime","2100-01-01 00:15:00"));return null;});
        Map<String,Object> offer=service.interviewOffers(1L,user).get(0);
        assertEquals("2099-12-31 23:45",offer.get("startTime"));
        assertEquals("2100-01-01 00:15",offer.get("endTime"));
    }
}
