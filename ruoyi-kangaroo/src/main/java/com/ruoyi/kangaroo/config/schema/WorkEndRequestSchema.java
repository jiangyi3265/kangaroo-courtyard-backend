package com.ruoyi.kangaroo.config.schema;

import java.util.*;
import org.springframework.stereotype.Component;

@Component
public class WorkEndRequestSchema implements KgSchemaContributor {
    @Override public Map<String,List<String>> requiredIndexes() { return Collections.singletonMap("kg_work_end_request",Collections.singletonList("PRIMARY")); }
    @Override public String migration() { return "sql/kangaroo/V122__work_end_request.sql"; }
}
