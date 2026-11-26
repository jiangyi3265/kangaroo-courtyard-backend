package com.ruoyi.kangaroo.support;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.imageio.*;
import javax.imageio.stream.MemoryCacheImageInputStream;
import com.alibaba.fastjson2.*;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.community.KgChatImage;
import com.ruoyi.kangaroo.security.WxMiniAppClient;
import org.springframework.stereotype.Component;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;

@Component
public class WxKfMedia {
    static final int MAX_INPUT = 10 * 1024 * 1024;
    private static final int MAX_UPLOAD = 2 * 1024 * 1024;
    private final WxMiniAppClient client;
    public WxKfMedia(WxMiniAppClient client) { this.client = client; }

    static byte[] read(InputStream in, int limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192]; int n;
        while ((n=in.read(buf)) != -1) {
            if (out.size()+n > limit) throw new IOException("size");
            out.write(buf,0,n);
        }
        return out.toByteArray();
    }

    static final class Picture {
        final byte[] bytes; final int width,height;
        final String mime;
        Picture(byte[] bytes,String mime,int width,int height) {
            this.bytes=bytes; this.mime=mime; this.width=width; this.height=height;
        }
    }

    static Picture prepare(byte[] data) { return inspect(data,true); }

    private static Picture inspect(byte[] data,boolean forUpload) {
        try (MemoryCacheImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            if (data.length > MAX_INPUT) throw new ServiceException("请选择不超过10MB的图片");
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new ServiceException("无法读取图片，请选择 JPG、PNG、GIF 或 WebP");
            ImageReader reader = readers.next();
            try {
                reader.setInput(in,true,true);
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!Arrays.asList("jpg","jpeg","png","gif","webp").contains(format)) throw new ServiceException("图片格式不支持");
                int w=reader.getWidth(0), h=reader.getHeight(0);
                if (w<=0 || h<=0 || w>8192 || h>8192 || (long)w*h>16000000) throw new ServiceException("图片尺寸过大，请压缩后发送");
                if (!forUpload) return new Picture(data,"image/"+("jpg".equals(format)?"jpeg":format),w,h);
                BufferedImage source=reader.read(0);
                if ("jpeg".equals(format) || "jpg".equals(format)) source=KgChatImage.orientJpeg(source,data);
                w=source.getWidth(); h=source.getHeight();
                while (true) {
                    BufferedImage rgb=new BufferedImage(w,h,BufferedImage.TYPE_INT_RGB);
                    Graphics2D g=rgb.createGraphics();
                    try {
                        g.setColor(Color.WHITE); g.fillRect(0,0,w,h);
                        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                        g.drawImage(source,0,0,w,h,null);
                    } finally { g.dispose(); }
                    ByteArrayOutputStream out=new ByteArrayOutputStream();
                    if (!ImageIO.write(rgb,"jpg",out)) throw new IOException();
                    if (out.size()<=MAX_UPLOAD) return new Picture(out.toByteArray(),"image/jpeg",w,h);
                    w=Math.max(1,w*3/4); h=Math.max(1,h*3/4);
                }
            } finally { reader.dispose(); }
        } catch (IOException ex) { throw new ServiceException("无法解码图片，请重新选择"); }
    }

    static String reason(int code) {
        switch(code) {
            case 45015: return "已超过微信允许的客服回复时间（用户发消息后48小时）";
            case 45047: return "已达到微信客服回复条数上限（用户发消息后最多5条）";
            case 70000: return "微信因未成年人保护规则限制了本次发送";
            case 43101: return "用户拒绝接收消息";
            case 40001: case 40014: case 42001: return "微信接口凭证失效，请稍后重试";
            case 40007: return "图片素材无效或已过期";
            case 45001: return "图片超过微信允许的大小";
        }
        return "微信客服接口返回错误（"+code+"）";
    }

    private byte[] call(String path, String contentType, byte[] data,int limit) throws Exception {
        HttpURLConnection conn=(HttpURLConnection)new URL("https://api.weixin.qq.com/cgi-bin/"+path+"&access_token="+
                URLEncoder.encode(client.sharedAccessToken(),"UTF-8")).openConnection();
        try {
            conn.setInstanceFollowRedirects(false); conn.setConnectTimeout(3000); conn.setReadTimeout(6000);
            if (data!=null) {
                conn.setDoOutput(true); conn.setRequestMethod("POST"); conn.setRequestProperty("Content-Type",contentType);
                conn.setFixedLengthStreamingMode(data.length);
                try (OutputStream out=conn.getOutputStream()) { out.write(data); }
            }
            try (InputStream in=conn.getInputStream()) { return read(in,limit); }
        } finally { conn.disconnect(); }
    }

    private JSONObject checked(byte[] bytes) {
        JSONObject result=JSON.parseObject(new String(bytes,StandardCharsets.UTF_8));
        if (result==null) throw new ServiceException("微信接口返回空响应");
        int code=result.getIntValue("errcode");
        if (code==40001 || code==40014 || code==42001) client.invalidateAccessToken();
        if (code!=0) throw new ServiceException(reason(code));
        return result;
    }

    Picture download(String media) throws Exception {
        byte[] bytes=call("media/get?media_id="+URLEncoder.encode(media,"UTF-8"),null,null,MAX_INPUT);
        if (bytes.length>0 && bytes[0]=='{') checked(bytes);
        return inspect(bytes,false);
    }

    void send(String openid,String text,Picture pic) throws Exception {
        Map<String,Object> body=p("touser",openid);
        if (pic==null) {
            body.put("msgtype","text"); body.put("text",p("content",text));
        } else {
            String boundary="kf"+UUID.randomUUID().toString();
            ByteArrayOutputStream form=new ByteArrayOutputStream();
            form.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"media\"; filename=\"image.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            form.write(pic.bytes);
            form.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.US_ASCII));
            String media=checked(call("media/upload?type=image","multipart/form-data; boundary="+boundary,form.toByteArray(),65536)).getString("media_id");
            if (media==null || media.isEmpty()) throw new ServiceException("微信未返回图片素材编号");
            body.put("msgtype","image"); body.put("image",p("media_id",media));
        }
        JSONObject response=checked(call("message/custom/send?","application/json;charset=UTF-8",JSON.toJSONBytes(body),65536));
        if (!response.containsKey("errcode")) throw new ServiceException("微信未确认发送结果");
    }
}
