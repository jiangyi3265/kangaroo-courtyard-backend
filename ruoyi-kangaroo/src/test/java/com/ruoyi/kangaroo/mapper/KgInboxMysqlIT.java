package com.ruoyi.kangaroo.mapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import javax.sql.DataSource;

import org.apache.ibatis.builder.xml.XMLMapperBuilder;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.apache.ibatis.session.SqlSessionFactoryBuilder;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.transaction.SpringManagedTransactionFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.controller.app.AppMessageController;
import com.ruoyi.kangaroo.domain.KgMessage;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgCommunityGuard;
import com.ruoyi.kangaroo.ext.community.KgPostService;
import com.ruoyi.kangaroo.ext.staff.RolePhase;
import com.ruoyi.kangaroo.ext.staff.StaffSupport;
import com.ruoyi.kangaroo.security.AppLoginUser;
import com.ruoyi.kangaroo.security.AppUserContext;
import com.ruoyi.kangaroo.security.StaffGrantView;
import com.ruoyi.kangaroo.service.impl.KgMessageServiceImpl;

/**
 * 消息页改版（2026-10-15）在真实 MySQL 上的效果：分组归属、分页、按组已读不报 1093、互动通知随对象消失、点赞合并与并发只插一行。
 * 只在设置了 KG_TEST_DB_PASSWORD 时跑（和其它 *IT 一样不进默认的 mvn test）：
 * 新建一次性库 kg_scratch_xxxxxxxx，表结构从 KG_TEST_TEMPLATE_DB（默认 dkxy）照抄（create table like，只读模板），跑完删库。
 * 模板库还没执行 V43 时这里补上 kg_message.actor_id。
 */
@EnabledIfEnvironmentVariable(named = "KG_TEST_DB_PASSWORD", matches = ".+")
class KgInboxMysqlIT
{
    static final String[] TABLES = { "kg_message", "kg_app_user", "kg_post", "kg_post_comment", "kg_post_like", "kg_post_comment_like",
            "kg_user_block", "kg_notify_pref", "kg_staff_grant", "kg_chat_conv", "kg_chat_member", "kg_chat_reception", "kg_role_switch",
            "kg_application", "kg_job", "kg_store", "kg_activity", "kg_user_follow", "kg_city", "kg_insurance_apply", "kg_insurance_payment", "kg_mediation_case", "kg_merchant_request", "kg_ops_daily", "kg_ops_monthly", "kg_shop_order", "kg_stay_order", "sys_config" };
    static final String ROUTE = "/pages/community/index?postId=11&view=comments";

    String database;
    JdbcTemplate root, sql;
    KgMessageMapper mapper;
    KgMessageServiceImpl messages;
    KgPostService posts;

