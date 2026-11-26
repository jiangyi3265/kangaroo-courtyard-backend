package com.ruoyi.kangaroo.ext.operations;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.common.exception.ServiceException;

class OpsDailyScopeChangeTest {
    @Test void finalDraftShrinksAfterReplacementAndCanBeSubmitted() { checkScopeChange(false); }
    @Test void revokedStoreDoesNotPreventOpeningTheReminder() { checkScopeChange(true); }

    /** 往日的代岗草稿：18:00 刷新漏跑（final_data=0）时，次日打开按当时的门店补齐完整数据，不按今天的职责改写范围。 */
    @Test void pastStandInDraftCompletesWithItsOriginalStores() {
        DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        JdbcTemplate sql=new JdbcTemplate(ds);
        sql.execute("create table kg_ops_daily(report_id bigint auto_increment primary key, owner_id bigint,city_id bigint,role_code varchar,biz_date date,stand_in int default 0,status varchar default 'draft',final_data int,store_ids varchar,revision bigint default 1,owner_name varchar,city_name varchar,window_start timestamp,window_end timestamp,data_cutoff timestamp,auto_json varchar,manual_json varchar,progress_json varchar,summary_text varchar,form_json varchar,create_time timestamp,update_time timestamp,submitted_at timestamp)");
        Map<String,Object> manual=p("tomorrowPlan","联系商家","agreedShops","甲","issues","无");
        sql.update("insert into kg_ops_daily(report_id,owner_id,city_id,role_code,biz_date,stand_in,status,final_data,store_ids,revision,auto_json,manual_json) values(9,7,1,'manager','2026-11-24',1,'draft',0,'[21,22]',4,'{}',?)", com.alibaba.fastjson2.JSON.toJSONString(manual));
        OpsDaily daily=new OpsDaily();
        daily.clock=Clock.fixed(LocalDateTime.parse("2026-11-25T10:00").atZone(OpsRules.ZONE).toInstant(),OpsRules.ZONE);
        OpsScope scope=spy(new OpsScope());
        Map<String,Object> own=p("roleCode","manager","cityId",1L,"storeIds",Arrays.asList(21L,22L),"standIn",true,"responsible",true);
        doReturn(Collections.singletonList(own)).when(scope).owned(7L);
        doReturn(true).when(scope).canObserve(eq(7L),anyMap());
        OpsMetrics metrics=mock(OpsMetrics.class);
        when(metrics.daily(any(),eq("manager"),any(),any())).thenReturn(p("counts",p(),"workforce",Collections.emptyList(),"business",Collections.emptyList()));
        ReflectionTestUtils.setField(daily,"db",new KgJdbc(ds));
        ReflectionTestUtils.setField(daily,"scope",scope);
        ReflectionTestUtils.setField(daily,"metrics",metrics);
        ReflectionTestUtils.setField(daily,"targets",mock(OpsTargets.class));
        // 次日乙店已补人，今天的代岗只剩甲：往日这份仍按甲乙补齐，不缩范围。
        own.put("storeIds",Collections.singletonList(21L));
        Map<String,Object> row=daily.open(7,1,"manager","2026-11-24",true);
        assertEquals(Arrays.asList(21L,22L),row.get("storeIds"));
        assertEquals(1,sql.queryForObject("select final_data from kg_ops_daily",Integer.class));
        assertEquals(manual,row.get("manual"));
        verify(metrics).daily(eq(Arrays.asList(21L,22L)),eq("manager"),eq(LocalDate.parse("2026-11-24")),any());
        verify(metrics,never()).daily(eq(Collections.singletonList(21L)),any(),any(),any());
        // 范围没变时（只是刷新漏跑），补齐后可以按原规则提交。
        sql.update("update kg_ops_daily set final_data=0");
        own.put("storeIds",Arrays.asList(21L,22L));
        row=daily.open(7,1,"manager","2026-11-24",true);
        assertEquals(true,row.get("canSubmit"));
        assertEquals("submitted",daily.save(7,9,p("revision",row.get("revision"),"manual",manual),true).get("status"));
    }

