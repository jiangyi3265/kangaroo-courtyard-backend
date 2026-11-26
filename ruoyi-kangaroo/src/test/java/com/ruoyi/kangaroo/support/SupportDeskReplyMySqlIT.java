package com.ruoyi.kangaroo.support;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.staff.StaffSupport;
import com.ruoyi.kangaroo.ext.user.KgSupportService;
import java.net.URLEncoder;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.DefaultTransactionDefinition;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

// Local MySQL fixture with V133, kg_app_user and kg_support_ticket. Each case rolls back.
@EnabledIfSystemProperty(named = "support.test.pipe", matches = "kf133[a-zA-Z0-9]+")
class SupportDeskReplyMySqlIT {
    private KgJdbc db;
    private SupportDesk desk;
    private KgSupportService tickets;
    private final StaffSupport notifications = mock(StaffSupport.class);
    private DataSourceTransactionManager transactions;
    private TransactionStatus transaction;
    private long conversation;

    @BeforeEach void setUp() throws Exception {
        String pipe = "\\\\.\\pipe\\" + System.getProperty("support.test.pipe");
        DriverManagerDataSource source = new DriverManagerDataSource(
                "jdbc:mysql://localhost/fixture?useSSL=false&socketFactory=com.mysql.cj.protocol.NamedPipeSocketFactory"
                + "&namedPipePath=" + URLEncoder.encode(pipe, "UTF-8"), "root", "");
        transactions = new DataSourceTransactionManager(source);
        transaction = transactions.getTransaction(new DefaultTransactionDefinition());
        db = new KgJdbc(source);
        desk = new SupportDesk(db, new WxKfStore(db), mock(WxKfMedia.class));
        tickets = new KgSupportService();
        ReflectionTestUtils.setField(tickets, "db", db);
        ReflectionTestUtils.setField(tickets, "support", notifications);
        conversation = db.insert("kg_wx_kf_conv", p("openid", "test-openid", "last_msg_time", new java.sql.Timestamp(0)));
    }

    @AfterEach void rollBack() {
        if (transaction != null) transactions.rollback(transaction);
    }

    private long message(String client, String sender, String status) {
        return db.insert("kg_wx_kf_msg", p("conv_id", conversation, "client_id", client,
                "sender", sender, "kind", "text", "text", "fixture", "send_status", status));
    }

    private void assertClient(Map<?, ?> row, String expected) {
        assertTrue(row.containsKey("clientId"), "missing clientId");
        assertEquals(expected, row.get("clientId"));
    }

    private List<?> messages(Long after) {
        return (List<?>) desk.detail("wechat", conversation, null, after).get("messages");
    }

    @Test void detailReturnsClientIdAndExplicitNull() {
        message(null, "user", "ok");
        message("client-detail", "staff", "ok");
        List<?> rows = messages(null);
        assertEquals(2, rows.size());
        assertClient((Map<?, ?>) rows.get(0), null);
        assertClient((Map<?, ?>) rows.get(1), "client-detail");
    }

    @Test void afterReturnsPendingClientIdAndExplicitNull() {
        long cursor = message("older", "staff", "ok");
        message("client-pending", "staff", "pending");
        message(null, "user", "ok");
        List<?> rows = messages(cursor);
        assertEquals(2, rows.size());
        Map<?, ?> pending = (Map<?, ?>) rows.get(0);
        assertEquals("pending", pending.get("sendStatus"));
        assertClient(pending, "client-pending");
        assertClient((Map<?, ?>) rows.get(1), null);
    }

    @Test void sendReturnsSuppliedClientIdAndExplicitNull() {
        for (String client : new String[] {"client-send", null}) {
            Map<?, ?> sent = desk.send(conversation, "客服", "答复", client, null);
            assertEquals("ok", sent.get("sendStatus"));
            assertClient(sent, client);
        }
    }

    private long ticket(String status) {
        db.update("insert into kg_app_user(user_id,status,del_flag) values(7,'0','0')", p());
        return db.insert("kg_support_ticket", p("app_user_id", 7, "question", "问题",
                "reply", "原回复", "status", status, "replied_by", "原客服"));
    }

    private Map<String, Object> state(long id) {
        return db.one("select reply,status,replied_by from kg_support_ticket where ticket_id=:id", p("id", id));
    }

    @Test void closedTicketKeepsOriginalReplyAndSendsNoNotification() {
        long id = ticket("closed");
        Map<String, Object> original = state(id);
        ServiceException error = assertThrows(ServiceException.class, () -> tickets.reply(id, "新回复", "新客服"));
        assertEquals("工单已关闭，不能再回复，请刷新后查看", error.getMessage());
        assertEquals(original, state(id));
        verifyNoInteractions(notifications);
    }

    @Test void openTicketSavesReplyAndNotifiesItsOwnerOnce() {
        long id = ticket("open");
        tickets.reply(id, "新回复", "新客服");
        assertEquals(p("reply", "新回复", "status", "replied", "repliedBy", "新客服"), state(id));
        verify(notifications).notifyUser(7L, "system", "客服回复了你的问题", "新回复", "support_ticket", id,
                "/pages/home/assistant?ticket=" + id);
        verifyNoMoreInteractions(notifications);
    }
}
