package com.ruoyi.kangaroo.security;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import com.ruoyi.common.constant.HttpStatus;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.staff.RolePhase;

/**
 * 当前请求的小程序登录账号上下文。由 AppAuthInterceptor 写入并在请求结束时清理。
 *
 * 业务代码一律通过 getUserId() 获取用户身份，禁止信任请求参数中传入的 userId。
 */
public class AppUserContext
{
    private static final ThreadLocal<AppLoginUser> HOLDER = new ThreadLocal<AppLoginUser>();

    private static final ThreadLocal<java.util.List<Long>> MESSAGE_STORES = new ThreadLocal<>();
    private static final ThreadLocal<String> MESSAGE_ROLE = new ThreadLocal<>();
    private static final ThreadLocal<Long> MESSAGE_CITY_ID = new ThreadLocal<>();
    private static final ThreadLocal<java.util.List<Long>> INSURANCE_STORES = new ThreadLocal<>();
    public static java.util.List<Long> messageStores(){return MESSAGE_STORES.get();}
    public static String messageRole(){return MESSAGE_ROLE.get();}
    public static Long messageCityId() { return MESSAGE_CITY_ID.get(); }
    public static void messageScope(List<Long> stores,String role) { messageScope(stores,role,null); }
    public static void messageScope(List<Long> stores,String role,Long cityId) {
        MESSAGE_STORES.set(stores); MESSAGE_ROLE.set(role); MESSAGE_CITY_ID.set(cityId);
        INSURANCE_STORES.remove(); WORKFLOW_CITIES.remove(); EXPIRY_CITY_ALIASES.remove();
    }

    public static void insuranceScope(java.util.List<Long> stores) { INSURANCE_STORES.set(stores); }
    public static List<Long> insuranceScope() { return INSURANCE_STORES.get(); }

    /** Insurance writes stay in the selected store or the selected city's real grants. */
    public static java.util.List<Long> insuranceStores(String role) {
        if (role.equals(messageRole()) && INSURANCE_STORES.get() != null) return INSURANCE_STORES.get();
        return messageMediationStores(role);
    }

    private static final ThreadLocal<java.util.function.Supplier<java.util.List<String>>> WORKFLOW_CITIES = new ThreadLocal<>();
    public static java.util.function.Supplier<java.util.List<String>> workflowCityLookup() { return WORKFLOW_CITIES.get(); }
    public static void workflowCityLookup(java.util.function.Supplier<java.util.List<String>> lookup) { WORKFLOW_CITIES.set(lookup); }
    public static java.util.List<String> workflowCities() {
        java.util.function.Supplier<java.util.List<String>> lookup = WORKFLOW_CITIES.get();
        if (lookup == null) return java.util.Collections.emptyList();
        java.util.List<String> cities = lookup.get();
        WORKFLOW_CITIES.set(() -> cities);
        return cities;
    }

    public static java.util.List<Long> reportStores(String role) {
        if (messageRole()!=null) return insuranceStores(role);
        java.util.Set<Long> stores = new java.util.LinkedHashSet<>();
        if (get()!=null) for (StaffGrantView grant : get().getStaffGrants()) {
            if (role.equals(grant.getRoleCode()) && Boolean.TRUE.equals(grant.getActive()) && grant.getStoreId()!=null
                    && !Boolean.TRUE.equals(grant.getSharedRecruitment())) stores.add(grant.getStoreId());
        }
        return new java.util.ArrayList<>(stores);
    }

    /** 读取历史换工到期提醒时，按现有角色重新核对收件门店。没有身份标头的混合角色账号须先选身份。 */
    public static List<Long> volunteerExpiryStores() {
        Set<Long> ids = new LinkedHashSet<>();
        String selected = messageRole(), legacyRole = null;
        if (get() == null) return Collections.emptyList();
        List<Long> scope = selected == null ? null : insuranceStores(selected);
        Long cityGrant = RolePhase.isCityLead(selected) ? null : messageCityId();
        for (StaffGrantView g : get().getStaffGrants()) {
            if (!Boolean.TRUE.equals(g.getActive()) || Boolean.TRUE.equals(g.getSharedRecruitment())) continue;
            String role = g.getRoleCode();
            boolean eligible = "manager".equals(role) || "keeper".equals(role)
                    || ("staff".equals(role) && !RolePhase.isNew()) || RolePhase.isCityLead(role);
            if (selected == null) {
                if (!eligible || legacyRole != null && !legacyRole.equals(role)) return Collections.emptyList();
                legacyRole = role;
            } else if (!eligible || !selected.equals(role)) continue;
            Long store = g.getStoreId();
            if (store != null && (cityGrant != null ? cityGrant.equals(g.getCityId()) : scope == null || scope.contains(store))) ids.add(store);
        }
        return new ArrayList<>(ids);
    }

