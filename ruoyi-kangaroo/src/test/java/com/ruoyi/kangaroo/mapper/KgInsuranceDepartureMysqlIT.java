package com.ruoyi.kangaroo.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.staff.*;
import com.ruoyi.kangaroo.security.*;
import com.ruoyi.kangaroo.controller.app.AppInsuranceFinanceController;
import com.ruoyi.kangaroo.controller.app.AppMessageController;
import com.ruoyi.framework.web.exception.GlobalExceptionHandler;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

@EnabledIfEnvironmentVariable(named="KG_TEST_DB_PASSWORD",matches=".+")
class KgInsuranceDepartureMysqlIT {
    private MockMvc insuranceHttp(AppTokenService tokens) {
        AppMessageController scopes = new AppMessageController();
        ReflectionTestUtils.setField(scopes, "messageCities", ReflectionTestUtils.getField(finance, "cityLeads"));
        ProxyFactory proxy = new ProxyFactory(finance);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(tx.getTransactionManager(), new AnnotationTransactionAttributeSource()));
        AppInsuranceFinanceController controller = new AppInsuranceFinanceController();
        ReflectionTestUtils.setField(controller, "finance", proxy.getProxy());
        ReflectionTestUtils.setField(controller, "scopes", scopes);
        AppAuthInterceptor auth = new AppAuthInterceptor();
        ReflectionTestUtils.setField(auth, "appTokenService", tokens);
        ReflectionTestUtils.setField(auth, "identities", mock(AppIdentityLoader.class));
        return MockMvcBuilders.standaloneSetup(controller).addInterceptors(auth)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @Test void paidPolicyBeforeCoverageMovesFromMerchantToManagerToCityOverHttp() throws Exception {
        sql.update("update kg_insurance_payment set method='wechat',pay_no='fixture-only-90'");
        com.ruoyi.kangaroo.ext.pay.KgPayService paymentChannel = mock(com.ruoyi.kangaroo.ext.pay.KgPayService.class);
        ReflectionTestUtils.setField(finance, "pay", paymentChannel);
        AppTokenService tokens = mock(AppTokenService.class);
        MockMvc mvc = insuranceHttp(tokens);
        String apply = "/app/insurance/applies/5", tasks = "/app/insurance/refund-tasks";
        String refund = apply + "/refund";

        loginForInsuranceRequest(tokens, 7, "merchant");
        mvc.perform(post(refund).servletPath(refund).header("X-Message-Scope", "store:2:merchant")
                .contentType(MediaType.APPLICATION_JSON).content("{\"requestKey\":\"before-coverage-90\",\"reason\":\"提前离店\","
                        + "\"destination\":\"original\",\"departureDate\":\"2025-11-17\"}"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.refund.amountFen").value(9000));
        long refundId = sql.queryForObject("select refund_id from kg_insurance_refund where apply_id=5", Long.class);
        String verify = refund + "/" + refundId + "/verify";
        loginForInsuranceRequest(tokens, 9, "city_lead");
        mvc.perform(get(tasks).servletPath(tasks).header("X-Message-Scope", "store:2:city_lead"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.rows[0].applyId").value(5))
                .andExpect(jsonPath("$.data.rows[0].canPayDeparture").value(false));
        AppLoginUser manager = loginForInsuranceRequest(tokens, 8, "manager");
        StaffGrantView shop = manager.getStaffGrants().get(0);
        shop.setCityId(12L);
        StaffGrantView city = new StaffGrantView();
        city.setRoleCode("manager");
        city.setActive(true);
        city.setCityId(12L);
        manager.setStaffGrants(Arrays.asList(shop, city));
        String cityManager = "city:12:manager";
        mvc.perform(get(tasks).servletPath(tasks).header("X-Message-Scope", cityManager))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.rows[0].applyId").value(5));
        mvc.perform(get(apply).servletPath(apply).header("X-Message-Scope", "store:2:manager"))
                .andExpect(jsonPath("$.data.canVerifyDeparture").value(true));
        mvc.perform(post(verify).servletPath(verify).header("X-Message-Scope", cityManager)
                .contentType(MediaType.APPLICATION_JSON).content("{\"departureDate\":\"2025-11-17\"}"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.canVerifyDeparture").value(false));
        loginForInsuranceRequest(tokens, 9, "city_lead");
        mvc.perform(get(tasks).servletPath(tasks).header("X-Message-Scope", "store:2:city_lead"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.rows[0].applyId").value(5));
        mvc.perform(get(apply).servletPath(apply).header("X-Message-Scope", "store:2:city_lead"))
                .andExpect(jsonPath("$.data.canPayDeparture").value(true))
                .andExpect(jsonPath("$.data.refund.amountFen").value(9000));
        assertEquals(0, sql.queryForObject("select refund_amount from kg_insurance_payment where apply_id=5", Integer.class));
    }

    private AppLoginUser loginForInsuranceRequest(AppTokenService tokens, long uid, String role) {
        identity(uid, role, 2);
        AppLoginUser account = AppUserContext.get();
        when(tokens.getLoginUser(any())).thenReturn(account);
        AppUserContext.remove();
        return account;
    }

    @Test void cityLeadVerifiesExistingDepartureAndSeparatelyRefundsOnceOverHttp() throws Exception {
        identity(7, "merchant", 2);
        finance.requestRefund(5, p("requestKey","reported-before-start","departureDate","2025-11-17","destination","balance","reason","提前离店"));
        long rid = sql.queryForObject("select refund_id from kg_insurance_refund where apply_id=5", Long.class);
        String record = "/app/insurance/applies/5";
        String verify = record + "/refund/" + rid + "/verify", pay = record + "/refund/" + rid + "/pay";
        String correctedDate = "{\"departureDate\":\"2025-11-27\"}";
        String lead = "store:2:city_lead";
        AppTokenService tokens = mock(AppTokenService.class);
        MockMvc mvc = insuranceHttp(tokens);
        loginForInsuranceRequest(tokens, 7, "merchant");
        mvc.perform(post(verify).servletPath(verify).header("X-Message-Scope","store:2:merchant")
                .contentType(MediaType.APPLICATION_JSON).content(correctedDate)).andExpect(jsonPath("$.code").value(403));

        loginForInsuranceRequest(tokens, 9, "city_lead");
        mvc.perform(get(record).servletPath(record).header("X-Message-Scope",lead))
                .andExpect(jsonPath("$.data.canVerifyDeparture").value(true))
                .andExpect(jsonPath("$.data.canPayDeparture").value(false));
        mvc.perform(post(pay).servletPath(pay).header("X-Message-Scope",lead)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(jsonPath("$.code").value(409));
        mvc.perform(post(verify).servletPath(verify).header("X-Message-Scope",lead)
                .contentType(MediaType.APPLICATION_JSON).content(correctedDate)).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.refund.amountFen").value(6000))
                .andExpect(jsonPath("$.data.refund.handleNote").value("城市负责人已核实离店日期"))
                .andExpect(jsonPath("$.data.canVerifyDeparture").value(false))
                .andExpect(jsonPath("$.data.canPayDeparture").value(true));
        assertEquals(9L, sql.queryForObject("select verified_by from kg_insurance_refund where refund_id=?", Long.class, rid));
        assertEquals(0, sql.queryForObject("select refund_amount from kg_insurance_payment where apply_id=5", Integer.class));
        assertEquals(0, sql.queryForObject("select count(*) from kg_insurance_entry", Integer.class));
        mvc.perform(post(verify).servletPath(verify).header("X-Message-Scope",lead)
                .contentType(MediaType.APPLICATION_JSON).content(correctedDate)).andExpect(jsonPath("$.code").value(409));
        mvc.perform(post(pay).servletPath(pay).header("X-Message-Scope",lead)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.canPayDeparture").value(false));
        mvc.perform(post(pay).servletPath(pay).header("X-Message-Scope",lead)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(jsonPath("$.code").value(409));
        assertEquals("app:9", sql.queryForObject("select handled_by from kg_insurance_refund where refund_id=?", String.class, rid));
        assertEquals("城市负责人已核实离店日期", sql.queryForObject("select handle_note from kg_insurance_refund where refund_id=?", String.class, rid));
        assertEquals(6000, sql.queryForObject("select balance from kg_insurance_account where user_id=7", Integer.class));
        assertEquals(1, sql.queryForObject("select count(*) from kg_insurance_entry where refund_id=?", Integer.class, rid));
    }

    JdbcTemplate root,sql;
    String database;
    KgInsuranceFinance finance;
    TransactionTemplate tx;

    @Test void applicationEntryFindsOnlyThisApplicationsAuthorizedRecordsOverHttp() throws Exception {
        identity(7,"merchant",2);
        finance.requestRefund(5,p("requestKey","application-route","departureDate","2025-11-17","destination","balance","reason","提前离开"));
        sql.update("insert into kg_store(store_id,store_name,city) values(8,'新接待店','丽江')");
        sql.update("update kg_job set recruit_store_id=8 where job_id=1");
        sql.update("insert into kg_insurance_apply(apply_id,app_id,app_user_id,store_id,plan_id,start_date,end_date,applied_by,status) "
                + "values(6,3,18,2,4,'2025-12-18','2026-01-16',7,'closed'),(7,3,18,8,4,'2026-01-17','2026-02-15',22,'closed'),(8,33,18,2,4,'2026-02-16','2026-03-17',7,'closed')");
        AppTokenService tokens=mock(AppTokenService.class);
        MockMvc mvc=insuranceHttp(tokens);
        String path="/app/insurance/applications/3";
        loginForInsuranceRequest(tokens,9,"city_lead");
        mvc.perform(get(path).servletPath(path).header("X-Message-Scope","store:2:city_lead"))
                .andExpect(jsonPath("$.code").value(200)).andExpect(jsonPath("$.data.rows.length()").value(2))
                .andExpect(jsonPath("$.data.rows[0].applyId").value(5)).andExpect(jsonPath("$.data.rows[0].canVerifyDeparture").value(true))
                .andExpect(jsonPath("$.data.storeId").value(2)).andExpect(jsonPath("$.data.canApply").value(false));
        mvc.perform(get(path).servletPath(path).header("X-Message-Scope","user")).andExpect(jsonPath("$.code").value(403));
        AppLoginUser helper=loginForInsuranceRequest(tokens,10,"manager");
        helper.getStaffGrants().get(0).setSharedRecruitment(true);
        mvc.perform(get(path).servletPath(path).header("X-Message-Scope","store:2:manager")).andExpect(jsonPath("$.code").value(403));
        loginForInsuranceRequest(tokens,7,"merchant");
        mvc.perform(get(path).servletPath(path).header("X-Message-Scope","user")).andExpect(jsonPath("$.data.rows.length()").value(1))
                .andExpect(jsonPath("$.data.rows[0].applyId").value(5)).andExpect(jsonPath("$.data.rows[0].canVerifyDeparture").value(false));
    }

    @Test void applicationEntryOffersOnlyEligibleCandidateAndAllowsAFormerVolunteerToViewExistingRecord() {
        identity(7,"merchant",2);
        sql.update("update kg_insurance_apply set status='closed'");
        Map<String,Object> fresh=finance.forApplication(3);
        assertEquals(true,fresh.get("canApply"));
        assertEquals(1,((List<?>)fresh.get("candidates")).size());
        assertEquals(1,((List<?>)fresh.get("plans")).size());
        sql.update("update kg_application set status='terminated'");
        Map<String,Object> old=finance.forApplication(3);
        assertEquals(false,old.get("canApply"));assertTrue(((List<?>)old.get("candidates")).isEmpty());
        assertEquals(1,((List<?>)old.get("rows")).size());
    }

    @Test void adminRefundSearchMatchesThePolicyAndTheDisplayedProcessingStatus() {
        sql.update("update kg_insurance_apply set insured_name='筛选测试' where apply_id=5");
        sql.update("insert into kg_insurance_refund(apply_id,store_id,payer_user_id,request_key,request_hash,"
                + "amount,destination,status,prior_status,reason) values(5,2,7,'admin-filter','test',9000,'original','pending','effective','筛选测试')");
        assertEquals(1, ((Number)finance.adminRefunds(1, 10, "pending", "TEST-INS").get("total")).intValue());
        for (String status : Arrays.asList("approved", "processing")) {
            sql.update("update kg_insurance_refund set status=? where apply_id=5", status);
            Map<String,Object> byPolicy = finance.adminRefunds(1, 10, "processing", "EST-IN");
            assertEquals(1, ((Number)byPolicy.get("total")).intValue());
            List<?> rows = (List<?>)byPolicy.get("rows");
            assertEquals(1, rows.size());
            assertEquals("processing", ((Map<?,?>)rows.get(0)).get("status"));
            assertEquals(1, ((Number)finance.adminRefunds(1, 10, "processing", "筛选测试").get("total")).intValue());
            assertEquals(0, ((Number)finance.adminRefunds(1, 10, "pending", "TEST-INS").get("total")).intValue());
        }
        assertEquals(0, ((Number)finance.adminRefunds(1, 10, "processing", "UNRELATED").get("total")).intValue());
    }

    @BeforeEach void setup(){
        String template=System.getenv().getOrDefault("KG_TEST_TEMPLATE_DB","dkxy");
        assertTrue(template.matches("[A-Za-z0-9_]+"));
        database="kg_scratch_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
        root=new JdbcTemplate(KgInboxMysqlIT.source(""));
        root.execute("create database "+database+" character set utf8mb4 collate utf8mb4_unicode_ci");
        DataSource ds=KgInboxMysqlIT.source(database);
        sql=new JdbcTemplate(ds);
        for(String table:Arrays.asList("kg_store","kg_job","kg_app_user","kg_staff_grant","kg_application","kg_insurance_plan","kg_insurance_apply","kg_insurance_refund","kg_insurance_payment","kg_insurance_entry","kg_insurance_account","kg_insurance_request"))
            sql.execute("create table "+table+" like "+template+"."+table);
        // Some local V111 templates predate V125. Complete only the empty scratch copy.
        Set<String> refundColumns = new HashSet<>(sql.queryForList(
                "select column_name from information_schema.columns where table_schema=database() and table_name='kg_insurance_refund'", String.class));
        for (String definition : Arrays.asList("departure_date date", "verified_departure_date date", "verified_by bigint", "verified_at datetime")) {
            if (!refundColumns.contains(definition.split(" ")[0])) {
                sql.execute("alter table kg_insurance_refund add column " + definition + " null");
            }
        }
        sql.update("insert into kg_store(store_id,store_name,city) values(2,'测试门店','平潭')");
        sql.update("insert into kg_job(job_id,store_id,job_type,title,city) values(1,2,'volunteer','测试岗位','平潭')");
        sql.update("insert into kg_application(app_id,app_no,job_id,store_id,app_user_id,real_name,phone,status) values(3,'TEST',1,2,18,'测试义工','13000000000','onboarded')");
        sql.update("insert into kg_insurance_plan(plan_id,plan_name) values(4,'测试保单')");
        sql.update("insert into kg_insurance_apply(apply_id,app_id,app_user_id,store_id,plan_id,start_date,end_date,applied_by,policy_no,status) values(5,3,18,2,4,'2025-11-18','2025-12-17',7,'TEST-INS','effective')");
        sql.update("insert into kg_insurance_payment(apply_id,payer_user_id,store_id,request_key,request_hash,amount,method,status,expire_time) values(5,7,2,'test-payment','test',9000,'balance','paid',now())");
        DataSourceTransactionManager manager=new DataSourceTransactionManager(ds);
        tx=new TransactionTemplate(manager);
        finance=new KgInsuranceFinance();
        ReflectionTestUtils.setField(finance,"transactionManager",manager);
        ReflectionTestUtils.setField(finance,"db",new KgJdbc(ds));
        KgInsuranceService insurance = new KgInsuranceService();
        ReflectionTestUtils.setField(insurance,"db",new KgJdbc(ds));
        ReflectionTestUtils.setField(finance,"insurance",insurance);
        ReflectionTestUtils.setField(finance,"support",mock(StaffSupport.class));
        CityLeadScope cities=mock(CityLeadScope.class);
        when(cities.stores(9L)).thenReturn(Collections.singletonMap(2L,p("city","平潭")));
        when(cities.town("平潭")).thenReturn("平潭");
        ReflectionTestUtils.setField(finance,"cityLeads",cities);
    }

    @AfterEach void close(){
        AppUserContext.remove();
        if(root!=null && database.matches("kg_scratch_[a-f0-9]{12}"))root.execute("drop database "+database);
    }

    void identity(long uid,String role,long store){
        AppLoginUser u=new AppLoginUser();u.setUserId(uid);
        StaffGrantView g=new StaffGrantView();g.setActive(true);g.setStoreId(store);g.setRoleCode(role);u.setStaffGrants(Collections.singletonList(g));
        AppUserContext.set(u);AppUserContext.messageScope(Collections.singletonList(store),role);
    }
    void step(long rid,String action,String date){
        tx.execute(s -> finance.departure(5,rid,p("departureDate",date,"amountFen",8999),action));
    }

    @Test void merchantManagerAndCityPayExactlyOnce(){
        identity(7,"merchant",2);
        Map<String,Object> body=p("requestKey","refund-1234","reason","义工离岗","destination","balance","departureDate","2025-11-27","amountFen",8999);
        finance.requestRefund(5,body); finance.requestRefund(5,body);
        long rid=sql.queryForObject("select refund_id from kg_insurance_refund",Long.class);
        assertEquals(6000,sql.queryForObject("select amount from kg_insurance_refund",Integer.class));
        identity(9,"city_lead",2);
        assertThrows(ServiceException.class,()->step(rid,"pay",null));
        identity(8,"manager",88);
        assertThrows(ServiceException.class,()->step(rid,"verify","2025-11-28"));
        identity(8,"manager",2);step(rid,"verify","2025-11-28");
        assertEquals(5700,sql.queryForObject("select amount from kg_insurance_refund",Integer.class));
        assertThrows(ServiceException.class,()->step(rid,"pay",null));
        identity(9,"city_lead",2);
        assertEquals(1,((List<?>)finance.cityRefunds().get("rows")).size());
        step(rid,"pay",null);
        assertThrows(ServiceException.class,()->step(rid,"pay",null));
        assertEquals(5700,sql.queryForObject("select balance from kg_insurance_account where user_id=7",Integer.class));
        assertEquals("success",sql.queryForObject("select status from kg_insurance_refund",String.class));
        assertEquals(1,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
        identity(7,"merchant",2);
        body.put("requestKey","refund-another");assertThrows(ServiceException.class,()->finance.requestRefund(5,body));
    }

    @Test void reviewAndPaymentNotificationsFollowTheTransitionsExactlyOnce() {
        sql.update("insert into kg_app_user(user_id,openid) values(8,'reviewer'),(10,'revoked'),(11,'other-store')");
        sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(8,2,'manager','0'),(10,2,'manager','1'),(11,3,'manager','0')");
        CityLeadScope cities = (CityLeadScope) ReflectionTestUtils.getField(finance, "cityLeads");
        when(cities.leadsOf(2L)).thenReturn(Collections.singletonList(9L));
        com.ruoyi.kangaroo.service.IKgMessageService messages = mock(com.ruoyi.kangaroo.service.IKgMessageService.class);
        ReflectionTestUtils.setField(finance, "messages", messages);
        identity(7,"merchant",2);
        Map<String,Object> body = p("requestKey","staged-notice","reason","提前离店","destination","balance","departureDate","2025-11-17");
        finance.requestRefund(5,body);
        finance.requestRefund(5,body);
        long rid = sql.queryForObject("select refund_id from kg_insurance_refund", Long.class);
        verify(messages).send(eq(8L), eq("staff"), eq("contract"), eq("保险退费待核实"), anyString(), eq("insurance_policy"), eq(5L), eq("/pages/staff/insurance-account?storeId=2&applyId=5&refundRole=manager"));
        verify(messages).send(eq(9L), eq("staff"), eq("contract"), eq("店家已申请保险退费"), anyString(), eq("insurance_city_refund"), eq(5L), contains("refundRole=city_lead"));
        identity(9,"city_lead",2);
        Map<?,?> waiting = ((List<Map<?,?>>)finance.refundTasks(null).get("rows")).get(0);
        assertEquals(false, waiting.get("canPayDeparture"));
        Map<?,?> oldClient = ((List<Map<?,?>>)finance.cityRefunds().get("rows")).get(0);
        assertEquals(waiting.get("applyId"), oldClient.get("applyId"));
        assertEquals(false, oldClient.get("canPayDeparture"));
        assertThrows(ServiceException.class, () -> step(rid,"pay",null));
        identity(8,"manager",2);
        assertThrows(ServiceException.class, () -> finance.cityRefunds());
        step(rid,"verify","2025-11-17");
        assertThrows(ServiceException.class, () -> step(rid,"verify","2025-11-17"));
        verify(messages).send(eq(9L), eq("staff"), eq("contract"), eq("保险退费待办理"), anyString(), eq("insurance_city_refund"), eq(5L), contains("refundRole=city_lead"));
        verifyNoMoreInteractions(messages);
        assertTrue(((List<?>)finance.refundTasks(null).get("rows")).isEmpty());
        assertEquals(0,sql.queryForObject("select refund_amount from kg_insurance_payment",Integer.class));
    }

    @Test void outstandingRefundCanBeFoundAcrossActualManagerStoresButWritesRequireTheCorrectStore() {
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,destination,prior_status,reason,departure_date) values(77,5,2,7,'existing','old',9000,'balance','effective','历史申请','2025-11-17')");
        identity(8,"manager",88);
        StaffGrantView other = new StaffGrantView();
        other.setStoreId(2L); other.setActive(true); other.setRoleCode("manager"); other.setCityId(101L);
        StaffGrantView city = new StaffGrantView();
        city.setCityId(101L); city.setActive(true); city.setRoleCode("manager");
        AppLoginUser me = AppUserContext.require();
        me.setStaffGrants(Arrays.asList(me.getStaffGrants().get(0), other, city));
        AppMessageController scopes = new AppMessageController();
        scopes.selectMessageScope("store:88:manager");
        List<?> rows = (List<?>)finance.refundTasks(null).get("rows");
        assertEquals(1, rows.size());
        assertEquals(false, ((Map<?,?>)rows.get(0)).get("canVerifyDeparture"));
        assertThrows(ServiceException.class, () -> step(77,"verify","2025-11-17"));
        scopes.selectMessageScope("city:101:manager");
        assertEquals(true, finance.detail(5,false).get("canVerifyDeparture"));
        assertThrows(ServiceException.class, () -> finance.refundTasks(88L));
        other.setSharedRecruitment(true);
        scopes.selectMessageScope("store:88:manager");
        assertTrue(((List<?>)finance.refundTasks(null).get("rows")).isEmpty());
        scopes.selectMessageScope("store:2:manager");
        assertThrows(ServiceException.class, () -> finance.refundTasks(null));
        assertThrows(ServiceException.class, () -> step(77,"verify","2025-11-17"));
    }

    @Test void cityStoreSelectionIncludesItsOwnCityButNotOtherAuthorizedCities() {
        CityLeadScope cities = (CityLeadScope) ReflectionTestUtils.getField(finance,"cityLeads");
        Map<Long,Map<String,Object>> accessible = new LinkedHashMap<>();
        accessible.put(2L, p("city","平潭"));
        accessible.put(88L, p("city","平潭岛"));
        accessible.put(99L, p("city","丽江"));
        when(cities.stores(9L)).thenReturn(accessible);
        when(cities.town("平潭岛")).thenReturn("平潭");
        when(cities.town("丽江")).thenReturn("丽江");
        AppMessageController scopes = new AppMessageController();
        ReflectionTestUtils.setField(scopes,"messageCities",cities);
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,destination,prior_status,reason,departure_date) values(77,5,2,7,'existing','old',9000,'balance','effective','历史申请','2025-11-17')");
        identity(9,"city_lead",88);
        scopes.selectMessageScope("store:88:city_lead");
        assertEquals(1, ((List<?>)finance.refundTasks(null).get("rows")).size());
        assertThrows(ServiceException.class, () -> finance.refundTasks(99L));
        identity(9,"city_lead",99);
        scopes.selectMessageScope("store:99:city_lead");
        assertTrue(((List<?>)finance.refundTasks(null).get("rows")).isEmpty());
        assertThrows(ServiceException.class, () -> finance.detail(5,false));
        assertThrows(ServiceException.class, () -> step(77,"verify","2025-11-17"));
        assertNull(sql.queryForObject("select verified_by from kg_insurance_refund where refund_id=77", Long.class));
    }

    @Test void originalPaymentWaitsForChannelConfirmation(){
        sql.update("update kg_insurance_payment set method='wechat', pay_no='test-pay-05'");
        com.ruoyi.kangaroo.ext.pay.KgPayService channel=mock(com.ruoyi.kangaroo.ext.pay.KgPayService.class);
        ReflectionTestUtils.setField(finance,"pay",channel);
        Map<String,Object> payment=p("bizId",5,"refundNo","refund-test");
        when(channel.refund("test-pay-05",6000L,"按已核实的离店日期退费","app:9")).thenAnswer(invocation->{
            finance.beforeRefund(payment,6000);
            finance.onRefundRequested(payment,"refund-test",6000);
            return p("status","processing");
        });
        identity(7,"merchant",2);
        finance.requestRefund(5,p("requestKey","refund-wx-05","reason","离岗退费","destination","original","departureDate","2025-11-27"));
        long rid=sql.queryForObject("select refund_id from kg_insurance_refund",Long.class);
        identity(8,"manager",2);step(rid,"verify","2025-11-27");
        identity(9,"city_lead",2);step(rid,"pay",null);
        assertEquals("processing",sql.queryForObject("select status from kg_insurance_refund",String.class));
        assertEquals(0,sql.queryForObject("select refund_amount from kg_insurance_payment",Integer.class));
        tx.executeWithoutResult(s->finance.onRefunded(payment,6000));
        tx.executeWithoutResult(s->finance.onRefunded(payment,6000));
        assertEquals(6000,sql.queryForObject("select refund_amount from kg_insurance_payment",Integer.class));
        assertEquals(0,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }

    @Test void originalRefundClosureRetainsMaximumLengthReviewNoteAndAllowsReapplicationAfterRecheck() {
        String note = String.join("", Collections.nCopies(500, "核"));
        String refundSql = " from kg_insurance_refund where refund_id=21";
        sql.update("update kg_insurance_payment set method='wechat',pay_no='fixture-closed'");
        sql.update("update kg_insurance_apply set status='refunding'");
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,approved_amount,destination,prior_status,status,reason,handle_note,channel_refund_no) "
                + "values(21,5,2,7,'fixture-long-note','fixture',9000,9000,'original','effective','processing','退费',?,'fixture-refund')", note);
        com.ruoyi.kangaroo.ext.pay.KgPayService channel = mock(com.ruoyi.kangaroo.ext.pay.KgPayService.class);
        ReflectionTestUtils.setField(finance, "pay", channel);
        when(channel.recheckInsuranceRefund("fixture-closed", "fixture-refund")).thenReturn("closed");
        identity(7, "merchant", 2);
        Map<String,Object> payment = p("bizId", 5, "refundNo", "fixture-refund");
        tx.executeWithoutResult(status -> finance.onRefundClosed(payment, 9000));
        tx.executeWithoutResult(status -> finance.onRefundClosed(payment, 9000));
        assertEquals("failed", sql.queryForObject("select status" + refundSql, String.class));
        assertEquals(note, sql.queryForObject("select handle_note" + refundSql, String.class));
        Map<?,?> failed = (Map<?,?>)finance.detail(5,false).get("refund");
        assertEquals(note + "；微信退款关闭，需核对渠道结果", failed.get("handleNote"));
        Map<String,Object> rechecked = tx.execute(status -> finance.recheck(21,"test-admin"));
        assertEquals("closed", sql.queryForObject("select status" + refundSql, String.class));
        assertEquals(note, sql.queryForObject("select handle_note" + refundSql, String.class));
        assertEquals(note + "；已向微信核实关闭，未退款，可重新申请", ((Map<?,?>)rechecked.get("refund")).get("handleNote"));
        assertEquals(true, finance.detail(5,false).get("canRefund"));
        String legacy = "历史备注；已向微信核实关闭，未退款，可重新申请";
        sql.update("update kg_insurance_refund set handle_note=? where refund_id=21", legacy);
        assertEquals(legacy, ((Map<?,?>)finance.detail(5,false).get("refund")).get("handleNote"));
        finance.requestRefund(5,p("requestKey","reapply-after-close","reason","重新申请退费","destination","balance","departureDate","2025-11-17"));
        assertEquals("pending",sql.queryForObject("select status from kg_insurance_refund where request_key='reapply-after-close'",String.class));
        assertEquals(0, sql.queryForObject("select refund_amount from kg_insurance_payment", Integer.class));
    }

    @Test void channelAlreadyClosedCanReconcileAnInsuranceRefundStillProcessing() {
        sql.update("update kg_insurance_payment set method='wechat',pay_no='fixture-closed'");
        sql.update("update kg_insurance_apply set status='refunding'");
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,approved_amount,destination,prior_status,status,reason,channel_refund_no) "
                + "values(21,5,2,7,'fixture-old-refund','fixture',9000,9000,'original','effective','processing','退费','fixture-refund')");
        com.ruoyi.kangaroo.ext.pay.KgPayService channel = mock(com.ruoyi.kangaroo.ext.pay.KgPayService.class);
        ReflectionTestUtils.setField(finance, "pay", channel);
        when(channel.recheckInsuranceRefund("fixture-closed", "fixture-refund")).thenReturn("closed");

        Map<String,Object> result = tx.execute(status -> finance.recheck(21,"test-admin"));
        assertEquals("closed", ((Map<?,?>)result.get("refund")).get("status"));
        identity(7,"merchant",2);
        assertEquals(true, finance.detail(5,false).get("canRefund"));
        assertEquals(0, sql.queryForObject("select refund_amount from kg_insurance_payment", Integer.class));
    }

    @Test void legacyPendingRefundRequiresDateAndCanReachZero(){
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,destination,prior_status,reason) values(22,5,2,7,'old-refund','old',9000,'balance','effective','历史申请')");
        assertThrows(ServiceException.class,()->finance.audit(22,p("approve",true,"reason","旧审核","amountFen",9000),"operator"));
        identity(7,"merchant",2);
        assertEquals(true,finance.detail(5,false).get("canAddDeparture"));step(22,"add","2025-11-27");
        identity(8,"manager",2);step(22,"verify","2025-12-17");
        assertEquals("rejected",sql.queryForObject("select status from kg_insurance_refund",String.class));
        assertEquals(0,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }

    @Test void legacyRequestAllowsAnActualDepartureOnTheLastCoveredDay(){
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,store_id,payer_user_id,request_key,request_hash,amount,destination,prior_status,reason) values(23,5,2,7,'old-full','old',9000,'balance','effective','历史申请')");
        identity(7,"merchant",2);
        step(23,"add","2025-12-17");
        assertEquals("pending",sql.queryForObject("select status from kg_insurance_refund",String.class));
        identity(8,"manager",2);
        assertEquals(true,finance.detail(5,false).get("canVerifyDeparture"));
        step(23,"verify","2025-12-17");
        assertEquals("rejected",sql.queryForObject("select status from kg_insurance_refund",String.class));
        Map<?,?> refund=(Map<?,?>)finance.detail(5,false).get("refund");
        assertEquals(9000L,((Number)refund.get("amountFen")).longValue());
        assertEquals(0L,refund.get("approvedFen"));
        identity(9,"city_lead",2);
        assertTrue(((List<?>)finance.cityRefunds().get("rows")).isEmpty());
        assertEquals(0,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }
}
