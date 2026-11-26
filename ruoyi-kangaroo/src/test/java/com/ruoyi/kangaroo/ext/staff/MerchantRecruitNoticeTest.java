package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgChatReception;
import com.ruoyi.kangaroo.controller.app.AppWorkbenchController;
import com.ruoyi.kangaroo.security.AppAuth;

class MerchantRecruitNoticeTest {
    final KgJdbc db = mock(KgJdbc.class);
    final StaffSupport support = mock(StaffSupport.class);
    final KgChatReception reception = mock(KgChatReception.class);
    final com.ruoyi.kangaroo.service.IKgStaffGrantService grants = mock(com.ruoyi.kangaroo.service.IKgStaffGrantService.class);
    final KgWorkbenchService service = new KgWorkbenchService();
    final StaffSupport.Ctx merchant = new StaffSupport.Ctx();

    @BeforeEach void setup() {
        ReflectionTestUtils.setField(service, "db", db);
        ReflectionTestUtils.setField(service, "support", support);
        ReflectionTestUtils.setField(service, "reception", reception);
        ReflectionTestUtils.setField(service, "grants", grants);
        com.ruoyi.kangaroo.security.StaffGrantView assigned = new com.ruoyi.kangaroo.security.StaffGrantView();
        assigned.setStoreId(9L); assigned.setActive(true); assigned.setRoleCode("manager");
        when(grants.loadActiveGrantViews(42L)).thenReturn(java.util.Collections.singletonList(assigned));
        merchant.storeId = 9L;
        merchant.role = "merchant";
        when(support.ctxForStore(9L)).thenReturn(merchant);
        when(db.must(contains("a.store_id=:s and a.app_id=:a"), eq(p("s",9L,"a",5L)), anyString()))
                .thenReturn(p("jobId", 6L, "appUserId", 3L));
        when(db.one(contains("kg_app_user"), eq(p("u",3L)))).thenReturn(p("status","0","delFlag","0"));
        when(reception.volunteerContact(9L, 6L)).thenReturn(42L);
    }

    @Test void sendsOnlyAnOriginalApplicationLinkToTheAssignedManager() {
        when(support.notifyStaffWithId(eq(42L), anyString(), anyString(), anyString(), eq("application"), eq(5L), anyString())).thenReturn(19L);
        assertEquals("已通知主理人查看报名", service.notifyRecruitManager(9L, 5L));
        verify(support).notifyStaffWithId(42L, "staff", "商家邀请查看报名", "请在报名详情中查看本次招聘申请。",
                "application", 5L, "/pages/staff/applications?s=2&appId=5&storeId=9");
    }

    @Test void unavailableRecipientOrDisabledInboxIsReported() {
        when(support.notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString())).thenReturn(null);
        assertThrows(ServiceException.class, () -> service.notifyRecruitManager(9L,5L));
        when(reception.volunteerContact(9L,6L)).thenReturn(null);
        assertThrows(ServiceException.class, () -> service.notifyRecruitManager(9L,5L));
    }

    @Test void wrongStoreOrApplicationDoesNotSend() {
        when(support.ctxForStore(7L)).thenThrow(new ServiceException("无授权",403));
        assertThrows(ServiceException.class, () -> service.notifyRecruitManager(7L,5L));
        when(db.must(anyString(), eq(p("s",9L,"a",10L)), anyString())).thenThrow(new ServiceException("报名不存在",404));
        assertThrows(ServiceException.class, () -> service.notifyRecruitManager(9L,10L));
        verifyNoInteractions(reception);
    }

    @Test void revokedRecipientDoesNotReceiveNotice() {
        when(grants.loadActiveGrantViews(42L)).thenReturn(java.util.Collections.emptyList());
        assertThrows(ServiceException.class, () -> service.notifyRecruitManager(9L,5L));
        verify(support,never()).notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }

    @Test void repeatedNoticeDoesNotWriteAgain() {
        when(db.count(contains("date_sub(now(), interval 1 minute)"), anyMap())).thenReturn(1L);
        assertEquals("刚刚已通知主理人",service.notifyRecruitManager(9L,5L));
        verify(support,never()).notifyStaffWithId(anyLong(),anyString(),anyString(),anyString(),anyString(),anyLong(),anyString());
    }

    @Test void merchantPermissionIsLimitedToTheNoticeEndpoint() {
        for (java.lang.reflect.Method m : AppWorkbenchController.class.getDeclaredMethods()) {
            if (m.getName().equals("notifyRecruitManager")) assertTrue(m.getAnnotation(AppAuth.class).merchant());
            if (java.util.Arrays.asList("resumePoster","forward","forwardStores","sharedResume").contains(m.getName()))
                assertFalse(m.getAnnotation(AppAuth.class).merchant(),m.getName());
        }
    }
}
