package com.ruoyi.kangaroo.ext.stay;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;
import java.time.LocalDate;
import java.util.Map;

class StayBookingChannelTest {
    @Test void explicitHouseTypeWinsOverStoreSettlementType() {
        assertEquals("direct", StayBookingChannel.type(p("houseType","direct","opType","managed")));
        assertEquals("managed", StayBookingChannel.type(p("houseType","managed","opType","direct")));
        assertEquals("direct", StayBookingChannel.type(p("opType","direct")));
        assertEquals("managed", StayBookingChannel.type(p("opType","franchise")));
    }
    @Test void directStayQuotesItsRealPriceAndAvailableUnits() {
        KgJdbc db = mock(KgJdbc.class);
        KgStayBrowseService service = new KgStayBrowseService();
        ReflectionTestUtils.setField(service,"db",db);
        when(db.one(contains("sys_config"),anyMap())).thenReturn(p("configValue","true"));
        Map<String,Object> room = p("roomTypeId",9L,"stayId",2L,"capacity",2,"stock",1,"basePriceFen",12000);
        when(db.one(contains("select t.*"),anyMap())).thenReturn(room);
        when(db.one(contains("select s.*"),anyMap())).thenReturn(p("stayId",2L,"houseType","direct","opType","direct"));
        LocalDate in = LocalDate.now().plusDays(2);
        String out = in.plusDays(7).toString();
        Map<String,Object> quote = service.quote(9L,in.toString(),out,1,null);
        assertEquals(true,quote.get("bookable"));
        assertEquals(84000L,quote.get("payFen"));
        room.put("stock",0);
        assertEquals(false,service.quote(9L,in.toString(),out,1,null).get("bookable"));
        verify(db,never()).update(anyString(),anyMap());
    }
}
