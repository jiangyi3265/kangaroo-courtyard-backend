package com.ruoyi.kangaroo.support;

import java.util.*;
import java.sql.Timestamp;
import com.alibaba.fastjson2.JSON;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.dao.DuplicateKeyException;
import org.apache.commons.codec.digest.DigestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.util.AccountState;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static com.ruoyi.kangaroo.ext.staff.StaffSupport.cut;

@Service
public class WxKfStore {
    private final KgJdbc db;
    public WxKfStore(KgJdbc db) { this.db=db; }

    @Transactional public Long receive(Map<String,String> f) {
        String openid=f.get("FromUserName"), kind=f.get("MsgType");
        if (openid==null || openid.isEmpty()) throw new IllegalArgumentException();
        boolean event="event".equals(kind);
        String session=event ? cut(f.get("SessionFrom"),255) : null;
        Timestamp time=new Timestamp(Math.multiplyExact(Long.parseLong(f.get("CreateTime")),1000L));
        Map<String,Object> params=p("o",openid,"s",session,"t",time);
        // SessionFrom is client-supplied. Never attach one user's messages to another user's account.
        String candidate=session==null ? "" : session.split("\\|",2)[0];
        params.put("candidate",candidate.matches("[1-9][0-9]{0,17}") ? Long.valueOf(candidate) : null);
        db.update("insert into kg_wx_kf_conv(openid,last_msg_time,app_user_id) values(:o,:t,"
                +"coalesce((select user_id from kg_app_user where openid=:o and binary openid=:o limit 1),"
                +"(select user_id from kg_app_user where user_id=:candidate and (openid is null or openid='')))) "
                +"on duplicate key update app_user_id=coalesce(values(app_user_id),app_user_id)",params);
        Map<String,Object> conv=db.must("select conv_id from kg_wx_kf_conv where openid=:o for update",params,"会话不存在");
        long id=KgJdbc.asLong(conv.get("convId"));
        String text=f.get("Content"), card=null, wxId=f.get("MsgId");
        if (event) {
            text="用户进入客服会话";
            wxId="event:"+DigestUtils.sha256Hex(openid+"|"+time.getTime()+"|"+session);
        } else if ("image".equals(kind)) text="[图片]";
        else if ("miniprogrampage".equals(kind)) {
            kind="card"; text=cut(f.get("Title"),2000);
            card=JSON.toJSONString(p("title",text,"pagePath",cut(f.get("PagePath"),2048)));
        }
        if (wxId==null || wxId.isEmpty()) throw new IllegalArgumentException();
        long msg;
        try {
            msg=db.insert("kg_wx_kf_msg",p("conv_id",id,"wx_msg_id",wxId,"wx_media_id","image".equals(kind)?f.get("MediaId"):null,"sender",event?"system":"user",
                    "kind",kind,"text",cut(text,2000),"card_json",card,"create_time",time));
        } catch(DuplicateKeyException duplicate) { return null; }
        params.put("id",id); params.put("preview",cut(text==null?"":text,80));
        String activity=event
                ? "session_from=if(last_enter_time is null or last_enter_time<=:t,:s,session_from),enter_quota_used=if(last_enter_time is null or last_enter_time<=:t,0,enter_quota_used),last_enter_time=greatest(coalesce(last_enter_time,:t),:t)"
                : "status=if(:t>=last_msg_time,'open',status),staff_unread=staff_unread+1,quota_used=if(last_user_msg_time is null or last_user_msg_time<=:t,0,quota_used),last_user_msg_time=greatest(coalesce(last_user_msg_time,:t),:t)";
        db.update("update kg_wx_kf_conv set "+activity+",last_preview=if(:t>=last_msg_time,:preview,last_preview),last_msg_time=greatest(last_msg_time,:t) where conv_id=:id",params);
        return msg;
    }

    public void image(long msg,WxKfMedia.Picture pic) {
        db.update("insert into kg_wx_kf_image(msg_id,mime,width,height,image_bytes,sha256) values(:id,:mime,:w,:h,:bytes,:sha)"
                +" on duplicate key update msg_id=values(msg_id)",
                p("id",msg,"mime",pic.mime,"w",pic.width,"h",pic.height,"bytes",pic.bytes,"sha",DigestUtils.sha256Hex(pic.bytes)));
    }

    @Transactional public Map<String,Object> reserve(long id,String staff,String text,String clientId,WxKfMedia.Picture pic) {
        Map<String,Object> ps=p("id",id,"client",clientId);
        Map<String,Object> c=db.must("select openid,app_user_id,status,last_user_msg_time,last_enter_time from kg_wx_kf_conv where conv_id=:id for update",ps,"微信会话不存在");
        if (clientId!=null) {
            Map<String,Object> existing=db.one("select m.msg_id,m.text,i.sha256 from kg_wx_kf_msg m left join kg_wx_kf_image i on i.msg_id=m.msg_id where m.conv_id=:id and m.client_id=:client",ps);
            if (existing!=null) {
                if (!Objects.equals(text,existing.get("text")) || !Objects.equals(pic==null?null:DigestUtils.sha256Hex(pic.bytes),existing.get("sha256"))) throw new ServiceException("重复提交的内容不一致");
                return existing;
            }
        }
        if ("closed".equals(c.get("status"))) throw new ServiceException("请先重新打开会话");
        if (c.get("appUserId")!=null) AccountState.requireActive(db,KgJdbc.asLong(c.get("appUserId")));
        long msg=db.insert("kg_wx_kf_msg",p("conv_id",id,"sender","staff","staff_name",cut(staff,64),
                "client_id",clientId,"kind",pic==null?"text":"image","text",text,"send_status","pending"));
        if (pic!=null) image(msg,pic);
        c.put("msgId",msg);
        return c;
    }

    @Transactional public void finish(long id,long msg,String preview,String error,Map<String,Object> activity) {
        Map<String,Object> ps=p("id",id,"msg",msg,"preview",cut(preview,80),"err",cut(error,200),
                "userTime",activity.get("lastUserMsgTime"),"enterTime",activity.get("lastEnterTime"));
        db.update("update kg_wx_kf_msg set send_status="+(error==null?"'ok'":"'failed'")+",error=:err where msg_id=:msg and send_status='pending'",ps);
        if (error==null) db.update("update kg_wx_kf_conv set quota_used=quota_used+if(last_user_msg_time <=> :userTime,1,0),"
                +"enter_quota_used=enter_quota_used+if(last_enter_time <=> :enterTime,1,0),"
                +"status=if(status='closed' or not(last_user_msg_time <=> :userTime),status,'replied'),last_msg_time=now(),last_preview=:preview where conv_id=:id",ps);
    }
}
