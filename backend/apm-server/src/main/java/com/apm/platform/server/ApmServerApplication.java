package com.apm.platform.server;

import com.apm.platform.profiling.ProfilingProperties;
import com.apm.platform.storage.ClickHouseProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication(scanBasePackages = "com.apm.platform")
@EnableScheduling
@EnableJpaRepositories(basePackages = "com.apm.platform.controlplane.repository")
@EntityScan(basePackages = "com.apm.platform.controlplane.domain")
@EnableConfigurationProperties({ClickHouseProperties.class, ProfilingProperties.class})
public class ApmServerApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApmServerApplication.class, args);
    }
}
