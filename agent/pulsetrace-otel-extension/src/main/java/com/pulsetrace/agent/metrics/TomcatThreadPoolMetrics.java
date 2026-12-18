package com.pulsetrace.agent.metrics;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.metrics.ObservableLongMeasurement;

import javax.management.MBeanServer;
import javax.management.ObjectName;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Registers lightweight JMX-backed OpenTelemetry gauges for Apache Tomcat thread pools
 * (supporting both embedded {@code Tomcat:type=ThreadPool,*} and standalone {@code Catalina:type=ThreadPool,*}).
 * Uses a single {@code batchCallback} and caches discovered MBean {@link ObjectName}s
 * to minimize per-export CPU and allocation overhead.
 */
public final class TomcatThreadPoolMetrics {

    private static final Logger LOGGER = Logger.getLogger(TomcatThreadPoolMetrics.class.getName());
    private static final AttributeKey<String> POOL_NAME = AttributeKey.stringKey("pool.name");
    private static final long CACHE_TTL_NANOS = 60_000_000_000L;
    private static final List<ObjectName> QUERY_PATTERNS = buildQueryPatterns();

    private TomcatThreadPoolMetrics() {
    }

    private static List<ObjectName> buildQueryPatterns() {
        List<ObjectName> list = new ArrayList<>(2);
        try {
            list.add(new ObjectName("Tomcat:type=ThreadPool,*"));
            list.add(new ObjectName("Catalina:type=ThreadPool,*"));
        } catch (Exception ignored) {
        }
        return Collections.unmodifiableList(list);
    }

    public static void register(Meter meter) {
        MBeanServer mbeanServer = ManagementFactory.getPlatformMBeanServer();

        ObservableLongMeasurement currentThreads = meter.gaugeBuilder("tomcat.threads.current")
                .ofLongs()
                .setDescription("Current number of threads in the Tomcat thread pool")
                .setUnit("{thread}")
                .buildObserver();

        ObservableLongMeasurement busyThreads = meter.gaugeBuilder("tomcat.threads.busy")
                .ofLongs()
                .setDescription("Number of busy threads in the Tomcat thread pool")
                .setUnit("{thread}")
                .buildObserver();

        ObservableLongMeasurement maxThreads = meter.gaugeBuilder("tomcat.threads.max")
                .ofLongs()
                .setDescription("Configured maximum threads in the Tomcat thread pool")
                .setUnit("{thread}")
                .buildObserver();

        ObservableLongMeasurement currentConnections = meter.gaugeBuilder("tomcat.connections.current")
                .ofLongs()
                .setDescription("Current active connections on the Tomcat connector")
                .setUnit("{connection}")
                .buildObserver();

        final CachedPoolHolder cache = new CachedPoolHolder();

        meter.batchCallback(() -> {
            List<PoolEntry> pools = cache.getOrRefresh(mbeanServer);
            for (PoolEntry pool : pools) {
                recordIfPresent(mbeanServer, pool.objectName, "currentThreadCount", pool.attributes, currentThreads);
                recordIfPresent(mbeanServer, pool.objectName, "currentThreadsBusy", pool.attributes, busyThreads);
                recordIfPresent(mbeanServer, pool.objectName, "maxThreads", pool.attributes, maxThreads);
                recordIfPresent(mbeanServer, pool.objectName, "connectionCount", pool.attributes, currentConnections);
            }
        }, currentThreads, busyThreads, maxThreads, currentConnections);
    }

    private static void recordIfPresent(
            MBeanServer mbeanServer,
            ObjectName objectName,
            String attributeName,
            Attributes attributes,
            ObservableLongMeasurement measurement) {
        try {
            Object val = mbeanServer.getAttribute(objectName, attributeName);
            if (val instanceof Number) {
                measurement.record(((Number) val).longValue(), attributes);
            }
        } catch (Exception e) {
            LOGGER.log(Level.FINE, "[PulseTrace] Tomcat JMX attribute read skipped for " + attributeName, e);
        }
    }

    private static final class PoolEntry {
        final ObjectName objectName;
        final Attributes attributes;

        PoolEntry(ObjectName objectName, Attributes attributes) {
            this.objectName = objectName;
            this.attributes = attributes;
        }
    }

    private static final class CachedPoolHolder {
        private volatile List<PoolEntry> entries = Collections.emptyList();
        private volatile long lastRefreshNanos = 0L;

        List<PoolEntry> getOrRefresh(MBeanServer mbeanServer) {
            long now = System.nanoTime();
            if (!entries.isEmpty() && (now - lastRefreshNanos) < CACHE_TTL_NANOS) {
                return entries;
            }
            List<PoolEntry> discovered = new ArrayList<>();
            for (ObjectName query : QUERY_PATTERNS) {
                try {
                    Set<ObjectName> names = mbeanServer.queryNames(query, null);
                    for (ObjectName objectName : names) {
                        String poolName = objectName.getKeyProperty("name");
                        if (poolName == null) {
                            poolName = objectName.getCanonicalName();
                        }
                        discovered.add(new PoolEntry(objectName, Attributes.of(POOL_NAME, poolName)));
                    }
                } catch (Exception e) {
                    LOGGER.log(Level.FINE, "[PulseTrace] Tomcat JMX query skipped", e);
                }
            }
            entries = discovered.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(discovered);
            lastRefreshNanos = now;
            return entries;
        }
    }
}
