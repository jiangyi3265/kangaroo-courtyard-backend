package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.security.AppLoginUser;
import com.ruoyi.kangaroo.security.StaffGrantView;
import com.ruoyi.kangaroo.service.IKgMessageService;

/** 到岗起止日期独立于录用状态。商家提交新版本，报名人确认后才更新正式行程。 */
@Service
public class KgApplicationDatesService {
    @Autowired private KgJdbc db;
    @Autowired private IKgMessageService messages;
    @Autowired private StaffSupport support;
    @Autowired(required=false) private CityLeadScope cityLeads;
    @Autowired(required=false) private CityGrantScope cityGrants;
    private static final List<String> EDITABLE = Arrays.asList("user_confirmed", "store_confirmed", "contract_signed");

    private Map<String,Object> application(Long id, boolean lock) {
        if (id == null || id <= 0) throw new ServiceException("报名编号无效",400);
        Map<String,Object> app = db.must("select a.app_id,a.app_user_id,a.store_id,a.status,a.arrival_date,a.stay_days,"
                + "a.offboard_time,a.volunteer_done_time,j.job_type,j.start_date job_start_date,j.min_days "
                + "from kg_application a join kg_job j on j.job_id=a.job_id "
                + "where a.app_id=:a and a.del_flag='0'" + (lock ? " for update" : ""), p("a",id), "报名记录不存在");
        if ("volunteer".equals(app.get("jobType")) && "onboarded".equals(app.get("status"))) {
            // 结束协商和续期共用报名行锁，拿到锁后再看对方刚提交的状态。
            app.put("ending",db.count("select count(*) from kg_work_end_request where app_id=:a and state='pending'",p("a",id)) > 0);
        }
        return app;
    }
    private boolean staffAllowed(Long uid, Long store, String action) {
        Map<String,Object> ps = p("u",uid,"s",store);
        if (db.count("select count(*) from kg_app_user u join kg_store s on s.store_id=:s "
                + "where u.user_id=:u and u.status='0' and u.del_flag='0' and s.status='0' and s.del_flag='0'",ps) != 1) return false;
        for (Map<String,Object> g : db.list("select role_code from kg_staff_grant where app_user_id=:u and store_id=:s and status='0' and del_flag='0'",ps))
            if (RolePhase.usable(str(g.get("roleCode"))) && StaffPerms.allows(str(g.get("roleCode")),"jobs",action)) return true;
        if (cityLeads != null && cityLeads.covers(uid,store) && StaffPerms.allows("city_lead","jobs",action)) return true;
        // 按城市授权：本城门店按所选角色算（这家店有门店授权或撤销记录时以门店授权为准）
        String cityRole = cityGrants == null ? null : cityGrants.recruitmentRoleAt(uid,store);
        return cityRole != null && StaffPerms.allows(cityRole,"jobs",action);
    }
    private Map<String,Object> authorized(AppLoginUser actor, Long id, boolean staff, boolean write, boolean lock) {
        Map<String,Object> a = application(id,lock);
        if (!Arrays.asList("volunteer","parttime","fulltime").contains(str(a.get("jobType"))))
            throw new ServiceException("线上任务不设置到岗日期",422);
        Long uid = actor.getUserId();
        if (staff ? !staffAllowed(uid,number(a.get("storeId")),write ? StaffPerms.EDIT : StaffPerms.VIEW) : !uid.equals(number(a.get("appUserId"))))
            throw new ServiceException("无权查看或修改这次报名的时间",403);
        if (staff && write && uid.equals(number(a.get("appUserId")))) throw new ServiceException("请由本店其他负责人调整本人报名的日期",403);
        return a;
    }
    private Map<String,Object> latest(Long id) {
        return db.one("select app_id,revision,plan_kind,start_date,end_date,proposed_by,proposed_time,confirmed_by,confirmed_time "
                + "from kg_application_date_plan where app_id=:a order by revision desc limit 1",p("a",id));
    }
    public Map<String,Object> detail(AppLoginUser actor, Long id, boolean staff, String scope) {
        return view(actor,authorized(actor,id,staff,false,false),staff,scope);
    }
    private boolean renewalIdentity(AppLoginUser actor, Long store, String scope) {
        if (scope == null || actor.getStaffGrants() == null) return false;
        for (StaffGrantView g : actor.getStaffGrants()) {
            String role = g.getRoleCode();
            if (!Boolean.TRUE.equals(g.getActive()) || !RolePhase.usable(role) || !StaffPerms.allows(role,"jobs",StaffPerms.EDIT)) continue;
            boolean selected = scope.equals("store:"+g.getStoreId()+":"+role) && g.getStoreId()!=null;
            if (selected && store.equals(g.getStoreId())) return true;
            if (selected && "city_lead".equals(role) && cityLeads!=null && cityLeads.selectedStores(actor.getUserId(),g).contains(store)) return true;
            // 按城市授权的门店行保留了 cityId，即使拦截器已过滤掉没有 storeId 的城市锚点。
            if (store.equals(g.getStoreId()) && g.getCityId()!=null && scope.equals("city:"+g.getCityId()+":"+role)) return true;
        }
        return false;
    }
    private Map<String,Object> view(AppLoginUser actor, Map<String,Object> a, boolean staff, String scope) {
        Long id = number(a.get("appId"));
        Map<String,Object> plan = latest(id), out = new LinkedHashMap<>();
        out.put("appId",id);
        // 仅返回日期和确认状态，不公开员工账号标识。
        out.put("revision",plan == null ? 0L : number(plan.get("revision")));
        boolean renewal = renewalPlan(plan);
        out.put("kind",renewal ? "renewal" : "arrival");
        out.put("startDate",plan == null ? null : plan.get("startDate"));
        out.put("endDate",plan == null ? null : plan.get("endDate"));
        out.put("proposedTime",plan == null ? null : plan.get("proposedTime"));
        out.put("confirmedTime",plan == null ? null : plan.get("confirmedTime"));
        out.put("state",plan == null ? "not_set" : plan.get("confirmedTime") == null ? "pending" : "confirmed");
        out.put("applicationStart",a.get("arrivalDate"));
        LocalDate currentEnd = applicationEnd(a);
        out.put("applicationEnd", currentEnd == null ? null : currentEnd.toString());
        int minDays = Math.max(1,number(a.get("minDays")) == null ? 1 : number(a.get("minDays")).intValue());
        LocalDate earliest = today(), jobStart = parseOptional(a.get("jobStartDate"));
        if (jobStart != null && jobStart.isAfter(earliest)) earliest = jobStart;
        out.put("minDate",earliest.toString()); out.put("minDays",minDays);
        boolean active = EDITABLE.contains(str(a.get("status")));
        boolean editable = staff && !actor.getUserId().equals(number(a.get("appUserId")))
                && staffAllowed(actor.getUserId(),number(a.get("storeId")),StaffPerms.EDIT);
        boolean inService = "volunteer".equals(a.get("jobType")) && "onboarded".equals(a.get("status"));
        String hint = renewalBlock(a,currentEnd);
        boolean canExtend = hint.isEmpty();
        boolean canRenew = canExtend && editable && renewalIdentity(actor,number(a.get("storeId")),scope);
        boolean validProposal = canExtend && renewal && currentEnd.plusDays(1).equals(parseOptional(plan.get("startDate")))
                && !date(plan,"endDate").isBefore(minEnd(currentEnd)) && !date(plan,"endDate").isAfter(maxEnd(a,currentEnd));
        if (canExtend && staff && !canRenew) hint = "如需续期，请切换到管理这份报名的门店身份，或联系门店负责人。";
        else if (canExtend && renewal && plan.get("confirmedTime")==null && !validProposal)
            hint = "这份续期提议的日期已失效，请联系门店重新发起。";
        out.put("renewalHint", inService || renewal ? hint : "");
        out.put("renewalMode",inService);
        out.put("canRenew",canRenew);
        out.put("minRenewalEnd",canExtend ? minEnd(currentEnd).toString() : null);
        out.put("maxRenewalEnd",canExtend ? maxEnd(a,currentEnd).toString() : null);
        out.put("canEdit",editable && active);
        out.put("canConfirm",!staff && plan != null && plan.get("confirmedTime") == null
                && (renewal ? validProposal : active));
        out.put("closed",!active && !canExtend);
        return out;
    }

