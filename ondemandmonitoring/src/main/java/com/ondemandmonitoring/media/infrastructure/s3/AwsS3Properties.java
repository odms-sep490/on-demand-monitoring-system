package com.ondemandmonitoring.media.infrastructure.s3;

import com.ondemandmonitoring.media.service.StorageLayout;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.Setter;
import lombok.experimental.FieldDefaults;
import org.springframework.boot.context.properties.ConfigurationProperties;

@Getter
@Setter
@ConfigurationProperties(prefix = "aws.s3")
@FieldDefaults(level = AccessLevel.PRIVATE)
public class AwsS3Properties {

    String accessKeyBao;
    String secretKeyBao;
    String bucket;
    String rootPrefix = "";
    String mediaPrefix = "drone-media";
    String orderPrefix = "orders";

    @jakarta.annotation.PostConstruct
    void validateLayout() {
        layout();
    }

    public StorageLayout layout() {
        if (!rootPrefix.isEmpty() && !"odms-monitoring-media-dev".equals(bucket))
            throw new IllegalArgumentException("E2E storage requires the Dev bucket");
        return new StorageLayout(rootPrefix,
                mediaPrefix, orderPrefix);
    }
}