    private void checkScopeChange(boolean revoked) {
        DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        JdbcTemplate sql=new JdbcTemplate(ds);
        sql.execute("create table kg_ops_daily(report_id bigint auto_increment primary key, owner_id bigint,city_id bigint,role_code varchar,biz_date date,stand_in int default 0,status varchar default 'draft',final_data int,store_ids varchar,revision bigint default 1,owner_name varchar,city_name varchar,window_start timestamp,window_end timestamp,data_cutoff timestamp,auto_json varchar,manual_json varchar,progress_json varchar,summary_text varchar,form_json varchar,create_time timestamp,update_time timestamp,submitted_at timestamp)");
        Map<String,Object> manual=p("tomorrowPlan","联系商家","agreedShops","甲","issues","无");
        sql.update("insert into kg_ops_daily(report_id,owner_id,city_id,role_code,biz_date,stand_in,status,final_data,store_ids,revision,auto_json,manual_json) values(9,7,1,'manager','2026-11-24',1,'draft',1,'[21,22]',4,'{}',?)", com.alibaba.fastjson2.JSON.toJSONString(manual));
        OpsDaily daily=new OpsDaily();
        daily.clock=Clock.fixed(LocalDateTime.parse("2026-11-24T18:10").atZone(OpsRules.ZONE).toInstant(),OpsRules.ZONE);
        OpsScope scope=spy(new OpsScope());
        Map<String,Object> own=p("roleCode","manager","cityId",1L,"storeIds",Collections.singletonList(21L),"standIn",true,"responsible",true);
        doReturn(Collections.singletonList(own)).when(scope).owned(7L);
        doReturn(!revoked).when(scope).canObserve(eq(7L),anyMap());
        OpsMetrics metrics=mock(OpsMetrics.class);
        when(metrics.daily(eq(Collections.singletonList(21L)),eq("manager"),any(),any())).thenReturn(p("counts",p(),"workforce",Collections.emptyList(),"business",Collections.emptyList()));
        ReflectionTestUtils.setField(daily,"db",new KgJdbc(ds));
        ReflectionTestUtils.setField(daily,"scope",scope);
        ReflectionTestUtils.setField(daily,"metrics",metrics);
        ReflectionTestUtils.setField(daily,"targets",mock(OpsTargets.class));
        sql.execute("create table kg_ops_reminder_item(delivery_key varchar,sent_at timestamp,message_id bigint)");
        doNothing().when(scope).requireAdminCity(1,false);
        doReturn(Arrays.asList(7L)).when(scope).principals();doReturn(Arrays.asList(21L,22L)).when(scope).cityStores(1L);
        own.put("storeNames",Arrays.asList("甲"));own.put("dutyStoreId",21L);
        OpsReminders reminders=new OpsReminders();reminders.clock=daily.clock;
        ReflectionTestUtils.setField(reminders,"scope",scope);ReflectionTestUtils.setField(reminders,"db",new KgJdbc(ds));
        assertEquals(1L,reminders.preview(1,"daily","2026-11-24","manager",7L).get("eligibleCount"));
        reminders.clock=Clock.offset(daily.clock,Duration.ofDays(1));
        assertEquals(0L,reminders.preview(1,"daily","2026-11-24","manager",7L).get("eligibleCount"));
        if(!revoked) {
            sql.update("update kg_ops_daily set auto_json=?,progress_json='[]'",com.alibaba.fastjson2.JSON.toJSONString(p("counts",p(),"workforce",Collections.emptyList(),"business",Collections.emptyList())));
            assertEquals(4L,daily.read(7,9).get("revision"));
            Clock current=daily.clock;daily.clock=reminders.clock;
            assertEquals(Arrays.asList(21L,22L),daily.open(7,1,"manager","2026-11-24",true).get("storeIds"));
            assertEquals(false,daily.get(7,9).get("editable"));
            own.put("storeIds",Arrays.asList(21L,22L,23L));
            assertEquals(4L,daily.get(7,9).get("revision"));
            assertEquals(true,daily.open(7,1,"manager","2026-11-24",true).get("canSubmit"));
            assertEquals("submitted",daily.save(7,9,p("revision",4L,"manual",manual),true).get("status"));
            sql.update("update kg_ops_daily set status='draft',revision=4,submitted_at=null,manual_json=?",com.alibaba.fastjson2.JSON.toJSONString(manual));
            daily.clock=current;own.put("storeIds",Collections.singletonList(21L));
        }
        Map<String,Object> row=revoked ? daily.get(7,9) : daily.open(7,1,"manager","2026-11-24",true);
        assertEquals(Collections.singletonList(21L), row.get("storeIds"));
        assertEquals(5L,row.get("revision"));
        assertEquals(manual,row.get("manual"));
        assertEquals(true,row.get("canSubmit"));
        assertFalse(((Map<?,?>)row.get("auto")).containsKey("scopeHistory"));
        assertTrue(sql.queryForObject("select auto_json from kg_ops_daily",String.class).contains("[21,22]"));
        assertEquals(409,assertThrows(ServiceException.class,()->daily.save(7,9,p("revision",4L,"manual",manual),true)).getCode());
        assertEquals("submitted",daily.save(7,9,p("revision",5L,"manual",manual),true).get("status"));
        if (!revoked) {
            Map<String,Object> replacement=p("roleCode","manager","cityId",1L,"storeIds",Collections.singletonList(22L));
            doReturn(Collections.singletonList(replacement)).when(scope).owned(8L);
            when(metrics.daily(eq(Collections.singletonList(22L)),eq("manager"),any(),any())).thenReturn(p("counts",p(),"workforce",Collections.emptyList(),"business",Collections.emptyList()));
            OpsForms forms=mock(OpsForms.class);
            when(forms.current("manager")).thenReturn(OpsForms.defaults("manager"));
            ReflectionTestUtils.setField(daily,"forms",forms);
            Map<String,Object> next=daily.open(8,1,"manager","2026-11-24",false);
            assertEquals(Collections.singletonList(22L),next.get("storeIds"));
            assertEquals(true,next.get("canSubmit"));
            assertTrue(Collections.disjoint(OpsScope.ids(row), OpsScope.ids(next)));
        }
    }
}
