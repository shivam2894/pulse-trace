package com.apm.platform.server;

import com.apm.platform.storage.ClickHouseProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(scanBasePackages = "com.apm.platform")
@EnableConfigurationProperties(ClickHouseProperties.class)
public class ApmServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApmServerApplication.class, args);
    }
}
