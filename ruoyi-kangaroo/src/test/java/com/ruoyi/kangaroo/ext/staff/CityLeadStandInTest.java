package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.util.ReflectionTestUtils.*;

import java.util.*;
import org.junit.jupiter.api.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgChatReception;
import com.ruoyi.kangaroo.ext.manage.KgManageService;
import com.ruoyi.kangaroo.ext.manage.KgTaskService;
import com.ruoyi.kangaroo.ext.operations.OpsScope;
import com.ruoyi.kangaroo.ext.stay.KgStayCommentService;
import com.ruoyi.kangaroo.ext.user.KgCityService;
import com.ruoyi.kangaroo.security.AppLoginUser;
import com.ruoyi.kangaroo.service.IKgMessageService;

class CityLeadStandInTest {
    private final KgJdbc db = mock(KgJdbc.class);
    private final StaffSupport support = mock(StaffSupport.class);
    private final CityLeadScope leads = mock(CityLeadScope.class);
    private final String old = RolePhase.code();
    private final StaffSupport.Ctx ctx = new StaffSupport.Ctx();

    @BeforeEach void begin() {
        RolePhase.set(RolePhase.NEW);
        ctx.storeId=10L;
        ctx.role="city_lead";
        ctx.me=mock(AppLoginUser.class);
        when(ctx.me.getUserId()).thenReturn(15L);
        when(ctx.me.hasStoreAccess(10L)).thenReturn(true);
    }
    @AfterEach void restore() { RolePhase.set(old); }

