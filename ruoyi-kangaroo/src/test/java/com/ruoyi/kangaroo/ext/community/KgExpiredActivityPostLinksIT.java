package com.ruoyi.kangaroo.ext.community;

import static com.ruoyi.kangaroo.ext.KgJdbc.p;
import static org.junit.jupiter.api.Assertions.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.kangaroo.ext.KgJdbc;

class KgExpiredActivityPostLinksIT
{
    private DataSource source(String schema)
    {
        return new DriverManagerDataSource("jdbc:mysql://127.0.0.1:3306/" + schema
                + "?serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false",
                "root", System.getenv("KG_TEST_DB_PASSWORD"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void expiredTargetsDisappearFromExistingCardsPickerAndPublishValidation()
    {
        Assumptions.assumeTrue(System.getenv("KG_TEST_DB_PASSWORD") != null);
        String schema = "kg_postlinks_it_" + UUID.randomUUID().toString().replace("-", "");
        JdbcTemplate admin = new JdbcTemplate(source(""));
        admin.execute("create database " + schema);
        try
        {
            DataSource ds = source(schema);
            JdbcTemplate sql = new JdbcTemplate(ds);
            sql.execute("create table kg_post (post_id bigint primary key, app_user_id bigint, title varchar(60), city varchar(32),"
                    + " images text, kind varchar(16), status varchar(16), del_flag char(1), activity_id bigint,"
                    + " ref_type varchar(16), ref_id bigint, link_type varchar(16), link_id bigint)");
            sql.execute("create table kg_activity (activity_id bigint primary key, status varchar(16), start_time datetime, end_time datetime)");
            sql.execute("insert into kg_activity values (2,'ended',now(),now()+interval 1 day),"
                    + "(3,'online',now()-interval 5 hour,now()-interval 1 second),"
                    + "(4,'cancelled',now(),now()+interval 1 day),(5,'online',now()-interval 5 hour,null),"
                    + "(6,'online',now(),now()+interval 1 hour)");
            sql.execute("insert into kg_post (post_id,activity_id,ref_type,ref_id,link_type,link_id) values "
                    + "(1,null,null,null,null,null),(2,2,null,null,null,null),(3,null,'activity',3,null,null),"
                    + "(4,null,null,null,'activity',4),(5,5,null,null,null,null),(6,6,null,null,null,null)");
            sql.execute("update kg_post set app_user_id=7, title=concat('post ', post_id), kind='daily', status='online', del_flag='0'");
            KgPostService service = new KgPostService();
            ReflectionTestUtils.setField(service, "db", new KgJdbc(ds));
            List<Map<String, Object>> picker = (List<Map<String, Object>>) service.linkables("post", "", null, 1, 7L).get("rows");
            assertEquals(Arrays.asList(6L, 1L), picker.stream().map(row -> row.get("id")).collect(Collectors.toList()));
            for (long id = 1; id <= 6; id++)
            {
                boolean visible = id == 1 || id == 6;
                assertEquals(visible, service.pickableLink("post", id, 7L) != null, "publish target " + id);
                Map<String, Object> daily = p("postId", 101L, "kind", "daily", "linkType", "post", "linkId", id);
                assertEquals(visible, service.links(Collections.singletonList(daily)).containsKey(101L), "existing card " + id);
            }
        }
        finally
        {
            if (schema.matches("kg_postlinks_it_[a-f0-9]{32}"))
            {
                admin.execute("drop database " + schema);
            }
        }
    }
}
