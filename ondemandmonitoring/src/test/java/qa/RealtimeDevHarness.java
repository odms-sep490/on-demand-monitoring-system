package qa;

import com.ondemandmonitoring.mission.workspace.*;
import com.ondemandmonitoring.mission.domain.Mission;
import com.ondemandmonitoring.mission.domain.MissionStaffAssignment;
import com.ondemandmonitoring.mission.domain.MissionDeviceAssignment;
import com.ondemandmonitoring.finance.gateway.*;
import com.ondemandmonitoring.finance.service.*;
import com.ondemandmonitoring.finance.service.impl.*;
import com.ondemandmonitoring.finance.repository.*;
import static org.mockito.Mockito.mock;
import com.ondemandmonitoring.finance.event.QuoteApprovedEvent;
import com.ondemandmonitoring.notification.websocket.OrderChange;
import com.ondemandmonitoring.refund.event.RefundStatusChangedEvent;
import com.ondemandmonitoring.refund.enums.RefundStatus;
import org.springframework.context.annotation.*;
import org.springframework.boot.SpringApplication;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="RT03_URL",matches=".+")
class RealtimeDevHarness {
    private static final Map<String, Jwt> tokens = new java.util.concurrent.ConcurrentHashMap<>();

    @Configuration
    @org.springframework.boot.autoconfigure.EnableAutoConfiguration
    @Import({com.ondemandmonitoring.config.SecurityConfig.class,
        com.ondemandmonitoring.config.WebSocketConfig.class,
        com.ondemandmonitoring.config.WebSocketAuthInterceptor.class,
        com.ondemandmonitoring.config.AccountSockets.class,
        com.ondemandmonitoring.config.ActiveAccountFilter.class,
        com.ondemandmonitoring.user.controller.UserController.class,
        com.ondemandmonitoring.user.service.impl.UserProfileServiceImpl.class,
        com.ondemandmonitoring.user.service.AuthenticatedUserResolver.class,
        com.ondemandmonitoring.user.service.impl.UserIdentityServiceImpl.class,
        com.ondemandmonitoring.user.service.IdentityLinkLock.class,
        com.ondemandmonitoring.common.exception.GlobalExceptionHandler.class,
        MissionWorkspaceEvents.class, MissionWorkspaceNotifier.class, MissionWorkspaceWriteListener.class,
        MissionWorkspaceHibernateConfiguration.class,
        com.ondemandmonitoring.finance.controller.CustomerFinanceController.class,
        com.ondemandmonitoring.notification.websocket.WorkRecipients.class,
        com.ondemandmonitoring.notification.websocket.WorkEventSender.class,
        com.ondemandmonitoring.finance.websocket.CustomerOrderNotificationListener.class,
        com.ondemandmonitoring.refund.websocket.CustomerRefundNotificationListener.class})
    @org.springframework.boot.persistence.autoconfigure.EntityScan("com.ondemandmonitoring")
    @org.springframework.data.jpa.repository.config.EnableJpaRepositories(basePackageClasses={PaymentRepository.class, com.ondemandmonitoring.user.repository.UserRepository.class})
    static class Server {
        @Bean com.ondemandmonitoring.user.avatar.AvatarStorageService avatars() {
            return mock(com.ondemandmonitoring.user.avatar.AvatarStorageService.class);
        }
        @Bean com.ondemandmonitoring.user.mapper.UserProfileMapper mapper() {
            return org.mapstruct.factory.Mappers.getMapper(com.ondemandmonitoring.user.mapper.UserProfileMapper.class);
        }
        @Bean org.springframework.security.oauth2.jwt.JwtDecoder cognitoAccessTokenDecoder() {
            return raw -> {
                Jwt jwt = tokens.get(raw);
                if (jwt == null) throw new org.springframework.security.oauth2.jwt.BadJwtException("Unknown fixture");
                return jwt;
            };
        }
        @Bean com.ondemandmonitoring.refund.service.IRefundHoldService holds(){
            return mock(com.ondemandmonitoring.refund.service.IRefundHoldService.class);
        }
        @Bean IQuoteService quotes(){ return mock(IQuoteService.class); }
        @Bean IPaymentPersistenceService persistence(InvoiceRepository invoices, MissionPaymentMilestoneRepository milestones,
                PaymentRepository payments, com.ondemandmonitoring.user.service.AuthenticatedUserResolver user) {
            return new PaymentPersistenceService(invoices, milestones, payments, user, mock(IMissionPaymentEligibilityService.class),
                    mock(com.ondemandmonitoring.finance.util.PaymentReferenceGenerator.class),
                    mock(com.ondemandmonitoring.order.repository.OrderRepository.class), java.time.Clock.systemUTC());
        }
        @Bean IPaymentService paymentService(IPaymentPersistenceService persistence, org.springframework.core.env.Environment env) {
            return new PaymentService(persistence, mock(IPaymentWebhookService.class),
                    mock(PaymentGateway.class), mock(PaymentStatusGateway.class), env);
        }
    }

