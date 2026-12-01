package com.ondemandmonitoring.imagequality;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ondemandmonitoring.media.domain.MediaAsset;
import com.ondemandmonitoring.media.enums.*;
import com.ondemandmonitoring.media.repository.MediaAssetRepository;
import com.ondemandmonitoring.media.service.*;
import com.ondemandmonitoring.mission.service.IMissionAuthorizationService;
import com.ondemandmonitoring.role.enumeration.RoleCode;
import com.ondemandmonitoring.user.service.AuthenticatedUserResolver;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@EnabledIfEnvironmentVariable(named="QUALITY_ACCESS_TEST_JDBC_URL", matches="jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/odms_quality_access_verification")
class ImageQualityAccessPostgresTest {
    @Test void persistedQualityRemainsReadableAfterAcceptanceWithoutAllowingAnyMutation() throws Exception {
        String url=System.getenv("QUALITY_ACCESS_TEST_JDBC_URL");
        String username=System.getenv("QUALITY_ACCESS_TEST_DB_USER"), password=System.getenv("QUALITY_ACCESS_TEST_DB_PASSWORD");
        var admin=new JdbcTemplate(new DriverManagerDataSource(url,username,password));
        String schema="quality_access_"+UUID.randomUUID().toString().replace("-","");
        admin.execute("create schema "+schema);
        try {
            var source=new DriverManagerDataSource(url+"?currentSchema="+schema,username,password);
            var db=new JdbcTemplate(source);
            db.execute("create table drone_media(id varchar(255) primary key, mission_id varchar(255), original_file_name varchar(255), media_type varchar(30), storage_status varchar(30), media_status varchar(30), created_at timestamptz default now())");
            try(var connection=source.getConnection()) {
                ScriptUtils.executeSqlScript(connection,new ClassPathResource("seeddata/migrations/add_image_quality.sql"));
            }
            db.update("insert into drone_media(id,mission_id,original_file_name,media_type,storage_status,media_status) values ('image','mission','image.jpg','IMAGE','AVAILABLE','AVAILABLE')");
            UUID id=UUID.randomUUID();
            db.update("insert into image_quality_check(id,media_id,mission_id,requested_by,request_key,customer_request,profile,status,decision,result) values (?,'image','mission','inspector',?,false,'PANORAMA','COMPLETED','PASS','{\"decision\":\"PASS\"}'::jsonb)",id,UUID.randomUUID());
            var media=mock(MediaAssetRepository.class);
            var asset=new MediaAsset();
            asset.setMissionId("mission");asset.setType("IMAGE");asset.setStorageStatus(MediaStorageStatus.AVAILABLE);
            asset.setMediaStatus(MediaStatus.AVAILABLE);asset.setValidatedAt(Instant.now());asset.setFileSize(1024L);
            when(media.findById("image")).thenReturn(Optional.of(asset));
            var authorization=mock(IMissionAuthorizationService.class);
            when(authorization.canViewMissionMedia("mission")).thenReturn(true);
            when(authorization.canReviewImageQuality("mission")).thenReturn(true);
            var user=mock(AuthenticatedUserResolver.class,RETURNS_DEEP_STUBS);
            when(user.getCurrentUser().getId()).thenReturn("inspector");
            when(user.getCurrentUser().getRole().getCode()).thenReturn(RoleCode.STAFF);
            var service=new ImageQualityService(db,new TransactionTemplate(new DataSourceTransactionManager(source)),media,
                mock(ICustomerMediaService.class),mock(IMediaObjectStorage.class),mock(IResultRetentionAccessService.class),authorization,user,new ObjectMapper());
            service.enabled=true;service.token="test-only";service.maxBytes=8388608;service.batchLimit=20;
            try {
                service.review(id,"PASS","Inspector confirmed image");
                var requested=service.request("image",UUID.randomUUID(),"DETAIL",false);
                service.cancel((UUID)requested.get("id"));
                int checks=db.queryForObject("select count(*) from image_quality_check",Integer.class);
                int reviews=db.queryForObject("select count(*) from image_quality_review",Integer.class);
                int events=db.queryForObject("select count(*) from image_quality_event",Integer.class);
                when(authorization.canReviewImageQuality("mission")).thenReturn(false);
                assertEquals(1,service.mission("mission").size());
                assertFalse(service.history("image",false).isEmpty());
                assertEquals("PASS",((Map<?,?>)((List<?>)service.read(id).get("reviews")).getFirst()).get("decision"));
                for (Runnable action : List.<Runnable>of(
                        () -> service.request("image",UUID.randomUUID(),"PANORAMA",false),
                        () -> service.batch("mission",UUID.randomUUID(),"PANORAMA"),
                        () -> service.review(id,"FAIL","Cannot alter an accepted inspection"),
                        () -> service.cancel(id))) {
                    assertEquals("QUALITY_REVIEW_FORBIDDEN",assertThrows(ResponseStatusException.class,action::run).getReason());
                }
                assertEquals(checks,db.queryForObject("select count(*) from image_quality_check",Integer.class));
                assertEquals(reviews,db.queryForObject("select count(*) from image_quality_review",Integer.class));
                assertEquals(events,db.queryForObject("select count(*) from image_quality_event",Integer.class));
                when(authorization.canViewMissionMedia("mission")).thenReturn(false);
                assertThrows(ResponseStatusException.class,()->service.mission("mission"));
                assertThrows(ResponseStatusException.class,()->service.read(id));
            } finally { service.shutdown(); }
        } finally { admin.execute("drop schema "+schema+" cascade"); }
    }
}
