package com.ondemandmonitoring.imagequality;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.ondemandmonitoring.media.infrastructure.s3.ResultRetentionProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

@EnabledIfEnvironmentVariable(named = "QUALITY_TEST_JDBC_URL", matches = "jdbc:postgresql://(localhost|127\\.0\\.0\\.1):.*")
class ImageQualityRetentionPostgresTest {
    @Test
    void clearsOnlyExpiredPayloadsAndObsoleteFailuresAcrossBatches() {
        var source = new DriverManagerDataSource(System.getenv("QUALITY_TEST_JDBC_URL"),
                System.getenv("QUALITY_TEST_DB_USER"), System.getenv("QUALITY_TEST_DB_PASSWORD"));
        var tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        var db = new JdbcTemplate(source);
        var properties = new ResultRetentionProperties();
        properties.setBatchSize(2);
        var job = new ImageQualityRetentionJob(new NamedParameterJdbcTemplate(db), tx, properties);
        tx.executeWithoutResult(transaction -> {
            transaction.setRollbackOnly();
            db.execute("create schema quality_retention_fixture");
            db.execute("set local search_path to quality_retention_fixture");
            db.execute("create table orders (id text primary key, result_expires_at timestamptz)");
            db.execute("create table missions (id text primary key, order_id text)");
            db.execute("create table drone_media (id text primary key, mission_id text)");
            db.execute("create table result_review_rounds (order_id text, status text)");
            db.execute("create table result_revision_cases (order_id text, status text, active boolean)");
            new ResourceDatabasePopulator(new ClassPathResource("seeddata/migrations/add_image_quality.sql")).execute(source);
            db.execute("""
                    insert into orders values ('expired',now()), ('future',now()+interval '1 day'),
                        ('pending',null), ('review',now()), ('revision',now());
                    insert into missions select id,id from orders;
                    insert into drone_media select id,id from missions;
                    insert into result_review_rounds values ('review','OPEN');
                    insert into result_revision_cases values ('revision','OPEN',true);
                    insert into image_quality_check(id,media_id,mission_id,requested_by,request_key,customer_request,
                                                    profile,status,decision,result,completed_at)
                        select gen_random_uuid(),id,id,'staff',gen_random_uuid(),false,'PANORAMA',
                               'COMPLETED','PASS','{}',now() from missions;
                    insert into image_quality_review(id,check_id,reviewer_id,decision)
                        select gen_random_uuid(),id,'inspector','FAIL' from image_quality_check where media_id='expired';
                    insert into image_quality_check(id,media_id,mission_id,requested_by,request_key,customer_request,
                                                    profile,status,created_at,completed_at)
                        select gen_random_uuid(),media,media,actor,gen_random_uuid(),false,'PANORAMA',
                               state,now()-interval '10 days',now()-age from (values
                            ('expired','old','FAILED',interval '8 days'),
                            ('expired','recent','FAILED',interval '7 days'),
                            ('future','staff','FAILED',interval '8 days'),
                            ('future','other','FAILED',interval '8 days'),
                            ('expired','worker','PROCESSING',null),
                            ('expired','queue','PENDING',null)) v(media,actor,state,age);
                    insert into image_quality_event(check_id,actor,action)
                        select id,'worker',status from image_quality_check;
                    """);
            job.run();
            job.run();
            assertEquals(4, db.queryForObject("select count(*) from image_quality_check where result is not null", Integer.class));
            assertEquals("PASS", db.queryForObject("select decision from image_quality_check where media_id='expired' and result is null and status='COMPLETED'", String.class));
            assertEquals("FAIL", db.queryForObject("select decision from image_quality_review", String.class));
            assertEquals("other,recent", db.queryForObject("select string_agg(requested_by,',' order by requested_by) from image_quality_check where status='FAILED'", String.class));
            assertEquals(9, db.queryForObject("select count(*) from image_quality_event", Integer.class));
        });
    }
}
