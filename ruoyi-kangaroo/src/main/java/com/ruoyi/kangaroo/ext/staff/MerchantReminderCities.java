package com.ruoyi.kangaroo.ext.staff;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import java.util.*;
import org.springframework.stereotype.Component;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.security.AppUserContext;

/** Apply the business city's alias rules to the selected worker's addressed reminders. */
@Component
public class MerchantReminderCities {
    private final KgJdbc db;
    private final CityLeadScope cities;

    public MerchantReminderCities(KgJdbc db, CityLeadScope cities) {
        this.db = db;
        this.cities = cities;
    }

    public void attach() {
        List<Long> expiryStores = AppUserContext.volunteerExpiryStores();
        if (!expiryStores.isEmpty()) {
            Long recipient = AppUserContext.getUserId();
            AppUserContext.expiryCityLookup(() -> expiryAliases(recipient, expiryStores));
        }
        List<Long> stores = AppUserContext.workflowStores();
        if (stores.isEmpty()) return;
        Long uid = AppUserContext.getUserId();
        boolean reviewsActivities = !"manager".equals(AppUserContext.messageRole());
        AppUserContext.workflowCityLookup(() -> names(uid, stores, reviewsActivities));
    }

    /** 历史概况链接只记了收件门店。同城用发送端的归一规则，按收件人实际存在的提醒找不同写法。 */
    private List<Map<String,Object>> expiryAliases(Long recipient, List<Long> stores) {
        List<Map<String,Object>> pairs = db.list("select distinct anchor.city anchor_city, coalesce(nullif(j.city,''),s.city) job_city "
                + "from kg_message m join kg_application a on a.app_id=m.biz_id join kg_job j on j.job_id=a.job_id "
                + "join kg_store s on s.store_id=coalesce(j.recruit_store_id,j.store_id) "
                + "join kg_store anchor on concat('&',substring_index(m.route,'?',-1),'&') like concat('%&storeId=',anchor.store_id,'&%') "
                + "where m.recipient_id=:uid and m.mode='staff' and m.biz_type='volunteer_expiry' and m.del_flag='0' "
                + "and m.route like '/pages/staff/volunteers?%' and anchor.store_id in (:stores) "
                + "and anchor.city<>coalesce(nullif(j.city,''),s.city)",p("uid",recipient,"stores",stores));
        List<Map<String,Object>> matches = new ArrayList<>();
        for (Map<String,Object> pair : pairs) {
            String anchor = cities.town(pair.get("anchorCity"));
            if (KgVolunteerDailyService.specificCity(anchor) && anchor.equals(cities.town(pair.get("jobCity")))) matches.add(pair);
        }
        return matches;
    }

    private List<String> names(Long uid, List<Long> stores, boolean reviewsActivities) {
        Set<String> towns = new LinkedHashSet<>();
        for (Map<String,Object> anchor : db.list("select distinct city from kg_store where store_id in (:ids) and status='0' and del_flag='0'",p("ids",stores))) {
            String town = cities.town(anchor.get("city"));
            if (!town.isEmpty()) towns.add(town);
        }
        Set<String> names = new LinkedHashSet<>(towns);
        // Requests already store the canonical name. Activities retain the original spelling.
        if (reviewsActivities && !towns.isEmpty()) {
            for (Map<String,Object> row : db.list("select distinct a.city from kg_message m join kg_activity a on a.activity_id=m.biz_id "
                    + "where m.recipient_id=:uid and m.mode='staff' and m.title='有商家活动待审核' and m.del_flag='0' and a.source='merchant' and a.del_flag='0' "
                    + "and (m.biz_type='activity' or (m.biz_type='merchant_request' and m.route regexp concat('^/pages/staff/service-activities[?]storeId=[0-9]+&id=',m.biz_id,'$')))", p("uid",uid))) {
                if (towns.contains(cities.town(row.get("city")))) names.add(String.valueOf(row.get("city")));
            }
        }
        return new ArrayList<>(names);
    }
}