    @Test void browser() throws Exception {
        String run="rt03live";
        String url=System.getenv("RT03_URL");
        assertTrue(url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/rt03_copy_[0-9]+"));
        boolean planning = "true".equals(System.getenv("RT07_WRITE_COPY"));
        if (planning) assertEquals("rt07", System.getenv("SPRING_DATASOURCE_USERNAME"));
        Path dir=Files.createTempDirectory(Path.of(System.getenv("TEMP")),run);
        try(var app=SpringApplication.run(Server.class,
            "--spring.config.name=realtime-test-only","--server.address=127.0.0.1","--server.port=18242",
            "--app.ws.allowed-origins=http://127.0.0.1:5193","--cors.address=http://127.0.0.1:5193","--spring.jpa.hibernate.ddl-auto=none",
            "--spring.datasource.url="+url,"--spring.sql.init.mode=never","--spring.datasource.hikari.read-only="+!planning,
            "--aws.region=ap-southeast-1","--aws.s3.bucket=odms-monitoring-media-dev",
            "--aws.s3.root-prefix=e2e/"+run,"--spring.servlet.multipart.max-file-size=6MB")){
            var db=app.getBean(JdbcTemplate.class);
            assertEquals(url.substring(url.lastIndexOf('/')+1),db.queryForObject("select current_database()",String.class));

            var row=db.queryForMap("""
                select o.id,o.user_id,i.cognito_sub from orders o join users u on u.id=o.user_id
                join user_identities i on i.user_id=u.id where u.is_active and i.cognito_sub is not null
                order by o.id limit 1
                """);
            String user=row.get("user_id").toString(), order=row.get("id").toString();
            String other = db.queryForObject("select id from orders where user_id=? and id<>? order by id limit 1",
                    String.class, row.get("user_id"), row.get("id"));
            String token="test.eyJleHAiOjQxMDI0NDQ4MDB9."+UUID.randomUUID();
            tokens.put(token,Jwt.withTokenValue(token).header("alg","test")
                    .subject(row.get("cognito_sub").toString()).claim("cognito:groups",List.of("CUSTOMER"))
                    .expiresAt(Instant.now().plusSeconds(1800)).build());
            var tx=new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
            tx.setReadOnly(true);
            var socket=app.getBean(SimpMessagingTemplate.class);
            // Prefer the order reviewer for the Manager probe.
            var observers = db.queryForList("""
                select distinct on (r.code) r.code, u.id, i.cognito_sub from users u
                join roles r on r.role_id=u.role_id join user_identities i on i.user_id=u.id
                where u.is_active and i.cognito_sub is not null and u.id <> ?
                order by r.code, (u.id=(select review_by from orders where id=?)) desc, u.id
                """, row.get("user_id"), row.get("id"));
            String unrelated = observers.stream().filter(o -> "CUSTOMER".equals(o.get("code").toString()))
                    .findFirst().orElseThrow().get("id").toString();
            List<String> sessions = new ArrayList<>();
            for (var observer : observers) {
                String role = observer.get("code").toString();
                String credential = "test.eyJleHAiOjQxMDI0NDQ4MDB9." + UUID.randomUUID();
                tokens.put(credential, Jwt.withTokenValue(credential).header("alg", "test")
                        .subject(observer.get("cognito_sub").toString()).claim("cognito:groups", List.of(role))
                        .expiresAt(Instant.now().plusSeconds(1800)).build());
                sessions.add(role + " " + credential);
            }
            String invoice = db.queryForObject("select id from invoices where order_id=? limit 1",String.class, order);
            Files.writeString(dir.resolve("invoice"),invoice);
            if ("LIVE".equals(System.getenv("APP_REALTIME_PAYMENTS"))) {
                Files.writeString(dir.resolve("reference"),db.queryForObject(
                    "select transaction_reference from payments where invoice_id=? and status='SUCCESS' order by payment_type limit 1",
                    String.class, invoice));
            }
            var write = new TransactionTemplate(app.getBean(PlatformTransactionManager.class));
            String missionId = planning ? db.queryForObject("select id from missions order by id limit 1",String.class) : null;
            var staff = planning ? db.queryForList("""
                    select u.id, i.cognito_sub, a.id as assignment from users u join roles r on r.role_id=u.role_id
                    join user_identities i on i.user_id=u.id
                    left join mission_staff_assignments a on a.staff_id=u.id and a.mission_id=? and a.is_current
                    where r.code='STAFF' and u.is_active and i.cognito_sub is not null order by a.id nulls last
                    """, missionId) : List.<Map<String,Object>>of();
            if (planning) {
                List<String> crew = new ArrayList<>();
                for(var member : List.of(staff.getFirst(), staff.getLast())) {
                    String credential = "test.eyJleHAiOjQxMDI0NDQ4MDB9." + UUID.randomUUID();
                    tokens.put(credential, Jwt.withTokenValue(credential).header("alg","test")
                            .subject(member.get("cognito_sub").toString()).claim("cognito:groups",List.of("STAFF"))
                            .expiresAt(Instant.now().plusSeconds(1800)).build());
                    crew.add(credential);
                }
                assertNull(staff.getLast().get("assignment"));
                Files.write(dir.resolve("crew"),crew);
            }
            Files.write(dir.resolve("observers"), sessions);
            Files.writeString(dir.resolve("fixtures"),user+" "+order+" "+token);
            for(int i=0;i<18000 && !Files.exists(dir.resolve("done"));i++){
                if (planning) for (String step : List.of("move","swap","equipment","media","undoMove")) {
                    if (!Files.deleteIfExists(dir.resolve(step))) continue;
                    write.executeWithoutResult(status -> {
                        var em = org.springframework.orm.jpa.EntityManagerFactoryUtils.getTransactionalEntityManager(
                                app.getBean(jakarta.persistence.EntityManagerFactory.class));
                        Objects.requireNonNull(em);
                        switch (step) {
                            case "move", "undoMove" -> {
                                Mission m = em.find(Mission.class,missionId);
                                m.setScheduledStartAt(m.getScheduledStartAt().plusSeconds(86400));
                                m.setScheduledEndAt(m.getScheduledEndAt().plusSeconds(86400));
                                em.flush();
                                if (step.equals("undoMove")) status.setRollbackOnly();
                            }
                            case "swap" -> {
                                // One person may fill several positions. Keep inactive history on the original crew.
                                for (var member : staff) {
                                    if (!member.get("id").equals(staff.getFirst().get("id"))) continue;
                                    var assignment = em.find(MissionStaffAssignment.class, member.get("assignment"));
                                    if (member == staff.getFirst()) {
                                        assignment.setStaff(em.getReference(com.ondemandmonitoring.user.domain.User.class,staff.getLast().get("id")));
                                    } else {
                                        assignment.setIsCurrent(false);
                                    }
                                }
                            }
                            case "equipment" -> em.find(MissionDeviceAssignment.class,db.queryForObject(
                                    "select id from mission_device_assignments where mission_id=? limit 1", String.class,missionId))
                                    .setReplacementRequestedAt(Instant.now());
                            case "media" -> app.getBean(MissionWorkspaceEvents.class).changed(missionId,Set.of("media"));
                        }
                    });
                }
                for(String command:List.of("quote","refund","other","wrongOwner","rollback","burst","requested","submitted","accepted","status","updated","created","payment","mismatch","paymentRollback")){
                    if(!Files.deleteIfExists(dir.resolve(command))) continue;
                    Instant at=Instant.now();
                    if(command.equals("burst")){
                        for(int n=0;n<8;n++) socket.convertAndSend("/topic/notifications/refresh",(Object) Map.of("at",at));
                    } else tx.executeWithoutResult(status -> {
                        if (List.of("payment","mismatch","paymentRollback").contains(command)) {
                            var change=OrderChange.payment(order,command.equals("mismatch") ? "missing" : invoice);
                            app.publishEvent(change);
                            app.publishEvent(change);
                            if(command.equals("paymentRollback")) status.setRollbackOnly();
                            return;
                        }
                        OrderChange.Kind kind = switch (command) {
                            case "requested" -> OrderChange.Kind.INFORMATION_REQUESTED;
                            case "submitted" -> OrderChange.Kind.INFORMATION_SUBMITTED;
                            case "accepted" -> OrderChange.Kind.QUOTE_ACCEPTED;
                            case "status" -> OrderChange.Kind.ORDER_STATUS_CHANGED;
                            case "updated" -> OrderChange.Kind.ORDER_UPDATED;
                            case "created" -> OrderChange.Kind.ORDER_SUBMITTED;
                            case "rollback" -> OrderChange.Kind.INFORMATION_REQUESTED;
                            default -> null;
                        };
                        if (kind != null) {
                            app.publishEvent(new OrderChange(order, kind));
                            app.publishEvent(new OrderChange(order, kind));
                        }
                        if (kind != null && !command.equals("rollback")) return;
                        if(command.equals("refund")) app.publishEvent(new RefundStatusChangedEvent(user,order,"rf1",RefundStatus.PROCESSING,at));
                        else {
                            var event=new QuoteApprovedEvent(command.equals("wrongOwner") ? unrelated : user,
                                    command.equals("other") ? other : order,"q1",at);
                            app.publishEvent(event);
                            app.publishEvent(event);
                        }
                        if(command.equals("rollback")) status.setRollbackOnly();
                    });
                }
                Thread.sleep(100);
            }
            assertTrue(Files.exists(dir.resolve("done")));
        } finally {
            tokens.clear();
            Files.deleteIfExists(dir.resolve("crew"));
            Files.deleteIfExists(dir.resolve("reference"));
            Files.deleteIfExists(dir.resolve("invoice"));
            Files.deleteIfExists(dir.resolve("observers"));
            Files.deleteIfExists(dir.resolve("fixtures"));
        }
    }
}
