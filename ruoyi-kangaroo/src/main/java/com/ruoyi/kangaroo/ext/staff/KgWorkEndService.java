package com.ruoyi.kangaroo.ext.staff;

import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.user.KgMembershipRewards;
import com.ruoyi.kangaroo.security.AppLoginUser;
import com.ruoyi.kangaroo.security.admin.AdminCityContext;
import com.ruoyi.kangaroo.security.StaffGrantView;
import com.ruoyi.kangaroo.service.IKgStaffGrantService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.governance.Governance.*;

@Service
public class KgWorkEndService {
    @Autowired private KgJdbc db;
    @Autowired private IKgStaffGrantService grants;
    @Autowired private StaffSupport support;
    @Autowired private KgMembershipRewards memberRewards;

    private Map<String,Object> application(Long id, boolean lock) {
        return db.must("select a.app_id,a.app_user_id,a.store_id,coalesce(j.recruit_store_id,a.store_id) recruit_store_id,"
                + "a.status,a.offboard_time,a.volunteer_done_time,j.job_type from kg_application a join kg_job j on j.job_id=a.job_id "
                + "where a.app_id=:id and a.del_flag='0' and j.job_type in ('volunteer','fulltime','parttime')"
                + (lock ? " for update" : ""),p("id",id),"报名记录不存在");
    }

    private String role(AppLoginUser actor, Map<String,Object> app, boolean staff) {
        if (actor.getUserId().equals(KgJdbc.asLong(app.get("appUserId")))) {
            if (!staff) return "user";
            throw new ServiceException("不能审核自己的报名",403);
        }
        if (!staff) throw new ServiceException("报名记录不存在",403);
        return staffRole(grants.loadActiveGrantViews(actor.getUserId()), KgJdbc.asLong(app.get("storeId")), KgJdbc.asLong(app.get("recruitStoreId")));
    }

    public static String staffRole(java.util.List<StaffGrantView> activeGrants, Long managingStore, Long actualStore) {
        boolean merchant = false;
        for (StaffGrantView g : activeGrants) {
            if (!Boolean.TRUE.equals(g.getActive()) || g.getStoreId() == null) continue;
            boolean ownsRecruit = g.getStoreId().equals(actualStore);
            boolean manages = g.getStoreId().equals(managingStore) || ownsRecruit;
            if (manages && ("manager".equals(g.getRoleCode()) || ("city_lead".equals(g.getRoleCode()) && RolePhase.isNew()))) return "manager";
            if (ownsRecruit && "merchant".equals(g.getRoleCode())) merchant = true;
        }
        return merchant ? "merchant" : "";
    }

    private Map<String,Object> request(Long id) {
        return db.one("select revision,initiator,state,reason from kg_work_end_request where app_id=:id",p("id",id));
    }

    private Map<String,Object> lockForChange(Long id) {
        Map<String,Object> current = application(id,false);
        if ("parttime".equals(current.get("jobType"))) {
            // 入职与积分也要锁用户行，统一先锁用户、再锁报名。
            db.one("select user_id from kg_app_user where user_id=:u for update",p("u",current.get("appUserId")));
        }
        return application(id,true);
    }

    static Map<String,Object> options(String role, Map<String,Object> app, Map<String,Object> req) {
        boolean ended = app.get("offboardTime") != null || app.get("volunteerDoneTime") != null || "completed".equals(app.get("status"));
        boolean active = !ended && "onboarded".equals(app.get("status"));
        boolean pending = req != null && "pending".equals(req.get("state"));
        String by = req == null ? "" : str(req.get("initiator"));
        boolean decide = active && pending && ("user".equals(by) ? ("manager".equals(role) || "merchant".equals(role)) : "user".equals(role));
        return p("ended",ended,"role",role,"pending",pending && !ended,"reason",req == null ? "" : req.get("reason"),
                "rejected",!ended && req != null && "rejected".equals(req.get("state")),
                "revision",req == null ? 0 : req.get("revision"),
                "canRequest",active && !pending && ("user".equals(role) || "merchant".equals(role)),
                "canDecide",decide,"canFinish",active && !pending && "manager".equals(role));
    }

