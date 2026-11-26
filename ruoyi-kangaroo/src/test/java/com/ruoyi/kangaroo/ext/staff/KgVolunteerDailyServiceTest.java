package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.user.KgCityService;
import com.ruoyi.kangaroo.security.AppLoginUser;
import com.ruoyi.kangaroo.security.StaffGrantView;

class KgVolunteerDailyServiceTest {
    @Test void renewedTermGetsItsOwnRemindersAndOffboardingStopsThem() {
        KgJdbc db = mock(KgJdbc.class);
        StaffSupport support = mock(StaffSupport.class);
        KgVolunteerDailyService service = spy(new KgVolunteerDailyService());
        ReflectionTestUtils.setField(service,"db",db);
        ReflectionTestUtils.setField(service,"support",support);
        doReturn("平潭").when(service).city("平潭");
        Map<String,Object> app = p("storeId",10L,"arrivalDate","2026-11-01","stayDays",30,"city","平潭");
        String openTerm = "a.offboard_time is null and a.volunteer_done_time is null";
        when(db.one(argThat(q -> q != null && q.contains(openTerm) && q.contains("for update")),anyMap())).thenReturn(app);
        when(db.list(contains("kg_staff_grant"),anyMap())).thenReturn(Collections.singletonList(
                p("appUserId",1L,"storeId",10L,"city","平潭","roleCode","manager")));
        Set<String> keys = new HashSet<>();
        when(db.claimIdem(anyString(),eq("volunteer_expiry"))).thenAnswer(call -> keys.add(call.getArgument(0)));

        service.remindOne(100L, LocalDate.of(2026,11,25));
        app.put("stayDays", 45); // 报名人确认续至 12 月 15 日后，正式报名才更新。
        service.remindOne(100L, LocalDate.of(2026,11,27));
        service.remindOne(100L, LocalDate.of(2026,12,10));
        service.remindOne(100L, LocalDate.of(2026,12,10));
        // 离岗登记和换工完成都会让加锁读取查不到记录。
        when(db.one(contains(openTerm),anyMap())).thenReturn(null);
        service.remindOne(100L, LocalDate.of(2026,12,12));
        assertEquals(new HashSet<>(Arrays.asList("volunteer-expiry:100:2026-11-30:5:1",
                "volunteer-expiry:100:2026-12-15:5:1")), keys);
        verify(support,times(2)).notifyStaff(eq(1L),anyString(),anyString(),anyString(),
                eq("volunteer_expiry"),eq(100L),anyString());
    }

