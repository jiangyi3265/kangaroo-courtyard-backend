package com.ruoyi.kangaroo.ext.staff;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.domain.KgApplication;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.mapper.KgApplicationMapper;
import com.ruoyi.kangaroo.security.*;
import com.ruoyi.kangaroo.service.IKgStaffGrantService;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

/** Each run creates its own empty local MySQL schema. No delivery or external accounts. */
class KgWorkEndIT {
    String schema;
    JdbcTemplate root, sql;
    DataSource ds;
    TransactionTemplate tx;
    KgWorkEndService work;
    AppLoginUser user=actor(1), merchant=actor(2), manager=actor(3);
    static AppLoginUser actor(long id) { AppLoginUser a=new AppLoginUser();a.setUserId(id);a.setNickname("测试");return a; }
    DataSource source(String schema) {
        return new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/"+schema+"?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false","root",System.getenv("KG_TEST_DB_PASSWORD"));
    }
    @BeforeEach void setup() throws Exception {
        Assumptions.assumeTrue(System.getenv("KG_TEST_DB_PASSWORD") != null);
        schema="kg_work_end_it_"+UUID.randomUUID().toString().replace("-","");
        root=new JdbcTemplate(source(""));root.execute("create database "+schema+" character set utf8mb4");
        ds=source(schema);sql=new JdbcTemplate(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));
        sql.execute("create table kg_job(job_id bigint primary key,job_type varchar(20),recruit_store_id bigint)");
        sql.execute("create table kg_app_user(user_id bigint primary key)");
        sql.execute("create table kg_application(app_id bigint primary key,job_id bigint,app_user_id bigint,store_id bigint,status varchar(32),"+
                "del_flag char(1) default '0',offboard_time datetime,volunteer_done_time datetime,offboard_by varchar(64),offboard_note varchar(180),update_time datetime)");
        sql.execute("create table kg_application_log(log_id bigint auto_increment primary key,app_id bigint,from_status varchar(32),to_status varchar(32),operator_type varchar(12),operator_id varchar(64),operator_name varchar(64),reason varchar(255),create_time datetime)");
        String migration=new String(Files.readAllBytes(Paths.get("../sql/kangaroo/V122__work_end_request.sql")),StandardCharsets.UTF_8);
        int at=migration.indexOf("create table if not exists kg_work_end_request");
        sql.execute(migration.substring(at,migration.indexOf(";",at)));
        sql.update("insert into kg_job values (1,'volunteer',20),(2,'fulltime',null),(3,'online',null),(4,'parttime',null)");
        sql.update("insert into kg_app_user values(1)");
        sql.update("insert into kg_application(app_id,job_id,app_user_id,store_id,status) values(7,1,1,10,'onboarded')");
        work=new KgWorkEndService();IKgStaffGrantService grants=mock(IKgStaffGrantService.class);
        for (AppLoginUser a : new AppLoginUser[]{merchant,manager}) {
            StaffGrantView g=new StaffGrantView();g.setActive(true);g.setStoreId(a==merchant?20L:10L);g.setRoleCode(a==merchant?"merchant":"manager");
            StaffGrantView cityOnly=new StaffGrantView();cityOnly.setRoleCode("manager");cityOnly.setActive(true);
            when(grants.loadActiveGrantViews(a.getUserId())).thenReturn(java.util.Arrays.asList(cityOnly,g));
        }
        ReflectionTestUtils.setField(work,"db",new KgJdbc(ds));
        ReflectionTestUtils.setField(work,"grants",grants);
        ReflectionTestUtils.setField(work,"support",mock(StaffSupport.class));
    }
    @AfterEach void cleanup() { if (schema!=null && schema.matches("kg_work_end_it_[a-f0-9]{32}") && root!=null) root.execute("drop database "+schema); }
    Map<String,Object> act(AppLoginUser who,String action,int rev) {
        return tx.execute(s -> work.change(who,7L,who!=user,p("action",action,"revision",rev,"reason","双方已沟通离岗")));
    }
    @Test void userRequestCanBeApprovedByManagingHost() {
        assertEquals(true,act(user,"request",0).get("pending"));
        StaffSupport notifications = (StaffSupport) ReflectionTestUtils.getField(work, "support");
        verify(notifications).notifyUser(eq(1L),eq("apply"),eq("义工申请提前离职"),anyString(),
                eq("application"),eq(7L),eq("/pages/jobs/interview?appId=7&focus=workEnd"));
        for (long store : new long[]{10L,20L}) {
            verify(notifications).notifyStore(eq(store),eq("apply"),eq("义工申请提前离职"),anyString(),
                    eq("application"),eq(7L),eq("/pages/staff/applications?appId=7&storeId="+store+"&focus=workEnd"));
        }
        assertThrows(ServiceException.class,()->act(user,"approve",1));
        assertEquals(true,act(manager,"approve",1).get("ended"));
        assertThrows(ServiceException.class,()->act(merchant,"approve",1));
        assertEquals(2,sql.queryForObject("select count(*) from kg_application_log",Integer.class));
    }
    @Test void merchantRequiresUserConsentAndRejectionsCanBeRetried() {
        act(merchant,"request",0);
        assertThrows(ServiceException.class,()->act(manager,"finish",1));
        assertThrows(ServiceException.class,()->act(merchant,"approve",1));
        assertTrue((Boolean)act(user,"reject",1).get("rejected"));
        assertThrows(ServiceException.class,()->act(merchant,"request",0));
        act(merchant,"request",2);
        assertEquals(true,act(user,"approve",3).get("ended"));
    }
    @Test void managerCanMarkEndedWithoutAnyRequestAndOtherUsersCannotRead() {
        assertThrows(ServiceException.class,()->work.detail(actor(999),7L,false));
        assertThrows(ServiceException.class,()->act(merchant,"finish",0));
        assertEquals(true,act(manager,"finish",0).get("ended"));
        assertNotNull(sql.queryForObject("select offboard_time from kg_application where app_id=7",java.sql.Timestamp.class));
    }
    @Test void twoOnboardingTransactionsCannotBothAcquireAPosition() throws Exception {
        sql.update("update kg_application set status='contract_signed', job_id=4 where app_id=7");
        sql.update("insert into kg_application(app_id,job_id,app_user_id,store_id,status) values(8,4,1,20,'contract_signed')");
        KgApplicationMapper mapper=mapper();
        java.util.concurrent.CountDownLatch start=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.List<java.util.concurrent.Future<Boolean>> futures=new java.util.ArrayList<>();
            for (long id : new long[]{7,8}) futures.add(pool.submit(() -> {
                start.await();
                return tx.execute(s -> {
                    mapper.lockApplicant(1L);
                    if (mapper.activePosition(1L,id) != null) return false;
                    return sql.update("update kg_application set status='onboarded' where app_id=?",id) == 1;
                });
            }));
            start.countDown();
            boolean first=futures.get(0).get(5,java.util.concurrent.TimeUnit.SECONDS);
            boolean second=futures.get(1).get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertNotEquals(first,second);
            assertEquals(1,sql.queryForObject("select count(*) from kg_application where status='onboarded'",Integer.class));
        } finally { pool.shutdownNow(); }
    }
    @Test void existingDuplicatePositionsAreNeverTreatedAsPendingApplications() throws Exception {
        KgApplicationMapper mapper=mapper();
        sql.update("insert into kg_application(app_id,job_id,app_user_id,store_id,status) values(8,4,1,20,'onboarded')");
        tx.execute(s -> {
            mapper.lockApplicant(1L);
            assertEquals(8L,mapper.activePosition(1L,7L));
            assertEquals(7L,mapper.activePosition(1L,8L));
            assertTrue(mapper.pendingPositions(1L,7L).isEmpty());
            return null;
        });
        assertEquals(2,sql.queryForObject("select count(*) from kg_application where status='onboarded' and offboard_time is null",Integer.class));
    }

    @Test void savedWorkEndNotificationsReachTheSameSectionAsNewMessages() {
        com.ruoyi.kangaroo.domain.KgMessage m=new com.ruoyi.kangaroo.domain.KgMessage();
        m.setBizType("application");
        for (String title : new String[]{"义工申请提前离职","商家申请协商提前结束","本段工作已结束","提前结束申请未获同意"}) {
            m.setTitle(title);
            for (String route : new String[]{"/pages/jobs/interview?appId=7","/pages/staff/applications?appId=7&storeId=20"}) {
                m.setRoute(route);
                assertEquals(route+"&focus=workEnd",m.getRoute());
                m.setRoute(m.getRoute());
                assertEquals(route+"&focus=workEnd",m.getRoute());
            }
        }
        m.setTitle("安排面试");m.setRoute("/pages/jobs/interview?appId=7");
        assertEquals("/pages/jobs/interview?appId=7",m.getRoute());
    }

    private KgApplicationMapper mapper() throws Exception {
        SqlSessionFactoryBean factory=new SqlSessionFactoryBean();factory.setDataSource(ds);
        factory.setTypeAliases(KgApplication.class);factory.setMapperLocations(new ClassPathResource("mapper/kangaroo/KgApplicationMapper.xml"));
        return new SqlSessionTemplate(factory.getObject()).getMapper(KgApplicationMapper.class);
    }

    @Test void exclusiveQueriesIncludeOnlyOnsiteJobsAndReleaseAfterDeparture() throws Exception {
        KgApplicationMapper mapper=mapper();
        sql.update("insert into kg_application(app_id,job_id,app_user_id,store_id,status) values(8,4,1,20,'contract_signed'),(9,3,1,20,'submitted'),(10,1,1,20,'withdrawn'),(11,2,1,20,'submitted')");
        tx.execute(s -> { assertEquals(1L,mapper.lockApplicant(1L));assertEquals(7L,mapper.activePosition(1L,8L));
            assertEquals(Arrays.asList(8L,11L),mapper.pendingPositions(1L,7L));return null; });
        act(manager,"finish",0);
        assertNull(mapper.activePosition(1L,8L));
    }
}
