package com.apm.platform.server;

import com.apm.platform.ingestion.IngestionIsolationConfig;
import com.apm.platform.shared.otlp.OtlpContractConstants;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(classes = Phase0FoundationTest.TestConfig.class)
class Phase0FoundationTest {

    @Configuration
    @EnableAutoConfiguration(exclude = {DataSourceAutoConfiguration.class, FlywayAutoConfiguration.class})
    @Import(IngestionIsolationConfig.class)
    static class TestConfig {
    }

    @Autowired
    @Qualifier("telemetryIngestionExecutor")
    private Executor ingestionExecutor;

    @Test
    void ingestionExecutorIsBoundedAndIsolated() {
        assertInstanceOf(ThreadPoolTaskExecutor.class, ingestionExecutor);
        ThreadPoolTaskExecutor exec = (ThreadPoolTaskExecutor) ingestionExecutor;
        assertEquals("apm-ingest-", exec.getThreadNamePrefix());
        assertTrue(exec.getMaxPoolSize() > 0);
        assertTrue(exec.getQueueCapacity() > 0);
    }

    @Test
    void otlpConstantsMatchSpecification() {
        assertEquals(4317, OtlpContractConstants.OTLP_GRPC_PORT);
        assertEquals(4318, OtlpContractConstants.OTLP_HTTP_PORT);
        assertEquals("service.name", OtlpContractConstants.ATTR_SERVICE_NAME);
        assertEquals("X-APM-API-Key", OtlpContractConstants.API_KEY_HEADER);
    }

    @Test
    void phase0ContractsAndMigrationsExist() throws Exception {
        Path root = Path.of("").toAbsolutePath().getParent().getParent();
        assertTrue(Files.exists(root.resolve("contracts/openapi/control-plane-v1.yaml")),
                "OpenAPI contract must exist");
        assertTrue(Files.exists(root.resolve("contracts/otlp/otlp-ingestion-contract.yaml")),
                "OTLP contract must exist");
        assertTrue(Files.exists(root.resolve("infra/docker-compose.yml")),
                "Docker Compose file must exist");
        assertTrue(Files.exists(root.resolve("infra/clickhouse/migrations/001_init_telemetry.sql")),
                "ClickHouse migration must exist");
        assertTrue(Files.exists(root.resolve("backend/apm-control-plane/src/main/resources/db/migration/V1__init_control_plane.sql")),
                "PostgreSQL Flyway V1 migration must exist");
    }
}
