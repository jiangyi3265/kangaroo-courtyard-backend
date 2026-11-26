package com.ruoyi.kangaroo.ext.staff;

import com.ruoyi.common.exception.ServiceException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;

final class InsuranceDeparture {
    private InsuranceDeparture() {}

    static LocalDate date(Object value) {
        try {
            LocalDate date = LocalDate.parse(String.valueOf(value));
            if (date.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai"))))
                throw new ServiceException("实际离店日期不能晚于今天",400);
            return date;
        } catch (DateTimeParseException ex) {
            throw new ServiceException("请选择有效的实际离店日期",400);
        }
    }

    static long quote(long paid, long refunded, Object start, Object end, LocalDate departure) {
        LocalDate first = LocalDate.parse(String.valueOf(start)), last = LocalDate.parse(String.valueOf(end));
        long days = ChronoUnit.DAYS.between(first,last)+1;
        if (days<=0) throw new ServiceException("保单保障日期无效，请核对保单",409);
        long unused = Math.max(0,Math.min(days,ChronoUnit.DAYS.between(departure,last)));
        long entitlement = BigDecimal.valueOf(paid).multiply(BigDecimal.valueOf(unused))
            .divide(BigDecimal.valueOf(days),0,RoundingMode.HALF_UP).longValueExact();
        return Math.max(0,entitlement-refunded);
    }
}
