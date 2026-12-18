package com.ondemandmonitoring;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;
import org.springframework.scheduling.annotation.EnableScheduling;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

@Slf4j
@EnableJpaAuditing
@EnableScheduling
@org.springframework.transaction.annotation.EnableTransactionManagement(order = org.springframework.core.Ordered.LOWEST_PRECEDENCE - 100)
@SpringBootApplication
public class OndemandmonitoringApplication {

    public static void main(String[] args) {
        ConfigurableApplicationContext context = SpringApplication.run(OndemandmonitoringApplication.class, args);
        var environment = context.getEnvironment();
        String port = environment.getProperty("local.server.port",
                environment.getProperty("server.port", "8080"));
        String contextPath = environment.getProperty("server.servlet.context-path", "");
        String swaggerPath = environment.getProperty("springdoc.swagger-ui.path", "/swagger-ui.html");
        String swaggerUrl = "http://localhost:%s%s%s".formatted(port, normalize(contextPath), normalize(swaggerPath));
        log.info("Swagger UI: {}", swaggerUrl);
        if (environment.getProperty("OPENCD_AUTO_START", Boolean.class, false)) {
            startOpenCd();
        }
    }

    private static void startOpenCd() {
        Path scripts = Files.isDirectory(Path.of("scripts")) ? Path.of("scripts") : Path.of("../scripts");
        Path launcher = scripts.resolve("start-change-ai.ps1").toAbsolutePath().normalize();
        if (!System.getProperty("os.name").startsWith("Windows") || !Files.isRegularFile(launcher)) {
            log.warn("Open-CD auto-start requires the Windows project launcher at {}", launcher);
            return;
        }
        try {
            var worker = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive",
                    "-WindowStyle", "Hidden", "-ExecutionPolicy", "Bypass", "-File", launcher.toString(),
                    "-AutoStart").inheritIO().start();
            worker.onExit().thenAccept(process -> {
                if (process.exitValue() != 0) {
                    log.warn("Open-CD launcher exited with code {}. Check http://127.0.0.1:8001/ready", process.exitValue());
                }
            });
        } catch (IOException error) {
            log.warn("Could not launch Open-CD", error);
        }
    }

    private static String normalize(String path) {
        if (path == null || path.isBlank() || "/".equals(path)) return "";
        return path.startsWith("/") ? path : "/" + path;
    }
}
