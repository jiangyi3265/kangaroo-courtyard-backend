package com.ruoyi.kangaroo.ext.user;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.staff.StaffSupport;

class KgSupportTicketHistoryIT {
    @Test void oldReplyOpensByIdOnlyForItsOwner() throws Exception {
        String password = System.getenv("KG_TEST_DB_PASSWORD");
        Assumptions.assumeTrue(password != null);
        String schema = "kg_ticket_it_" + UUID.randomUUID().toString().replace("-", "");
        String local = "jdbc:mysql://127.0.0.1:3306/";
        String options = "?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false";
        JdbcTemplate server = new JdbcTemplate(new DriverManagerDataSource(local + options, "root", password));
        server.execute("create database " + schema + " character set utf8mb4");
        try {
            DriverManagerDataSource ds = new DriverManagerDataSource(local + schema + options,"root",password);
            JdbcTemplate sql = new JdbcTemplate(ds);
            sql.execute("create table kg_app_user(user_id bigint primary key,status char(1),del_flag char(1))");
            sql.execute("insert into kg_app_user values(7,'0','0'),(8,'0','0')");
            sql.execute("create table kg_idempotency(idem_key varchar(128) primary key,biz_type varchar(32) not null,biz_id bigint,create_time datetime)");
            sql.execute("create table kg_support_ticket(ticket_id bigint primary key auto_increment,app_user_id bigint,context varchar(16),"
                    + "question varchar(500),summary varchar(500),related varchar(500),status varchar(16),reply varchar(1000),"
                    + "replied_by varchar(64),replied_time datetime,create_time datetime,update_time datetime,satisfaction tinyint)");
            KgSupportService service = new KgSupportService();
            StaffSupport inbox = mock(StaffSupport.class);
            ReflectionTestUtils.setField(service,"db",new KgJdbc(ds));
            ReflectionTestUtils.setField(service,"support",inbox);
            com.ruoyi.kangaroo.security.AppRateLimiter limiter = mock(com.ruoyi.kangaroo.security.AppRateLimiter.class);
            ReflectionTestUtils.setField(service,"limiter",limiter);
            String order = "订单：ST123　客房";
            Number id = (Number)service.createTicket(7L,p("question","测试咨询","context","order","related",order)).get("ticketId");
            service.reply(id.longValue(),"已处理","test");
            verify(inbox).notifyUser(eq(7L),eq("system"),anyString(),anyString(),eq("support_ticket"),eq(id.longValue()),
                    eq("/pages/home/assistant?ticket=" + id));
            for (int i=0;i<21;i++) sql.update("insert into kg_support_ticket(app_user_id,status) values(7,'closed')");
            assertEquals(20,service.myTickets(7L).size());
            assertFalse(service.myTickets(7L).stream().anyMatch(t -> id.equals(t.get("ticketId"))));
            Map<String,Object> old = service.ticketDetail(7L,id.longValue());
            assertEquals("已处理",old.get("reply"));
            assertEquals("replied",old.get("status"));
            assertEquals("order",old.get("context"));
            assertEquals(order,old.get("related"));
            assertThrows(ServiceException.class,() -> service.ticketDetail(8L,id.longValue()));

            Map<String,Object> followUp = p("followUpTicketId", id.toString(), "question", "追问（工单 "+id+"）：还有问题",
                    "context", "profile", "related", "错误的订单", "summary", "错误的摘要", "requestId","ticket-followup-0012345");
            assertThrows(ServiceException.class, () -> service.createTicket(8L,followUp));
            assertEquals(Integer.valueOf(0),sql.queryForObject("select count(*) from kg_support_ticket where app_user_id=8",Integer.class));
            long largeId = 9_007_199_254_740_993_123L;
            sql.execute("alter table kg_support_ticket auto_increment="+largeId);
            TransactionTemplate tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
            Object followUpId = tx.execute(s -> service.createTicket(7L,followUp).get("ticketId"));
            assertEquals(String.valueOf(largeId),followUpId);
            assertEquals(followUpId,tx.execute(s -> service.createTicket(7L,followUp).get("ticketId")));
            Map<String,Object> created = service.ticketDetail(7L,largeId);
            assertEquals(followUpId,created.get("ticketId"));
            assertEquals("order",created.get("context"));
            assertEquals(order,created.get("related"));
            assertEquals("追问工单 "+id+"：测试咨询",created.get("summary"));

            Map<String,Object> request = p("question","重试测试","context","order","related",order,"requestId","ticket-test-00123456789");
            ExecutorService workers = Executors.newFixedThreadPool(2);
            CountDownLatch ready = new CountDownLatch(2);
            Object first;
            try {
                Callable<Object> submit = () -> {
                    ready.countDown();
                    assertTrue(ready.await(5,TimeUnit.SECONDS));
                    return tx.execute(s -> service.createTicket(7L,request).get("ticketId"));
                };
                Future<Object> a=workers.submit(submit), b=workers.submit(submit);
                first=a.get(12,TimeUnit.SECONDS);
                assertEquals(first,b.get(12,TimeUnit.SECONDS));
            } finally { workers.shutdownNow(); }
            assertEquals(Integer.valueOf(1),sql.queryForObject("select count(*) from kg_support_ticket where question='重试测试' and app_user_id=7",Integer.class));
            clearInvocations(limiter);
            assertNotEquals(first,tx.execute(s -> service.createTicket(8L,request).get("ticketId")));
            sql.update("insert into kg_support_ticket(app_user_id,status) values(7,'open'),(7,'open'),(7,'open')");
            assertEquals(first,tx.execute(s -> service.createTicket(7L,request).get("ticketId")), "已提交回执应先于待处理数量检查");
            verify(limiter,never()).check(eq("support:ticket"),eq("7"),anyInt(),anyInt(),anyString());
            Map<String,Object> edited=new java.util.LinkedHashMap<>(request);
            edited.put("question","相同标识的不同内容");
            ServiceException conflict=assertThrows(ServiceException.class,() -> tx.execute(s -> service.createTicket(7L,edited)));
            assertEquals(Integer.valueOf(409),conflict.getCode());
            assertTrue(conflict.getMessage().contains("标识"));
            edited.put("requestId","ticket-another-0012345");
            assertTrue(assertThrows(ServiceException.class,() -> tx.execute(s -> service.createTicket(7L,edited))).getMessage().contains("5 个"));
            sql.update("update kg_support_ticket set status='closed' where ticket_id=?",first);
            assertNotNull(tx.execute(s -> service.createTicket(7L,edited)).get("ticketId"),"上次配额失败应同步回滚占用的键");
        } finally {
            server.execute("drop database " + schema);
        }
    }
}
