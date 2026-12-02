package com.ondemandmonitoring.imagequality;

import java.sql.Connection;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

/**
 * Ensures additive image-quality tables (image_quality_check, image_quality_review, image_quality_event)
 * exist on PostgreSQL databases so IMAGE_QUALITY_ENABLED=true works out of the box without manual SQL runs.
 */
@Component
@RequiredArgsConstructor
public class ImageQualitySchemaInitializer implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(ImageQualitySchemaInitializer.class);
    private final DataSource dataSource;

    @Override
    public void run(ApplicationArguments args) {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            if (product == null || !product.toLowerCase().contains("postgres")) {
                return;
            }
            var populator = new ResourceDatabasePopulator(
                    new ClassPathResource("seeddata/migrations/add_image_quality.sql"));
            populator.setContinueOnError(true);
            populator.execute(dataSource);
        } catch (Exception ex) {
            log.warn("Skipped automatic image_quality schema initialization: {}", ex.getMessage());
        }
    }
}
