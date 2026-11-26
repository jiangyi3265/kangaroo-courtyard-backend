package com.ruoyi.kangaroo.ext.staff;

import static org.junit.jupiter.api.Assertions.*;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import com.ruoyi.common.exception.ServiceException;

class InsuranceDepartureTest {
    long quote(long paid,long returned,String date){
        return InsuranceDeparture.quote(paid,returned,"2026-11-18","2026-12-17",LocalDate.parse(date));
    }
    @Test void datesAreInclusiveAndPriorRefundsAreDeducted() {
        assertEquals(6000,quote(9000,0,"2026-11-27"));
        assertEquals(5900,quote(9000,100,"2026-11-27"));
        assertEquals(0,quote(9000,7000,"2026-11-27"));
        assertEquals(9000,quote(9000,0,"2026-11-17"));
        assertEquals(8700,quote(9000,0,"2026-11-18"));
        assertEquals(0,quote(9000,0,"2026-12-17"));
        assertEquals(0,quote(9000,0,"2026-12-18"));
    }
    @Test void roundsOnceAtTheCent(){
        assertEquals(667,quote(1000,0,"2026-11-27"));
        assertEquals(1,quote(1,0,"2026-12-02"));
    }
    @Test void ignoresNoInvalidActualDeparture(){
        assertThrows(ServiceException.class,()->InsuranceDeparture.date("2026-02-30"));
        assertThrows(ServiceException.class,()->InsuranceDeparture.date("2099-01-01"));
    }
}
