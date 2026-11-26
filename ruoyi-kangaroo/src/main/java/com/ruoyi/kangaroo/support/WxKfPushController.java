package com.ruoyi.kangaroo.support;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.annotation.Anonymous;
import com.ruoyi.kangaroo.config.KangarooProperties;
import com.ruoyi.kangaroo.security.AppAuth;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

@RestController
@AppAuth(required=false)
@RequestMapping("/app/wechat/kf/push")
public class WxKfPushController {
    private final WxKfInbox inbox;
    private final boolean enabled;
    private final String token, aesKey;
    private final KangarooProperties properties;

    public WxKfPushController(WxKfInbox inbox, KangarooProperties properties,
            @Value("${kangaroo.wechat.kf.enabled:false}") boolean enabled,
            @Value("${kangaroo.wechat.kf.token:}") String token,
            @Value("${kangaroo.wechat.kf.aesKey:}") String aesKey) {
        this.inbox = inbox; this.properties = properties; this.enabled = enabled; this.token = token; this.aesKey = aesKey;
    }

    @Anonymous @GetMapping
    public ResponseEntity<String> verify(@RequestParam Map<String,String> q) throws Exception {
        if (!WxPushCodec.verified(q.get("signature"),token,q.get("timestamp"),q.get("nonce"),null))
            return ResponseEntity.status(403).build();
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(q.get("echostr"));
    }

    @Anonymous @PostMapping
    public ResponseEntity<String> push(@RequestParam Map<String,String> q, HttpServletRequest request) {
        try {
            byte[] bytes = WxKfMedia.read(request.getInputStream(), 128 * 1024);
            String body = new String(bytes, StandardCharsets.UTF_8).trim();
            boolean json = body.startsWith("{");
            Map<String,String> fields = WxPushCodec.parse(body,json);
            String encrypted = fields.get("Encrypt"), ts = q.get("timestamp"), nonce = q.get("nonce");
            boolean secure = encrypted != null || "aes".equals(q.get("encrypt_type")) || q.containsKey("msg_signature");
            if (secure && encrypted == null) return ResponseEntity.status(403).build();
            if (!WxPushCodec.verified(q.get(secure ? "msg_signature" : "signature"),token,ts,nonce,encrypted))
                return ResponseEntity.status(403).build();
            if (secure) fields = WxPushCodec.parse(WxPushCodec.decrypt(encrypted,aesKey,properties.getWxAppId()),json);
            String kind = fields.get("MsgType");
            boolean forward = Arrays.asList("text","image","miniprogrampage").contains(kind);
            String reply = "success";
            if (forward) {
                reply = WxPushCodec.format(p("ToUserName",fields.get("FromUserName"),"FromUserName",fields.get("ToUserName"),
                        "CreateTime",Long.parseLong(fields.get("CreateTime")),"MsgType","transfer_customer_service"),json);
                if (secure) {
                    String cipher = WxPushCodec.encrypt(reply,aesKey,properties.getWxAppId());
                    String now = Long.toString(System.currentTimeMillis()/1000);
                    reply = WxPushCodec.format(p("Encrypt",cipher,"TimeStamp",Long.valueOf(now),"Nonce",nonce,
                            "MsgSignature",WxPushCodec.signature(token,now,nonce,cipher)),json);
                }
            }
            if (enabled && (forward || ("event".equals(kind) && "user_enter_tempsession".equals(fields.get("Event"))))) {
                try { inbox.submit(fields); }
                catch (RuntimeException ex) { WxKfInbox.logFailure("enqueue",ex); }
            }
            MediaType type = !forward ? MediaType.TEXT_PLAIN : MediaType.parseMediaType(json ? "application/json;charset=UTF-8" : "application/xml;charset=UTF-8");
            return ResponseEntity.ok().contentType(type).body(reply);
        } catch (Exception invalid) { return ResponseEntity.badRequest().build(); }
    }
}
