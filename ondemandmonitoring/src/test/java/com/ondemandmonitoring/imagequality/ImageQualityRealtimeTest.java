package com.ondemandmonitoring.imagequality;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.*;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.*;

class ImageQualityRealtimeTest {
    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Config {
        @Bean NamedParameterJdbcTemplate db() { return mock(NamedParameterJdbcTemplate.class); }
        @Bean SimpMessagingTemplate messaging() { return mock(SimpMessagingTemplate.class); }
        @Bean ImageQualityRealtime events(ApplicationEventPublisher publisher, NamedParameterJdbcTemplate db,
                SimpMessagingTemplate messaging) { return new ImageQualityRealtime(publisher, db, messaging); }
        @Bean PlatformTransactionManager transactionManager() {
            return new AbstractPlatformTransactionManager() {
                @Override protected Object doGetTransaction() { return new Object(); }
                @Override protected void doBegin(Object tx, TransactionDefinition definition) {}
                @Override protected void doCommit(DefaultTransactionStatus status) {}
                @Override protected void doRollback(DefaultTransactionStatus status) {}
            };
        }
    }

    @Test void onlyPublishesAfterCommitToTheActiveRequesterWithNoResultPayload() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var db = context.getBean(NamedParameterJdbcTemplate.class);
            var messaging = context.getBean(SimpMessagingTemplate.class);
            when(db.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(List.of("requester-sub"));
            var events = context.getBean(ImageQualityRealtime.class);
            var id = UUID.randomUUID();
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
                events.changed(id, "image", "requester");
                verifyNoInteractions(db, messaging);
            });
            verify(db).queryForList(contains("u.is_active and r.is_active"), eq(Map.of("requester", "requester")), eq(String.class));
            verify(messaging).convertAndSendToUser(eq("requester-sub"), eq("/queue/image-quality-events"),
                    argThat((Object value) -> value instanceof ImageQualityRealtime.Message message
                            && message.checkId().equals(id) && message.mediaId().equals("image")));
        }
    }

    @Test void rollbackAndUncommittedCallsDoNotPublish() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var events = context.getBean(ImageQualityRealtime.class);
            new TransactionTemplate(context.getBean(PlatformTransactionManager.class)).executeWithoutResult(status -> {
                events.changed(UUID.randomUUID(), "image", "requester");
                status.setRollbackOnly();
            });
            events.changed(UUID.randomUUID(), "image", "requester");
            verifyNoInteractions(context.getBean(NamedParameterJdbcTemplate.class), context.getBean(SimpMessagingTemplate.class));
        }
    }

    @Test void missingOrDisabledRequesterAndNotificationOutagesDoNotFailCommittedWork() {
        try (var context = new AnnotationConfigApplicationContext(Config.class)) {
            var db = context.getBean(NamedParameterJdbcTemplate.class);
            var messaging = context.getBean(SimpMessagingTemplate.class);
            var events = context.getBean(ImageQualityRealtime.class);
            var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            when(db.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(List.of());
            tx.executeWithoutResult(status -> events.changed(UUID.randomUUID(), "image", "disabled"));
            verifyNoInteractions(messaging);
            when(db.queryForList(anyString(), anyMap(), eq(String.class))).thenThrow(new IllegalStateException("offline"));
            assertThatCode(() -> tx.executeWithoutResult(status -> events.changed(UUID.randomUUID(), "image", "requester")))
                    .doesNotThrowAnyException();
        }
    }
}
