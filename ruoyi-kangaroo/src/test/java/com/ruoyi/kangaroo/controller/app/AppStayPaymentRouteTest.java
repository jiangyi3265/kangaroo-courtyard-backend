package com.ruoyi.kangaroo.controller.app;

import com.ruoyi.kangaroo.ext.pay.KgPayService;
import com.ruoyi.kangaroo.ext.stay.KgStayBrowseService;
import com.ruoyi.kangaroo.ext.user.KgMemberWallet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.AutowiredAnnotationBeanPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.Map;
import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class AppStayPaymentRouteTest {
    @Test void allNamedSpringArgumentsAreResolvableInReleasedControllers() {
        DefaultParameterNameDiscoverer names = new DefaultParameterNameDiscoverer();
        for (Class<?> controller : new Class<?>[]{AppStayController.class, AppMessageController.class}) {
            for (Method method : controller.getDeclaredMethods()) {
                Parameter[] parameters = method.getParameters();
                for (int index = 0; index < parameters.length; index++) {
                    Parameter parameter = parameters[index];
                    PathVariable path = parameter.getAnnotation(PathVariable.class);
                    RequestParam query = parameter.getAnnotation(RequestParam.class);
                    boolean implicit = path != null && path.name().isEmpty() && path.value().isEmpty()
                            || query != null && query.name().isEmpty() && query.value().isEmpty();
                    if (implicit && !Map.class.isAssignableFrom(parameter.getType())) {
                        String[] found = names.getParameterNames(method);
                        assertNotNull(found, method.toString());
                        assertNotNull(found[index], method.toString());
                    }
                }
            }
        }
    }

    @Test void detailAndQuoteResolveUsingSpringBindingAndInjectedServices() throws Exception {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        for (Field field : AppStayController.class.getDeclaredFields()) {
            if (field.isAnnotationPresent(Autowired.class)) {
                beans.registerSingleton(field.getName(), mock(field.getType()));
            }
        }
        AppStayController controller = new AppStayController();
        AutowiredAnnotationBeanPostProcessor wiring = new AutowiredAnnotationBeanPostProcessor();
        wiring.setBeanFactory(beans);
        wiring.processInjection(controller);
        KgPayService pay = beans.getBean(KgPayService.class);
        when(pay.acceptsStorePayment(10L)).thenReturn(true);
        when(beans.getBean(KgStayBrowseService.class).detail(6L, null)).thenReturn(p("storeId", 10L));
        when(beans.getBean(KgMemberWallet.class).quote(isNull(), anyMap()))
                .thenReturn(p("stay", p("storeId", 12L), "payFen", 0));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(controller).build();
        mvc.perform(get("/app/stay/6"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.storeId").value(10))
                .andExpect(jsonPath("$.data.onlinePaymentAvailable").value(true));
        mvc.perform(post("/app/stay/orders/quote").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"stayId\":6}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.onlinePaymentAvailable").value(false))
                .andExpect(jsonPath("$.data.payFen").value(0));
        verify(beans.getBean(KgStayBrowseService.class)).detail(6L, null);
        verify(beans.getBean(KgMemberWallet.class)).quote(null, p("stayId", 6));
    }
}
