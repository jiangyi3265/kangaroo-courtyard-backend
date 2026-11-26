package com.ruoyi.kangaroo.support;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import com.ruoyi.kangaroo.config.KangarooProperties;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WxKfPushTest {
    static final String TOKEN="AAAAA", KEY="AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", APP="wxba5fad812f8e6fb9";
    private final WxKfInbox inbox=mock(WxKfInbox.class);
    private WxKfPushController controller(WxKfInbox target,boolean enabled) {
        KangarooProperties props=new KangarooProperties(); props.setWxAppId(APP);
        return new WxKfPushController(target,props,enabled,TOKEN,KEY);
    }

    @Test void officialSignatureAndCipherVector() throws Exception {
        String cipher="ELGduP2YcVatjqIS+eZbp80MNLoAUWvzzyJxgGzxZO/5sAvd070Bs6qrLARC9nVHm48Y4hyRbtzve1L32tmxSQ==";
        assertTrue(WxPushCodec.verified("1b9339964ed2e271e7c7b6ff2b0ef902fc94dea1",TOKEN,"1713424427","415670741",cipher));
        assertEquals("{\"demo_resp\":\"good luck\"}",WxPushCodec.decrypt(cipher,KEY,APP));
        assertThrows(Exception.class,()->WxPushCodec.decrypt(cipher,KEY,"wrong-app"));
    }
    private Map<String,String> query(String cipher) throws Exception {
        Map<String,String> q=new HashMap<>(); q.put("timestamp","100"); q.put("nonce","rnd");
        q.put(cipher==null?"signature":"msg_signature",WxPushCodec.signature(TOKEN,"100","rnd",cipher));
        return q;
    }
    private MockHttpServletRequest request(String body,boolean json) {
        MockHttpServletRequest req=new MockHttpServletRequest(); req.setContentType(json?"application/json":"text/xml");
        req.setContent(body.getBytes(StandardCharsets.UTF_8)); return req;
    }
    private String packet(String type,boolean json) throws Exception {
        return WxPushCodec.format(p("ToUserName","gh123","FromUserName","u1","CreateTime",100,"MsgType",type,
                "MsgId","9223372036854775808","Content","中文"),json);
    }
    @Test void verifiesEchoAndRejectsBadSignaturesBeforeStoring() throws Exception {
        WxKfPushController c=controller(inbox,true); Map<String,String> q=query(null); q.put("echostr","echo");
        assertEquals("echo",c.verify(q).getBody()); q.put("signature","bad"); assertEquals(403,c.verify(q).getStatusCodeValue());
        assertEquals(403,c.push(q,request(packet("text",false),false)).getStatusCodeValue()); verifyNoInteractions(inbox);
    }
    @Test void springWritesTheProtocolBodyDirectly() throws Exception {
        org.springframework.test.web.servlet.MockMvc mvc=org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(controller(inbox,false)).build();
        for (boolean json:new boolean[]{false,true}) {
            Map<String,String> q=query(null);
            org.springframework.mock.web.MockHttpServletResponse response=mvc.perform(
                    org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/app/wechat/kf/push")
                    .param("timestamp",q.get("timestamp")).param("nonce",q.get("nonce")).param("signature",q.get("signature"))
                    .contentType(json?"application/json":"text/xml").content(packet("text",json).getBytes(StandardCharsets.UTF_8)))
                    .andReturn().getResponse();
            assertEquals(200,response.getStatus());
            assertEquals("transfer_customer_service",WxPushCodec.parse(response.getContentAsString(),json).get("MsgType"));
        }
    }
    @Test void allUserMessagesForwardInOriginalFormatEvenWhenDisabled() throws Exception {
        for(boolean json:new boolean[]{true,false}) for(String kind:Arrays.asList("text","image","miniprogrampage")) {
            ResponseEntity<String> out=controller(inbox,false).push(query(null),request(packet(kind,json),json));
            assertEquals(200,out.getStatusCodeValue()); assertEquals(json?"json":"xml",out.getHeaders().getContentType().getSubtype());
            Map<String,String> transfer=WxPushCodec.parse(out.getBody(),json);
            assertEquals("u1",transfer.get("ToUserName")); assertEquals("gh123",transfer.get("FromUserName"));
            assertEquals("100",transfer.get("CreateTime")); assertEquals("transfer_customer_service",transfer.get("MsgType"));
            if(json) assertTrue(new com.fasterxml.jackson.databind.ObjectMapper().readTree(out.getBody()).get("CreateTime").isIntegralNumber());
        }
        verifyNoInteractions(inbox);
    }
    @Test void encryptedAndCompatibilityRepliesUseAuthenticatedInnerContent() throws Exception {
        for(boolean json:new boolean[]{true,false}) for(boolean compat:new boolean[]{true,false}) {
            String cipher=WxPushCodec.encrypt(packet("text",json),KEY,APP);
            Map<String,Object> env=p("Encrypt",cipher); if(compat) env.put("MsgType","event");
            ResponseEntity<String> out=controller(inbox,true).push(query(cipher),request(WxPushCodec.format(env,json),json));
            Map<String,String> result=WxPushCodec.parse(out.getBody(),json);
            assertTrue(WxPushCodec.verified(result.get("MsgSignature"),TOKEN,result.get("TimeStamp"),result.get("Nonce"),result.get("Encrypt")));
            assertEquals("transfer_customer_service",WxPushCodec.parse(WxPushCodec.decrypt(result.get("Encrypt"),KEY,APP),json).get("MsgType"));
        }
        verify(inbox,times(4)).submit(anyMap());
    }
    @Test void enterEventAcknowledgedAndUnknownEventsIgnored() throws Exception {
        WxKfPushController c=controller(inbox,true);
        for(String event:Arrays.asList("user_enter_tempsession","other")) {
            String body=WxPushCodec.format(p("MsgType","event","Event",event,"SessionFrom","12|support-fab"),true);
            assertEquals("success",c.push(query(null),request(body,true)).getBody());
        }
        verify(inbox).submit(argThat(f->"12|support-fab".equals(f.get("SessionFrom"))));
    }
    @Test void slowFailingDatabaseAndFullQueueDoNotDelayTransfer() throws Exception {
        WxKfStore store=mock(WxKfStore.class);
        CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
        when(store.receive(anyMap())).thenAnswer(inv->{started.countDown(); release.await(8,TimeUnit.SECONDS); throw new IllegalStateException();});
        WxKfInbox real=new WxKfInbox(store,mock(WxKfMedia.class));
        try {
            assertTimeout(java.time.Duration.ofSeconds(2),()->assertTrue(controller(real,true).push(query(null),request(packet("text",true),true)).getBody().contains("transfer_customer_service")));
            assertTrue(started.await(2,TimeUnit.SECONDS));
        } finally { release.countDown(); real.close(); }
        doThrow(new RejectedExecutionException()).when(inbox).submit(anyMap());
        assertTrue(controller(inbox,true).push(query(null),request(packet("text",false),false)).getBody().contains("transfer_customer_service"));
    }
}
