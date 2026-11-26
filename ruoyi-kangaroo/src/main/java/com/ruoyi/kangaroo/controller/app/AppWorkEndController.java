package com.ruoyi.kangaroo.controller.app;

import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.kangaroo.ext.staff.KgWorkEndService;
import com.ruoyi.kangaroo.security.*;

@RestController
@RequestMapping("/app")
@AppAuth
public class AppWorkEndController {
    @Autowired private KgWorkEndService work;

    @GetMapping("/application/{id}/work-end")
    public AjaxResult mine(@PathVariable Long id) { return AjaxResult.success(work.detail(AppUserContext.require(),id,false)); }

    @PostMapping("/application/{id}/work-end")
    public AjaxResult act(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(work.change(AppUserContext.require(),id,false,body));
    }

    @AppAuth(staff=true,merchant=true,cityLeadAfterSwitch=true)
    @GetMapping("/staff/applications/{id}/work-end")
    public AjaxResult store(@PathVariable Long id) { return AjaxResult.success(work.detail(AppUserContext.requireStaff(),id,true)); }

    @AppAuth(staff=true,merchant=true,cityLeadAfterSwitch=true)
    @PostMapping("/staff/applications/{id}/work-end")
    public AjaxResult handle(@PathVariable Long id,@RequestBody Map<String,Object> body) {
        return AjaxResult.success(work.change(AppUserContext.requireStaff(),id,true,body));
    }
}
