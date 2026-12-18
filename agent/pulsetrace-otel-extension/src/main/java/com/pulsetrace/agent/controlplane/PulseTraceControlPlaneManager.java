package com.pulsetrace.agent.controlplane;

import com.pulsetrace.agent.config.DynamicAgentConfig;
import com.pulsetrace.agent.config.PulseTraceAgentConfig;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Coordinates periodic agent heartbeats and ETag-based dynamic configuration polling
 * against the PulseTrace Control Plane, with jitter and exponential backoff on failures.
 */
public final class PulseTraceControlPlaneManager {

    private static final Logger LOGGER = Logger.getLogger(PulseTraceControlPlaneManager.class.getName());
    private static final int MAX_BACKOFF_SECONDS = 300;

    private final PulseTraceAgentConfig staticConfig;
    private final ControlPlaneClient client;
    private final AtomicReference<DynamicAgentConfig> dynamicConfigRef;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger heartbeatFailures = new AtomicInteger(0);
    private final AtomicInteger configFailures = new AtomicInteger(0);

    public PulseTraceControlPlaneManager(
            PulseTraceAgentConfig staticConfig,
            AtomicReference<DynamicAgentConfig> dynamicConfigRef) {
        this(staticConfig, new ControlPlaneClient(staticConfig), dynamicConfigRef);
    }

    public PulseTraceControlPlaneManager(
            PulseTraceAgentConfig staticConfig,
            ControlPlaneClient client,
            AtomicReference<DynamicAgentConfig> dynamicConfigRef) {
        this.staticConfig = staticConfig;
        this.client = client;
        this.dynamicConfigRef = dynamicConfigRef;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "pulsetrace-control-plane");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        if (!staticConfig.hasControlPlaneUrl()) {
            LOGGER.info("[PulseTrace] No controlPlaneUrl configured; heartbeat and dynamic config polling disabled.");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }

        long initialJitterMs = ThreadLocalRandom.current().nextLong(0, 1500);
        scheduler.schedule(this::runHeartbeatCycle, initialJitterMs, TimeUnit.MILLISECONDS);
        scheduler.schedule(this::runConfigPollCycle, initialJitterMs + 250, TimeUnit.MILLISECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "pulsetrace-cp-shutdown"));
        LOGGER.info("[PulseTrace] Control-plane sync started for " + staticConfig.serviceName()
                + " (" + staticConfig.environment() + "), key=" + staticConfig.maskedApiKey());
    }

    void runHeartbeatCycle() {
        if (!running.get()) {
            return;
        }
        long nextDelaySec = staticConfig.heartbeatIntervalSec();
        try {
            ControlPlaneClient.HeartbeatResult result = client.sendHeartbeat();
            if (result.isSuccess()) {
                int prevFailures = heartbeatFailures.getAndSet(0);
                if (prevFailures > 0) {
                    LOGGER.info("[PulseTrace] Control-plane heartbeat recovered after " + prevFailures + " failure(s).");
                }
            } else if (!result.isDisabled()) {
                int failures = heartbeatFailures.incrementAndGet();
                nextDelaySec = computeBackoffSeconds(staticConfig.heartbeatIntervalSec(), failures);
                if (failures == 1 || failures % 5 == 0) {
                    Level level = result.isAuthError() ? Level.SEVERE : Level.WARNING;
                    LOGGER.log(level, "[PulseTrace] Heartbeat failed (" + result.error().orElse("unknown")
                            + "); backing off for " + nextDelaySec + "s.");
                }
            }
        } catch (Throwable t) {
            int failures = heartbeatFailures.incrementAndGet();
            nextDelaySec = computeBackoffSeconds(staticConfig.heartbeatIntervalSec(), failures);
            LOGGER.log(Level.WARNING, "[PulseTrace] Unexpected heartbeat error: " + t.getMessage());
        }

        if (running.get() && !scheduler.isShutdown()) {
            long jitteredMs = applyJitterMs(nextDelaySec * 1000L);
            scheduler.schedule(this::runHeartbeatCycle, jitteredMs, TimeUnit.MILLISECONDS);
        }
    }

    void runConfigPollCycle() {
        if (!running.get()) {
            return;
        }
        long nextDelaySec = staticConfig.configPollIntervalSec();
        try {
            String currentEtag = dynamicConfigRef.get().versionEtag();
            ControlPlaneClient.ConfigPollResult result = client.fetchConfig(currentEtag);
            switch (result.status()) {
                case UPDATED:
                    result.config().ifPresent(newCfg -> {
                        DynamicAgentConfig prev = dynamicConfigRef.getAndSet(newCfg);
                        if (!newCfg.equals(prev)) {
                            LOGGER.info("[PulseTrace] Applied dynamic config etag=" + newCfg.versionEtag()
                                    + ", samplingRate=" + newCfg.samplingRate()
                                    + ", slowThresholdMs=" + newCfg.slowRequestThresholdMs());
                        }
                    });
                    configFailures.set(0);
                    nextDelaySec = result.nextPollDelaySec();
                    break;
                case NOT_MODIFIED:
                    configFailures.set(0);
                    nextDelaySec = result.nextPollDelaySec();
                    break;
                case HTTP_ERROR:
                case NETWORK_ERROR:
                    int failures = configFailures.incrementAndGet();
                    nextDelaySec = computeBackoffSeconds(staticConfig.configPollIntervalSec(), failures);
                    if (failures == 1 || failures % 5 == 0) {
                        Level level = result.isAuthError() ? Level.SEVERE : Level.WARNING;
                        LOGGER.log(level, "[PulseTrace] Config poll failed (" + result.error().orElse("unknown")
                                + "); backing off for " + nextDelaySec + "s.");
                    }
                    break;
                case DISABLED:
                    return;
            }
        } catch (Throwable t) {
            int failures = configFailures.incrementAndGet();
            nextDelaySec = computeBackoffSeconds(staticConfig.configPollIntervalSec(), failures);
            LOGGER.log(Level.WARNING, "[PulseTrace] Unexpected config poll error: " + t.getMessage());
        }

        if (running.get() && !scheduler.isShutdown()) {
            long jitteredMs = applyJitterMs(nextDelaySec * 1000L);
            scheduler.schedule(this::runConfigPollCycle, jitteredMs, TimeUnit.MILLISECONDS);
        }
    }

    static long computeBackoffSeconds(int baseSeconds, int failures) {
        int exp = Math.min(6, Math.max(0, failures - 1));
        long backoff = (long) baseSeconds * (1L << exp);
        return Math.min(MAX_BACKOFF_SECONDS, Math.max(baseSeconds, backoff));
    }

    private static long applyJitterMs(long baseMs) {
        long delta = Math.max(100L, baseMs / 10);
        long offset = ThreadLocalRandom.current().nextLong(-delta, delta + 1);
        return Math.max(1000L, baseMs + offset);
    }

    public void shutdown() {
        if (running.compareAndSet(true, false)) {
            scheduler.shutdownNow();
        }
    }
}
