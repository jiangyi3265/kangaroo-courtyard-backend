package com.ruoyi.kangaroo.ext.user;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;

class KgOrderArrivalActionTest
{
    private List<Map<String, Object>> actions(String status, String jobType)
    {
        KgJdbc db = mock(KgJdbc.class);
        when(db.list(anyString(), anyMap())).thenAnswer(i -> i.getArgument(0, String.class).contains("from kg_application a join kg_job j")
                ? Collections.singletonList(p("appId", 7L, "status", status, "jobType", jobType, "title", "岗位", "reviewed", 1L))
                : Collections.emptyList());
        KgUserHubService service = new KgUserHubService();
        ReflectionTestUtils.setField(service, "db", db);
        return (List<Map<String, Object>>) service.orders(2L, null).get(0).get("btns");
    }

    @Test void tripCardsFollowActualInterviewTravelOnboardingAndDeparture() {
        for (Object[] sample : new Object[][]{
                {"submitted",null,null,null,"待确认信息","进行中"}, {"review_passed",null,null,null,"待预约面试","进行中"},
                {"interview_booked",null,null,null,"待视频面试","进行中"}, {"interview_done",null,null,null,"面试后待确认","进行中"},
                {"user_confirmed",null,null,null,"待门店确认","进行中"}, {"store_confirmed",null,null,null,"待签署安全协议","进行中"},
                {"contract_signed",null,null,null,"待订票确认","进行中"}, {"contract_signed",7L,"2099-01-01",null,"到店准备","进行中"},
                {"contract_signed",7L,"2020-01-01",null,"待到店确认","进行中"}, {"onboarded",null,null,null,"当前在岗","进行中"},
                {"onboarded",null,null,"2026-01-01","工作已结束","已完成"}, {"completed",null,null,null,"工作已结束","已完成"}
        }) {
            KgJdbc db = mock(KgJdbc.class);
            when(db.list(anyString(),anyMap())).thenAnswer(i -> i.getArgument(0,String.class).contains("from kg_application a join kg_job j")
                    ? Collections.singletonList(p("appId",7L,"jobType","parttime","status",sample[0],"arrivalRecordId",sample[1],
                    "reportedArrival",sample[2],"workEndTime",sample[3])) : Collections.emptyList());
            KgUserHubService service=new KgUserHubService();
            ReflectionTestUtils.setField(service,"db",db);
            assertEquals(sample[4],service.orders(2L,(String)sample[5]).get(0).get("status"));
            if ("当前在岗".equals(sample[4])) assertTrue(service.orders(2L,"已完成").isEmpty());
        }
    }

    @Test void unsignedApplicantMustStillReadAndSign()
    {
        String buttons = actions("store_confirmed", "volunteer").toString();
        assertTrue(buttons.contains("签署责任书"));
        assertTrue(buttons.contains("appId=7&view=terms"));
        assertFalse(buttons.contains("到店确认"));
    }

    @Test void signedAndArrivedApplicantsReachArrivalConfirmation()
    {
        for (String status : new String[] { "contract_signed", "onboarded", "completed" })
        {
            String buttons = actions(status, "volunteer").toString();
            assertTrue(buttons.contains("到店确认"), status);
            assertTrue(buttons.contains("appId=7&s=5"), status);
            assertFalse(buttons.contains("签约到店"), status);
        }
    }

    @Test void remoteWorkHasNoArrivalAction()
    {
        String buttons = actions("contract_signed", "online").toString();
        assertFalse(buttons.contains("到店确认"));
        assertFalse(buttons.contains("/pages/jobs/contract"));
    }
}
