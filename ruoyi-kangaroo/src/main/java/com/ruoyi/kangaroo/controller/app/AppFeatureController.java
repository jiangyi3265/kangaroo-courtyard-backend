package com.ruoyi.kangaroo.controller.app;
import javax.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.*;
import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.community.KgCommunityFeature;
import com.ruoyi.kangaroo.security.AppAuth;

@RestController
@RequestMapping("/app/features")
public class AppFeatureController {
    private final KgCommunityFeature community;
    @org.springframework.beans.factory.annotation.Value("${kangaroo.travel-pet.enabled:false}")
    private boolean travelPetEnabled;
    public AppFeatureController(KgCommunityFeature community) { this.community=community; }
    @AppAuth(required=false)
    @GetMapping
    public AjaxResult features(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        java.util.Map<String,Object> flags=KgJdbc.p("recruitmentEnabled", community.recruitmentEnabled(), "stayBookingEnabled", community.stayBookingEnabled(), "communityEnabled", community.enabled(), "wishEnabled", community.wishEnabled(), "groupChatEnabled", community.groupChatEnabled(), "privateChatEnabled", community.privateChatEnabled());
        if(travelPetEnabled)flags.put("travelPetEnabled",true);
        return AjaxResult.success(flags);
    }
}
