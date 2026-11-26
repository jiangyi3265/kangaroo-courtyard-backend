package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.util.ReflectionTestUtils.setField;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.pay.KgPayService;
import com.ruoyi.kangaroo.security.*;
import com.ruoyi.kangaroo.service.IKgMessageService;

class InsuranceDepartureDecisionTest {
    private final KgInsuranceFinance service=new KgInsuranceFinance();
    private final KgPayService channel=mock(KgPayService.class);
    private final IKgMessageService messages=mock(IKgMessageService.class);
    private final StaffSupport support=mock(StaffSupport.class);
    private final CityLeadScope coverage=mock(CityLeadScope.class);
    private final String phase=RolePhase.code();
    private JdbcTemplate sql;
    private TransactionTemplate tx;

    @BeforeEach void setup() {
        RolePhase.set(RolePhase.NEW);
        DriverManagerDataSource source=new DriverManagerDataSource("jdbc:h2:mem:refund"+System.nanoTime()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        sql=new JdbcTemplate(source);tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        sql.execute("create table kg_insurance_apply(apply_id bigint,app_id bigint,plan_id bigint,store_id bigint,app_user_id bigint,policy_no varchar,status varchar,start_date date,end_date date,del_flag varchar,update_time timestamp)");
        sql.execute("create table kg_insurance_plan(plan_id bigint,plan_name varchar)");
        sql.execute("create table kg_store(store_id bigint,store_name varchar)");
        sql.execute("create table kg_application(app_id bigint)");
        sql.execute("create table kg_insurance_payment(apply_id bigint,payer_user_id bigint,store_id bigint,pay_no varchar,amount bigint,method varchar,status varchar,refund_amount bigint,refund_required int,paid_at timestamp)");
        sql.execute("create table kg_insurance_refund(refund_id bigint,apply_id bigint,amount bigint,approved_amount bigint,departure_date date,verified_departure_date date,verified_by bigint,verified_at timestamp,handle_note varchar,handled_by varchar,handled_at timestamp,completed_at timestamp,status varchar,prior_status varchar,destination varchar)");
        sql.execute("create table kg_insurance_account(user_id bigint primary key,balance bigint,updated_at timestamp)");
        sql.execute("create table kg_insurance_entry(entry_id bigint auto_increment primary key,user_id bigint,amount bigint,balance_after bigint,business_key varchar unique,apply_id bigint,refund_id bigint,type varchar)");
        sql.update("insert into kg_application values(11)");
        sql.update("insert into kg_insurance_apply values(1,11,1,3,40,'POL','refunding','2025-01-01','2025-01-10','0',null)");
        sql.update("insert into kg_insurance_payment values(1,42,3,null,1000,'balance','paid',0,0,null)");
        sql.update("insert into kg_insurance_refund(refund_id,apply_id,amount,departure_date,status,prior_status,destination) values(2,1,800,'2025-01-02','pending','effective','balance')");
        setField(service,"db",new KgJdbc(source));setField(service,"pay",channel);
        setField(service,"support",support);setField(service,"insurance",mock(KgInsuranceService.class));
        when(coverage.covers(31L,3L)).thenReturn(true);when(coverage.leadsOf(3L)).thenReturn(Arrays.asList(31L,40L));
        setField(service,"cityLeads",coverage);setField(service,"messages",messages);
        actor(30,"manager");
    }
    @AfterEach void clear(){RolePhase.set(phase);AppUserContext.remove();sql.execute("set db_close_delay 0");}
    private void actor(long uid,String role){
        AppLoginUser user=new AppLoginUser();user.setUserId(uid);AppUserContext.set(user);
        AppUserContext.messageScope(Arrays.asList(3L),role);AppUserContext.insuranceScope(Arrays.asList(3L));
    }
    private Map<String,Object> step(String name,String date,long fen){
        return tx.execute(s->service.departure(1,2,p("departureDate",date,"amountFen",fen),name));
    }
    private String status(){return sql.queryForObject("select status from kg_insurance_refund",String.class);}
    @Test void managerZeroWaitsForCityAndCityCanCloseWithoutPaying() {
        step("verify","2025-01-10",0);
        assertEquals("pending",status());
        verify(messages).send(eq(31L),anyString(),anyString(),eq("保险退费待决定"),anyString(),eq("insurance_city_refund"),eq(1L),contains("refundRole=city_lead"));
        verify(messages,never()).send(eq(40L),anyString(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
        assertThrows(ServiceException.class,()->step("pay","2025-01-10",0));
        actor(31,"city_lead");
        assertEquals(true,service.detail(1,false).get("canVerifyDeparture"));
        step("pay","2025-01-10",0);
        assertEquals("rejected",status());assertEquals("effective",sql.queryForObject("select status from kg_insurance_apply",String.class));
        assertEquals(0,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }
    @Test void rejectedVerifiedLegacyAmountIsFinalForPayer() {
        sql.update("update kg_insurance_refund set status='rejected',verified_departure_date=departure_date,amount=800");
        actor(42,"merchant");assertEquals(false,service.detail(1,false).get("canRefund"));
    }
    @Test void cityCorrectsManagerZeroAndCreditsExactlyOnce() {
        step("verify","2025-01-10",0);actor(31,"city_lead");
        assertThrows(ServiceException.class,()->step("verifyPay","2025-01-03",699));
        assertEquals(0,sql.queryForObject("select amount from kg_insurance_refund",Integer.class));
        step("verifyPay","2025-01-03",700);
        assertEquals("success",status());assertEquals(700,sql.queryForObject("select balance from kg_insurance_account",Integer.class));
        assertThrows(ServiceException.class,()->step("verifyPay","2025-01-03",700));
        assertEquals(1,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }
    @Test void directDecisionUsesOriginalRouteAfterRecusalAndScopeChecks() {
        sql.update("update kg_insurance_payment set pay_no='local-order',method='wechat'");
        sql.update("update kg_insurance_refund set destination='original'");
        actor(40,"manager");assertThrows(ServiceException.class,()->step("verify","2025-01-02",800));
        actor(32,"city_lead");assertThrows(ServiceException.class,()->step("verifyPay","2025-01-02",800));
        actor(31,"city_lead");step("verifyPay","2025-01-02",800);
        verify(channel).refund(eq("local-order"),eq(800L),anyString(),eq("app:31"));
        assertEquals("approved",status());
    }
    @Test void cityCanSaveCorrectionOnExistingPendingAndRequotesSeparatePayment() {
        sql.update("update kg_insurance_refund set verified_departure_date=departure_date,verified_by=30");
        actor(31,"city_lead");step("verify","2025-01-04",600);
        assertThrows(ServiceException.class,()->step("pay","2025-01-02",800));
        step("pay","2025-01-04",600);
        assertEquals(600,sql.queryForObject("select balance from kg_insurance_account",Integer.class));
    }
    @Test void olderMiniProgramPayWithEmptyBodyUsesSavedVerification() {
        actor(31,"city_lead");
        assertThrows(ServiceException.class,()->tx.execute(s->service.departure(1,2,new HashMap<>(),"pay")));
        assertEquals("pending",status());
        step("verify","2025-01-04",600);
        sql.update("update kg_insurance_apply set end_date='2025-01-20'");
        assertThrows(ServiceException.class,()->tx.execute(s->service.departure(1,2,new HashMap<>(),"pay")));
        sql.update("update kg_insurance_apply set end_date='2025-01-10'");
        tx.execute(s->service.departure(1,2,new HashMap<>(),"pay"));
        assertEquals("success",status());
        assertEquals(600,sql.queryForObject("select balance from kg_insurance_account",Integer.class));
    }
    @Test void cityChangeKeepsManagerReferenceAndLogsTheDecision() {
        step("verify","2025-01-10",0);
        actor(31,"city_lead");step("verifyPay","2025-01-04",600);
        String note=sql.queryForObject("select handle_note from kg_insurance_refund",String.class);
        assertTrue(note.contains("换工主理人核实离店日期 2025-01-10，可退 ¥0.00"),note);
        assertTrue(note.contains("城市负责人把核实日期从 2025-01-10（可退 ¥0.00）改为 2025-01-04（可退 ¥6.00）"),note);
        verify(support).op(any(),eq("insurance_departure_verify"),anyString(),eq("general"),contains("离店日期 2025-01-10"),eq(true),isNull());
        verify(support).op(any(),eq("insurance_departure_pay"),anyString(),eq("fund"),contains("2025-01-10→2025-01-04"),eq(true),isNull());
    }
    @Test void payerCannotDecideOwnRefund() {
        when(coverage.covers(42L,3L)).thenReturn(true);
        actor(42,"city_lead");
        assertEquals(403,assertThrows(ServiceException.class,()->step("verifyPay","2025-01-02",800)).getCode());
        assertEquals(false,service.detail(1,false).get("canVerifyAndPayDeparture"));
        assertEquals("pending",status());
    }
    @Test void olderLeadVerifyAtZeroClosesButNewSaveOnlyWaits() {
        actor(31,"city_lead");
        tx.execute(s->service.departure(1,2,p("departureDate","2025-01-10","saveOnly",true),"verify"));
        assertEquals("pending",status());
        tx.execute(s->service.departure(1,2,p("departureDate","2025-01-10"),"verify"));
        assertEquals("rejected",status());
        assertEquals("effective",sql.queryForObject("select status from kg_insurance_apply",String.class));
    }
    private ServiceException emptyPayFails() {
        return assertThrows(ServiceException.class,()->tx.execute(s->service.departure(1,2,new HashMap<>(),"pay")));
    }
    @Test void olderMiniProgramEmptyPayNeedsTheLeadsOwnConfirmation() {
        step("verify","2025-01-04",600);
        actor(31,"city_lead");
        ServiceException stale=emptyPayFails();
        assertEquals(409,stale.getCode());
        assertTrue(stale.getMessage().contains("离店 2025-01-04、可退 ¥6.00"),stale.getMessage());
        assertEquals("pending",status());
        tx.execute(s->service.departure(1,2,p("departureDate","2025-01-04"),"verify"));
        tx.execute(s->service.departure(1,2,new HashMap<>(),"pay"));
        assertEquals("success",status());
        assertEquals(600,sql.queryForObject("select balance from kg_insurance_account",Integer.class));
    }
    @Test void anotherLeadsChangeStopsAStaleEmptyPay() {
        when(coverage.covers(32L,3L)).thenReturn(true);
        actor(31,"city_lead");tx.execute(s->service.departure(1,2,p("departureDate","2025-01-04"),"verify"));
        actor(32,"city_lead");tx.execute(s->service.departure(1,2,p("departureDate","2025-01-02","saveOnly",true),"verify"));
        actor(31,"city_lead");
        assertEquals(409,emptyPayFails().getCode());
        assertEquals("pending",status());
        assertEquals(800,sql.queryForObject("select amount from kg_insurance_refund",Integer.class));
        assertEquals(0,sql.queryForObject("select count(*) from kg_insurance_entry",Integer.class));
    }
    @Test void zeroVerifiedOffersNoPayButtonAndRecusalIsFlagged() {
        step("verify","2025-01-10",0);
        actor(31,"city_lead");
        Map<String,Object> lead=service.detail(1,false);
        assertEquals(false,lead.get("canPayDeparture"));
        assertEquals(true,lead.get("canVerifyAndPayDeparture"));
        assertEquals(false,lead.get("selfRecused"));
        when(coverage.covers(42L,3L)).thenReturn(true);
        actor(42,"city_lead");
        assertEquals(true,service.detail(1,false).get("selfRecused"));
    }
    @Test void noteKeepsTheFirstReferenceAndTheLatestDecision() {
        step("verify","2025-01-02",800);
        actor(31,"city_lead");
        for (int i=0;i<12;i++) {
            String date=i%2==0 ? "2025-01-04" : "2025-01-03";
            tx.execute(s->service.departure(1,2,p("departureDate",date,"saveOnly",true),"verify"));
        }
        verify(support).op(any(),eq("insurance_departure_verify"),anyString(),eq("general"),contains("原核实人 #30"),eq(true),isNull());
        String note=sql.queryForObject("select handle_note from kg_insurance_refund",String.class);
        assertTrue(note.startsWith("换工主理人核实离店日期 2025-01-02，可退 ¥8.00；"),note);
        assertTrue(note.endsWith("城市负责人把核实日期从 2025-01-04（可退 ¥6.00）改为 2025-01-03（可退 ¥7.00）"),note);
        step("verifyPay","2025-01-10",0);
        note=sql.queryForObject("select handle_note from kg_insurance_refund",String.class);
        assertTrue(note.length()<500 && note.endsWith("已结案"),note);
        assertTrue(note.startsWith("换工主理人核实离店日期 2025-01-02"),note);
    }
    @Test void reverifyingOwnOlderRecordStillLogsTheFirstVerificationTime() {
        sql.update("update kg_insurance_refund set verified_departure_date=departure_date,verified_by=31,verified_at='2024-12-30 09:15:00'");
        actor(31,"city_lead");
        tx.execute(s->service.departure(1,2,p("departureDate","2025-01-02","saveOnly",true),"verify"));
        verify(support).op(any(),eq("insurance_departure_verify"),anyString(),eq("general"),contains("原核实人 #31，2024-12-30 09:15:00"),eq(true),isNull());
    }
    @Test void legacyVerificationNoteGainsItsDateWhenTheCityChangesIt() {
        sql.update("update kg_insurance_refund set verified_departure_date=departure_date,verified_by=30,handle_note='换工主理人已核实离店日期'");
        actor(31,"city_lead");step("verifyPay","2025-01-04",600);
        String note=sql.queryForObject("select handle_note from kg_insurance_refund",String.class);
        assertTrue(note.startsWith("换工主理人已核实离店日期（2025-01-02，可退 ¥8.00）；城市负责人把核实日期从 2025-01-02（可退 ¥8.00）改为 2025-01-04（可退 ¥6.00）"),note);
        verify(support).op(any(),eq("insurance_departure_pay"),anyString(),eq("fund"),contains("原核实人 #30"),eq(true),isNull());
    }
    @Test void unissuedAndChannelAnomaliesStayWithPlatform() {
        actor(31,"city_lead");sql.update("update kg_insurance_apply set policy_no=null");
        assertThrows(ServiceException.class,()->step("verifyPay","2025-01-02",800));
        sql.update("update kg_insurance_apply set policy_no='POL'");
        sql.update("update kg_insurance_refund set status='failed'");
        assertThrows(ServiceException.class,()->step("verifyPay","2025-01-02",800));
    }
    @Test void legacyKeepsItsZeroClosureAndSeparatePayment() {
        RolePhase.set(RolePhase.LEGACY);
        assertThrows(ServiceException.class,()->step("verifyPay","2025-01-02",800));
        step("verify","2025-01-10",0);assertEquals("rejected",status());
    }
}
