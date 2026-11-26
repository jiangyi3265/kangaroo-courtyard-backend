package com.ruoyi.kangaroo.ext.community;

import java.time.LocalDate;
import java.time.ZoneId;
import com.ruoyi.kangaroo.ext.staff.ArrivalConfirmationPolicy;

/** 用户端的线下岗位行程，按报名、到店和实际离岗记录展示。 */
public final class ApplicationTripStage {
    private ApplicationTripStage() { }

    public static int arrivalStep(boolean reported, Object reportedDate, Object agreedDate) {
        if (!reported) return 5;
        String expected = ArrivalConfirmationPolicy.expectedDate(reportedDate, agreedDate);
        return expected != null && !LocalDate.parse(expected).isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai"))) ? 7 : 6;
    }

    public static String label(String status, boolean ended, int arrivalStep) {
        switch (status) {
            case "submitted": return "待确认信息";
            case "review_passed": return "待预约面试";
            case "interview_booked": return "待视频面试";
            case "interview_done": return "面试后待确认";
            case "user_confirmed": return "待门店确认";
            case "store_confirmed": return "待签署安全协议";
            case "contract_signed": return arrivalStep == 7 ? "待到店确认" : arrivalStep == 6 ? "到店准备" : "待订票确认";
            case "onboarded": return ended ? "工作已结束" : "当前在岗";
            case "completed": return "工作已结束";
            case "review_rejected": return "审核未通过";
            case "withdrawn": return "已撤回";
            case "terminated": return "报名已结束";
            default: return "进度待核实";
        }
    }
}
