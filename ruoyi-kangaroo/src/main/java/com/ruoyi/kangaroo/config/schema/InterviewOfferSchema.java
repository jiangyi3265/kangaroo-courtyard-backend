package com.ruoyi.kangaroo.config.schema;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import javax.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.ruoyi.kangaroo.ext.KgJdbc;

@Component
public class InterviewOfferSchema implements KgSchemaContributor {
    private final KgJdbc db;
    private final boolean enabled;

    public InterviewOfferSchema(KgJdbc db, @Value("${kangaroo.schema.assert-indexes:true}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
    }

    @Override public String migration() {
        return "sql/kangaroo/V123__interview_offers.sql";
    }

    @Override public Map<String,List<String>> requiredIndexes() {
        return Collections.singletonMap("kg_interview_offer", Collections.singletonList("uk_offer_app_time"));
    }

    @PostConstruct public void checkSlotColumn() {
        if (enabled && db.count("select count(*) from information_schema.columns where table_schema=database() "
                + "and table_name='kg_interview_slot' and column_name='offer_only'", KgJdbc.p()) != 1)
            throw new IllegalStateException("面试时段缺少 offer_only，请执行 " + migration());
    }
}