    @Test void policyRegistrarChecksLiveScopeAndPhase() {
        KgInsuranceService service=new KgInsuranceService();
        setField(service,"cityLeads",leads);
        when(leads.covers(15L,10L)).thenReturn(true);
        assertTrue(service.cityRegistrar(15L,10L));
        assertFalse(service.cityRegistrar(15L,11L));
        RolePhase.set(RolePhase.LEGACY);
        assertFalse(service.cityRegistrar(15L,10L));
    }
    @Test void paidPolicyNotifiesOnlyNonInsuredStandInsDuringVacancy() {
        KgInsuranceFinance finance=new KgInsuranceFinance();
        IKgMessageService messages=mock(IKgMessageService.class);
        setField(finance,"db",db); setField(finance,"support",support);
        setField(finance,"cityLeads",leads); setField(finance,"messages",messages);
        when(db.must(anyString(),anyMap(),anyString())).thenReturn(p("storeId",10L,"appUserId",11L,"payerUserId",12L));
        when(leads.leadsOf(10L)).thenReturn(Arrays.asList(11L,15L));
        when(db.list(contains("g.role_code='manager'"),anyMap())).thenReturn(Arrays.asList(p("appUserId",15L)));
        invokeMethod(finance,"paidNotice",20L);
        verify(messages).send(eq(15L),eq("staff"),anyString(),anyString(),anyString(),eq("insurance_policy"),eq(20L),endsWith("storeId=10&applyId=20&registrationRole=city_lead"));
        verify(messages,never()).send(eq(11L),anyString(),anyString(),anyString(),anyString(),eq("insurance_policy"),anyLong(),anyString());
        when(db.list(contains("g.role_code='manager'"),anyMap())).thenReturn(Arrays.asList(p("appUserId",16L)));
        invokeMethod(finance,"paidNotice",21L);
        verify(messages,never()).send(eq(15L),anyString(),anyString(),anyString(),anyString(),eq("insurance_policy"),eq(21L),anyString());
    }
    @Test void offersAndClosedJobArchivingRequireNewPhaseForLead() {
        assertTrue(RolePhase.interviewOfferStaff("city_lead"));
        KgStaffJobService jobs=new KgStaffJobService();
        setField(jobs,"db",db); setField(jobs,"support",support);
        when(db.update(contains("status='closed'"),eq(p("ids",Arrays.asList(4L),"s",10L,"u","staff:15")))).thenReturn(1);
        assertEquals(1,jobs.batch(ctx,Arrays.asList(4L),"archive"));
        RolePhase.set(RolePhase.LEGACY);
        assertFalse(RolePhase.interviewOfferStaff("city_lead"));
        assertThrows(ServiceException.class,()->jobs.batch(ctx,Arrays.asList(4L),"archive"));
    }
    @Test void contactSelectsActiveManagerBeforeNonApplicantLead() {
        KgChatReception reception=new KgChatReception();
        KgCityService cities=mock(KgCityService.class);
        setField(reception,"db",db); setField(reception,"cities",cities); setField(reception,"cityLeads",leads);
        when(cities.jobCity("大理")).thenReturn("大理");
        when(db.one(contains("nullif(j.city"),anyMap())).thenReturn(p("city","大理"));
        when(leads.leadsOf(10L)).thenReturn(Arrays.asList(12L,15L));
        when(db.one(contains("'city_lead' role_code"),eq(p("u",15L)))).thenReturn(p("appUserId",15L));
        assertEquals(15L,reception.volunteerContact(10L,90L,12L));
        when(db.list(contains("g.role_code='manager'"),anyMap())).thenReturn(Arrays.asList(p("city","大理","appUserId",19L)));
        assertEquals(19L,reception.volunteerContact(10L,90L,12L));
        when(db.one(contains("select coordinator_user_id"),anyMap())).thenReturn(p("coordinatorUserId",15L));
        assertEquals(15L,reception.volunteerContact(10L,90L,12L));
        assertEquals(19L,reception.volunteerContact(10L,90L,15L));
        assertNull(reception.volunteerContact(11L,90L,19L));
    }
    @Test void cityInboxAcceptsAddressedWorkWithinChosenCityOnly() throws Exception {
        org.apache.ibatis.session.Configuration config=new org.apache.ibatis.session.Configuration();
        config.getTypeAliasRegistry().registerAlias("KgMessage",com.ruoyi.kangaroo.domain.KgMessage.class);
        String path="mapper/kangaroo/KgMessageMapper.xml";
        try(java.io.InputStream in=getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in);
            new org.apache.ibatis.builder.xml.XMLMapperBuilder(in,config,path,config.getSqlFragments()).parse();
        }
        com.ruoyi.kangaroo.security.AppUserContext.set(ctx.me);
        try {
            com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(10L),"city_lead");
            com.ruoyi.kangaroo.security.AppUserContext.insuranceScope(Arrays.asList(10L,11L));
            org.apache.ibatis.mapping.MappedStatement statement=config.getMappedStatement("com.ruoyi.kangaroo.mapper.KgMessageMapper.selectAppMessages");
            Map<String,Object> params=p("recipientId",15L,"mode","staff","category",null,"msgId",1L);
            String city=statement.getBoundSql(params).getSql();
            assertTrue(city.contains("work_store.store_id in"));
            assertTrue(city.contains("registrationRole=city_lead"));
            assertTrue(city.contains("seat.app_user_id="));
            com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(12L),"merchant");
            assertFalse(statement.getBoundSql(params).getSql().contains("work_store.store_id in"));
        } finally { com.ruoyi.kangaroo.security.AppUserContext.remove(); }
    }

    @Test void taskExecutionUsesActualStoreGrant() {
        KgTaskService tasks=new KgTaskService();
        setField(tasks,"db",db); setField(tasks,"cityLeads",leads);
        when(leads.covers(15L,10L)).thenReturn(true);
        when(db.one(contains("select g.role_code"),anyMap())).thenReturn(null);
        assertEquals("city_lead",invokeMethod(tasks,"roleAt",15L,10L));
        assertNull(invokeMethod(tasks,"roleAt",15L,12L));
    }
    @Test void bothReportRolesBelongToLeadButOnlyVacantRoleSendsReminder() {
        OpsScope scope=new OpsScope();
        CityGrantScope secondary=mock(CityGrantScope.class);
        setField(scope,"db",db); setField(scope,"leads",leads); setField(scope,"cityGrants",secondary);
        when(db.one(contains("select nickname"),anyMap())).thenReturn(p("nickname","代岗人"));
        Map<String,Object> store=p("storeId",10L,"cityId",1L,"cityName","大理","storeName","一店");
        when(leads.stores(15L)).thenReturn(Collections.singletonMap(10L,store));
        when(leads.leadsOf(10L)).thenReturn(Arrays.asList(15L,21L));
        when(db.list(contains("c.name city_name"),anyMap())).thenReturn(Arrays.asList(store));
        when(secondary.holderIds(10L,Arrays.asList("keeper"))).thenReturn(Arrays.asList(17L));
        assertEquals(1,scope.owned(15L).size());
        List<Map<String,Object>> duties=scope.reportingDuties(15L);
        assertEquals(1,duties.size());
        assertEquals("manager",duties.get(0).get("roleCode"));
        assertEquals(15L,duties.get(0).get("ownerId"));
        assertEquals(10L,duties.get(0).get("dutyStoreId"));
    }
    @Test void dualRoleReportUsesRealGrantAndOnlyAssignedVacancies() {
        org.springframework.jdbc.datasource.DriverManagerDataSource source=new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:dual"+System.nanoTime()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        org.springframework.jdbc.core.JdbcTemplate sql=new org.springframework.jdbc.core.JdbcTemplate(source);
        sql.execute("create table kg_store(store_id bigint,store_name varchar,city varchar,cover varchar,address varchar,status varchar,del_flag varchar)");
        sql.execute("create table kg_city(city_id bigint,name varchar,full_name varchar,status varchar)");
        sql.execute("create table kg_staff_grant(grant_id bigint,store_id bigint,city_id bigint,app_user_id bigint,role_code varchar,status varchar,del_flag varchar,revoked_by varchar)");
        sql.execute("create table kg_app_user(user_id bigint,nickname varchar,status varchar,del_flag varchar)");
        sql.update("insert into kg_city values(2,'大理','大理市','0')");
        for(int store=1;store<=4;store++)sql.update("insert into kg_store values(?,?,'大理','','','0','0')",store,"门店"+store);
        sql.update("insert into kg_app_user values(15,'兼任','0','0'),(22,'小院','0','0')");
        sql.update("insert into kg_staff_grant values(1,null,2,15,'city_lead','0','0',null),(2,1,null,15,'keeper','0','0',null),(3,2,null,22,'keeper','0','0',null)");
        KgJdbc jdbc=new KgJdbc(source);
        CityLeadScope realLeads=new CityLeadScope(); KgCityService cities=mock(KgCityService.class);
        when(cities.jobCity(anyString())).thenAnswer(i->i.getArgument(0));
        setField(realLeads,"cities",cities); setField(realLeads,"db",jdbc);
        OpsScope scope=new OpsScope(); setField(scope,"db",jdbc); setField(scope,"leads",realLeads); setField(scope,"cityGrants",mock(CityGrantScope.class));
        Map<String,Object> own=scope.requireOwned(15,2,"keeper");
        assertNotEquals(true,own.get("standIn"));
        assertEquals(Arrays.asList(1L),OpsScope.ids(own));
        assertEquals(Arrays.asList(3L,4L),OpsScope.ids(scope.requireOwned(15,2,"keeper",true)));
        assertEquals(3,scope.reportingDuties(15).size());
        assertFalse(scope.canFill(15,p("ownerId",15L,"cityId",2L,"roleCode","keeper","standIn",1,"bizDate","2026-11-24","storeIds",Arrays.asList(2L)),java.time.LocalDate.parse("2026-11-24")));
        com.ruoyi.kangaroo.ext.operations.OpsJobs jobs=new com.ruoyi.kangaroo.ext.operations.OpsJobs();
        com.ruoyi.kangaroo.ext.operations.OpsNotices notices=mock(com.ruoyi.kangaroo.ext.operations.OpsNotices.class);
        setField(jobs,"scope",scope);setField(jobs,"db",db);setField(jobs,"notices",notices);
        when(db.count(contains("kg_mediation_case"),anyMap())).thenReturn(1L);
        invokeMethod(jobs,"overdue",java.time.LocalDateTime.parse("2026-11-24T18:30"));
        verify(notices).send(eq(2L),eq(15L),eq("overdue:2026-11-24:2:keeper"),anyString(),anyString(),anyString(),eq(2L),anyString());
        verify(notices).send(eq(2L),eq(15L),eq("overdue:2026-11-24:2:keeper:standIn"),anyString(),anyString(),anyString(),eq(2L),endsWith("storeId=3"));
        RolePhase.set(RolePhase.LEGACY);
        assertEquals(1,scope.reportingDuties(15).size());
        assertThrows(ServiceException.class,()->scope.requireOwned(15,2,"keeper",true));
    }
    @Test void assignmentIncludesOnlyScopedLeadAndResumeReadRequiresReceipt() {
        KgWorkbenchService work=new KgWorkbenchService();
        setField(work,"db",db); setField(work,"support",support);
        when(support.coveredCityLeads(10L)).thenReturn(Arrays.asList(15L));
        when(db.one(contains("nickname name"),anyMap())).thenReturn(p("userId",15L,"name","甲"));
        assertEquals(15L,work.staffs(10L,true).get(0).get("userId"));
        assertTrue(work.staffs(11L).isEmpty());
        KgResumeShareService shares=new KgResumeShareService(db,support,work);
        when(db.one(contains("from kg_resume_forward"),anyMap())).thenReturn(p("targetStoreId",10L,"appId",90L));
        when(support.ctx(10L)).thenReturn(ctx);
        assertThrows(ServiceException.class,()->shares.view(1L));
        verify(db,never()).one(contains("a.real_name,a.age"),anyMap());
        when(db.count(contains("from kg_resume_forward_recipient"),eq(p("u",15L,"id",1L)))).thenReturn(1L);
        when(support.coveredCityLeads(10L)).thenReturn(Collections.singletonList(15L));
        when(db.one(contains("a.real_name,a.age"),anyMap())).thenReturn(p("realName","王甲","appUserId",12L));
        assertFalse(shares.view(1L).containsKey("appUserId"));
        // 签收表或原消息（不看是否已删）任一能证明是收件人即可：删掉消息不影响查看
        verify(db,never()).count(contains("del_flag"),anyMap());
    }
    @Test void resumeReadFallsBackOnlyToMessagesTheForwardActuallySent() {
        KgWorkbenchService work=new KgWorkbenchService();
        setField(work,"db",db); setField(work,"support",support);
        KgResumeShareService shares=new KgResumeShareService(db,support,work);
        when(support.ctx(10L)).thenReturn(ctx);
        when(db.one(contains("from kg_resume_forward"),anyMap())).thenReturn(p("targetStoreId",10L,"appId",90L,"msgIds","70,71"));
        when(support.coveredCityLeads(10L)).thenReturn(Collections.singletonList(15L));
        when(db.one(contains("a.real_name,a.age"),anyMap())).thenReturn(p("realName","王甲","appUserId",12L));
        // 挂了同一转发号、但消息号不在这次转发里的消息不算
        when(db.count(contains("msg_id in (:m)"),eq(p("u",15L,"id",1L,"m",Arrays.asList(99L))))).thenReturn(1L);
        assertThrows(ServiceException.class,()->shares.view(1L));
        when(db.count(contains("msg_id in (:m)"),eq(p("u",15L,"id",1L,"m",Arrays.asList(70L,71L))))).thenReturn(1L);
        assertFalse(shares.view(1L).containsKey("appUserId"));
    }
    @Test void returnedWeeklyAlsoReachesStillAuthorizedOriginalAuthor() {
        KgManageService manage=new KgManageService();
        setField(manage,"db",db); setField(manage,"support",support);
        when(db.must(contains("kg_weekly_report"),anyMap(),anyString())).thenReturn(p("storeId",10L,"weekStart","2026-11-16","submittedBy",15L,"reportType","recruit","status","submitted","version",1));
        when(db.list(contains("select app_user_id from kg_staff_grant"),anyMap())).thenReturn(Arrays.asList(p("appUserId",16L)));
        when(support.coveredCityLeads(10L)).thenReturn(Arrays.asList(15L,17L));
        manage.weeklyReturn(20L,"请补充","平台");
        verify(support).notifyStaff(eq(15L),anyString(),anyString(),anyString(),eq("weekly_report"),eq(20L),endsWith("reportId=20&as=recruit&storeId=10"));
        verify(support,never()).notifyStaff(eq(17L),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }
    @Test void specialistAndApprovedCommentExcludeAuthorWhenStaffMissing() {
        KgOnlineTaskService jobs=new KgOnlineTaskService();
        setField(jobs,"db",db); setField(jobs,"support",support);
        when(support.coveredCityLeads(10L)).thenReturn(Arrays.asList(15L,19L));
        assertEquals(1,jobs.notifyManagersOfSpecialistTask(ctx,32L,p("title","线上任务")));
        verify(support).notifyStaff(eq(19L),anyString(),anyString(),anyString(),eq("job"),eq(32L),endsWith("jobId=32&storeId=10"));
        KgStayCommentService comments=new KgStayCommentService();
        setField(comments,"db",db); setField(comments,"support",support);
        when(db.must(contains("kg_stay_comment"),anyMap(),anyString())).thenReturn(p("storeId",10L,"stayId",4L,"appUserId",15L,"status","pending","content","评价"));
        when(db.update(contains("update kg_stay_comment"),anyMap())).thenReturn(1);
        comments.approve(33L,"平台");
        verify(support).notifyStaff(eq(19L),anyString(),anyString(),anyString(),anyString(),eq(33L),endsWith("storeId=10&commentId=33"));
        verify(support,never()).notifyStaff(eq(15L),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }
    @Test void urgentRecruitingFallsBackOnlyOnSelectedEmployeeChannels() {
        KgDispatchService dispatch=new KgDispatchService();
        setField(dispatch,"db",db); setField(dispatch,"support",support);
        when(db.must(contains("from kg_job j join kg_store"),anyMap(),anyString())).thenReturn(p("jobId",32L,"storeId",10L,"title","换工","status","published","headcount",2,"hiredCount",1));
        when(support.coveredCityLeads(10L)).thenReturn(Arrays.asList(15L,19L));
        when(support.notifyStaffWithId(eq(19L),anyString(),anyString(),anyString(),eq("job"),eq(32L),anyString())).thenReturn(100L);
        String until=StaffSupport.fmt(StaffSupport.addDays(new Date(),1),"yyyy-MM-dd HH:mm");
        assertEquals(1,dispatch.urgent(ctx,32L,1,until,Arrays.asList("manager"),false).get("cityLeadNotified"));
        assertNull(dispatch.urgent(ctx,32L,1,until,Collections.emptyList(),false).get("cityLeadNotified"));
    }
}
