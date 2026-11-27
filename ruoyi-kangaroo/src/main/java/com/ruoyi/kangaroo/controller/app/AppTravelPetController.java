package com.ruoyi.kangaroo.controller.app;

import com.ruoyi.common.core.domain.AjaxResult;
import com.ruoyi.kangaroo.ext.pet.TravelPetService;
import com.ruoyi.kangaroo.security.AppAuth;
import com.ruoyi.kangaroo.security.AppUserContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

@RestController
@AppAuth
@RequestMapping("/app/travel-pet")
@ConditionalOnProperty(name="kangaroo.travel-pet.enabled", havingValue="true")
public class AppTravelPetController {
    private final TravelPetService pets;
    public AppTravelPetController(TravelPetService pets) { this.pets = pets; }

    @GetMapping
    public AjaxResult home() { return AjaxResult.success(pets.home(AppUserContext.getUserId())); }

    @GetMapping("/album")
    public AjaxResult album(@RequestParam(defaultValue="0") long before) {
        return AjaxResult.success(pets.album(AppUserContext.getUserId(), before));
    }

    public static class Action {
        public Long revision;
        public String value;
        public Long target;
        public String[] items;
    }

    @PostMapping("/{action}")
    public AjaxResult act(@PathVariable String action, @RequestBody Action request) {
        return AjaxResult.success(pets.act(AppUserContext.getUserId(), action, request));
    }
}
