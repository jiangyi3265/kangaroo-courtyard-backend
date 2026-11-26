package com.ruoyi.kangaroo.support;

import java.lang.reflect.Method;
import java.util.*;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.access.prepost.PreAuthorize;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.common.annotation.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SupportDeskTest {
    @Test void allEndpointsRequireTheirExistingPermissionsAndSuppressPrivateAuditData() {
        Map<String,Object> perms=p("conversations","ticket:list","detail","ticket:query","text","ticket:audit","sendImage","ticket:audit",
                "status","ticket:audit","image","ticket:query","aiUsers","supportchat:list","aiMessages","supportchat:query");
        for(Method m:SupportDeskController.class.getDeclaredMethods()) {
            assertEquals("@ss.hasPermi('kangaroo:"+perms.remove(m.getName())+"')",m.getAnnotation(PreAuthorize.class).value());
            assertFalse(m.getAnnotation(Log.class).isSaveResponseData());
        }
        assertTrue(perms.isEmpty());
        for(Method m:WxKfPushController.class.getDeclaredMethods()) assertTrue(m.isAnnotationPresent(Anonymous.class));
    }

    @Test void duplicateDoesNotResetQuotaOrIncrementUnread() {
        KgJdbc db=mock(KgJdbc.class);
        when(db.must(anyString(),anyMap(),anyString())).thenReturn(p("convId",1L));
        when(db.insert(eq("kg_wx_kf_msg"),anyMap())).thenThrow(new DuplicateKeyException("wx_msg_id"));
        Map<String,String> msg=new HashMap<>(); msg.put("CreateTime","123"); msg.put("FromUserName","user");
        msg.put("MsgType","text"); msg.put("MsgId","8112233445566"); msg.put("Content","你好");
        assertNull(new WxKfStore(db).receive(msg));
        verify(db,never()).update(startsWith("update kg_wx_kf_conv"),anyMap());
    }

    @Test void showsWindowQuotaAndChinesePlatformErrors() {
        LocalDateTime now=LocalDateTime.of(2026,11,24,9,0);
        Map<String,Object> base=p("id",1L,"type","wechat","status","open","lastUserMsgTime","2026-11-22 10:00:00","quotaUsed",2,"enterQuotaUsed",0);
        Map<String,Object> c=new HashMap<>(base);
        SupportDesk.labels(c,now); assertEquals(true,c.get("canReply")); assertEquals(3,c.get("replyRemaining")); assertEquals("2026-11-24 10:00:00",c.get("replyDeadline"));
        c=new HashMap<>(base); SupportDesk.labels(c,now.plusHours(2)); assertEquals(false,c.get("canReply"));
        c=new HashMap<>(base); c.put("quotaUsed",5); SupportDesk.labels(c,now); assertEquals(0,c.get("replyRemaining")); assertNotNull(c.get("replyHint"));
        c=new HashMap<>(base); c.put("lastUserMsgTime",null); c.put("lastEnterTime","2026-11-24 08:59:45"); SupportDesk.labels(c,now); assertEquals(2,c.get("replyRemaining"));
        assertTrue(WxKfMedia.reason(45015).contains("48小时")); assertTrue(WxKfMedia.reason(45047).contains("5条"));
        assertTrue(WxKfMedia.reason(43101).contains("拒绝")); assertTrue(WxKfMedia.reason(42001).contains("凭证"));
    }

    @Test void virtualQuestionReplyAndCursor() {
        Map<String,Object> row=p("question","问题","createTime","t1","reply","答复","repliedTime","t2","repliedBy","客服");
        List<Map<String,Object>> m=SupportDesk.ticketMessages(row,null,null);
        assertEquals(2,m.size()); assertEquals("user",m.get(0).get("sender")); assertEquals("客服",m.get(1).get("staffName"));
        assertEquals(m.subList(1,2),SupportDesk.ticketMessages(row,null,1L));
        row.remove("reply"); assertEquals(1,SupportDesk.ticketMessages(row,null,null).size());
    }

    @Test void pagesMergedConversationTypesByLastMessageAcrossBothTables() {
        DriverManagerDataSource ds=new DriverManagerDataSource("jdbc:h2:mem:"+UUID.randomUUID()+";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1","sa","");
        JdbcTemplate sql=new JdbcTemplate(ds);
        sql.execute("create table kg_app_user(user_id bigint,nickname varchar,avatar varchar)");
        sql.execute("create table kg_wx_kf_conv(conv_id bigint,app_user_id bigint,last_preview varchar,last_msg_time datetime,status varchar,staff_unread int,session_from varchar,last_user_msg_time datetime,last_enter_time datetime,enter_quota_used int,quota_used int,create_time datetime)");
        sql.execute("create table kg_support_ticket(ticket_id bigint,app_user_id bigint,question varchar,reply varchar,replied_time datetime,create_time datetime,status varchar,context varchar,summary varchar,related varchar,satisfaction int,replied_by varchar)");
        sql.execute("insert into kg_wx_kf_conv(conv_id,app_user_id,last_msg_time,status,quota_used,enter_quota_used) values(12,7,'2026-11-22','open',0,0),(13,7,'2026-11-24','open',0,0)");
        sql.execute("insert into kg_support_ticket(ticket_id,app_user_id,question,create_time,status) values(34,7,'测试','2026-11-23','open')");
        SupportDesk service=new SupportDesk(new KgJdbc(ds),null,null);
        Map<String,Object> first=service.conversations(Collections.emptyMap(),1,2);
        List<?> rows=(List<?>)first.get("rows");
        assertEquals(3L,first.get("total")); assertEquals("wechat:13",((Map<?,?>)rows.get(0)).get("key")); assertEquals("ticket:34",((Map<?,?>)rows.get(1)).get("key"));
        rows=(List<?>)service.conversations(Collections.emptyMap(),2,2).get("rows");
        assertEquals("wechat:12",((Map<?,?>)rows.get(0)).get("key"));
    }
}
