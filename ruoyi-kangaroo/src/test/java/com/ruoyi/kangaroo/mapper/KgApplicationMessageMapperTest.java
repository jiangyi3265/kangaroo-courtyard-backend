package com.ruoyi.kangaroo.mapper;

import static org.junit.jupiter.api.Assertions.*;
import java.io.InputStream;
import java.util.*;
import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import com.ruoyi.kangaroo.domain.KgMessage;

class KgApplicationMessageMapperTest {
    Configuration config;
    @BeforeEach void setup() throws Exception {
        config = new Configuration(); config.getTypeAliasRegistry().registerAlias("KgMessage", KgMessage.class);
        String path = "mapper/kangaroo/KgMessageMapper.xml";
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            new XMLMapperBuilder(in, config, path, config.getSqlFragments()).parse();
        }
    }
    BoundSql bound(String name, Long before) {
        Map<String, Object> p = new HashMap<>(); p.put("recipientId", 7L); p.put("appId", 81L); p.put("before", before); p.put("limit", 21);
        return config.getMappedStatement("com.ruoyi.kangaroo.mapper.KgMessageMapper." + name).getBoundSql(p);
    }
    String sql(String name, Long before) { return bound(name, before).getSql().replaceAll("\\s+", " ").trim(); }
    @Test void noticesAndUnreadShareOwnerApplicationAndUserModeScope() {
        for (String name : new String[] {"selectApplicationNotices", "countApplicationUnread"}) {
            String q = sql(name, null);
            assertTrue(q.contains("recipient_id = ? and mode = 'user' and del_flag = '0'"), q);
            assertTrue(q.contains("biz_type = 'application' and biz_id = ?"), q);
            assertTrue(q.contains("own_app.app_id = ?") && q.contains("own_app.app_user_id = ?") && q.contains("own_app.del_flag = '0'"), q);
        }
        assertTrue(sql("countApplicationUnread", null).contains("read_flag = '0'"));
    }
    @Test void selectedHostSeesApplicationMessagesOnlyForLiveHostGrants() {
        String prior = com.ruoyi.kangaroo.ext.staff.RolePhase.code();
        try {
            com.ruoyi.kangaroo.ext.staff.RolePhase.set("new");
            com.ruoyi.kangaroo.security.AppLoginUser user = new com.ruoyi.kangaroo.security.AppLoginUser();
            List<com.ruoyi.kangaroo.security.StaffGrantView> grants = new ArrayList<>();
            for (int id=1; id<=5; id++) {
                com.ruoyi.kangaroo.security.StaffGrantView view = new com.ruoyi.kangaroo.security.StaffGrantView();
                view.setRoleCode(id==4 ? "merchant" : id==5 ? "online_staff" : "manager");
                view.setStoreId((long)id);
                view.setActive(id!=3);
                grants.add(view);
            }
            user.setStaffGrants(grants);
            com.ruoyi.kangaroo.security.AppUserContext.set(user);
            com.ruoyi.kangaroo.security.AppUserContext.messageScope(Collections.singletonList(1L),"manager");
            assertEquals(Arrays.asList(1L,2L),com.ruoyi.kangaroo.security.AppUserContext.messageRecruitmentStores());
            String query=sql("selectAppMessages",null);
            assertTrue(query.contains("host_job.job_type='volunteer'") && query.contains("host_app.store_id in ( ? , ? )"),query);
            assertTrue(query.contains("host_job.job_type in ('parttime','fulltime') and kg_message.biz_type='application' and kg_message.title='商家邀请查看报名'"),query);
            assertTrue(query.contains("host_app.app_id=kg_message.biz_id"),query);
            // Both the selected identity and the separate online-staff account filter must allow the notice.
            assertEquals(2, query.split("host_chat.source='volunteer_lead'", -1).length - 1, query);
            com.ruoyi.kangaroo.security.AppUserContext.messageScope(Collections.singletonList(4L),"merchant");
            String merchantQuery=sql("selectAppMessages",null);
            assertFalse(merchantQuery.contains("host_job.job_type"));
            for (String name : Arrays.asList("selectAppMessages", "selectVisibleMessage", "markRead", "countUnread")) {
                String scoped = sql(name, null);
                assertEquals(2, scoped.split("end_store.store_id=end_job.recruit_store_id", -1).length - 1, scoped);
                assertTrue(scoped.contains("end_job.job_type in ('volunteer','parttime','fulltime')"), scoped);
                assertTrue(scoped.contains("kg_message.title in ('义工申请提前离职','商家申请协商提前结束','本段工作已结束','提前结束申请未获同意')"), scoped);
            }
            com.ruoyi.kangaroo.security.AppUserContext.messageScope(Collections.singletonList(5L),"online_staff");
            assertFalse(sql("selectAppMessages",null).contains("end_job.recruit_store_id"));
        } finally {
            com.ruoyi.kangaroo.security.AppUserContext.remove();
            com.ruoyi.kangaroo.ext.staff.RolePhase.set(prior);
        }
    }

    @Test void stableCursorUsesBoundParametersAndNewestIdFirst() {
        String first = sql("selectApplicationNotices", null), older = sql("selectApplicationNotices", 103L);
        assertFalse(first.contains("msg_id <")); assertTrue(older.contains("msg_id < ?"));
        assertTrue(older.endsWith("order by msg_id desc limit ?"));
        assertTrue(bound("selectApplicationNotices", 103L).getParameterMappings().stream().anyMatch(p -> "before".equals(p.getProperty())));
    }
    @Test void merchantPreviewKeepsCurrentChatAclAndCanonicalOfflineStorePair() {
        String q = sql("selectApplicationChat", null);
        assertTrue(q.contains("recipient_id = ? and mode = 'user' and del_flag = '0' and biz_type = 'chat_conv'"), q);
        for (String fragment : new String[] {"kg_chat_reception", "cm.left_time is null", "newer.msg_id>kg_message.msg_id", "scoped_chat.store_id=own_app.store_id", "scoped_chat.conv_id=kg_message.biz_id", "own_app.app_user_id=?", "scoped_chat.source='progress'", "scoped_chat.pair_key=concat('offline:',own_app.store_id,':u',?)"})
            assertTrue(q.replaceAll("\\s+", "").contains(fragment.replaceAll("\\s+", "")), fragment);
        assertFalse(q.contains("scoped_chat.source_id="), "同一门店会话跨报名复用，不能误按最近关联报名排除它");
        assertTrue(q.endsWith("order by create_time desc, msg_id desc limit 1"));
    }
}
