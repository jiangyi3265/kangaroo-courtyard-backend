package com.ruoyi.kangaroo.config.schema;

import java.util.*;
import javax.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import com.ruoyi.kangaroo.ext.KgJdbc;

@Component
public class ApplicationDatesSchema implements KgSchemaContributor {
    private final KgJdbc db;
    private final boolean enabled;
    public ApplicationDatesSchema(KgJdbc db, @Value("${kangaroo.schema.assert-indexes:true}") boolean enabled) {
        this.db = db;
        this.enabled = enabled;
    }
    @Override public Map<String,List<String>> requiredIndexes() { return Collections.singletonMap("kg_application_date_plan",Collections.singletonList("PRIMARY")); }
    @Override public String migration() { return "sql/kangaroo/V93__application_dates.sql"; }

    @PostConstruct
    public void checkRenewalMigration() {
        if (enabled && (db.count("select count(*) from kg_schema_version where version=136 and name='volunteer_renewal'", KgJdbc.p()) != 1
                || db.count("select count(*) from information_schema.columns where table_schema=database() and table_name='kg_application_date_plan' and column_name='plan_kind'", KgJdbc.p()) != 1)) {
            throw new IllegalStateException("Run sql/kangaroo/V136__volunteer_renewal.sql");
        }
    }
}
