package com.ruoyi.kangaroo.ext.operations;

import java.time.*;
import java.math.*;
import java.util.*;
import java.nio.file.*;
import java.io.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.governance.KgMediationService;
import com.ruoyi.kangaroo.security.StaffGrantView;
import com.ruoyi.kangaroo.service.IKgStaffGrantService;
import com.ruoyi.kangaroo.ext.staff.*;
import com.ruoyi.kangaroo.ext.user.KgCityService;
import com.ruoyi.kangaroo.security.admin.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.operations.OpsRules.*;

/** Synthetic records only; the runner enforces a UUID-named localhost database. */
class OperationsDatabaseTest {
    static com.ruoyi.kangaroo.mapper.KgMessageMapper messages;static KgJdbc db;static TransactionTemplate tx;static OpsScope scope;static OpsMetrics metrics;static OpsTargets targets;static OpsDaily daily;static OpsMonthly monthly;static OpsQueries queries;static OpsNotices notices;static OpsJobs jobs;static StaffSupport staff;
    static final long CITY=88001,OTHER=88002,KEEPER=89001,MANAGER=89002,LEAD=89003,STRANGER=89004,STORE=87001;
    static String previousRolePhase;
    static KgMediationService mediation;
    static IKgStaffGrantService staffGrants;
    @AfterAll static void restoreRolePhase(){if(previousRolePhase!=null)RolePhase.set(previousRolePhase);}
    @BeforeAll static void init()throws Exception{
        previousRolePhase=RolePhase.code();
        String name=System.getenv("KG_MEMBER_TEST_DB");assertNotNull(name);assertTrue(name.matches("kg_member_exec_[a-f0-9]{32}"));
        DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/"+name+"?useUnicode=true&characterEncoding=UTF-8&serverTimezone=Asia/Shanghai",System.getenv("KG_MEMBER_TEST_USER"),System.getenv("KG_TEST_DB_PASSWORD"));
        db=new KgJdbc(ds);tx=new TransactionTemplate(new DataSourceTransactionManager(ds));AdminCitySqlGuard guard=new AdminCitySqlGuard(ds);guard.init();wire(db,"adminCityGuard",guard);
        org.apache.ibatis.session.Configuration cfg=new org.apache.ibatis.session.Configuration(new org.apache.ibatis.mapping.Environment("isolated",new org.mybatis.spring.transaction.SpringManagedTransactionFactory(),ds));cfg.getTypeAliasRegistry().registerAlias("KgMessage",com.ruoyi.kangaroo.domain.KgMessage.class);
        String resource="mapper/kangaroo/KgMessageMapper.xml";try(InputStream stream=OperationsDatabaseTest.class.getClassLoader().getResourceAsStream(resource)){new org.apache.ibatis.builder.xml.XMLMapperBuilder(stream,cfg,resource,cfg.getSqlFragments()).parse();}
        messages=new org.mybatis.spring.SqlSessionTemplate(new org.apache.ibatis.session.SqlSessionFactoryBuilder().build(cfg)).getMapper(com.ruoyi.kangaroo.mapper.KgMessageMapper.class);
        KgCityService city=mock(KgCityService.class);when(city.jobCity(anyString())).thenAnswer(i->i.getArgument(0));CityGrantScope grants=new CityGrantScope();wire(grants,"db",db,"cities",city);CityLeadScope leads=new CityLeadScope();wire(leads,"db",db,"cities",city,"cityGrants",grants);RolePhase.set("new");
        scope=new OpsScope();wire(scope,"db",db,"cityGrants",grants,"leads",leads);metrics=new OpsMetrics();wire(metrics,"db",db);targets=new OpsTargets();wire(targets,"db",db,"scope",scope,"metrics",metrics);OpsForms forms=new OpsForms();wire(forms,"db",db,"scope",scope);daily=new OpsDaily();wire(daily,"db",db,"scope",scope,"metrics",metrics,"targets",targets,"forms",forms);monthly=new OpsMonthly();wire(monthly,"db",db,"scope",scope,"metrics",metrics,"targets",targets);queries=new OpsQueries();wire(queries,"db",db,"scope",scope);
        staffGrants=mock(IKgStaffGrantService.class);mediation=new KgMediationService();wire(mediation,"db",db,"opsScope",scope,"cityScope",leads,"grants",staffGrants);
        staff=mock(StaffSupport.class);notices=new OpsNotices();wire(notices,"db",db,"scope",scope,"monthly",monthly,"staff",staff,"tx",tx);jobs=new OpsJobs();wire(jobs,"db",db,"scope",scope,"daily",daily,"monthly",monthly,"notices",notices,"mediation",mediation);
        db.update("insert into kg_city(city_id,name,full_name,status) values(88001,'测试甲市','测试甲市','0'),(88002,'测试乙市','测试乙市','0')",p());
        for(long id:Arrays.asList(KEEPER,MANAGER,LEAD,STRANGER))db.insert("kg_app_user",p("user_id",id,"openid","ops-fixture-"+id,"nickname","测试主理人"+id,"status","0","del_flag","0"));
        for(long id:Arrays.asList(STORE,87002L,87003L))db.insert("kg_store",p("store_id",id,"store_name","测试门店"+id,"city",id==87003?"测试乙市":"测试甲市","status","0","del_flag","0","op_type","merchant","create_time","2026-11-10 12:00:00"));
    }
    static void wire(Object obj,Object...pairs){for(int i=0;i<pairs.length;i+=2)ReflectionTestUtils.setField(obj,pairs[i].toString(),pairs[i+1]);}
    static void at(String t){Clock c=Clock.fixed(LocalDateTime.parse(t).atZone(ZONE).toInstant(),ZONE);daily.clock=c;targets.clock=c;monthly.clock=c;jobs.clock=c;}
    @BeforeEach void reset(){AdminCityContext.clear();db.update("delete from kg_ops_daily_change",p());db.update("delete from kg_ops_form_change",p());db.update("update kg_ops_form set revision=0,form_json=null",p());for(String t:Arrays.asList("kg_message","kg_pay_refund","kg_pay_order","kg_ops_notice","kg_ops_monthly","kg_ops_daily","kg_ops_target","kg_ops_result","kg_mediation_case","kg_interview","kg_online_settlement","kg_online_submission","kg_stay_calendar","kg_stay_order","kg_stay_room_type","kg_stay","kg_shop_order","kg_reimbursement","kg_activity","kg_application","kg_job","kg_staff_grant"))db.update("delete from "+t,p());
        grant(KEEPER,STORE,null,"keeper");grant(MANAGER,87002L,null,"manager");grant(LEAD,null,CITY,"city_lead");grant(STRANGER,87003L,null,"keeper");at("2026-11-15T17:30:00");org.mockito.Mockito.reset(staff);when(staff.notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString())).thenReturn(123L);
    }
    @AfterEach void clear(){AdminCityContext.clear();com.ruoyi.kangaroo.security.AppUserContext.remove();}
    static long grant(long uid,Long store,Long city,String role){return db.insert("kg_staff_grant",p("app_user_id",uid,"store_id",store,"city_id",city,"role_code",role,"status","0","del_flag","0"));}
    long target(String metric,long owner,long city,String role,int value){return number(tx.execute(s->targets.save(p("monthKey","2026-11","cityId",city,"roleCode",role,"ownerId",owner,"metricCode",metric,"targetValue",value),"test")).get("targetId"));}
    Map<String,Object> open(long uid,String role){return tx.execute(s->daily.open(uid,CITY,role,"2026-11-15"));}
    Map<String,Object> manual(String role){Map<String,Object> m=p("tomorrowPlan","明日跟进本店工作","remedies",p());if("keeper".equals(role))m.putAll(p("facilities","无","shortages","无","yesterdayIssues","无","activityPlan","周末徒步计划","offlineIncome","0","expenses",new ArrayList<>()));else m.putAll(p("agreedShops","测试门店：核对岗位","issues","无"));return m;}
    void code(int c,Runnable work){assertEquals(Integer.valueOf(c),assertThrows(ServiceException.class,work::run).getCode());}
    long activity(String status,String time,long store){return db.insert("kg_activity",p("store_id",store,"source","store","title","测试周末徒步","status",status,"start_time","2026-11-20 10:00:00","first_published_time",time,"create_time",time,"del_flag","0"));}
    long application(String type,long store,String submitted){long job=db.insert("kg_job",p("store_id",store,"job_type",type,"title","测试岗位","city","测试甲市","status","published","publish_time",submitted,"del_flag","0"));return db.insert("kg_application",p("app_no",UUID.randomUUID().toString().replace("-",""),"job_id",job,"store_id",store,"app_user_id",KEEPER,"real_name","测试申请人","phone","13900000000","submit_time",submitted,"create_time",submitted,"status","submitted","del_flag","0"));}

    @Test void springCanRegisterOperationsScheduler(){
        org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor processor=new org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor();
        try{processor.postProcessAfterInitialization(new OpsJobs(),"operationsScheduleRegistrationTest");assertEquals(1,processor.getScheduledTasks().size());}finally{processor.destroy();}
    }
    @Test void schedulerExpressionIncludesAllBeijingBusinessBoundaries()throws Exception{
        org.springframework.scheduling.annotation.Scheduled annotation=OpsJobs.class.getMethod("scheduled").getAnnotation(org.springframework.scheduling.annotation.Scheduled.class);
        ZoneId zone=ZoneId.of(annotation.zone());assertEquals(ZoneId.of("Asia/Shanghai"),zone);
        org.springframework.scheduling.support.CronExpression cron=org.springframework.scheduling.support.CronExpression.parse(annotation.cron());
        for(String time:Arrays.asList("2026-11-15T17:30:12","2026-11-15T18:00:12","2026-11-15T18:30:12","2026-12-01T00:05:12")){
            ZonedDateTime boundary=LocalDateTime.parse(time).atZone(zone);assertEquals(boundary,cron.next(boundary.minusSeconds(1)));
        }
    }
    @Test void draftFinalizationSubmissionAndFrozenHistory(){
        Map<String,Object> r=open(KEEPER,"keeper");assertEquals(0L,number(r.get("finalData")));assertEquals(false,r.get("canSubmit"));long id=number(r.get("reportId"));Map<String,Object> m=manual("keeper");m.put("offlineIncome","12.30");m.put("expenses",Arrays.asList(p("date","2026-11-15","item","采购纸巾","amount","2.10","handler","测试人"),p("date","2026-11-15","item","清洁用品","amount","3.20","handler","测试人")));
        final Map<String,Object> early=r;code(422,()->tx.execute(s->daily.save(KEEPER,id,p("revision",early.get("revision"),"manual",m),true)));
        tx.execute(s->daily.save(KEEPER,id,p("revision",early.get("revision"),"manual",m),false));at("2026-11-15T18:00:01");r=open(KEEPER,"keeper");assertEquals(1L,number(r.get("finalData")));assertEquals("12.30",((Map<?,?>)r.get("manual")).get("offlineIncome"));final Map<String,Object> complete=r;
        r=tx.execute(s->daily.save(KEEPER,id,p("revision",complete.get("revision"),"manual",m),true));assertEquals("submitted",r.get("status"));assertEquals(1230L,number(((Map<?,?>)r.get("totals")).get("totalIncomeFen")));assertEquals(530L,number(((Map<?,?>)r.get("totals")).get("totalExpenseFen")));
        activity("open","2026-11-15 12:00:00",STORE);assertEquals(r.get("auto"),open(KEEPER,"keeper").get("auto"));code(409,()->tx.execute(s->daily.save(KEEPER,id,p("revision",99,"manual",m),false)));
    }
    @Test void exactHalfOpenWindowAndCancelledActivities(){activity("open","2026-11-14 18:00:00",STORE);activity("open","2026-11-15 18:00:00",STORE);activity("cancelled","2026-11-15 13:00:00",STORE);activity("open","2026-11-15 12:00:00",87003L);Map<String,Object> c=metrics.counts(Arrays.asList(STORE),start(LocalDate.of(2026,11,15)),end(LocalDate.of(2026,11,15)));assertEquals(1L,c.get("activities"));assertNull(c.get("closureRate"));}
    @Test void workforceExecutesAllThreeLinesAndPreservesUnknownResults(){application("volunteer",87002L,"2026-11-15 12:00:00");application("online",87002L,"2026-11-15 12:00:00");Map<String,Object> r=open(MANAGER,"manager");List<?> lines=(List<?>)((Map<?,?>)r.get("auto")).get("workforce");assertEquals(3,lines.size());Map<?,?> c=(Map<?,?>)((Map<?,?>)r.get("auto")).get("counts");assertEquals(1L,number(c.get("volunteerApplications")));assertEquals(1L,number(c.get("onlineApplications")));}
    @Test void severeTargetRequiresRemedyAndSnapshotSurvivesLaterTargetEdit(){long target=target("activities",KEEPER,CITY,"keeper",30);at("2026-11-15T18:01:00");Map<String,Object> r=open(KEEPER,"keeper");Map<String,Object> m=manual("keeper");long id=number(r.get("reportId"));assertEquals("severe",((Map<?,?>)((List<?>)r.get("progress")).get(0)).get("status"));code(422,()->tx.execute(s->daily.save(KEEPER,id,p("revision",r.get("revision"),"manual",m),true)));m.put("remedies",p(String.valueOf(target),"明天发布2场，周三核对报名"));tx.execute(s->daily.save(KEEPER,id,p("revision",r.get("revision"),"manual",m),true));db.update("update kg_ops_target set target_value=1 where target_id=:id",p("id",target));assertEquals(new BigDecimal("30.00"),((Map<?,?>)((List<?>)daily.get(KEEPER,id).get("progress")).get(0)).get("target"));}
    @Test void revisionRaceAndHistoricalFabricationAreRejected(){Map<String,Object> r=open(KEEPER,"keeper");long id=number(r.get("reportId"));tx.execute(s->daily.save(KEEPER,id,p("revision",r.get("revision"),"manual",manual("keeper")),false));code(409,()->tx.execute(s->daily.save(KEEPER,id,p("revision",r.get("revision"),"manual",manual("keeper")),false)));code(422,()->tx.execute(s->daily.open(KEEPER,CITY,"keeper","2026-11-14")));code(422,()->tx.execute(s->daily.open(KEEPER,CITY,"keeper","2026-11-16")));}
    @Test void ownerCityLeadAndRevokedScope(){Map<String,Object> r=open(KEEPER,"keeper");long id=number(r.get("reportId"));assertNotNull(daily.get(LEAD,id));code(403,()->daily.get(STRANGER,id));code(403,()->tx.execute(s->daily.save(LEAD,id,p("revision",0,"manual",manual("keeper")),false)));db.update("update kg_staff_grant set status='1' where app_user_id=:u",p("u",KEEPER));code(403,()->daily.get(KEEPER,id));code(403,()->open(KEEPER,"keeper"));}
    @Test void aLeaderExcludedFromOneSnapshotStoreCannotReadTheAggregate(){grant(KEEPER,87002L,null,"keeper");Map<String,Object> r=open(KEEPER,"keeper");grant(LEAD,87002L,null,"merchant");code(403,()->daily.get(LEAD,number(r.get("reportId"))));}
    @Test void administratorScopeAppliesToReadsWritesAndTemplates(){long a=target("activities",0,CITY,"keeper",10);target("activities",0,OTHER,"keeper",20);AdminCityContext.set(Arrays.asList(CITY));assertEquals(1,targets.list("2026-11",null,null,null).size());assertEquals(1,targets.calculate(targets.list("2026-11",null,null,null),daily.now()).size());assertEquals(1,((List<?>)queries.options().get("cities")).size());code(403,()->target("activities",0,OTHER,"keeper",3));code(403,()->target("activities",0,0,"keeper",3));AdminCityContext.set(Collections.emptyList());assertTrue(targets.list("2026-11",null,null,null).isEmpty());}
    @Test void templateCopyIsIdempotentAndKeepsCityAdjustments(){target("activities",0,0,"keeper",12);assertEquals(Integer.valueOf(2),tx.execute(s->targets.copyTemplate(p("sourceMonth","2026-11","monthKey","2026-11","cityIds",Arrays.asList(CITY,OTHER)),"test")));db.update("update kg_ops_target set target_value=15 where city_id=:c",p("c",CITY));assertEquals(Integer.valueOf(0),tx.execute(s->targets.copyTemplate(p("sourceMonth","2026-11","monthKey","2026-11","cityIds",Arrays.asList(CITY,OTHER)),"test")));assertEquals(new BigDecimal("15.00"),targets.list("2026-11",CITY,null,null).get(0).get("targetValue"));}
    @Test void collaborationEvidenceCountsOnceAndCanBeRevoked(){Map<String,Object> b=p("storeId",STORE,"metricCode","managedContracts","occurredDate","2026-11-15","evidence","合同编号 TEST-001");Map<String,Object> r=tx.execute(s->targets.result(b,"tester"));Map<String,Object> c=metrics.counts(Arrays.asList(STORE),monthStart(YearMonth.of(2026,11)),daily.now());assertEquals(1L,c.get("managedContracts"));b.put("revision",r.get("revision"));b.put("status","1");tx.execute(s->targets.result(b,"tester"));assertEquals(0L,metrics.counts(Arrays.asList(STORE),monthStart(YearMonth.of(2026,11)),daily.now()).get("managedContracts"));}
    @Test void monthEndSnapshotIsImmutableAndUsesOnlySubmittedActions(){at("2026-11-15T18:01:00");Map<String,Object> r=open(KEEPER,"keeper");tx.execute(s->daily.save(KEEPER,number(r.get("reportId")),p("revision",r.get("revision"),"manual",manual("keeper")),true));at("2026-12-01T00:06:00");Map<String,Object> m=tx.execute(s->monthly.generate("2026-11",CITY,"keeper",KEEPER));assertEquals(1,((Number)((Map<?,?>)m.get("summary")).get("submittedReports")).intValue());assertNotNull(monthly.get(LEAD,number(m.get("summaryId"))));code(403,()->monthly.get(STRANGER,number(m.get("summaryId"))));activity("open","2026-11-20 12:00:00",STORE);assertEquals(m.get("summary"),tx.execute(s->monthly.generate("2026-11",CITY,"keeper",KEEPER)).get("summary"));}
    @Test void reminderReceiptsAreIdempotentAndRollBackWithFailedDelivery(){assertTrue(notices.send(CITY,KEEPER,"test:one","测试通知","内容","ops_scope",CITY,"/pages/staff/operations"));assertFalse(notices.send(CITY,KEEPER,"test:one","测试通知","内容","ops_scope",CITY,"/pages/staff/operations"));verify(staff,times(1)).notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());doThrow(new RuntimeException("simulated delivery failure")).when(staff).notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());assertThrows(RuntimeException.class,()->notices.send(CITY,KEEPER,"test:two","测试通知","内容","ops_scope",CITY,"/pages/staff/operations"));assertEquals(0,db.count("select count(*) from kg_ops_notice where event_key='test:two'",p()));}
    @Test void optedOutRecipientIsNotReportedAsDelivered(){when(staff.notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString())).thenReturn(null);assertFalse(notices.send(CITY,KEEPER,"test:disabled","测试通知","内容","ops_scope",CITY,"/pages/staff/operations"));assertFalse(notices.send(CITY,KEEPER,"test:disabled","测试通知","内容","ops_scope",CITY,"/pages/staff/operations"));verify(staff,times(1)).notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());}
    @Test void schedulerPrefillsFinalizesAndSendsOneReminderPerStage(){
        jobs.tick(LocalDateTime.of(2026,11,15,17,29));
        assertEquals(0,db.count("select count(*) from kg_ops_daily",p()));
        jobs.tick(LocalDateTime.of(2026,11,15,17,30));
        jobs.tick(LocalDateTime.of(2026,11,15,17,31));

        List<Map<String,Object>> reports=db.list("select report_id,owner_id,role_code,stand_in from kg_ops_daily order by owner_id,role_code",p());
        List<String> duties=new ArrayList<>();
        for(Map<String,Object> report:reports){
            duties.add(report.get("ownerId")+":"+report.get("roleCode")+":"+OpsScope.isStandIn(report));
        }
        assertEquals(Arrays.asList(KEEPER+":keeper:false",MANAGER+":manager:false",LEAD+":keeper:true",LEAD+":manager:true",STRANGER+":keeper:false"),duties);
        assertEquals(reports.size(),db.count("select count(*) from kg_ops_notice",p()));

        at("2026-11-15T18:00:01");
        jobs.tick(daily.now());
        assertEquals(reports.size(),db.count("select count(*) from kg_ops_daily where final_data=1",p()));
        at("2026-11-15T18:30:00");
        jobs.tick(daily.now());
        jobs.tick(daily.now());
        assertEquals(2L*reports.size(),db.count("select count(*) from kg_ops_notice",p()));
        for(Map<String,Object> report:reports){
            long uid=number(report.get("ownerId")), id=number(report.get("reportId"));
            for(String title:Arrays.asList("日报已预填","今日日报待提交")){
                verify(staff,times(1)).notifyStaffWithId(eq(uid),eq("system"),eq(title),anyString(),eq("ops_daily"),eq(id),contains("reportId="+id));
            }
        }
    }
    @Test void progressUsesChinaBusinessMonthBoundaries(){YearMonth m=YearMonth.of(2026,2);assertEquals(LocalDateTime.of(2026,1,31,18,0),monthStart(m));Map<String,Object> zero=progress(BigDecimal.TEN,BigDecimal.ZERO,m,monthStart(m),80,50);assertEquals("normal",zero.get("status"));assertEquals(28,zero.get("remainingDays"));Map<String,Object> end=progress(BigDecimal.TEN,new BigDecimal("8"),m,monthEnd(m),80,50);assertEquals("severe",end.get("status"));assertNull(end.get("dailyRequired"));assertEquals("not_applicable",progress(BigDecimal.TEN,null,m,monthEnd(m),80,50).get("status"));assertEquals(new BigDecimal("-2"),progress(BigDecimal.TEN,new BigDecimal("12"),m,monthEnd(m),80,50).get("missing"));}
    @Test void exportsContainChineseAndDoNotCreateExcelFormulas(@TempDir Path dir)throws Exception{
        at("2026-11-15T18:01:00");
        Map<String,Object> report=open(KEEPER,"keeper");
        OpsExport export=new OpsExport();
        List<List<String>> rows=export.rows(report);
        rows.add(Arrays.asList("测试内容","=HYPERLINK(\"test\")"));
        for(int i=0;i<80;i++)rows.add(Arrays.asList("长文本测试",String.join("",Collections.nCopies(5,"主理人明日跟进任务，核对支出与日报。"))));
        Path excel=Files.write(dir.resolve("report-test.xlsx"),export.excel(rows));
        Path pdf=Files.write(dir.resolve("report-test.pdf"),export.pdf(rows));
        try(InputStream stream=Files.newInputStream(excel);XSSFWorkbook book=new XSSFWorkbook(stream)){
            boolean found=false;
            for(org.apache.poi.ss.usermodel.Row row:book.getSheetAt(0)){
                for(org.apache.poi.ss.usermodel.Cell cell:row){
                    assertEquals(CellType.STRING,cell.getCellType());
                    if(cell.getStringCellValue().startsWith("=HYPERLINK"))found=true;
                }
            }
            assertTrue(found);
        }
        try(PDDocument doc=Loader.loadPDF(pdf.toFile())){
            assertTrue(doc.getNumberOfPages()>1);
            String text=new PDFTextStripper().getText(doc);
            assertTrue(text.contains("每日工作报告"));
            assertTrue(text.contains("今日平台营收"),"Chinese metric label must be searchable");
        }
    }
    @Test void personalMonthIncludesCityTargetsAndIsOnTime(){target("activities",0,CITY,"keeper",12);target("activities",KEEPER,CITY,"keeper",3);at("2026-12-01T00:06:00");Map<?,?> snap=(Map<?,?>)tx.execute(s->monthly.generate("2026-11",CITY,"keeper",KEEPER)).get("summary");assertEquals(2,((List<?>)snap.get("progress")).size());assertEquals(false,snap.get("lateSnapshot"));}
    @Test void cityOnlyGrantsSurviveAdministratorScope(){grant(KEEPER,null,CITY,"manager");AdminCityContext.set(Arrays.asList(CITY));List<Map<String,Object>> rows=queries.owners(CITY,"manager");assertTrue(rows.stream().anyMatch(r->number(r.get("ownerId"))==KEEPER));assertFalse(rows.stream().anyMatch(r->number(r.get("ownerId"))==STRANGER));}
    @Test void reportNoticesFollowSelectedIdentityAndStore(){Map<String,Object> r=open(KEEPER,"keeper");long id=number(r.get("reportId"));db.insert("kg_message",p("recipient_id",KEEPER,"mode","staff","category","system","title","日报预填","content","核对后提交","biz_type","ops_daily","biz_id",id,"route","/pages/staff/operations?reportId="+id,"read_flag","0","del_flag","0"));
        com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(STORE),"keeper");assertEquals(1,messages.countUnread(KEEPER,"staff"));
        com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(STORE),"manager");assertEquals(0,messages.countUnread(KEEPER,"staff"));assertEquals(0,messages.markAllRead(KEEPER,"staff",null,null));
        com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(87003L),"keeper");assertEquals(0,messages.countUnread(KEEPER,"staff"));
        com.ruoyi.kangaroo.security.AppUserContext.messageScope(Arrays.asList(STORE),"keeper");assertEquals(1,messages.markAllRead(KEEPER,"staff",null,null));assertEquals(0,messages.countUnread(KEEPER,"staff"));
    }
    @Test void refundLedgerCountsOnlyCurrentPartialRefundAndLegacyFallback(){
        db.insert("kg_stay_order",p("order_no","refund-fixture","stay_id",1,"store_id",STORE,"room_type_id",1,"app_user_id",KEEPER,"check_in","2026-11-10","check_out","2026-11-20","nights",10,"guest_name","测试人","guest_phone","13900000000","pay_fen",10000,"pay_no","p-test","paid_time","2026-11-01 12:00:00","refund_fen",3000,"refund_time","2026-11-15 12:00:00","del_flag","0"));
        db.insert("kg_pay_order",p("pay_no","p-test","biz_type","stay_order","biz_id",1,"app_user_id",KEEPER,"store_id",STORE,"amount",10000,"description","测试","channel","mock","status","paid"));
        db.insert("kg_pay_refund",p("refund_no","r-old","pay_no","p-test","amount",1000,"reason","测试","operator","test","status","success","success_time","2026-11-13 12:00:00"));
        db.insert("kg_pay_refund",p("refund_no","r-current","pay_no","p-test","amount",2000,"reason","测试","operator","test","status","success","success_time","2026-11-15 12:00:00"));
        at("2026-11-15T18:01:00");assertEquals(-2000L,number(((Map<?,?>)open(KEEPER,"keeper").get("totals")).get("platformIncomeFen")));
        AdminCityContext.set(Arrays.asList(CITY));Map<String,Object> snapshot=metrics.daily(Arrays.asList(STORE),"keeper",LocalDate.of(2026,11,15),end(LocalDate.of(2026,11,15)));List<?> fields=(List<?>)snapshot.get("business");assertEquals(new BigDecimal("-20.00"),((Map<?,?>)fields.get(3)).get("value"));
        AdminCityContext.clear();db.update("delete from kg_pay_refund",p());Map<String,Object> legacy=metrics.daily(Arrays.asList(STORE),"keeper",LocalDate.of(2026,11,15),end(LocalDate.of(2026,11,15)));assertEquals(new BigDecimal("-30.00"),((Map<?,?>)((List<?>)legacy.get("business")).get(3)).get("value"));
    }
    @Test void batchExportIncludesAllPagesAndExcludesOtherCities(){
        Map<String,Object> r=open(KEEPER,"keeper");long id=number(r.get("reportId"));for(int i=1;i<=31;i++)db.update("insert into kg_ops_daily(owner_id,city_id,role_code,biz_date,store_ids,owner_name,city_name,window_start,window_end,data_cutoff,auto_json,manual_json,progress_json,summary_text,create_time,update_time) select owner_id,city_id,role_code,date_sub(biz_date,interval :days day),store_ids,owner_name,city_name,window_start,window_end,data_cutoff,auto_json,manual_json,progress_json,summary_text,create_time,update_time from kg_ops_daily where report_id=:id",p("days",i,"id",id));
        tx.execute(s->daily.open(STRANGER,OTHER,"keeper","2026-11-15"));OpsBatchExport batch=new OpsBatchExport();wire(batch,"daily",daily,"monthly",monthly,"queries",queries,"export",new OpsExport());AdminCityContext.set(Arrays.asList(CITY));List<List<String>> rows=batch.rows("daily",null,"2026-10-01","2026-11-15",null,null,null,null);assertEquals(32,rows.stream().filter(row->row.get(0).equals("报表")).count());assertFalse(rows.toString().contains("测试乙市"));AdminCityContext.set(Collections.emptyList());assertEquals(0,batch.rows("daily",null,"2026-10-01","2026-11-15",null,null,null,null).stream().filter(row->row.get(0).equals("报表")).count());
    }
    @Test void futureExpensesCannotBeSubmitted(){at("2026-11-15T18:01:00");Map<String,Object> r=open(KEEPER,"keeper"),m=manual("keeper");m.put("expenses",Arrays.asList(p("date","2026-11-16","item","未来支出","amount","3.00","handler","测试人")));code(422,()->tx.execute(s->daily.save(KEEPER,number(r.get("reportId")),p("revision",r.get("revision"),"manual",m),true)));}

    long issue(long store,String city,String created,String closed){return db.insert("kg_mediation_case",p("case_no",UUID.randomUUID().toString(),"request_key",UUID.randomUUID().toString(),"order_type","stay","order_id",1,"order_no","fixture-order","user_id",KEEPER,"store_id",store,"city",city,"initiator_id",KEEPER,"initiator_role","user","category","履约","narrative","测试事项","claims","核对","incident_at",created,"phone","13900000000","status",closed==null?"pending":"closed","accept_deadline",created,"create_time",created,"closed_at",closed));}
    @Test void issuesAggregateByPeriodAndOverdueNoticesReachOwnerAndCityLeadOnce(){
        issue(STORE,"测试甲市","2026-11-01 12:00:00",null);
        issue(STORE,"测试甲市","2026-11-02 12:00:00","2026-11-03 12:00:00");
        issue(87003,"测试乙市","2026-11-01 12:00:00",null);
        AdminCityContext.set(Arrays.asList(CITY));
        Map<String,Object> query=queries.issues(null,"open",1,"2026-11-01","2026-11-15");
        Map<?,?> stats=(Map<?,?>)query.get("summary");
        assertEquals(2L,number(stats.get("total")));
        assertEquals(new BigDecimal("50.00"),stats.get("closureRate"));
        assertEquals(1L,number(query.get("total")));
        AdminCityContext.clear();

        at("2026-11-15T18:30:00");
        jobs.tick(daily.now());
        jobs.tick(daily.now());
        String event="overdue:2026-11-15:";
        List<String> receipts=new ArrayList<>();
        for(Map<String,Object> row:db.list("select recipient_id,event_key from kg_ops_notice where event_key like 'overdue:%' order by recipient_id,event_key",p())){
            receipts.add(row.get("recipientId")+"/"+row.get("eventKey"));
        }
        assertEquals(Arrays.asList(KEEPER+"/"+event+CITY+":keeper",LEAD+"/"+event+CITY+":city_lead",LEAD+"/"+event+CITY+":manager:standIn",STRANGER+"/"+event+OTHER+":keeper"),receipts);
        String route="/pages/governance/mediation?mode=city&overdue=1&cityId="+CITY;
        verify(staff,times(1)).notifyStaffWithId(eq(LEAD),eq("system"),eq("异常处理逾期提醒"),contains("1 起"),eq("ops_scope"),eq(CITY),eq(route));
        verify(staff,times(1)).notifyStaffWithId(eq(LEAD),eq("system"),eq("异常处理逾期提醒"),contains("1 起"),eq("ops_scope"),eq(CITY),eq(route+"&dutyRole=manager"));
        verify(staff).notifyStaffWithId(eq(KEEPER),eq("system"),eq("异常处理逾期提醒"),contains("1 起"),eq("ops_scope"),eq(CITY),eq("/pages/staff/operations?cityId="+CITY+"&role=keeper"));
    }
    private static StaffGrantView leadIdentity(Long store,Long city,String name){
        StaffGrantView g=new StaffGrantView();
        g.setStoreId(store);g.setCityId(city);g.setCity(name);g.setActive(true);g.setRoleCode("city_lead");return g;
    }
    @Test void cityOverdueQueueHonorsSelectedIdentityStandInAndRecusalBeforePagination(){
        String identity="city:"+CITY+":city_lead";
        grant(LEAD,null,OTHER,"city_lead");
        when(staffGrants.loadActiveGrantViews(LEAD)).thenReturn(Arrays.asList(leadIdentity(null,CITY,"测试甲市"),leadIdentity(null,OTHER,"测试乙市"),leadIdentity(STORE,null,"测试甲市")));
        String past="2000-01-01 12:00:00", future="2099-01-01 12:00:00";
        for(int i=0;i<31;i++)issue(STORE,"测试甲市",past,null);
        issue(STORE,"测试甲市",future,null);
        issue(STORE,"测试甲市",past,future);
        issue(87002,"测试甲市",past,null);
        issue(87003,"测试乙市",past,null);
        long own=issue(STORE,"测试甲市",past,null);
        db.update("update kg_mediation_case set user_id=:u where case_id=:c",p("u",LEAD,"c",own));
        Map<String,Object> second=mediation.cityCases(LEAD,CITY,"",identity,true,"",2);
        assertEquals(32L,number(second.get("total")));
        assertEquals(2,((List<?>)second.get("rows")).size());
        assertEquals(34L,number(mediation.cityCases(LEAD,CITY,"",identity,false,"",1).get("total")));
        assertEquals(31L,number(mediation.cityCases(LEAD,CITY,"manager","store:"+STORE+":city_lead",true,"",1).get("total")));
        assertEquals(1L,number(mediation.cityCases(LEAD,CITY,"keeper",identity,true,"",1).get("total")));
        code(403,()->mediation.cityCases(LEAD,OTHER,"",identity,true,"",1));
        code(403,()->mediation.cityCases(LEAD,OTHER,"","store:"+STORE+":city_lead",true,"",1));
        code(403,()->mediation.cityCases(LEAD,CITY,"","store:"+STORE+":merchant",true,"",1));
        code(403,()->mediation.cityCases(LEAD,CITY,"",null,true,"",1));
        grant(LEAD,87002L,null,"manager");
        assertEquals(31L,number(mediation.cityCases(LEAD,CITY,"",identity,true,"",1).get("total")));
        assertEquals(31L,mediation.countOverdueCityCases(LEAD,Arrays.asList(STORE,87002L),daily.now()));
        issue(STORE,"测试甲市",daily.now().minusDays(7).format(DT),null);
        assertEquals(31L,mediation.countOverdueCityCases(LEAD,Arrays.asList(STORE,87002L),daily.now()));
        assertEquals(32L,mediation.countOverdueCityCases(LEAD,Arrays.asList(STORE,87002L),daily.now().plusSeconds(1)));
        grant(MANAGER,STORE,null,"manager");
        code(403,()->mediation.cityCases(LEAD,CITY,"manager",identity,true,"",1));
    }
    @Test void interviewResultRequiresFinishedInterviewAndCorrectStoreAndKeepsRetryDate(){
        long app=application("volunteer",87002L,"2026-11-15 12:00:00"),id=db.insert("kg_interview",p("app_id",app,"slot_id",1,"start_time","2026-11-15 10:00:00","end_time","2026-11-15 10:30:00","status","booked"));KgStaffInterviewService service=new KgStaffInterviewService();wire(service,"db",db,"support",staff);StaffSupport.Ctx ctx=new StaffSupport.Ctx();ctx.storeId=87002L;ctx.role="manager";ctx.me=mock(com.ruoyi.kangaroo.security.AppLoginUser.class);when(ctx.me.getUserId()).thenReturn(MANAGER);when(ctx.me.hasStoreAccess(anyLong())).thenReturn(true);
        code(422,()->tx.execute(s->{service.result(ctx,id,"pass");return null;}));db.update("update kg_interview set status='done' where interview_id=:id",p("id",id));tx.execute(s->{service.result(ctx,id,"pass");return null;});db.update("update kg_interview set staff_result_time='2026-11-15 11:00:00' where interview_id=:id",p("id",id));tx.execute(s->{service.result(ctx,id,"pass");return null;});assertEquals("2026-11-15 11:00:00",text(db.one("select staff_result_time from kg_interview where interview_id=:id",p("id",id)).get("staffResultTime")));ctx.storeId=STORE;code(403,()->service.result(ctx,id,"reject"));ctx.storeId=87002L;when(ctx.me.getUserId()).thenReturn(KEEPER);code(403,()->service.result(ctx,id,"pass"));
    }

}