    @Test void inclusiveTermAndInvalidData() {
        assertEquals(LocalDate.of(2028,2,29),KgVolunteerDailyService.end("2028-02-01",29));
        assertEquals(LocalDate.of(2026,10,29),KgVolunteerDailyService.end("2026-10-29",1));
        assertNull(KgVolunteerDailyService.end(null,30));
        assertNull(KgVolunteerDailyService.end("2026-02-30",30));
        assertNull(KgVolunteerDailyService.end("2026-10-29",0));
    }
    @Test void sameContractGetsFiveAndThreeDayRemindersExactlyOncePerPerson() {
        KgJdbc db=mock(KgJdbc.class);StaffSupport support=mock(StaffSupport.class);KgCityService cities=mock(KgCityService.class);
        KgVolunteerDailyService service=new KgVolunteerDailyService();
        ReflectionTestUtils.setField(service,"db",db);ReflectionTestUtils.setField(service,"support",support);ReflectionTestUtils.setField(service,"cities",cities);
        when(cities.jobCity(anyString())).thenAnswer(i->i.getArgument(0));
        Map<String,Object> app=p("arrivalDate","2026-10-01","stayDays",30,"city","平潭","realName","小张","shopName","合作民宿");
        when(db.one(contains("for update"),anyMap())).thenReturn(app);
        when(db.list(contains("kg_staff_grant"),anyMap())).thenReturn(Arrays.asList(p("appUserId",1L,"storeId",10L,"city","平潭","roleCode","keeper"),p("appUserId",1L,"storeId",11L,"city","平潭","roleCode","keeper"),p("appUserId",2L,"storeId",20L,"city","丽江","roleCode","keeper")));
        Set<String> keys=new HashSet<String>();when(db.claimIdem(anyString(),eq("volunteer_expiry"))).thenAnswer(i->keys.add(i.getArgument(0)));
        for(int day:new int[]{24,25,25,26,27,27,28,29,30,31})service.remindOne(100L,LocalDate.of(2026,10,day));
        verify(support,times(2)).notifyStaff(eq(1L),eq("system"),anyString(),anyString(),eq("volunteer_expiry"),eq(100L),eq("/pages/staff/volunteers?storeId=10&tab=leaving&focusAppId=100"));
        verify(support,never()).notifyStaff(eq(2L),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
        assertEquals(new HashSet<String>(Arrays.asList("volunteer-expiry:100:2026-10-30:5:1","volunteer-expiry:100:2026-10-30:3:1")),keys);
        // 延期至11月29日：原窗口不再提醒，新5天窗口仍可以发出。
        app.put("stayDays",60);service.remindOne(100L,LocalDate.of(2026,10,29));
        verify(support,times(2)).notifyStaff(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
        service.remindOne(100L,LocalDate.of(2026,11,24));
        verify(support,times(3)).notifyStaff(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }
    @Test void catchupDoesNotSendBothMissedStagesTogether() {
        KgJdbc db=mock(KgJdbc.class);StaffSupport support=mock(StaffSupport.class);KgCityService cities=mock(KgCityService.class);
        KgVolunteerDailyService service=new KgVolunteerDailyService();
        ReflectionTestUtils.setField(service,"db",db);ReflectionTestUtils.setField(service,"support",support);ReflectionTestUtils.setField(service,"cities",cities);
        when(cities.jobCity(anyString())).thenAnswer(i->i.getArgument(0));
        when(db.one(anyString(),anyMap())).thenReturn(p("arrivalDate","2026-10-01","stayDays",30,"city","平潭"));
        when(db.list(anyString(),anyMap())).thenReturn(Collections.singletonList(p("appUserId",1L,"storeId",10L,"city","平潭","roleCode","keeper")));
        when(db.claimIdem(anyString(),anyString())).thenReturn(true);
        service.remindOne(100L,LocalDate.of(2026,10,28));
        verify(db).claimIdem("volunteer-expiry:100:2026-10-30:3:1","volunteer_expiry");
        verify(support,times(1)).notifyStaff(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }

    @Test void missingLocalHandlerOpensTheExpiringApplicationOnce() {
        RolePhase.set("new");
        try {
            KgJdbc db=mock(KgJdbc.class); StaffSupport support=mock(StaffSupport.class);
            KgVolunteerDailyService service=new KgVolunteerDailyService();
            ReflectionTestUtils.setField(service,"db",db);
            ReflectionTestUtils.setField(service,"support",support);
            KgCityService cities=mock(KgCityService.class);
            when(cities.jobCity(anyString())).thenAnswer(i->i.getArgument(0));
            ReflectionTestUtils.setField(service,"cities",cities);
            when(db.one(contains("for update"),anyMap())).thenReturn(p("arrivalDate","2026-10-01","stayDays",30,"city","平潭","storeId",30L,"recruitStoreId",10L));
            CityGrantScope grants=mock(CityGrantScope.class);
            ReflectionTestUtils.setField(service,"cityGrants",grants);
            when(grants.holders(10L)).thenReturn(Arrays.asList(p("appUserId",18L,"roleCode","staff")));
            when(support.coveredCityLeads(10L)).thenReturn(Arrays.asList(19L));
            when(db.claimIdem(anyString(),eq("volunteer_expiry"))).thenReturn(true,false);
            service.remindOne(100L,LocalDate.of(2026,10,27));
            service.remindOne(100L,LocalDate.of(2026,10,27));
            verify(support).notifyStaff(eq(19L),anyString(),anyString(),anyString(),eq("volunteer_expiry"),eq(100L),eq("/pages/staff/applications?appId=100&storeId=10"));
        } finally { RolePhase.set("legacy"); }
    }
    @Test void recipientWithMultipleGrantsOpensAssignedPublisherOrActualReception() {
        KgJdbc db = mock(KgJdbc.class);
        StaffSupport support = mock(StaffSupport.class);
        KgCityService cities = mock(KgCityService.class);
        KgVolunteerDailyService service = new KgVolunteerDailyService();
        ReflectionTestUtils.setField(service, "db", db);
        ReflectionTestUtils.setField(service, "support", support);
        ReflectionTestUtils.setField(service, "cities", cities);
        when(cities.jobCity(anyString())).thenAnswer(i -> i.getArgument(0));
        Map<String,Object> app = p("arrivalDate","2026-10-01","stayDays",30,"storeId",30L,"recruitStoreId",20L,"city","平潭");
        when(db.one(contains("for update"),anyMap())).thenReturn(app);
        when(db.list(contains("kg_staff_grant"),anyMap())).thenReturn(Arrays.asList(
                p("appUserId",1L,"storeId",10L,"roleCode","keeper","city","平潭"),
                p("appUserId",1L,"storeId",20L,"roleCode","keeper","city","平潭"),
                p("appUserId",2L,"storeId",30L,"roleCode","manager","city","平潭"),
                p("appUserId",3L,"storeId",10L,"roleCode","keeper","city","平潭"),
                p("appUserId",4L,"storeId",40L,"roleCode","keeper","city","不限")));
        when(db.claimIdem(anyString(),eq("volunteer_expiry"))).thenReturn(true);
        service.remindOne(100L,LocalDate.of(2026,10,27));
        verify(support).notifyStaff(eq(1L),anyString(),anyString(),anyString(),eq("volunteer_expiry"),eq(100L),eq("/pages/staff/applications?appId=100&storeId=20"));
        verify(support).notifyStaff(eq(2L),anyString(),anyString(),anyString(),eq("volunteer_expiry"),eq(100L),eq("/pages/staff/applications?appId=100&storeId=30"));
        verify(support).notifyStaff(eq(3L),anyString(),anyString(),anyString(),eq("volunteer_expiry"),eq(100L),eq("/pages/staff/volunteers?storeId=10&tab=leaving&focusAppId=100"));
        app.put("city","不限");
        service.remindOne(100L,LocalDate.of(2026,10,27));
        verify(support,never()).notifyStaff(eq(4L),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }

    @Test void cityListOnlyLinksGrantedApplicationOrReceptionStoreInSelectedRole() {
        KgJdbc db = mock(KgJdbc.class);
        StaffSupport support = mock(StaffSupport.class);
        KgVolunteerDailyService service = spy(new KgVolunteerDailyService());
        ReflectionTestUtils.setField(service,"db",db);
        ReflectionTestUtils.setField(service,"support",support);
        doReturn(LocalDate.of(2026,10,27)).when(service).today();
        doReturn("平潭").when(service).city("平潭");
        StaffSupport.Ctx ctx = new StaffSupport.Ctx();
        ctx.storeId=10L;
        ctx.role="keeper";
        ctx.me=new AppLoginUser();
        when(support.ctx(10L)).thenReturn(ctx);
        when(db.one(contains("select city"),anyMap())).thenReturn(p("city","平潭"));
        doReturn(Arrays.asList(p("jobId",1L,"shopId",20L,"shopName","实际接待店","recruitStoreId",20L)))
                .when(service).jobs("平潭");
        when(db.list(contains("a.offboard_time is null and a.volunteer_done_time is null"),anyMap())).thenReturn(Arrays.asList(
                p("jobId",1L,"storeId",30L,"appId",99L,"arrivalDate","2026-10-01","stayDays",30,"employmentEnded",1),
                p("jobId",1L,"storeId",30L,"appId",100L,"arrivalDate","2026-10-01","stayDays",30,"employmentEnded",0)));
        StaffGrantView grant=new StaffGrantView();
        grant.setActive(true);
        grant.setStoreId(20L);
        grant.setRoleCode("keeper");
        ctx.me.setStaffGrants(Collections.singletonList(grant));
        assertEquals(20L,firstDeparture(service).get("detailStoreId"));
        grant.setStoreId(30L);
        assertEquals(30L,firstDeparture(service).get("detailStoreId"));
        grant.setRoleCode("manager");
        assertEquals(false,firstDeparture(service).get("canManage"));
        grant.setRoleCode("keeper");
        grant.setActive(false);
        assertNull(firstDeparture(service).get("detailStoreId"));
        grant.setActive(true);
        grant.setStoreId(10L);
        assertEquals(false,firstDeparture(service).get("canManage"));
    }

    private Map<String,Object> firstDeparture(KgVolunteerDailyService service) {
        Map<String,Object> result = service.overview(10L);
        assertEquals(1L,result.get("leaving"));
        Map<String,Object> shop = KgVolunteerDailyService.list(result,"shops").get(0);
        Map<String,Object> departure = KgVolunteerDailyService.list(shop,"departures").get(0);
        assertEquals(100L,departure.get("appId"));
        return departure;
    }
}
