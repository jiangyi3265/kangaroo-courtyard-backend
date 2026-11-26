package com.ruoyi.kangaroo.ext.community;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class CommentIpRegionTest
{
    private String region(String peer, String realIp)
    {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(peer);
        if (realIp != null) request.addHeader("X-Real-IP", realIp);
        request.addHeader("X-Forwarded-For", "1.0.1.1, 1.0.1.2");
        return CommentIpRegion.fromRequest(request);
    }

    @Test void usesLocalProxyOverwriteAndNeverClientProvidedRegion()
    {
        assertEquals("福建", region("127.0.0.1", "1.0.1.1"));
        assertEquals("福建", region("1.0.1.1", "8.8.8.8"));
        assertNull(region("127.0.0.1", null));
        assertNull(region("192.168.0.2", "1.0.1.1"));
    }

    @Test void handlesIPv6AndStoresOnlyCoarseLabels()
    {
        assertEquals("福建", region("::1", "::ffff:1.0.1.2"));
        assertEquals("北京", region("::1", "2001:250::1"));
        // This range is recorded under CA in the November 2026 source CSV.
        assertEquals("加拿大", region("::1", "2001:4860:3100::1"));
    }

    @Test void unknownOrInvalidAddressesYieldNoLabel()
    {
        assertNull(CommentIpRegion.fromRequest(null));
        for (String input : new String[] { "", "unknown.example", "10.0.2.1", "::", "::1",
                "fe80::1", "ff02::1", "1.0.1.1, 1.0.1.2", "192.0.2.10", "2001:db8::2" })
            assertNull(region("127.0.0.1", input), input);
    }
}