    static DataSource source(String db)
    {
        String password = System.getenv("KG_TEST_DB_PASSWORD");
        String key = System.getenv("KG_MYSQL_RSA_PUBLIC_KEY_FILE");
        String security;
        try
        {
            security = key == null || key.isEmpty() ? "&allowPublicKeyRetrieval=true"
                    : "&allowPublicKeyRetrieval=false&serverRSAPublicKeyFile=" + URLEncoder.encode(key, StandardCharsets.UTF_8.name());
        }
        catch (java.io.UnsupportedEncodingException e)
        {
            throw new IllegalStateException(e);
        }
        return new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/" + db + "?serverTimezone=Asia/Shanghai&useSSL=false"
                + "&sessionVariables=time_zone%3D'%2B08%3A00'" + security, "root", password);
    }

    @BeforeEach
    void setup() throws Exception
    {
        String template = Optional.ofNullable(System.getenv("KG_TEST_TEMPLATE_DB")).filter(s -> !s.isEmpty()).orElse("dkxy");
        assertTrue(template.matches("[A-Za-z0-9_]+"), template);
        database = "kg_scratch_" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        root = new JdbcTemplate(source(""));
        root.execute("create database " + database + " character set utf8mb4 collate utf8mb4_unicode_ci");
        DataSource ds = source(database);
        sql = new JdbcTemplate(ds);
        for (String t : TABLES)
        {
            sql.execute("create table " + t + " like " + template + "." + t);
        }
        if (sql.queryForObject("select count(*) from information_schema.columns where table_schema = database() and table_name = 'kg_message' and column_name = 'actor_id'", Integer.class) == 0)
        {
            sql.execute("alter table kg_message add column actor_id bigint null after biz_id");
        }
        if (sql.queryForObject("select count(*) from information_schema.columns where table_schema=database() and table_name='kg_message' and column_name='inbox_unread'", Integer.class) == 0)
            sql.execute("alter table kg_message add column inbox_unread int unsigned null");
        DataSourceTransactionManager manager = new DataSourceTransactionManager(ds);
        Configuration cfg = new Configuration(new Environment("it", new SpringManagedTransactionFactory(), ds));
        cfg.getTypeAliasRegistry().registerAlias("KgMessage", KgMessage.class);
        String resource = "mapper/kangaroo/KgMessageMapper.xml";
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(resource))
        {
            new XMLMapperBuilder(in, cfg, resource, cfg.getSqlFragments()).parse();
        }
        SqlSessionFactory factory = new SqlSessionFactoryBuilder().build(cfg);
        mapper = new SqlSessionTemplate(factory).getMapper(KgMessageMapper.class);
        KgJdbc db = new KgJdbc(ds);
        messages = new KgMessageServiceImpl();
        ReflectionTestUtils.setField(messages, "kgMessageMapper", mapper);
        ReflectionTestUtils.setField(messages, "jdbc", db);
        KgPostService target = new KgPostService();
        ReflectionTestUtils.setField(target, "db", db);
        ReflectionTestUtils.setField(target, "guard", mock(KgCommunityGuard.class));
        ReflectionTestUtils.setField(target, "support", mock(StaffSupport.class));
        ReflectionTestUtils.setField(target, "messages", messages);
        ProxyFactory f = new ProxyFactory(target);
        f.setProxyTargetClass(true);
        f.addAdvice(new TransactionInterceptor(manager, new AnnotationTransactionAttributeSource()));
        posts = (KgPostService) f.getProxy();
        fixtures();
    }

    @Test
    void mergedConversationShowsUnreadMessagesAcrossListCategoryAndTotal() {
        long convId=55771L;
        sql.update("insert into sys_config(config_name,config_key,config_value) values('group','kangaroo.group_chat.enabled','true')");
        sql.update("insert into kg_chat_conv(conv_id,conv_type,title) values(?,'group','旅行群')",convId);
        sql.update("insert into kg_chat_member(conv_id,app_user_id,role) values(?,1,'member')",convId);
        com.ruoyi.kangaroo.ext.community.KgChatService chats=new com.ruoyi.kangaroo.ext.community.KgChatService();
        ReflectionTestUtils.setField(chats,"db",new KgJdbc(sql.getDataSource()));
        Map<String,Object> conv=new java.util.HashMap<>(); conv.put("convId",convId); conv.put("convType","group");
        Runnable send=()->ReflectionTestUtils.invokeMethod(chats,"upsertConvNotice",1L,conv,"member","旅行群","有人留言",true);
        send.run();send.run();send.run();
        List<KgMessage> rows=mapper.selectAppMessagePage(1L,"user","group","main",0,20);
        assertEquals(1,rows.size());assertEquals(3,rows.get(0).getUnreadCount().intValue());
        assertEquals(3,mapper.countUnread(1L,"user"));assertArrayEquals(new long[]{1,3},buckets(1,"user").get("main"));
        assertEquals(3,((Number)mapper.countByCategory(1L,"user").get(0).get("unread")).intValue());
        ReflectionTestUtils.invokeMethod(chats,"upsertConvNotice",2L,conv,"member","旅行群","我：有人留言",false);
        assertEquals(1,sql.queryForObject("select count(*) from kg_message where recipient_id=2 and biz_type='chat_conv' and biz_id=? and read_flag='1' and read_time is not null and inbox_unread=0",Integer.class,convId));
        assertEquals(1,sql.queryForObject("select count(*) from kg_message where recipient_id=1 and biz_type='chat_conv' and biz_id=? and read_flag='0' and read_time is null and inbox_unread=3",Integer.class,convId));
        assertEquals(0,mapper.countUnread(2L,"user"));
        assertEquals(1,mapper.markAllRead(1L,"user",null,null));
        assertEquals(0,mapper.countUnread(1L,"user"));send.run();
        assertEquals(1,mapper.countUnread(1L,"user"));
    }

    @AfterEach
    void cleanup()
    {
        AppUserContext.remove();
        if (root != null && database != null && database.matches("kg_scratch_[a-f0-9]{8}"))
        {
            root.execute("drop database if exists " + database);
        }
    }

    /** 用户 1 是作者；2–7、9 有昵称（u2…），8 没填昵称；动态 11（两张图）；1 的一级评论 21，2 回复 1 的评论 22 */
    void fixtures()
    {
        for (long u = 1; u <= 12; u++)
        {
            sql.update("insert into kg_app_user (user_id, openid, nickname, status, del_flag) values (?, ?, ?, '0', '0')", u, "it-" + u, u == 8 ? "" : "u" + u);
        }
        sql.update("insert into kg_post (post_id, app_user_id, kind, title, content, images, status, likes, comments, del_flag, create_time) "
                + "values (11, 1, 'daily', '大理三天', '正文', '/profile/a.png,/profile/b.png', 'online', 0, 2, '0', now())");
        sql.update("insert into kg_post_comment (comment_id, post_id, app_user_id, parent_id, reply_user_id, content, status, create_time, del_flag) "
                + "values (21, 11, 1, 0, null, '欢迎来大理', 'visible', now(), '0'), (22, 11, 2, 21, 1, '怎么去古城？', 'visible', now(), '0')");
    }

    long msg(long to, String mode, String category, String bizType, Long bizId, Long actor, String readFlag)
    {
        sql.update("insert into kg_message (recipient_id, mode, category, title, content, biz_type, biz_id, actor_id, route, read_flag, del_flag, create_time) "
                + "values (?, ?, ?, ?, '正文', ?, ?, ?, '/r', ?, '0', now())", to, mode, category, category + "/" + bizType, bizType, bizId, actor, readFlag);
        // DriverManagerDataSource 每条语句一个新连接，last_insert_id() 拿不到；这些用例都是单线程写
        return sql.queryForObject("select max(msg_id) from kg_message", Long.class);
    }

    Map<String, long[]> buckets(long to, String mode)
    {
        Map<String, long[]> out = new TreeMap<String, long[]>();
        for (Map<String, Object> r : mapper.countByBucket(to, mode))
        {
            out.put(String.valueOf(r.get("bucket")), new long[] { ((Number) r.get("total")).longValue(), ((Number) r.get("unread")).longValue() });
        }
        return out;
    }

    List<Long> ids(long to, String mode, String bucket)
    {
        List<Long> out = new ArrayList<Long>();
        for (KgMessage m : mapper.selectAppMessagePage(to, mode, null, bucket, 0, 50))
        {
            out.add(m.getMsgId());
        }
        return out;
    }

    // ---------------------------------------------------------------- 分组

    private void copyWorkflowTable(String table) {
        String template=Optional.ofNullable(System.getenv("KG_TEST_TEMPLATE_DB")).filter(s -> !s.isEmpty()).orElse("dkxy");
        // setup() has already checked the template identifier.
        sql.execute("create table " + table + " like " + template + "." + table);
    }

    private StaffSupport.Ctx workflowActor(long uid,String role, Long... stores) {
        AppLoginUser user=new AppLoginUser();
        user.setUserId(uid);
        List<StaffGrantView> grants=new ArrayList<>();
        for(Long store:stores){
            StaffGrantView g=new StaffGrantView();
            g.setStoreId(store);g.setRoleCode(role);g.setCity("大理");g.setActive(true);
            grants.add(g);
        }
        user.setStaffGrants(grants);
        AppUserContext.set(user);
        AppUserContext.messageScope(Collections.singletonList(stores[0]),role);
        if ("city_lead".equals(role)) AppUserContext.insuranceScope(Arrays.asList(stores));
        attachWorkflowCities();
        StaffSupport.Ctx c=new StaffSupport.Ctx();
        c.me=user;c.storeId=stores[0];c.role=role;
        return c;
    }
    private void attachWorkflowCities(){
        KgJdbc jdbc = new KgJdbc(sql.getDataSource());
        com.ruoyi.kangaroo.ext.user.KgCityService cities = new com.ruoyi.kangaroo.ext.user.KgCityService();
        ReflectionTestUtils.setField(cities,"db",jdbc);
        com.ruoyi.kangaroo.ext.staff.CityLeadScope leads=new com.ruoyi.kangaroo.ext.staff.CityLeadScope();
        ReflectionTestUtils.setField(leads,"cities",cities);
        new com.ruoyi.kangaroo.ext.staff.MerchantReminderCities(jdbc,leads).attach();
    }

    private void assertInbox(long uid,Long... expected) {
        assertEquals(new HashSet<>(Arrays.asList(expected)), new HashSet<>(ids(uid,"staff",null)));
        assertEquals(expected.length,mapper.countUnread(uid,"staff"));
        for(Long id:expected) assertNotNull(mapper.selectVisibleMessage(id,uid,"staff"));
    }

    private long overdueNotice(long cityId, String route) {
        long id = msg(2L, "staff", "system", "ops_scope", cityId, null, "0");
        sql.update("update kg_message set title='异常处理逾期提醒',route=? where msg_id=?", route, id);
        return id;
    }

    @Test void overdueInboxMatchesCityAndIntendedRoleAcrossNewAndHistoricRoutes() {
        String previousPhase = RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            sql.update("insert into kg_city(city_id,name,full_name) values(31,'大理','大理市'),(32,'丽江','丽江市')");
            sql.update("insert into kg_store(store_id,store_name,city) values(21,'甲店','大理市'),(22,'乙店','丽江')");
            String newRoute = "/pages/governance/mediation?mode=city&overdue=1&cityId=";
            String oldRoute = "/pages/staff/operations?cityId=31&role=";
            long historic = overdueNotice(31, oldRoute + "city_lead");
            long current = overdueNotice(31, newRoute + "31");
            long historicManagerDuty = overdueNotice(31, oldRoute + "manager&standIn=1&storeId=21");
            long historicKeeperDuty = overdueNotice(31, oldRoute + "keeper&standIn=1&storeId=21");
            long managerDuty = overdueNotice(31, newRoute + "31&dutyRole=manager");
            long keeperDuty = overdueNotice(31, newRoute + "31&dutyRole=keeper");
            long manager = overdueNotice(31, oldRoute + "manager");
            long keeper = overdueNotice(31, oldRoute + "keeper");
            long otherCity = overdueNotice(32, newRoute + "32");

            workflowActor(2, "city_lead", 21L);
            assertInbox(2, historic, current, historicManagerDuty, historicKeeperDuty, managerDuty, keeperDuty);
            assertNull(mapper.selectVisibleMessage(otherCity, 2L, "staff"));
            workflowActor(2, "city_lead", 22L);
            assertInbox(2, otherCity);
            workflowActor(2, "manager", 21L);
            assertInbox(2, manager);
            assertNull(mapper.selectOwnMessageForDelete(managerDuty, 2L, "staff"));
            assertEquals(0, mapper.markRead(historicManagerDuty, 2L));
            workflowActor(2, "keeper", 21L);
            assertInbox(2, keeper);
            for (String role : Arrays.asList("merchant", "merchant_service", "online_staff")) {
                workflowActor(2, role, 21L);
                assertInbox(2);
                assertEquals(0, mapper.markRead(current, 2L));
            }
        } finally {
            RolePhase.set(previousPhase);
        }
    }

    @Test void expiryNotificationFollowsAddressedStoreAndCurrentIdentity() {
        String phase = RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            sql.update("insert into kg_role_switch(id,phase,create_time,update_time) values(1,'new',now(),now())");
            sql.update("insert into kg_city(name,full_name) values('大理','大理市'),('丽江','丽江市')");
            sql.update("insert into kg_store(store_id,store_name,city) values(21,'发布店','大理'),(22,'接待店','大理'),(23,'收件店','大理市'),"
                    + "(24,'异城店','丽江'),(25,'同城其他店','大理'),(26,'商家店','大理'),(27,'服务店','大理'),(28,'线上店','大理'),(29,'城市锚点','大理')");
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(2,21,'manager','0'),"
                    + "(2,22,'keeper','0'),(2,23,'keeper','0'),(2,24,'keeper','0'),(2,25,'keeper','0'),"
                    + "(2,26,'merchant','0'),(2,27,'merchant_service','0'),(2,28,'online_staff','0'),(2,29,'city_lead','0')");
            sql.update("insert into kg_job(job_id,store_id,recruit_store_id,job_type,title,city) values(11,21,22,'volunteer','换工岗位','大理')");
            sql.update("insert into kg_application(app_id,app_no,store_id,app_user_id,job_id,real_name,phone) values(31,'R31',21,1,11,'测试换工','1')");
            long notice = msg(2,"staff","system","volunteer_expiry",31L,null,"0");
            sql.update("update kg_message set title='换工合约即将到期', route='/pages/staff/volunteers?storeId=23' where msg_id=?",notice);
            AppMessageController controller = new AppMessageController();
            ReflectionTestUtils.setField(controller,"messageMapper",mapper);
            workflowActor(2,"keeper",23L);
            assertInbox(2,notice);
            assertEquals(Collections.singletonList(notice), mapper.selectUnreadIds(2L,"staff","system",null,20));
            Map<?,?> subscription = (Map<?,?>) controller.subscriptionMessage(notice,"staff").get("data");
            assertEquals(31L,subscription.get("bizId"));

            for (long otherStore : new long[] {24L,25L}) {
                workflowActor(2,"keeper",otherStore);
                assertInbox(2);
                assertNull(mapper.selectVisibleMessage(notice,2L,"staff"));
            }
            sql.update("update kg_message set route='/pages/staff/volunteers?storeId=24&tab=leaving&focusAppId=31' where msg_id=?",notice);
            StaffSupport.Ctx outside = workflowActor(2,"keeper",24L);
            outside.me.getStaffGrants().get(0).setCity("丽江");
            assertInbox(2);
            assertEquals(404,assertThrows(ServiceException.class,() -> controller.subscriptionMessage(notice,"staff")).getCode());
            for (String role : Arrays.asList("merchant","merchant_service","online_staff")) {
                long store = "merchant".equals(role) ? 26L : "merchant_service".equals(role) ? 27L : 28L;
                sql.update("update kg_message set route=? where msg_id=?","/pages/staff/volunteers?storeId="+store,notice);
                workflowActor(2,role,store);
                assertInbox(2);
                assertNull(mapper.selectVisibleMessage(notice,2L,"staff"));
                assertNull(mapper.selectOwnMessageForDelete(notice,2L,"staff"));
                assertEquals(0,mapper.markRead(notice,2L));
                assertEquals(0,mapper.markAllRead(2L,"staff","system",notice));
            }

            String detail = "/pages/staff/applications?appId=31&storeId=";
            sql.update("update kg_message set route=? where msg_id=?",detail + 21,notice);
            workflowActor(2,"manager",21L);
            assertInbox(2,notice);
            workflowActor(2,"keeper",22L);
            assertInbox(2);
            sql.update("update kg_message set route=? where msg_id=?",detail + 22,notice);
            workflowActor(2,"keeper",22L);
            assertInbox(2,notice);
            AppUserContext.messageScope(null,null);
            assertInbox(2,notice);
            StaffSupport.Ctx twoCities = workflowActor(2,"keeper",22L,24L);
            List<StaffGrantView> cityGrants = twoCities.me.getStaffGrants();
            cityGrants.get(0).setCityId(101L);
            cityGrants.get(1).setCityId(102L);
            cityGrants.get(1).setCity("丽江");
            for (long city : new long[]{101L,102L}) {
                StaffGrantView anchor = new StaffGrantView();
                anchor.setRoleCode("keeper");
                anchor.setCityId(city);
                anchor.setActive(true);
                cityGrants.add(anchor);
            }
            controller.selectMessageScope("city:101:keeper");
            assertInbox(2,notice);
            controller.selectMessageScope("city:102:keeper");
            assertInbox(2);
            assertEquals(404,assertThrows(ServiceException.class,() -> controller.subscriptionMessage(notice,"staff")).getCode());
            assertEquals(403,assertThrows(ServiceException.class,() -> controller.selectMessageScope("city:103:keeper")).getCode());
            workflowActor(2,"city_lead",29L,22L);
            assertInbox(2,notice);
            workflowActor(2,"city_lead",29L);
            assertInbox(2);

            StaffSupport.Ctx mixed = workflowActor(2,"keeper",22L);
            StaffGrantView merchant = new StaffGrantView();
            merchant.setRoleCode("merchant");
            merchant.setStoreId(26L);
            merchant.setActive(true);
            mixed.me.getStaffGrants().add(merchant);
            AppUserContext.messageScope(null,null);
            assertInbox(2);
            assertNull(mapper.selectVisibleMessage(notice,2L,"staff"));

            sql.update("update kg_staff_grant set status='1' where app_user_id=2 and store_id=22");
            StaffSupport.Ctx revoked = workflowActor(2,"keeper",22L);
            revoked.me.getStaffGrants().get(0).setActive(false);
            assertInbox(2);
            assertNull(mapper.selectVisibleMessage(notice,2L,"staff"));
        } finally { AppUserContext.remove();RolePhase.set(phase); }
    }

    @Test void workflowNoticesFollowCurrentStoreAndRole() {
        String phase=RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            sql.update("insert into kg_role_switch(id,phase,create_time,update_time) values(1,'new',now(),now())");
            sql.update("insert into kg_city(name,full_name,search_aliases) values('大理','大理市','大理古城')");
            sql.update("insert into kg_store(store_id,store_name,city) values(21,'甲','大理古城'),(22,'乙','大理市')");
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(2,21,'manager','0'),(3,21,'merchant_service','0'),(4,21,'city_lead','0'),(4,22,'manager','1'),(5,21,'city_lead','0')");
            sql.update("insert into kg_merchant_request(request_id,request_type,status,city,store_id,create_time) values(31,'managed','pending_verify','大理',null,now()),(32,'managed','pending_verify','大理',22,now()),(33,'managed','forwarded','大理',null,now()),(34,'managed','pending_verify','外城',null,now())");
            sql.update("insert into kg_activity(activity_id,title,source,city,store_id,start_time) values(41,'商家活动','merchant','云南大理',22,now())");
            long manual=msg(2,"staff","system","merchant_request",31L,null,"0");
            long other=msg(2,"staff","system","merchant_request",32L,null,"0");
            msg(2,"staff","system","merchant_request",34L,null,"0");
            long forwarded=msg(3,"staff","system","merchant_request",33L,null,"0");
            long event=msg(3,"staff","system","activity",41L,null,"0");
            sql.update("update kg_message set title=case when biz_type='activity' then '有商家活动待审核' when recipient_id=2 then '有商家需求待核实' else '有商家需求转给你' end");
            workflowActor(2,"manager",21L);assertInbox(2,manual,other);
            workflowActor(3,"merchant_service",21L);assertInbox(3,forwarded,event);
            assertTrue(ids(3,"staff","system").contains(event));
            assertFalse(ids(3,"staff","apply").contains(event));
            AppUserContext.messageScope(null,null);attachWorkflowCities();assertInbox(3,forwarded,event);
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(2,22,'manager','1'),(3,22,'merchant_service','1')");
            assertInbox(3,forwarded);assertNull(mapper.selectVisibleMessage(event,3L,"staff"));
            workflowActor(2,"manager",21L);assertInbox(2,manual);
            StaffSupport.Ctx mixed=workflowActor(6,"manager",21L);
            long managerReport=msg(6,"staff","system","daily_report",21L,null,"0");
            msg(6,"staff","system","daily_report",22L,null,"0");
            sql.update("update kg_message set route='/pages/manage/daily?storeId=21' where recipient_id=6");
            StaffGrantView keeper=new StaffGrantView();keeper.setRoleCode("keeper");keeper.setStoreId(22L);keeper.setActive(true);
            mixed.me.getStaffGrants().add(keeper);
            assertInbox(6,managerReport);
            AppUserContext.messageScope(null,null);assertInbox(6,managerReport);
            for(long uid:Arrays.asList(4L,5L)){
                long a=msg(uid,"staff","system","daily_report",21L,null,"0");
                long b=msg(uid,"staff","system","daily_report",22L,null,"0");
                long recruit=msg(uid,"staff","system","recruit_daily",22L,null,"0");
                if(uid==4){workflowActor(uid,"city_lead",21L);assertInbox(uid,a);}
                else{workflowActor(uid,"city_lead",21L,22L);assertInbox(uid,a,b,recruit);}
                StaffGrantView merchant=new StaffGrantView();merchant.setRoleCode("merchant");merchant.setStoreId(23L);merchant.setActive(true);
                AppUserContext.require().getStaffGrants().add(merchant);AppUserContext.messageScope(null,null);
                if(uid==4)assertInbox(uid,a);else assertInbox(uid,a,b,recruit);
            }
        } finally { AppUserContext.remove();RolePhase.set(phase); }
    }

    @Test void legacyActivityNoticeResolvesByActivityEvenWhenARequestHasTheSameId() {
        String phase = RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            sql.update("insert into kg_store(store_id,store_name,city) values(21,'服务门店','大理'),(22,'活动门店','大理'),(23,'异地门店','丽江')");
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(3,21,'merchant_service','0'),(3,23,'merchant','0')");
            sql.update("insert into kg_activity(activity_id,title,source,city,store_id,start_time) values(41,'待审核活动','merchant','大理',22,now())");
            sql.update("insert into kg_merchant_request(request_id,request_type,status,city,store_id,create_time) values(41,'managed','pending_verify','丽江',23,now())");
            long notice = msg(3,"staff","system","merchant_request",41L,null,"0");
            long newNotice = msg(3,"staff","system","activity",41L,null,"0");
            String route = "/pages/staff/service-activities?storeId=21&id=41";
            sql.update("update kg_message set route=?,title='有商家活动待审核' where msg_id in (?,?)",route,notice,newNotice);
            workflowActor(3,"merchant_service",21L);
            assertInbox(3,notice,newNotice);
            assertArrayEquals(new long[]{2,2},buckets(3,"staff").get("system"));
            assertTrue(ids(3,"staff","apply").isEmpty());
            assertEquals(0,mapper.markAllRead(3L,"staff","apply",null));
            assertEquals(route,mapper.selectVisibleMessage(notice,3L,"staff").getRoute());
            workflowActor(3,"merchant",23L);
            assertInbox(3);
            assertNull(mapper.selectVisibleMessage(notice,3L,"staff"));
            workflowActor(3,"merchant",22L);
            assertInbox(3);
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(3,22,'merchant_service','1')");
            workflowActor(3,"merchant_service",21L);
            assertInbox(3);
        } finally { AppUserContext.remove();RolePhase.set(phase); }
    }

    @Test void managerAndLeadReadOnlyEligibleCityRequestsAndActivities() {
        String phase=RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            copyWorkflowTable("kg_activity_signup");
            sql.update("insert into kg_store(store_id,store_name,city,status) values(21,'甲','大理','0'),(22,'乙','大理','0'),(23,'停用','大理','1')");
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(2,21,'manager','0'),(2,22,'manager','1'),(4,21,'city_lead','0'),(4,22,'merchant','0'),(5,21,'city_lead','0')");
            sql.update("insert into kg_merchant_request(request_id,request_type,status,city,store_id,create_time) values(31,'managed','pending_verify','大理',null,now()),(32,'managed','pending_verify','大理',22,now()),(33,'managed','pending_verify','大理',21,now()),(34,'managed','pending_verify','大理',23,now())");
            sql.update("insert into kg_activity(activity_id,title,source,city,store_id,status,start_time) values(41,'允许','merchant','大理',21,'pending',now()),(42,'排除','merchant','大理',22,'pending',now())");
            KgJdbc jdbc=new KgJdbc(sql.getDataSource());
            com.ruoyi.kangaroo.ext.staff.CityLeadScope leads=new com.ruoyi.kangaroo.ext.staff.CityLeadScope();
            com.ruoyi.kangaroo.ext.user.KgCityService cities=mock(com.ruoyi.kangaroo.ext.user.KgCityService.class);
            when(cities.jobCity(anyString())).thenAnswer(i -> i.getArgument(0));
            ReflectionTestUtils.setField(leads,"db",jdbc);ReflectionTestUtils.setField(leads,"cities",cities);
            com.ruoyi.kangaroo.ext.staff.KgMerchantRequestService requests=new com.ruoyi.kangaroo.ext.staff.KgMerchantRequestService();
            ReflectionTestUtils.setField(requests,"guard",mock(com.ruoyi.kangaroo.ext.community.KgCommunityGuard.class));
            ReflectionTestUtils.setField(requests,"db",jdbc);ReflectionTestUtils.setField(requests,"cityLeads",leads);
            StaffSupport support=mock(StaffSupport.class);
            when(support.coveredCityLeads(anyLong())).thenAnswer(i -> leads.leadsOf(i.getArgument(0)));
            ReflectionTestUtils.setField(requests,"support",support);
            assertEquals(Arrays.asList(4L,5L), requests.cityLeadIds(21L));
            assertEquals(Collections.singletonList(5L), requests.cityLeadIds(22L));
            StaffSupport.Ctx manager=workflowActor(2,"manager",21L);
            assertEquals(2L, ((Number)requests.intakeList(manager,null,null,1,10).get("total")).longValue());
            assertNotNull(requests.intakeDetail(manager,31L));assertNotNull(requests.intakeDetail(manager,33L));
            sql.update("update kg_merchant_request set create_by='staff:2' where request_id=33");
            assertEquals(1L,((Number)requests.intakeList(manager,null,null,1,10).get("total")).longValue());
            forbidden(()->requests.intakeDetail(manager,33L));forbidden(()->requests.intakeForward(manager,33L,null,null));
            forbidden(()->requests.intakeReturn(manager,33L,"请修改"));forbidden(()->requests.intakeOptions(manager,33L));
            StaffSupport.Ctx lead=workflowActor(4,"city_lead",21L);
            assertEquals(2L,((Number)requests.cityList(lead,null,null,1,10).get("total")).longValue());
            for(Long id:Arrays.asList(32L,34L)){
                forbidden(() -> requests.intakeDetail(manager,id));forbidden(() -> requests.intakeNote(manager,id,"备注"));
                forbidden(() -> requests.intakeForward(manager,id,null,null));forbidden(() -> requests.intakeReturn(manager,id,"退回"));
                forbidden(() -> requests.cityDetail(lead,id));
            }
            lead.actingFrom="city_lead";lead.role="merchant_service";
            assertEquals(1L,((Number)requests.serviceActivities(lead,null,1,10).get("total")).longValue());
            lead.role="city_lead";lead.actingFrom=null;
            assertEquals(1L,requests.hubCounts(lead).get("serviceAuditPending"));
        } finally {AppUserContext.remove();RolePhase.set(phase);}
    }

    @Test void resumeSearchAndSendUseTheSameStoreRecipients() {
        String phase=RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            copyWorkflowTable("kg_resume_forward");
            copyWorkflowTable("kg_resume_forward_recipient");
            sql.update("insert into kg_store(store_id,store_name,city) values(21,'甲','大理'),(22,'乙','大理'),(23,'丙','丽江')");
            sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(3,22,'merchant','0'),(1,22,'keeper','0'),(2,22,'manager','0')");
            sql.update("insert into kg_application(app_id,app_no,store_id,app_user_id,job_id,real_name,phone) values(31,'R31',21,1,1,'张','1')");
            KgJdbc jdbc=new KgJdbc(sql.getDataSource());
            StaffSupport support=mock(StaffSupport.class);
            StaffSupport.Ctx sender=workflowActor(2,"manager",21L);
            when(support.ctx(21L)).thenReturn(sender);
            when(support.coveredCityLeads(22L)).thenReturn(Arrays.asList(1L,2L,5L));
            when(support.notifyStaffWithId(eq(5L),anyString(),anyString(),anyString(),eq("resume_forward"),anyLong(),anyString())).thenReturn(77L);
            com.ruoyi.kangaroo.ext.staff.CityGrantScope cities=mock(com.ruoyi.kangaroo.ext.staff.CityGrantScope.class);
            when(cities.holders(23L)).thenReturn(Collections.singletonList(KgJdbc.p("appUserId",6L,"roleCode","manager")));
            com.ruoyi.kangaroo.ext.staff.KgResumeShareService shares=new com.ruoyi.kangaroo.ext.staff.KgResumeShareService(jdbc,support,mock(com.ruoyi.kangaroo.ext.staff.KgWorkbenchService.class));
            ReflectionTestUtils.setField(shares,"cityGrants",cities);
            assertEquals(23L,shares.stores(21L,"丙",31L).get(0).get("storeId"));
            assertEquals(true,shares.stores(21L,"乙",31L).get(0).get("canForwardToLead"));
            assertEquals(1,shares.send(21L,31L,22L,"",false).get("count"));
            assertEquals(Collections.singletonList(5L), sql.queryForList("select recipient_id from kg_resume_forward_recipient",Long.class));
        } finally {AppUserContext.remove();RolePhase.set(phase);}
    }

    @Test void submittedStoreTaskIsCheckedExactlyOnceByHeadquartersOnlyWhenVacant() {
        for(String table:Arrays.asList("kg_task","kg_task_assignee","kg_point_entry"))copyWorkflowTable(table);
        sql.update("insert into kg_store(store_id,store_name,city) values(21,'甲','大理')");
        sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(2,21,'manager','0'),(3,21,'keeper','0')");
        sql.update("insert into kg_task(task_id,store_id,title,task_date,start_time,end_time,status) values(51,21,'整理房间','2025-01-01','09:00','11:00','published')");
        sql.update("insert into kg_task_assignee(task_id,app_user_id,nickname,source,status) values(51,2,'阿林','assigned','accepted')");
        com.ruoyi.kangaroo.ext.manage.KgTaskService tasks=new com.ruoyi.kangaroo.ext.manage.KgTaskService();
        ReflectionTestUtils.setField(tasks,"db",new KgJdbc(sql.getDataSource()));
        ReflectionTestUtils.setField(tasks,"support",mock(StaffSupport.class));
        try {
            workflowActor(2,"manager",21L);
            Map<String,Object> body=KgJdbc.p("userId",2L,"hours",2,"rating",5,"comment","完成");
            assertEquals(409,assertThrows(com.ruoyi.common.exception.ServiceException.class,()->tasks.headquartersCheck(51L,body,"总部")).getCode());
            tasks.submitCompleted(51L);
            assertTrue(tasks.headquartersQueue().isEmpty());
            assertEquals(409,assertThrows(com.ruoyi.common.exception.ServiceException.class,()->tasks.headquartersCheck(51L,body,"总部")).getCode());
            sql.update("update kg_staff_grant set status='1' where app_user_id=3");
            assertEquals(1,tasks.headquartersQueue().size());
            assertEquals(20,tasks.headquartersCheck(51L,body,"总部").get("points"));
            assertTrue(tasks.headquartersQueue().isEmpty());
            assertThrows(com.ruoyi.common.exception.ServiceException.class,()->tasks.headquartersCheck(51L,body,"总部"));
            assertEquals(20,sql.queryForObject("select sum(delta) from kg_point_entry",Integer.class));
        } finally {AppUserContext.remove();}
    }

    private static void forbidden(org.junit.jupiter.api.function.Executable call){
        assertEquals(403,assertThrows(com.ruoyi.common.exception.ServiceException.class,call).getCode());
    }

    @Test
    void insuranceInboxFollowsTheCurrentReviewRoleAndStoreGrants()
    {
        String previousPhase = RolePhase.code();
        try {
            RolePhase.set(RolePhase.NEW);
            for (long id : Arrays.asList(21L, 22L)) {
                sql.update("insert into kg_insurance_apply(apply_id,app_id,app_user_id,store_id,plan_id,start_date,end_date,applied_by) values(?,?,1,?,1,'2026-11-18','2026-12-17',1)", id, id, id);
            }
            long managerNotice = msg(2, "staff", "contract", "insurance_policy", 21L, null, "0");
            long cityNotice = msg(2, "staff", "contract", "insurance_city_refund", 21L, null, "0");
            long outsideCity = msg(2, "staff", "contract", "insurance_city_refund", 22L, null, "0");
            msg(2, "staff", "contract", "insurance_policy", 22L, null, "0");

            AppLoginUser user = new AppLoginUser();
            user.setUserId(2L);
            StaffGrantView lead = new StaffGrantView();
            lead.setRoleCode("city_lead"); lead.setStoreId(21L); lead.setCity("平潭"); lead.setActive(true); lead.setFullAccess(true);
            StaffGrantView manager = new StaffGrantView();
            manager.setRoleCode("manager"); manager.setStoreId(21L); manager.setActive(true);
            StaffGrantView shared = new StaffGrantView();
            shared.setRoleCode("manager"); shared.setStoreId(22L); shared.setSharedRecruitment(true); shared.setActive(true);
            user.setStaffGrants(Arrays.asList(lead, manager, shared));
            AppUserContext.set(user);
            AppUserContext.messageScope(Collections.singletonList(21L), "manager");
            assertEquals(Collections.singletonList(managerNotice), ids(2, "staff", null));
            assertEquals(0, mapper.markRead(cityNotice, 2L));
            AppUserContext.messageScope(Collections.singletonList(21L), "city_lead");
            assertEquals(Collections.singletonList(cityNotice), ids(2, "staff", null));
            assertEquals(1, mapper.countUnread(2L, "staff"));
            assertEquals(0, mapper.markRead(outsideCity, 2L));
            assertEquals(1, mapper.markRead(cityNotice, 2L));
            assertEquals(0, mapper.countUnread(2L, "staff"));
        } finally {
            AppUserContext.remove();
            RolePhase.set(previousPhase);
        }
    }

    @Test
    void bucketOfForUserAndStaffModes()
    {
        // 按分组核对所有类型时，先让聊天及本店订单对测试账号确实可见。
        sql.update("insert into sys_config(config_name,config_key,config_value) values('私聊','kangaroo.private_chat.enabled','true'),('群聊','kangaroo.group_chat.enabled','true')");
        sql.update("insert into kg_store(store_id,store_name,city) values(21,'测试店','大理')");
        sql.update("insert into kg_staff_grant(app_user_id,store_id,role_code,status) values(9,21,'keeper','0')");
        sql.update("insert into kg_stay_order(order_id,order_no,stay_id,store_id,room_type_id,app_user_id,check_in,check_out,nights,guest_name,guest_phone,pay_fen) "
                + "values(11,'INBOX-11',1,21,1,1,'2026-10-20','2026-10-21',1,'测试','1',100)");
        workflowActor(9,"keeper",21L);
        AppUserContext.messageScope(null,null);
        Map<String, List<Long>> want = new HashMap<String, List<Long>>();
        String[][] user = { { "comment", "post" }, { "like", "post_like" }, { "system", null }, { "system", "job_subscribe" }, { "system", "post" },
                { "system", "activity" }, { "apply", "application" }, { "interview", "application" }, { "contract", "insurance" },
                { "order", "stay_order" }, { "chat", "x" }, { "group", "x" } };
        String[] userBucket = { "comment", "like", "system", "system", "system", "main", "main", "main", "main", "main", "main", "main" };
        for (int i = 0; i < user.length; i++)
        {
            want.computeIfAbsent("user:" + userBucket[i], k -> new ArrayList<Long>()).add(msg(9, "user", user[i][0], user[i][1], 11L, null, "0"));
        }
        String[][] staff = { { "apply", "application" }, { "interview", "application" }, { "contract", "application" }, { "staff", "resume_forward" },
                { "system", "activity" }, { "order", "activity" }, { "order", "stay_order" }, { "system", "job" }, { "system", null }, { "chat", "x" } };
        String[] staffBucket = { "apply", "apply", "apply", "apply", "apply", "order", "order", "system", "system", "main" };
        for (int i = 0; i < staff.length; i++)
        {
            want.computeIfAbsent("staff:" + staffBucket[i], k -> new ArrayList<Long>()).add(msg(9, "staff", staff[i][0], staff[i][1], 11L, null, "0"));
        }
        for (Map.Entry<String, List<Long>> e : want.entrySet())
        {
            String[] k = e.getKey().split(":");
            List<Long> got = ids(9, k[0], k[1]);
            Collections.sort(got);
            assertEquals(e.getValue(), got, e.getKey());
            assertEquals(e.getValue().size(), buckets(9, k[0]).get(k[1])[0], e.getKey());
        }
        assertEquals(new TreeSet<String>(Arrays.asList("comment", "like", "main", "system")), buckets(9, "user").keySet());
        assertEquals(new TreeSet<String>(Arrays.asList("apply", "main", "order", "system")), buckets(9, "staff").keySet());
        // 不分组时和老列表一样全给
        assertEquals(user.length, mapper.selectAppMessagePage(9L, "user", null, null, 0, 50).size());
        assertEquals(user.length, mapper.countUnread(9L, "user"));
    }

    // ---------------------------------------------------------------- 分页

    @Test
    void pagingWalksNewestFirstWithoutGapsOrRepeats()
    {
        for (int i = 0; i < 45; i++)
        {
            msg(9, "user", "apply", "application", (long) i, null, "0");
        }
        sql.update("update kg_message set create_time = date_add('2026-10-01 00:00:00', interval msg_id second)");
        List<Long> seen = new ArrayList<Long>();
        for (int page = 0; page < 3; page++)
        {
            List<KgMessage> rows = mapper.selectAppMessagePage(9L, "user", null, "main", page * 20, 21);
            assertEquals(page < 2 ? 21 : 5, rows.size(), "第 " + (page + 1) + " 页多取一条来判断还有没有下一页");
            for (KgMessage m : rows.subList(0, Math.min(20, rows.size())))
            {
                seen.add(m.getMsgId());
            }
        }
        List<Long> sorted = new ArrayList<Long>(seen);
        sorted.sort(Comparator.reverseOrder());
        assertEquals(45, new HashSet<Long>(seen).size());
        assertEquals(sorted, seen, "最近的在前");
    }

    // ---------------------------------------------------------------- 按组已读

    @Test
    void readAllPerBucketRunsOnMysqlAndOnlyClearsThatBucket()
    {
        msg(9, "user", "system", "job", 1L, null, "0");
        msg(9, "user", "system", "job", 2L, null, "0");
        msg(9, "user", "apply", "application", 3L, null, "0");
        msg(9, "user", "like", "post_like", 11L, 2L, "0");
        msg(9, "staff", "apply", "application", 4L, null, "0");
        msg(9, "staff", "system", "activity", 5L, null, "0");
        msg(9, "staff", "order", "activity", 6L, null, "0");
        assertEquals(2, mapper.markAllRead(9L, "user", "system", null));
        assertArrayEquals(new long[] { 2, 0 }, buckets(9, "user").get("system"));
        assertArrayEquals(new long[] { 1, 1 }, buckets(9, "user").get("main"));
        assertArrayEquals(new long[] { 1, 1 }, buckets(9, "user").get("like"));
        assertEquals(2, mapper.markAllRead(9L, "staff", "apply", null));
        assertArrayEquals(new long[] { 1, 1 }, buckets(9, "staff").get("order"));
        // 不带分组 = 老的「全部已读」
        assertEquals(2, mapper.markAllRead(9L, "user", null, null));
        assertEquals(0, mapper.countUnread(9L, "user"));
        assertEquals(1, mapper.countUnread(9L, "staff"));
    }

    // ---------------------------------------------------------------- 互动通知随对象消失

    @Test
    void deletingHidingOrBlockingHidesInteractionRowsAndLowersUnread()
    {
        long reply = msg(1, "user", "comment", "comment", 22L, 2L, "0");
        long like = msg(1, "user", "like", "post_like", 11L, 3L, "0");
        long legacy = msg(1, "user", "comment", "post", 11L, null, "0");
        long cl = msg(1, "user", "like", "comment_like", 21L, 2L, "0");
        assertEquals(4, mapper.countUnread(1L, "user"));

        List<KgMessage> rows = mapper.selectAppMessagePage(1L, "user", null, "comment", 0, 21);
        KgMessage r = rows.stream().filter(m -> m.getMsgId() == reply).findFirst().get();
        assertEquals("u2", r.getActorName());
        assertEquals("/profile/a.png", r.getCover());
        assertEquals("大理三天", r.getPostTitle());
        assertEquals(Long.valueOf(11L), r.getPostId());
        assertEquals("欢迎来大理", r.getQuote(), "回复：引用被回复的那条");
        KgMessage old = rows.stream().filter(m -> m.getMsgId() == legacy).findFirst().get();
        assertNull(old.getActorName(), "老评论通知没有触发人");
        assertEquals("/profile/a.png", old.getCover());
        assertEquals("欢迎来大理", mapper.selectAppMessagePage(1L, "user", null, "like", 0, 21).stream()
                .filter(m -> m.getMsgId() == cl).findFirst().get().getQuote(), "赞评论：引用被赞的那条");

        // 评论被删：那条评论通知消失
        sql.update("update kg_post_comment set del_flag = '2' where comment_id = 22");
        assertFalse(ids(1, "user", "comment").contains(reply));
        assertEquals(3, mapper.countUnread(1L, "user"));
        sql.update("update kg_post_comment set del_flag = '0' where comment_id = 22");
        // 评论被隐藏
        sql.update("update kg_post_comment set status = 'hidden' where comment_id = 21");
        assertFalse(ids(1, "user", "like").contains(cl));
        sql.update("update kg_post_comment set status = 'visible' where comment_id = 21");
        // 动态被隐藏 / 删除：四条都不显示
        sql.update("update kg_post set status = 'hidden' where post_id = 11");
        assertEquals(0, mapper.countUnread(1L, "user"));
        assertTrue(ids(1, "user", "comment").isEmpty() && ids(1, "user", "like").isEmpty());
        sql.update("update kg_post set status = 'online', del_flag = '2' where post_id = 11");
        assertEquals(0, mapper.countUnread(1L, "user"));
        sql.update("update kg_post set del_flag = '0' where post_id = 11");
        assertEquals(4, mapper.countUnread(1L, "user"));
        // 拉黑：任一方向
        sql.update("insert into kg_user_block (user_id, blocked_id, create_time) values (1, 2, now())");
        assertEquals(2, mapper.countUnread(1L, "user"), "1 拉黑 2：2 触发的两条都不显示");
        assertEquals(Arrays.asList(legacy), ids(1, "user", "comment"));
        sql.update("delete from kg_user_block");
        sql.update("insert into kg_user_block (user_id, blocked_id, create_time) values (3, 1, now())");
        assertFalse(ids(1, "user", "like").contains(like), "3 拉黑 1 也不显示");
        sql.update("delete from kg_user_block");
        assertEquals(4, mapper.countUnread(1L, "user"));
        // 分组计数与列表同一口径
        assertArrayEquals(new long[] { 2, 2 }, buckets(1, "user").get("comment"));
        // 老列表（不带分组）也按同一规则
        sql.update("update kg_post set status = 'hidden' where post_id = 11");
        assertTrue(mapper.selectAppMessages(1L, "user", null).isEmpty());
        assertTrue(mapper.countByCategory(1L, "user").isEmpty());
    }

    // ---------------------------------------------------------------- 点赞合并

    KgMessage likeRow()
    {
        List<KgMessage> rows = mapper.selectAppMessagePage(1L, "user", null, "like", 0, 21);
        return rows.isEmpty() ? null : rows.get(0);
    }

    int likeRows()
    {
        return sql.queryForObject("select count(*) from kg_message where recipient_id = 1 and biz_type = 'post_like' and biz_id = 11", Integer.class);
    }

    @Test
    void likesMergeIntoOneRowAndRetractOnlyWhileUnread() throws Exception
    {
        posts.like(11L, 2L);
        assertEquals("u2 赞了你的动态", likeRow().getTitle());
        posts.like(11L, 3L);
        posts.like(11L, 8L);
        KgMessage row = likeRow();
        assertEquals("用户8 等 3 人赞了你的动态", row.getTitle());
        assertEquals("用户8", row.getActorName());
        assertEquals(Long.valueOf(8L), row.getActorId());
        assertEquals("0", row.getReadFlag());
        assertEquals(1, mapper.countUnread(1L, "user"), "合并的一行只算 1 条未读");
        long id = row.getMsgId();
        // 未读时取消：重算人数和最近点赞的人，时间不动
        Date before = row.getCreateTime();
        Thread.sleep(1100);
        posts.like(11L, 8L);
        row = likeRow();
        assertEquals("u3 等 2 人赞了你的动态", row.getTitle());
        assertEquals(before, row.getCreateTime());
        // 读过以后：取消不改；新的赞从读的时间起算
        assertEquals(1, mapper.markAllRead(1L, "user", "like", null));
        Thread.sleep(1100);
        posts.like(11L, 2L);
        assertEquals("u3 等 2 人赞了你的动态", likeRow().getTitle());
        assertEquals("1", likeRow().getReadFlag());
        posts.like(11L, 4L);
        row = likeRow();
        assertEquals("u4 赞了你的动态", row.getTitle());
        assertEquals("0", row.getReadFlag());
        assertNotNull(sql.queryForObject("select read_time from kg_message where msg_id = ?", Date.class, id), "read_time 保留");
        // 这一轮唯一的人取消 → 整行不显示；再有人赞 → 同一行恢复
        posts.like(11L, 4L);
        assertNull(likeRow());
        assertEquals(0, mapper.countUnread(1L, "user"));
        posts.like(11L, 5L);
        row = likeRow();
        assertEquals("u5 赞了你的动态", row.getTitle());
        assertEquals(id, row.getMsgId().longValue());
        // 作者自己点赞不发
        posts.like(11L, 1L);
        assertEquals("u5 赞了你的动态", likeRow().getTitle());
        assertEquals(1, likeRows());
        // 赞评论单独一行
        posts.likeComment(22L, 3L);
        assertEquals("u3 赞了你的评论", sql.queryForObject("select title from kg_message where recipient_id = 2 and biz_type = 'comment_like' and biz_id = 22", String.class));
        // 暂停了社区互动：不写
        sql.update("insert into kg_notify_pref (app_user_id, pref_key, enabled, freq, update_time) values (2, 'community', '0', 'instant', now())");
        posts.likeComment(22L, 4L);
        assertEquals("u3 赞了你的评论", sql.queryForObject("select title from kg_message where recipient_id = 2 and biz_type = 'comment_like' and biz_id = 22", String.class));
    }

    @Test
    void concurrentLikesOnOnePostProduceOneRow() throws Exception
    {
        int n = 8;
        long[] users = { 2, 3, 4, 5, 6, 7, 9, 10 };
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CyclicBarrier start = new CyclicBarrier(n);
        try
        {
            List<Future<?>> work = new ArrayList<Future<?>>();
            for (long u : users)
            {
                work.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return posts.like(11L, u);
                }));
            }
            for (Future<?> w : work)
            {
                w.get(30, TimeUnit.SECONDS);
            }
        }
        finally
        {
            pool.shutdownNow();
        }
        assertEquals(1, likeRows());
        assertEquals(n, sql.queryForObject("select likes from kg_post where post_id = 11", Integer.class).intValue());
        assertTrue(likeRow().getTitle().endsWith(" 等 " + n + " 人赞了你的动态"), likeRow().getTitle());
        assertEquals(1, mapper.countUnread(1L, "user"));
    }

    // ---------------------------------------------------------------- 2026-10-16 复核修复

    /** 子页带 maxId 标已读：只读掉 maxId 及以前的，先读出的未读ID正好是被读掉的那些（新的在前） */
    @Test
    void readAllUpToMaxIdOnlyClearsOlderRowsAndListsThem()
    {
        long a = msg(9, "user", "system", "job", 1L, null, "1");
        long b = msg(9, "user", "system", "job", 2L, null, "0");
        long c = msg(9, "user", "system", "job", 3L, null, "0");
        long d = msg(9, "user", "system", "job", 4L, null, "0");
        long other = msg(9, "user", "like", "post_like", 11L, 2L, "0");
        assertTrue(a < b && b < c && c < d && d < other);
        assertEquals(Arrays.asList(c, b), mapper.selectUnreadIds(9L, "user", "system", c, 500));
        assertEquals(Arrays.asList(c), mapper.selectUnreadIds(9L, "user", "system", c, 1));
        assertEquals(2, mapper.markAllRead(9L, "user", "system", c));
        // 进来之后新来的 d、别的组都还没读
        assertEquals(Arrays.asList(d), mapper.selectUnreadIds(9L, "user", "system", null, 500));
        assertArrayEquals(new long[] { 4, 1 }, buckets(9, "user").get("system"));
        assertEquals(Arrays.asList(other, d), mapper.selectUnreadIds(9L, "user", null, null, 500), "不分组：全部没读的，新的在前");
    }

    /** 「u3 等 2 人赞了你的动态」：拉黑 u3 后改指 u2，整行照样显示；再拉黑 u2，一个不剩才不显示 */
    @Test
    void blockingTheLatestLikerRepointsTheMergedRow()
    {
        posts.like(11L, 2L);
        posts.like(11L, 3L);
        assertEquals("u3 等 2 人赞了你的动态", likeRow().getTitle());
        posts.block(3L, 1L);
        KgMessage row = likeRow();
        assertNotNull(row, "别人点的赞还在，不能整行跟着被拉黑的人一起不显示");
        assertEquals("u2 赞了你的动态", row.getTitle());
        assertEquals(Long.valueOf(2L), row.getActorId());
        assertEquals(1, mapper.countUnread(1L, "user"));
        posts.block(2L, 1L);
        assertNull(likeRow());
        assertEquals(0, mapper.countUnread(1L, "user"));
        assertEquals(1, likeRows(), "只是改指 / 隐藏，不多插行");
    }

    /** 被拉黑的人收到的、由拉黑人触发的点赞合并行也改指（双方任一方向拉黑都不显示对方） */
    @Test
    void blockerLikesOnTheBlockedUsersPostAreRepointedToo()
    {
        sql.update("insert into kg_post (post_id, app_user_id, kind, title, content, images, status, likes, comments, del_flag, create_time) "
                + "values (12, 5, 'daily', 't', 'c', '', 'online', 0, 0, '0', now())");
        posts.like(12L, 2L);
        posts.like(12L, 1L);
        List<KgMessage> rows = mapper.selectAppMessagePage(5L, "user", null, "like", 0, 21);
        assertEquals("u1 等 2 人赞了你的动态", rows.get(0).getTitle());
        posts.block(5L, 1L);
        rows = mapper.selectAppMessagePage(5L, "user", null, "like", 0, 21);
        assertEquals(1, rows.size());
        assertEquals("u2 赞了你的动态", rows.get(0).getTitle());
    }

    /** 触发人停用 / 注销：评论、赞通知不显示、不算未读；恢复后又出现；按组已读照样能跑（不报 1093） */
    @Test
    void disabledOrDeletedActorsHideTheirInteractionRows()
    {
        posts.like(11L, 2L);
        long comment = msg(1, "user", "comment", "comment", 22L, 2L, "0");
        long legacy = msg(1, "user", "comment", "post", 11L, null, "0");
        assertEquals(3, mapper.countUnread(1L, "user"));
        sql.update("update kg_app_user set status = '1' where user_id = 2");
        assertNull(likeRow());
        assertEquals(Arrays.asList(legacy), ids(1, "user", "comment"));
        assertEquals(1, mapper.countUnread(1L, "user"), "没记触发人的老通知照旧");
        sql.update("update kg_app_user set status = '0', del_flag = '2' where user_id = 2");
        assertEquals(1, mapper.countUnread(1L, "user"));
        sql.update("update kg_app_user set del_flag = '0' where user_id = 2");
        assertEquals(3, mapper.countUnread(1L, "user"));
        assertTrue(ids(1, "user", "comment").contains(comment));
        sql.update("update kg_app_user set status = '1' where user_id = 2");
        assertEquals(2, mapper.markAllRead(1L, "user", "comment", null));
        assertEquals(1, mapper.markAllRead(1L, "user", null, null));
    }
}
