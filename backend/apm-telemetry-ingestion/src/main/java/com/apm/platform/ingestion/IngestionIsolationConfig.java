package com.apm.platform.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Logical isolation boundary for telemetry ingestion workloads.
 * Uses a dedicated bounded thread pool and queue capacity so ingestion spikes
 * cannot starve control-plane HTTP/UI/alerting threads.
 */
@Configuration
@ConfigurationProperties(prefix = "apm.ingestion")
public class IngestionIsolationConfig {

    private int corePoolSize = 4;
    private int maxPoolSize = 16;
    private int queueCapacity = 1024;
    private int maxSpansPerSecondPerTenant = 10_000;

    @Bean(name = "telemetryIngestionExecutor")
    public Executor telemetryIngestionExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(corePoolSize);
        executor.setMaxPoolSize(maxPoolSize);
        executor.setQueueCapacity(queueCapacity);
        executor.setThreadNamePrefix("apm-ingest-");
        // CallerRunsPolicy / AbortPolicy provides explicit backpressure rather than unbounded queuing
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.initialize();
        return executor;
    }

    public int getCorePoolSize() { return corePoolSize; }
    public void setCorePoolSize(int corePoolSize) { this.corePoolSize = corePoolSize; }
    public int getMaxPoolSize() { return maxPoolSize; }
    public void setMaxPoolSize(int maxPoolSize) { this.maxPoolSize = maxPoolSize; }
    public int getQueueCapacity() { return queueCapacity; }
    public void setQueueCapacity(int queueCapacity) { this.queueCapacity = queueCapacity; }
    public int getMaxSpansPerSecondPerTenant() { return maxSpansPerSecondPerTenant; }
    public void setMaxSpansPerSecondPerTenant(int maxSpansPerSecondPerTenant) {
        this.maxSpansPerSecondPerTenant = maxSpansPerSecondPerTenant;
    }
}
