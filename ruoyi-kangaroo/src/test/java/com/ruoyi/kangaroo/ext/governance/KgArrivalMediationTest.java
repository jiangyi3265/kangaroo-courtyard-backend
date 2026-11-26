package com.ruoyi.kangaroo.ext.governance;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.governance.KgGovernanceExecutionTest.*;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
import org.junit.jupiter.api.*;
import com.ruoyi.common.exception.ServiceException;

/** Real disposable local database. No arrival transition, payment or external delivery. */
class KgArrivalMediationTest {
    private final KgGovernanceExecutionTest fixture = new KgGovernanceExecutionTest();
    @BeforeAll static void initialize() { setup(); }
    @BeforeEach void resetFixture() { fixture.reset(); }

    private long application(String status) {
        long id = fixture.app(1L);
        db.update("update kg_application set status=:s,onboard_time=null,volunteer_done_time=null where app_id=:a",p("s",status,"a",id));
        return id;
    }
    @Test void signedApplicantCanOpenCaseBeforeMerchantConfirmsArrival() {
        long app = application("contract_signed");
        assertEquals(true,orders.mineOne(1L,"application",app).get("eligible"));
        assertEquals(1L,((Number)orders.mine(1L,"user",1).get("total")).longValue());
        long cid = in(() -> service.create(1L,fixture.body(1L,app)));
        assertEquals("pending",service.detail(1L,cid,false).get("status"));
        Map<String,Object> unchanged=db.one("select status,onboard_time from kg_application where app_id=:a",p("a",app));
        assertEquals("contract_signed",unchanged.get("status"));assertNull(unchanged.get("onboardTime"));
        assertEquals(2L,service.detail(1L,cid,false).get("storeId"));
    }
    @Test void voluntaryApplicantCanRequestJuryFromNewApplication(){
        long app=application("submitted");
        Map<String,Object> row=orders.mineOne(1L,"application",app);
        assertEquals(true,row.get("eligible"));assertEquals(true,row.get("volunteerApplicant"));
        assertEquals(1L,((Number)orders.mine(1L,"user",1).get("total")).longValue());
        Map<String,Object> request=fixture.body(1L,app);request.put("requestJury",true);
        long cid=in(()->service.create(1L,request));
        assertEquals(1,db.count("select count(*) from kg_mediation_log where case_id=:c and note like '%申请大众评审%'",p("c",cid)));
        assertEquals(1,db.count("select count(*) from kg_mediation_event where case_id=:c and audience='headquarters'",p("c",cid)));
        assertEquals(1,db.count("select count(*) from kg_mediation_event where case_id=:c and audience='staff:3'",p("c",cid)));
        assertEquals(cid,((Number)orders.mineOne(1L,"application",app).get("existingCaseId")).longValue());
        assertEquals(0,db.count("select count(*) from kg_mediation_round where case_id=:c",p("c",cid)));
    }
    @Test void onlyTheVolunteerApplicantGetsEarlyDisputeAccess() {
        long early=application("submitted");
        assertThrows(ServiceException.class,()->orders.mineOne(2L,"application",early));
        for(String job:Arrays.asList("fulltime","parttime")){
            db.update("update kg_job j join kg_application a on a.job_id=j.job_id set j.job_type=:t where a.app_id=:a",p("t",job,"a",early));
            assertThrows(ServiceException.class,()->orders.mineOne(1L,"application",early));
            assertThrows(ServiceException.class,()->in(()->service.create(1L,fixture.body(1L,early))));
        }
        long app=application("contract_signed");
        assertThrows(ServiceException.class,() -> orders.mineOne(4L,"application",app));
        assertThrows(ServiceException.class,() -> in(() -> service.create(4L,fixture.body(4L,app))));
        assertEquals(0,db.count("select count(*) from kg_mediation_case",p()));
    }
    @Test void rejectedVolunteerCanDisputeTheShopDecisionWithinFifteenDays(){
        long app=application("review_rejected");
        db.update("update kg_application set update_time=date_sub(now(),interval 1 day) where app_id=:a",p("a",app));
        assertEquals(true,orders.mineOne(1L,"application",app).get("eligible"));
        db.update("update kg_application set update_time=date_sub(now(),interval 16 day) where app_id=:a",p("a",app));
        assertThrows(ServiceException.class,()->orders.mineOne(1L,"application",app));
    }

    @Test void recruitingMerchantCanCreateButOtherMerchantCannot() {
        long app=application("contract_signed");
        assertEquals(true,orders.mineOne(2L,"application",app).get("eligible"));
        assertThrows(ServiceException.class,() -> orders.mineOne(10L,"application",app));
        assertThrows(ServiceException.class,() -> in(() -> service.create(10L,fixture.body(10L,app))));
        long cid=in(() -> service.create(2L,fixture.body(2L,app)));
        assertEquals("merchant",service.detail(2L,cid,false).get("viewerRole"));
        assertEquals("user",service.detail(1L,cid,false).get("viewerRole"));
    }
    @Test void signedCaseRetriesReuseAndNewDuplicateIsRejected() {
        long app=application("contract_signed");Map<String,Object> request=fixture.body(1L,app);
        long cid=in(() -> service.create(1L,request));
        assertEquals(cid,in(() -> service.create(1L,request)));
        assertThrows(ServiceException.class,() -> in(() -> service.create(1L,fixture.body(1L,app))));
        assertThrows(ServiceException.class,() -> in(() -> service.create(2L,fixture.body(2L,app))));
        assertEquals(1,db.count("select count(*) from kg_mediation_case",p()));
    }
    @Test void otherOrderTypesDoNotGainSignedOrPreArrivalEligibility() {
        for(String type:Arrays.asList("stay","activity"))
            for(String state:Arrays.asList("contract_signed","store_confirmed","confirmed","pending","paid"))
                assertFalse(orders.eligible(p("orderType",type,"status",state)));
        assertTrue(orders.eligible(p("orderType","stay","status","checked_in")));
        assertTrue(orders.eligible(p("orderType","activity","status","confirmed","checkinTime",Governance.now())));
    }
}