    private static final ThreadLocal<Supplier<List<Map<String,Object>>>> EXPIRY_CITY_ALIASES = new ThreadLocal<>();
    public static Supplier<List<Map<String,Object>>> expiryCityLookup() { return EXPIRY_CITY_ALIASES.get(); }
    public static void expiryCityLookup(Supplier<List<Map<String,Object>>> lookup) { EXPIRY_CITY_ALIASES.set(lookup); }
    public static List<Map<String,Object>> expiryCityAliases() {
        Supplier<List<Map<String,Object>>> lookup = expiryCityLookup();
        if (lookup == null) return Collections.emptyList();
        List<Map<String,Object>> pairs = lookup.get();
        expiryCityLookup(() -> pairs);
        return pairs;
    }

    /** Current store identities eligible to process addressed merchant workflow reminders. */
    public static java.util.List<Long> workflowStores() {
        java.util.Set<Long> stores = new java.util.LinkedHashSet<>();
        AppLoginUser user = get();
        String role = messageRole();
        if (user == null || role != null && !java.util.Arrays.asList("manager","merchant_service","keeper").contains(role))
            return new java.util.ArrayList<>();
        java.util.List<Long> selected = "manager".equals(role) && INSURANCE_STORES.get() != null
                ? INSURANCE_STORES.get() : messageStores();
        for (StaffGrantView grant : user.getStaffGrants()) {
            String actual = grant.getRoleCode();
            boolean matches = role == null ? ("merchant_service".equals(actual) || "keeper".equals(actual)) : role.equals(actual);
            if (matches && grant.getStoreId() != null && (role == null || selected != null && selected.contains(grant.getStoreId()))
                    && Boolean.TRUE.equals(grant.getActive()) && !Boolean.TRUE.equals(grant.getSharedRecruitment())
                    && (!"keeper".equals(actual) || Boolean.TRUE.equals(grant.getAlsoService()))) stores.add(grant.getStoreId());
        }
        return new java.util.ArrayList<>(stores);
    }

    /** Managers can discover tasks at their other assigned stores, then select that store to act. */
    public static java.util.List<Long> messageInsuranceTaskStores(String role) {
        java.util.List<Long> selected = insuranceStores(role);
        if (!role.equals(messageRole()) || !"manager".equals(role) || selected.isEmpty() || INSURANCE_STORES.get() != null) return selected;
        java.util.Set<Long> stores = new java.util.LinkedHashSet<>();
        for (StaffGrantView grant : require().getStaffGrants()) {
            if (Boolean.TRUE.equals(grant.getActive()) && role.equals(grant.getRoleCode())
                    && !Boolean.TRUE.equals(grant.getSharedRecruitment()) && grant.getStoreId() != null) stores.add(grant.getStoreId());
        }
        return new java.util.ArrayList<>(stores);
    }

    /** Application messages can follow a recruitment host between stores. Other business messages stay scoped to the selected identity. */
    public static java.util.List<Long> messageRecruitmentStores()
    {
        java.util.List<Long> ids = new java.util.ArrayList<>();
        AppLoginUser user = get();
        if (user == null || !"manager".equals(messageRole()) || !com.ruoyi.kangaroo.ext.staff.RolePhase.isNew()) return ids;
        for (StaffGrantView grant : user.getStaffGrants()) {
            if (Boolean.TRUE.equals(grant.getActive()) && "manager".equals(grant.getRoleCode()) && grant.getStoreId() != null) ids.add(grant.getStoreId());
        }
        return ids;
    }

    /** Mediation notices use the freshly loaded grants and the currently selected identity. */
    public static java.util.List<Long> messageMediationStores(String role)
    {
        java.util.Set<Long> ids=new java.util.LinkedHashSet<Long>();AppLoginUser user=get();String selected=messageRole();
        if(user==null||(selected!=null&&!role.equals(selected)))return new java.util.ArrayList<Long>();
        for(StaffGrantView grant:user.getStaffGrants()){
            if(!Boolean.TRUE.equals(grant.getActive()) || Boolean.TRUE.equals(grant.getSharedRecruitment()))continue;
            if(selected==null&&!role.equals(grant.getRoleCode()))return new java.util.ArrayList<Long>();
            if(role.equals(grant.getRoleCode())&&grant.getStoreId()!=null&&(messageStores()==null||messageStores().contains(grant.getStoreId())))ids.add(grant.getStoreId());
        }
        return new java.util.ArrayList<Long>(ids);
    }