    public Map<String,Object> detail(AppLoginUser actor, Long id, boolean staff) {
        Map<String,Object> a=application(id,false);
        String r=role(actor,a,staff);
        if (r.isEmpty()) throw new ServiceException("没有该报名结束工作的权限",403);
        return options(r,a,request(id));
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> change(AppLoginUser actor, Long id, boolean staff, Map<String,Object> body) {
        Map<String,Object> a=lockForChange(id);
        String r=role(actor,a,staff);
        if (r.isEmpty()) throw new ServiceException("没有该报名结束工作的权限",403);
        return apply(a,r,actor.getUserId(),str(actor.getNickname()),false,body);
    }

    @Transactional(rollbackFor=Exception.class,isolation=Isolation.READ_COMMITTED)
    public void adminFinish(Long id, Long uid, String name, String reason) {
        Map<String,Object> a=lockForChange(id); // 必须先按后台城市权限锁住目标报名。
        java.util.List<Long> scope=AdminCityContext.cities();
        try {
            AdminCityContext.clear();
            Map<String,Object> o=options("manager",a,request(id));
            boolean approve=Boolean.TRUE.equals(o.get("canDecide"));
            apply(a,"manager",uid,name,true,p("action",approve ? "approve" : "finish","revision",o.get("revision"),"reason",reason));
        } finally {
            if (scope != null) AdminCityContext.set(scope);
        }
    }

    private Map<String,Object> apply(Map<String,Object> a,String role,Long uid,String name,boolean admin,Map<String,Object> body) {
        Long id=KgJdbc.asLong(a.get("appId"));
        Map<String,Object> old=request(id), o=options(role,a,old);
        String action=str(body.get("action"));
        boolean proposing="request".equals(action), direct="finish".equals(action), approve="approve".equals(action);
        if (!proposing && !direct && !approve && !"reject".equals(action)) throw new ServiceException("无效的处理方式",400);
        if (!Boolean.TRUE.equals(o.get(proposing ? "canRequest" : direct ? "canFinish" : "canDecide")))
            throw new ServiceException("当前进度或身份不能办理此操作，请刷新后核对",409);
        require(str(o.get("revision")).equals(str(body.get("revision"))),"申请记录已更新，请刷新后处理");
        int rev=((Number)o.get("revision")).intValue()+1;
        String reason=proposing || direct ? text(body,"reason",1,180) : str(old.get("reason"));
        String state=proposing ? "pending" : direct || approve ? "approved" : "rejected";
        Map<String,Object> params=p("id",id,"rev",rev,"role",role,"uid",uid,"reason",reason,"state",state,"by",(admin ? "admin" : role)+":"+uid);
        if (proposing || direct) {
            db.update("insert into kg_work_end_request(app_id,revision,initiator,proposed_by,state,reason,create_time) "
                    + "values(:id,:rev,:role,:uid,:state,:reason,now()) on duplicate key update revision=:rev,initiator=:role,"
                    + "proposed_by=:uid,state=:state,reason=:reason,create_time=now(),decided_by=null,decision_time=null",params);
        }
        if (!proposing) db.update("update kg_work_end_request set revision=:rev,state=:state,decided_by=:by,decision_time=now() where app_id=:id",params);
        if ("approved".equals(state)) {
            db.update("update kg_application set offboard_time=now(),offboard_by=:by,offboard_note=:reason,update_time=now() where app_id=:id",params);
            if ("parttime".equals(a.get("jobType"))) memberRewards.sync(KgJdbc.asLong(a.get("appUserId")));
        }
        String title=proposing ? ("user".equals(role) ? "义工申请提前离职" : "商家申请协商提前结束") : "approved".equals(state) ? "本段工作已结束" : "提前结束申请未获同意";
        db.insert("kg_application_log",p("app_id",id,"from_status",a.get("status"),"to_status",a.get("status"),"operator_type",admin ? "admin" : "user".equals(role) ? "user" : "staff",
                "operator_id",uid.toString(),"operator_name",StaffSupport.cut(name,64),"reason",title+"："+reason,"create_time",now()));
        support.notifyUser(KgJdbc.asLong(a.get("appUserId")),"apply",title,reason,"application",id,"/pages/jobs/interview?appId="+id+"&focus=workEnd");
        for (Long store : new java.util.LinkedHashSet<Long>(java.util.Arrays.asList(KgJdbc.asLong(a.get("recruitStoreId")),KgJdbc.asLong(a.get("storeId")))))
            support.notifyStore(store,"apply",title,"请在报名详情查看工作结束记录。","application",id,"/pages/staff/applications?appId="+id+"&storeId="+store+"&focus=workEnd");
        return options(role,application(id,false),request(id));
    }
}