    private static boolean renewalPlan(Map<String,Object> plan) {
        return plan != null && "renewal".equals(plan.get("planKind"));
    }
    private static LocalDate applicationEnd(Map<String,Object> app) {
        LocalDate start = parseOptional(app.get("arrivalDate"));
        Long days = number(app.get("stayDays"));
        return start == null || days == null || days < 1 ? null : start.plusDays(days-1);
    }
    private static LocalDate minEnd(LocalDate currentEnd) {
        LocalDate first = currentEnd.plusDays(1);
        return first.isBefore(today()) ? today() : first;
    }
    private static LocalDate maxEnd(Map<String,Object> a, LocalDate currentEnd) {
        LocalDate maxTerm = parseOptional(a.get("arrivalDate")).plusDays(3649);
        LocalDate maxExtension = currentEnd.plusDays(365);
        return maxExtension.isBefore(maxTerm) ? maxExtension : maxTerm;
    }
    private static String renewalBlock(Map<String,Object> a,LocalDate currentEnd) {
        if (a.get("offboardTime")!=null || a.get("volunteerDoneTime")!=null || "completed".equals(a.get("status")))
            return "这份换工已结束，无法继续续期。";
        if (!"volunteer".equals(a.get("jobType")) || !"onboarded".equals(a.get("status"))) return "仅在岗换工可以续期。";
        if (Boolean.TRUE.equals(a.get("ending"))) return "正在协商结束工作，暂时无法续期。";
        if (currentEnd==null) return "当前报名缺少有效的起止日期，请联系门店核对。";
        if (maxEnd(a,currentEnd).isBefore(minEnd(currentEnd))) return "这份报名已超出可续期的日期范围。";
        return "";
    }
    private static void requireStage(Map<String,Object> app, boolean renewal) {
        if (renewal) {
            String reason = renewalBlock(app,applicationEnd(app));
            if (!reason.isEmpty()) throw new ServiceException(reason,409);
        } else if (!EDITABLE.contains(str(app.get("status")))) {
            throw new ServiceException("仅可在双方确认及签署协议阶段调整到岗时间",409);
        }
    }
    private static void validateRenewal(LocalDate start,LocalDate end,Map<String,Object> app) {
        LocalDate currentEnd = applicationEnd(app);
        if (!currentEnd.plusDays(1).equals(start)) throw changed();
        if (end.isBefore(minEnd(currentEnd)) || end.isAfter(maxEnd(app,currentEnd)))
            throw new ServiceException("请选择有效的续期结束日期",422);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> propose(AppLoginUser actor, Long id, Map<String,Object> body, String scope) {
        authorized(actor,id,true,true,false);
        Map<String,Object> a = authorized(actor,id,true,true,true);
        long expected = revision(body);
        boolean renewal = "renewal".equals(body.get("kind"));
        if (renewal && !renewalIdentity(actor,number(a.get("storeId")),scope))
            throw new ServiceException("请使用这份报名所属门店的管理身份发起续期",403);
        LocalDate end = date(body,"endDate");
        Map<String,Object> old = latest(id);
        long actual = old == null ? 0 : number(old.get("revision"));
        boolean sameVersion = expected == actual || (old != null && expected == actual-1 && actor.getUserId().equals(number(old.get("proposedBy"))));
        if (renewal && renewalPlan(old) && sameVersion && old.get("confirmedTime")!=null && end.equals(parseOptional(old.get("endDate"))) && end.equals(applicationEnd(a)))
            return view(actor,a,true,scope);
        requireStage(a,renewal);
        LocalDate start = renewal ? applicationEnd(a).plusDays(1) : date(body,"startDate");
        if (renewal) validateRenewal(start,end,a); else validate(start,end,a);
        boolean same = old != null && renewalPlan(old) == renewal && end.toString().equals(str(old.get("endDate"))) && start.toString().equals(str(old.get("startDate")));
        // 双击/响应丢失后重试不重复发送通知，也不撤销已经完成的确认。
        if (same && sameVersion) return view(actor,a,true,scope);
        if (expected != actual) throw changed();
        db.update("insert into kg_application_date_plan (app_id,revision,plan_kind,start_date,end_date,proposed_by,proposed_time) "
                + "values (:a,:r,:kind,:s,:e,:u,now())",p("a",id,"r",actual+1,"kind",renewal ? "renewal" : "arrival","s",start.toString(),"e",end.toString(),"u",actor.getUserId()));
        if (renewal) messages.send(number(a.get("appUserId")),"user","apply","请确认换工续期",
                "门店提议将换工结束日由 "+applicationEnd(a)+" 延至 "+end+"。请打开报名进度核对，你确认后才会生效。",
                "application",id,"/pages/jobs/interview?appId="+id+"&focus=renewal");
        else messages.send(number(a.get("appUserId")),"user","apply","请确认到岗时间", "商家已" + (old == null ? "设置" : "调整")
                + "到岗／入住时间：" + start + " 至 " + end + "。请打开报名进度核对并确认。", "application",id,"/pages/jobs/interview?appId="+id);
        return view(actor,a,true,scope);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> confirm(AppLoginUser actor, Long id, Map<String,Object> body) {
        authorized(actor,id,false,true,false);
        Map<String,Object> a = authorized(actor,id,false,true,true), plan = latest(id);
        if (plan == null || revision(body) != number(plan.get("revision"))) throw changed();
        boolean renewal = renewalPlan(plan);
        if (renewal != "renewal".equals(body.get("kind"))) throw changed();
        if (plan.get("confirmedTime") != null) return view(actor,a,false,null);
        requireStage(a,renewal);
        LocalDate start = date(plan,"startDate"), end = date(plan,"endDate");
        if (renewal) validateRenewal(start,end,a); else validate(start,end,a);
        db.update("update kg_application_date_plan set confirmed_by=:u,confirmed_time=now() where app_id=:a and revision=:r and confirmed_time is null",
                p("u",actor.getUserId(),"a",id,"r",number(plan.get("revision"))));
        if (renewal) start = date(a,"arrivalDate");
        int days = (int)ChronoUnit.DAYS.between(start,end)+1;
        db.update("update kg_application set arrival_date=:s,stay_days=:d,update_time=now() where app_id=:a and del_flag='0'",
                p("s",start.toString(),"d",days,"a",id));
        String suffix = renewal ? "&focus=renewal" : "";
        support.notifyStore(number(a.get("storeId")),"apply",renewal ? "换工续期已确认" : "报名人已确认到岗时间",
                renewal ? "报名人已同意续期，新的换工结束日为 "+end+"。" : "已确认到岗／入住时间："+start+" 至 "+end+"，共 "+days+" 天。",
                "application",id,"/pages/staff/applications?appId="+id+(renewal ? "&storeId="+a.get("storeId") : "")+suffix);
        messages.send(actor.getUserId(),"user","apply",renewal ? "换工续期已确认" : "到岗时间已确认",
                renewal ? "你已同意续期，新的换工结束日为 "+end+"。" : "已与商家确认："+start+" 至 "+end+"，报名与行程日期已更新。",
                "application",id,"/pages/jobs/interview?appId="+id+suffix);
        a.put("arrivalDate",start.toString()); a.put("stayDays",days);
        return view(actor,a,false,null);
    }
    private static ServiceException changed() { return new ServiceException("时间段已更新，请刷新后重新核对确认",409); }
    private static long revision(Map<String,Object> body) {
        String s = body == null ? "" : str(body.get("revision"));
        if (!s.matches("[0-9]{1,15}")) throw new ServiceException("请刷新时间信息后重试",400);
        return Long.parseLong(s);
    }
    static int validate(LocalDate start, LocalDate end, Map<String,Object> a) {
        if (start.isBefore(today())) throw new ServiceException("开始日期已过，请联系商家重新设置",422);
        LocalDate earliest = parseOptional(a.get("jobStartDate"));
        if (earliest != null && start.isBefore(earliest)) throw new ServiceException("开始日期不能早于岗位可到岗日期",422);
        long days = ChronoUnit.DAYS.between(start,end)+1;
        Long min = number(a.get("minDays"));
        if (days < 1 || days > 365) throw new ServiceException("结束日期不能早于开始日期，时间段最多 365 天",422);
        if (min != null && days < min) throw new ServiceException("该岗位最短需停留 "+min+" 天",422);
        return (int)days;
    }
    private static LocalDate date(Map<String,Object> body,String key) {
        String s = body == null ? "" : str(body.get(key));
        if (!KgJdbc.isDate(s)) throw new ServiceException("请选择有效的起止日期",400);
        return LocalDate.parse(s);
    }
    private static LocalDate parseOptional(Object value) { String s = str(value); return KgJdbc.isDate(s) ? LocalDate.parse(s) : null; }
    private static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Shanghai")); }
    private static String str(Object value) { return value == null ? "" : String.valueOf(value); }
    private static Long number(Object value) { return KgJdbc.asLong(value); }
}