    /** 消息中的旅居业务按当前身份和本次请求刷新后的授权取交集，不能借账号的另一身份读订单。 */
    public static java.util.List<Long> messageStayStores()
    {
        java.util.Set<Long> ids = new java.util.LinkedHashSet<Long>();
        AppLoginUser user = get();
        String selected = messageRole();
        if (user == null || "user".equals(selected)) return new java.util.ArrayList<Long>();
        for (StaffGrantView grant : user.getStaffGrants())
        {
            if (!Boolean.TRUE.equals(grant.getActive())) continue;
            boolean allowed = com.ruoyi.kangaroo.ext.staff.RolePhase.usable(grant.getRoleCode())
                    && com.ruoyi.kangaroo.ext.staff.StaffPerms.allows(grant.getRoleCode(), "rooms", "view");
            // 老客户端没有选中身份：混合账号按最小权限，不将另一角色的旅居通知泄露给换工身份。
            if (selected == null && !allowed) return new java.util.ArrayList<Long>();
            if (allowed && (selected == null || selected.equals(grant.getRoleCode())) && grant.getStoreId() != null
                    && (messageStores() == null || messageStores().contains(grant.getStoreId()))) ids.add(grant.getStoreId());
        }
        return new java.util.ArrayList<Long>(ids);
    }

    /** 旧退款异常副本没有记录业务类型，只允许城市负责人本人在该身份查阅。 */
    public static boolean messageCityLead()
    {
        AppLoginUser user = get();
        if (user == null || !com.ruoyi.kangaroo.ext.staff.RolePhase.isNew()
                || (messageRole() != null && !"city_lead".equals(messageRole()))) return false;
        boolean found = false;
        for (StaffGrantView grant : user.getStaffGrants())
        {
            if (!Boolean.TRUE.equals(grant.getActive())) continue;
            if (messageRole() == null && !"city_lead".equals(grant.getRoleCode())) return false;
            if ("city_lead".equals(grant.getRoleCode()) && (messageStores() == null
                    || messageStores().contains(grant.getStoreId()))) found = true;
        }
        return found;
    }
    public static void set(AppLoginUser user)
    {
        HOLDER.set(user);
    }

    public static AppLoginUser get()
    {
        return HOLDER.get();
    }

    private static final ThreadLocal<String> CHAT_MODE = new ThreadLocal<>();
    public static void chatMode(String mode) { CHAT_MODE.set(mode); }
    public static String chatMode() { return CHAT_MODE.get(); }

    public static void remove()
    {
        HOLDER.remove();
        MESSAGE_STORES.remove(); MESSAGE_ROLE.remove(); MESSAGE_CITY_ID.remove(); INSURANCE_STORES.remove(); WORKFLOW_CITIES.remove(); EXPIRY_CITY_ALIASES.remove(); CHAT_MODE.remove();
    }

    /** 获取当前登录账号，未登录直接抛 401 */
    public static AppLoginUser require()
    {
        AppLoginUser user = HOLDER.get();
        if (user == null)
        {
            throw new ServiceException("未登录或登录已失效", HttpStatus.UNAUTHORIZED);
        }
        return user;
    }

    /** 当前登录账号 ID；未登录返回 null（给 @AppAuth(required = false) 的游客可浏览接口用，不能在那里调 getUserId()） */
    public static Long currentUserId()
    {
        AppLoginUser user = HOLDER.get();
        return user == null ? null : user.getUserId();
    }

    /** 获取当前登录账号 ID，未登录直接抛 401 */
    public static Long getUserId()
    {
        return require().getUserId();
    }

    /** 要求具备员工授权，否则抛 403 */
    public static AppLoginUser requireStaff()
    {
        AppLoginUser user = require();
        if (!user.hasStaffAccess())
        {
            throw new ServiceException("当前账号没有员工授权", HttpStatus.FORBIDDEN);
        }
        return user;
    }

    /** 要求对指定门店具备员工授权，否则抛 403 */
    public static AppLoginUser requireStore(Long storeId)
    {
        AppLoginUser user = requireStaff();
        if (!user.hasStoreAccess(storeId))
        {
            throw new ServiceException("没有该门店的操作权限", HttpStatus.FORBIDDEN);
        }
        return user;
    }
}
