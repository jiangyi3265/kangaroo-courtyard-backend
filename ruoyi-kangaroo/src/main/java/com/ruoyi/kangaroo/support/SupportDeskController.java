package com.ruoyi.kangaroo.support;

import java.io.*;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import com.ruoyi.common.annotation.Log;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.common.enums.BusinessType;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.common.utils.SecurityUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;

@RestController
@RequestMapping("/kangaroo/usersvc/support")
public class SupportDeskController {
    private final SupportDesk desk;
    public SupportDeskController(SupportDesk desk) { this.desk=desk; }

    @GetMapping("/conversations")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:list')")
    @Log(title="会话列表",businessType=BusinessType.OTHER,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> conversations(@RequestParam Map<String,String> q,
            @RequestParam(required=false) Integer pageNum,@RequestParam(required=false) Integer pageSize) {
        return desk.conversations(q,pageNum,pageSize);
    }

    @GetMapping("/conversations/{type}/{id}")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:query')")
    @Log(title="会话详情",businessType=BusinessType.OTHER,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> detail(@PathVariable String type,@PathVariable long id,
            @RequestParam(required=false) Long before,@RequestParam(required=false) Long after) {
        return AjaxResult.success(desk.detail(type,id,before,after));
    }

    @PostMapping("/wechat/{convId}/text")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:audit')")
    @Log(title="回复客服消息",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> text(@PathVariable long convId,@RequestBody Map<String,String> body) {
        return AjaxResult.success(desk.send(convId,SecurityUtils.getUsername(),body.get("text"),body.get("clientId"),null));
    }

    @PostMapping("/wechat/{convId}/image")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:audit')")
    @Log(title="回复客服图片",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> sendImage(@PathVariable long convId,@RequestParam("file") MultipartFile file,
            @RequestParam(required=false) String clientId) throws IOException {
        if (file.isEmpty() || file.getSize()>WxKfMedia.MAX_INPUT) throw new ServiceException("请选择不超过10MB的图片");
        try (InputStream in=file.getInputStream()) {
            WxKfMedia.Picture pic=WxKfMedia.prepare(WxKfMedia.read(in,WxKfMedia.MAX_INPUT));
            return AjaxResult.success(desk.send(convId,SecurityUtils.getUsername(),null,clientId,pic));
        }
    }

    @PutMapping("/wechat/{convId}/status")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:audit')")
    @Log(title="修改客服会话状态",businessType=BusinessType.UPDATE,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> status(@PathVariable long convId,@RequestBody Map<String,String> body) {
        desk.status(convId,body.get("status")); return KgJdbc.p("code",200);
    }

    @GetMapping("/wechat/image/{msgId}")
    @PreAuthorize("@ss.hasPermi('kangaroo:ticket:query')")
    @Log(title="查看客服图片",businessType=BusinessType.OTHER,isSaveRequestData=false,isSaveResponseData=false)
    public ResponseEntity<byte[]> image(@PathVariable long msgId) {
        Map<String,Object> row=desk.image(msgId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(row.get("mime").toString()))
                .body((byte[])row.get("imageBytes"));
    }

    @GetMapping("/ai/users")
    @PreAuthorize("@ss.hasPermi('kangaroo:supportchat:list')")
    @Log(title="AI客服用户列表",businessType=BusinessType.OTHER,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> aiUsers(@RequestParam Map<String,String> q,
            @RequestParam(required=false) Integer pageNum,@RequestParam(required=false) Integer pageSize) {
        return desk.aiUsers(q,pageNum,pageSize);
    }

    @GetMapping("/ai/users/{appUserId}/messages")
    @PreAuthorize("@ss.hasPermi('kangaroo:supportchat:query')")
    @Log(title="AI客服聊天记录",businessType=BusinessType.OTHER,isSaveRequestData=false,isSaveResponseData=false)
    public Map<String,Object> aiMessages(@PathVariable long appUserId,@RequestParam(required=false) Long before,
            @RequestParam(defaultValue="50") int size) {
        return AjaxResult.success(desk.aiMessages(appUserId,before,size));
    }
}
