package com.ruoyi.kangaroo.ext.stay;

import java.util.Map;

/** 旧房源缺少类型时，从门店运营类型推断展示分类。 */
public final class StayBookingChannel {
    private StayBookingChannel() {}
    public static String type(Map<String, Object> stay) {
        Object type = stay.get("houseType");
        if ("direct".equals(type) || "managed".equals(type)) return type.toString();
        return "direct".equals(stay.get("opType")) ? "direct" : "managed";
    }
}
