package com.ruoyi.kangaroo.support;

import java.util.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import com.alibaba.fastjson2.JSON;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.ruoyi.kangaroo.ext.KgJdbc.*;

@Service
public class SupportDesk {
    private static final String WX="select 'wechat' type,c.conv_id id,c.app_user_id,'微信客服会话' title,c.last_preview,c.last_msg_time last_time,"
            +"c.status,c.staff_unread unread,c.session_from,c.last_user_msg_time,c.last_enter_time,c.enter_quota_used,c.quota_used,"
            +"null context,null summary,null related,null satisfaction,null replied_by,c.create_time from kg_wx_kf_conv c";
    private static final String TICKET="select 'ticket' type,t.ticket_id id,t.app_user_id,t.question title,left(coalesce(nullif(t.reply,''),t.question),80) last_preview,"
            +"coalesce(t.replied_time,t.create_time) last_time,t.status,0 unread,null session_from,null last_user_msg_time,null last_enter_time,"
            +"null enter_quota_used,null quota_used,t.context,t.summary,t.related,t.satisfaction,t.replied_by,t.create_time from kg_support_ticket t";
    // client_id：后台页面用它把自动刷新拿到的「发送中」和自己刚发的那条认成同一条（Claude 11-24）
    private static final String MSG="select m.msg_id id,m.client_id,m.sender,m.staff_name,m.kind,m.text,m.card_json,m.create_time time,m.send_status,m.error,"
            +"i.width,i.height from kg_wx_kf_msg m left join kg_wx_kf_image i on i.msg_id=m.msg_id ";
    private static final DateTimeFormatter DT=DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private final KgJdbc db;
    private final WxKfStore store;
    private final WxKfMedia media;
    public SupportDesk(KgJdbc db,WxKfStore store,WxKfMedia media) { this.db=db; this.store=store; this.media=media; }

    static String conversationSql(String type) {
        String source;
        switch(type) {
            case "wechat": source=WX; break;
            case "ticket": source=TICKET; break;
            case "all": source=WX+" union all "+TICKET; break;
            default: throw new ServiceException("未知会话类型");
        }
        return "select c.*,u.nickname,u.avatar from ("+source+") c left join kg_app_user u on u.user_id=c.app_user_id where 1=1";
    }
    static String context(Object code) {
        if (code==null) return null;
        switch(code.toString()) {
            case "home": return "首页"; case "city": return "城市页"; case "profile": return "我的";
            case "order": return "订单"; case "staff": return "员工身份"; default: return code.toString();
        }
    }

    static void labels(Map<String,Object> c,LocalDateTime now) {
        c.put("key",c.get("type")+":"+c.get("id"));
        boolean closed="closed".equals(c.get("status"));
        c.put("statusLabel",closed?"已关闭":"replied".equals(c.get("status"))?"已回复":"待处理");
        c.put("contextLabel",context(c.get("context")));
        Object user=c.remove("lastUserMsgTime"), enter=c.remove("lastEnterTime");
        Long used=asLong(c.remove("quotaUsed")), enterUsed=asLong(c.remove("enterQuotaUsed"));
        if ("ticket".equals(c.get("type"))) { c.put("canReply",!closed); return; }
        LocalDateTime deadline=user==null?null:LocalDateTime.parse(user.toString(),DT).plusHours(48);
        LocalDateTime minute=enter==null?null:LocalDateTime.parse(enter.toString(),DT).plusMinutes(1);
        int remaining=Math.max(0,5-used.intValue());
        if (deadline==null || !deadline.isAfter(now) || remaining==0) {
            if (minute!=null && (deadline==null || minute.isAfter(now))) {
                deadline=minute; remaining=Math.max(0,2-enterUsed.intValue());
            }
        }
        boolean expired=deadline==null || !deadline.isAfter(now);
        String hint=closed?"请先重新打开会话":expired?"微信客服回复窗口已过，请等待用户再次发消息":remaining==0?"本次客服回复条数已用完，请等待用户再次发消息":null;
        c.put("canReply",hint==null); c.put("replyHint",hint); c.put("replyRemaining",expired?0:remaining);
        c.put("replyDeadline",deadline==null?null:DT.format(deadline));
    }

