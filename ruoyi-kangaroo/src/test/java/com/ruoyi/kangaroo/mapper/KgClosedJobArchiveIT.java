package com.ruoyi.kangaroo.mapper;

import java.util.Arrays;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import com.ruoyi.common.exception.ServiceException;
import com.ruoyi.kangaroo.ext.KgJdbc;
import com.ruoyi.kangaroo.ext.staff.KgStaffJobService;
import com.ruoyi.kangaroo.ext.staff.StaffSupport;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named="KG_TEST_DB_PASSWORD",matches=".+")
class KgClosedJobArchiveIT {
    @Test void authorizedRolesArchiveOnlyClosedJobsInTheirOwnStoreAndPreserveHistory() {
        String schema = "kg_archive_it_" + UUID.randomUUID().toString().replace("-","");
        JdbcTemplate root = new JdbcTemplate(KgInboxMysqlIT.source(""));
        root.execute("create database "+schema+" character set utf8mb4");
        try {
            DataSource ds = KgInboxMysqlIT.source(schema);
            JdbcTemplate sql = new JdbcTemplate(ds);
            sql.execute("create table kg_job(job_id bigint primary key,store_id bigint,job_type varchar(20),status varchar(20),"
                    +"del_flag char default '0',staff_archived tinyint default 0,update_time datetime,update_by varchar(64))");
            sql.execute("create table kg_application(app_id bigint primary key,job_id bigint)");
            sql.execute("insert into kg_job(job_id,store_id,status,job_type) values (1,3,'closed','volunteer'),(2,3,'published','volunteer'),(3,4,'closed','volunteer'),(4,3,'closed','fulltime')");
            sql.execute("insert into kg_application values(11,1)");
            StaffSupport.Ctx ctx = mock(StaffSupport.Ctx.class);
            ctx.storeId = 3L;
            when(ctx.uid()).thenReturn(12L);
            KgStaffJobService jobs = new KgStaffJobService();
            ReflectionTestUtils.setField(jobs,"db",new KgJdbc(ds));
            ReflectionTestUtils.setField(jobs,"support",mock(StaffSupport.class));
            ctx.role = "keeper";
            assertThrows(ServiceException.class,()->jobs.batch(ctx,Arrays.asList(1L),"archive"));
            ctx.role = "merchant";
            assertEquals(1,jobs.batch(ctx,Arrays.asList(1L,2L,3L),"archive"));
            assertEquals(0,jobs.batch(ctx,Arrays.asList(1L),"archive"));
            ctx.role = "manager";
            assertEquals(1,jobs.batch(ctx,Arrays.asList(4L),"archive"));
            assertEquals(1,sql.queryForObject("select count(*) from kg_application a join kg_job j on a.job_id=j.job_id where j.del_flag='0' and j.status='closed'",Integer.class));
            assertEquals(2,sql.queryForObject("select count(*) from kg_job where staff_archived=0",Integer.class));
        } finally {
            root.execute("drop database "+schema);
        }
    }
}
