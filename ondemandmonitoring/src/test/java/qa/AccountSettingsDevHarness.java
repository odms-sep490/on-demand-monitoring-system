package qa;

import com.ondemandmonitoring.auth.controller.SessionController;
import com.ondemandmonitoring.auth.port.out.IdentityProviderPort;
import com.ondemandmonitoring.auth.service.*;
import com.ondemandmonitoring.config.*;
import com.ondemandmonitoring.media.cleanup.*;
import com.ondemandmonitoring.media.infrastructure.s3.*;
import com.ondemandmonitoring.role.domain.Role;
import com.ondemandmonitoring.user.avatar.*;
import com.ondemandmonitoring.user.controller.UserController;
import com.ondemandmonitoring.user.domain.User;
import com.ondemandmonitoring.user.mapper.UserProfileMapper;
import com.ondemandmonitoring.user.repository.UserRepository;
import com.ondemandmonitoring.user.service.*;
import com.ondemandmonitoring.user.service.impl.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mapstruct.factory.Mappers;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.*;
import static org.mockito.Mockito.mock;
import static org.junit.jupiter.api.Assertions.*;

// Opt-in loopback server for a disposable copy. No seeders, shared jobs or real Cognito calls.
@EnabledIfEnvironmentVariable(named="AS20_RUN",matches="as20_[a-z0-9]+")
class AccountSettingsDevHarness {
    static final Map<String,Jwt> tokens = new java.util.concurrent.ConcurrentHashMap<>();

    @Configuration
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses={User.class,Role.class})
    @EnableJpaRepositories(basePackageClasses=UserRepository.class)
    @Import({SecurityConfig.class,WebSocketConfig.class,WebSocketAuthInterceptor.class,ActiveAccountFilter.class,UserController.class,UserProfileServiceImpl.class,
        AuthenticatedUserResolver.class,UserIdentityServiceImpl.class,IdentityLinkLock.class,
        AvatarController.class,AvatarStorageService.class,AvatarCleanupGuard.class,
        ObjectCleanupOutbox.class,ObjectCleanupWorker.class,ObjectCleanupProperties.class,
        S3ObjectStorageService.class,AwsS3Config.class,SessionController.class,AccountSockets.class,
        LogoutAllService.class,LoginService.class,RefreshedSessionVerifier.class,
        com.ondemandmonitoring.auth.controller.AuthController.class,RefreshTokenCookieService.class,
        com.ondemandmonitoring.common.exception.GlobalExceptionHandler.class})
    static class Server {
        @Bean UserProfileMapper mapper(){return Mappers.getMapper(UserProfileMapper.class);}
        @Bean IdentityProviderPort provider(){return mock(IdentityProviderPort.class);}
        @Bean IUserService users(){return mock(IUserService.class);}
        @Bean com.ondemandmonitoring.auth.mapper.AuthenticatedUserMapper authMapper(){
            return mock(com.ondemandmonitoring.auth.mapper.AuthenticatedUserMapper.class);
        }
        @Bean IAuthService auth(LoginService login){
            return new com.ondemandmonitoring.auth.service.impl.AuthServiceImpl(login,
                mock(RegisterService.class),mock(PasswordService.class),mock(SocialAuthService.class));
        }
        @Bean JwtDecoder cognitoAccessTokenDecoder(){
            return raw -> {
                Jwt jwt = tokens.get(raw);
                if (jwt==null) throw new BadJwtException("Unknown fixture");
                return jwt;
            };
        }
    }

    @Test void browser() throws Exception {
        String run=System.getenv("AS20_RUN");
        String url=System.getenv("AS20_URL");
        assertTrue(url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/as20_copy_[0-9]+"));
        Path dir=Files.createTempDirectory(Path.of(System.getenv("TEMP")),run);
        try(var app=SpringApplication.run(Server.class,
            "--spring.config.name=account-test-only","--server.address=127.0.0.1","--server.port=18241",
            "--app.ws.allowed-origins=http://127.0.0.1:5194","--cors.address=http://127.0.0.1:5194","--spring.jpa.hibernate.ddl-auto=none",
            "--spring.datasource.url="+url,"--spring.sql.init.mode=never",
            "--aws.region=ap-southeast-1","--aws.s3.bucket=odms-monitoring-media-dev",
            "--aws.s3.root-prefix=e2e/"+run,"--spring.servlet.multipart.max-file-size=6MB")){
            var db=app.getBean(JdbcTemplate.class);
            assertEquals(url.substring(url.lastIndexOf('/')+1),db.queryForObject("select current_database()",String.class));
            assertEquals(0,db.queryForObject("select count(*) from object_cleanup_outbox where status in ('PENDING','PROCESSING')",Integer.class));
            var worker=app.getBean(ObjectCleanupWorker.class);
            var accounts=db.queryForList("""
                select distinct on (r.code) r.code,u.id,i.cognito_sub from users u
                join roles r on r.role_id=u.role_id join user_identities i on i.user_id=u.id
                where u.is_active and u.avatar_s3_key is null order by r.code,u.id
                """);
            assertEquals(4,accounts.size());
            List<String> lines=new ArrayList<>();
            for(var row:accounts){
                String role=row.get("code").toString();
                for(int i=0;i<3;i++){
                    String raw="test.eyJleHAiOjQxMDI0NDQ4MDB9."+UUID.randomUUID();
                    tokens.put(raw,Jwt.withTokenValue(raw).header("alg","test")
                        .claim("scope","aws.cognito.signin.user.admin").subject(row.get("cognito_sub").toString()).claim("cognito:groups",List.of(role))
                        .expiresAt(Instant.now().plusSeconds(900)).build());
                    lines.add(role+" "+row.get("id")+" "+raw);
                }
            }
            Files.write(dir.resolve("fixtures"),lines);
            try{
                for(int i=0;i<1200 && !Files.exists(dir.resolve("done"));i++){
                    worker.poll();
                    Thread.sleep(500);
                }
                assertTrue(Files.exists(dir.resolve("done")));
                var provider = app.getBean(IdentityProviderPort.class);
                for(int i=0;i<lines.size();i+=3){
                    String[] parts=lines.get(i).split(" ");
                    org.mockito.Mockito.verify(provider).revoke("refresh-"+parts[0]);
                    org.mockito.Mockito.verify(provider).globalSignOut(parts[2]);
                }
                org.mockito.Mockito.verify(provider,org.mockito.Mockito.times(4)).globalSignOut(org.mockito.Mockito.anyString());
            } finally {
                worker.poll();
                tokens.clear();
                Files.deleteIfExists(dir.resolve("fixtures"));
            }
        }
    }
}