    private static void filter(StringBuilder sql,Map<String,Object> ps,Map<String,String> q,String key,String clause) {
        String val=q.get(key);
        if (val!=null && !val.trim().isEmpty()) { sql.append(" and ").append(clause); ps.put(key,val.trim()); }
    }
    public Map<String,Object> conversations(Map<String,String> q,Integer page,Integer size) {
        StringBuilder sql=new StringBuilder(conversationSql(q.getOrDefault("type","all")));
        Map<String,Object> ps=p();
        if (!"all".equals(q.get("status"))) filter(sql,ps,q,"status","c.status=:status");
        filter(sql,ps,q,"keyword","(c.title like concat('%',:keyword,'%') or c.last_preview like concat('%',:keyword,'%') or u.nickname like concat('%',:keyword,'%') or cast(c.app_user_id as char)=:keyword)");
        filter(sql,ps,q,"appUserId","c.app_user_id=:appUserId");
        filter(sql,ps,q,"beginTime","c.create_time>=:beginTime");
        filter(sql,ps,q,"endTime","c.create_time<=:endTime");
        Map<String,Object> pageData=db.page(sql+" order by c.last_time desc,c.type,c.id desc",ps,page,size);
        for (Map<String,Object> row:rows(pageData)) labels(row,LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        return pageData;
    }
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> rows(Map<String,Object> page) {
        return (List<Map<String,Object>>)page.get("rows");
    }

    static void message(Map<String,Object> row) {
        Object width=row.remove("width"),height=row.remove("height"),card=row.remove("cardJson");
        row.put("image",!"image".equals(row.get("kind"))?null:p("width",width,"height",height,"url","/kangaroo/usersvc/support/wechat/image/"+row.get("id")));
        row.put("card",card==null?null:JSON.parseObject(card.toString()));
    }
    static List<Map<String,Object>> ticketMessages(Map<String,Object> row,Long before,Long after) {
        List<Map<String,Object>> messages=new ArrayList<>();
        for (long id=1; id<=2; id++) {
            boolean reply=id==2;
            Object text=row.get(reply?"reply":"question");
            if (text==null || text.toString().isEmpty() || (before!=null && id>=before) || (after!=null && id<=after)) continue;
            messages.add(p("id",id,"sender",reply?"staff":"user","staffName",reply?row.get("repliedBy"):null,"kind","text","text",text,
                    "time",row.get(reply?"repliedTime":"createTime"),"image",null,"card",null,"sendStatus","ok","error",null));
        }
        return messages;
    }
    @Transactional public Map<String,Object> detail(String type,long id,Long before,Long after) {
        if (!Arrays.asList("wechat","ticket").contains(type) || before!=null && after!=null) throw new ServiceException("会话参数不正确");
        Map<String,Object> ps=p("id",id,"before",before,"after",after);
        if ("wechat".equals(type)) db.update("update kg_wx_kf_conv set staff_unread=0 where conv_id=:id",ps);
        Map<String,Object> conv=db.must(conversationSql(type)+" and c.id=:id",ps,"会话不存在");
        labels(conv,LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        if ("ticket".equals(type)) {
            Map<String,Object> t=db.must("select question,reply,replied_by,create_time,replied_time from kg_support_ticket where ticket_id=:id",ps,"工单不存在");
            return p("conversation",conv,"messages",ticketMessages(t,before,after),"hasMore",false);
        }
        String cursor=before!=null?" and m.msg_id<:before":after!=null?" and m.msg_id>:after":"";
        List<Map<String,Object>> msgs=db.list(MSG+"where m.conv_id=:id"+cursor+" order by m.msg_id "+(after==null?"desc":"asc")+" limit 31",ps);
        boolean more=trimPage(msgs,30,after==null);
        msgs.forEach(SupportDesk::message);
        return p("conversation",conv,"messages",msgs,"hasMore",more);
    }

    private static boolean trimPage(List<?> rows,int size,boolean reverse) {
        boolean more=rows.size()>size;
        if (more) rows.remove(size);
        if (reverse) Collections.reverse(rows);
        return more;
    }

    public Map<String,Object> aiUsers(Map<String,String> q,Integer page,Integer size) {
        Map<String,Object> ps=p();
        StringBuilder group=new StringBuilder("select a.app_user_id,max(a.chat_id) latest,count(*) qty from kg_support_chat a left join kg_app_user u on u.user_id=a.app_user_id where a.app_user_id is not null");
        filter(group,ps,q,"keyword","(a.content like concat('%',:keyword,'%') or u.nickname like concat('%',:keyword,'%') or cast(a.app_user_id as char)=:keyword)");
        filter(group,ps,q,"role","a.role=:role");
        filter(group,ps,q,"appUserId","a.app_user_id=:appUserId");
        filter(group,ps,q,"beginTime","a.create_time>=:beginTime"); filter(group,ps,q,"endTime","a.create_time<=:endTime");
        return db.page("select g.app_user_id,u.nickname,u.avatar,a.content last_text,a.create_time last_time,g.qty count from ("+group+
                " group by a.app_user_id) g join kg_support_chat a on a.chat_id=g.latest left join kg_app_user u on u.user_id=g.app_user_id order by a.create_time desc,a.chat_id desc",ps,page,size);
    }
    public Map<String,Object> aiMessages(long user,Long before,int size) {
        size=Math.min(100,Math.max(1,size));
        List<Map<String,Object>> msgs=db.list("select chat_id id,role,content,source,context,intent,create_time time from kg_support_chat where app_user_id=:user"
                +(before==null?"":" and chat_id<:before")+" order by chat_id desc limit "+(size+1),p("user",user,"before",before));
        boolean more=trimPage(msgs,size,true);
        for (Map<String,Object> row:msgs) row.put("contextLabel",context(row.get("context")));
        return p("messages",msgs,"hasMore",more);
    }

    public Map<String,Object> send(long id,String staff,String text,String clientId,WxKfMedia.Picture pic) {
        if (pic==null && (text==null || text.trim().isEmpty() || text.length()>2000)) throw new ServiceException("请输入1至2000字的回复");
        if (clientId!=null && (clientId.trim().isEmpty() || clientId.length()>100)) throw new ServiceException("消息请求编号不正确");
        Map<String,Object> pending=store.reserve(id,staff,text,clientId,pic);
        long msg=asLong(pending.get("msgId"));
        if (pending.containsKey("openid")) {
            String error=null;
            try { media.send(asStr(pending.get("openid")),text,pic); }
            catch(ServiceException business) { error=business.getMessage(); }
            catch(Exception network) { error="微信接口未确认发送结果，请核实后再发"; }
            store.finish(id,msg,pic==null?text:"[图片]",error,pending);
        }
        Map<String,Object> row=db.must(MSG+"where m.msg_id=:msg",p("msg",msg),"消息不存在");
        message(row); return row;
    }
    public void status(long id,String status) {
        if (!Arrays.asList("closed","open").contains(status)) throw new ServiceException("会话状态无效");
        db.must("select conv_id from kg_wx_kf_conv where conv_id=:id",p("id",id),"会话不存在");
        db.update("update kg_wx_kf_conv set status=:s where conv_id=:id",p("s",status,"id",id));
    }
    public Map<String,Object> image(long msg) {
        Map<String,Object> row=db.must("select i.mime,i.image_bytes,m.wx_media_id from kg_wx_kf_msg m left join kg_wx_kf_image i on i.msg_id=m.msg_id"
                +" where m.msg_id=:id and m.kind='image'",p("id",msg),"图片不存在");
        if (row.get("imageBytes")!=null) return row;
        // The desk can open the message before the background download finishes.
        if (row.get("wxMediaId")==null) throw new ServiceException("图片尚未就绪");
        try {
            WxKfMedia.Picture pic=media.download(asStr(row.get("wxMediaId")));
            store.image(msg,pic);
            return p("imageBytes",pic.bytes,"mime",pic.mime);
        } catch (ServiceException e) { throw e; }
        catch (Exception ex) { throw new ServiceException("微信图片暂时无法下载，请稍后重试"); }
    }
}
