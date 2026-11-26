package com.ruoyi.kangaroo.service.impl;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.controller.admin.KgAppUserController;
import com.ruoyi.kangaroo.domain.KgAppUser;
import com.ruoyi.kangaroo.mapper.KgAppUserMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KgAppUserHonoraryTitleTest
{
    @Test void onlyTheFixedTitleCanBeGrantedAndCleared() throws Exception
    {
        KgAppUserMapper mapper = mock(KgAppUserMapper.class);
        KgAppUserServiceImpl service = new KgAppUserServiceImpl();
        ReflectionTestUtils.setField(service, "kgAppUserMapper", mapper);
        KgAppUser user = new KgAppUser();
        user.setUserId(9L);
        when(mapper.selectKgAppUserByUserId(9L)).thenReturn(user);
        when(mapper.setHonoraryTitle(eq(9L), anyString(), eq("tester"))).thenReturn(1);
        assertEquals(1, service.setHonoraryTitle(9L, "城市鼠", "tester"));
        assertEquals(1, service.setHonoraryTitle(9L, "", "tester"));
        assertThrows(ServiceException.class, () -> service.setHonoraryTitle(9L, "城市负责人", "tester"));
        assertThrows(ServiceException.class, () -> service.setHonoraryTitle(9L, null, "tester"));
        verify(mapper, never()).updateKgAppUser(any());
        assertEquals("@ss.hasPermi('kangaroo:memberlevel:edit')", KgAppUserController.class
                .getMethod("setHonoraryTitle", Long.class, KgAppUser.class).getAnnotation(PreAuthorize.class).value());
    }
}
