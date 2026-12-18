package com.pulsetrace.agent.config;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Dynamic agent configuration fetched from the PulseTrace Control Plane.
 */
public final class DynamicAgentConfig {

    private static final DynamicAgentConfig DEFAULT = new DynamicAgentConfig(
            null, 1.0, 500L, false, Collections.emptyList());

    private final String versionEtag;
    private final double samplingRate;
    private final long slowRequestThresholdMs;
    private final boolean captureSqlParameters;
    private final List<String> urlNormalizationRules;

    public DynamicAgentConfig(
            String versionEtag,
            double samplingRate,
            long slowRequestThresholdMs,
            boolean captureSqlParameters,
            List<String> urlNormalizationRules) {
        this.versionEtag = versionEtag;
        this.samplingRate = clampSamplingRate(samplingRate);
        this.slowRequestThresholdMs = Math.max(1L, slowRequestThresholdMs);
        this.captureSqlParameters = captureSqlParameters;
        this.urlNormalizationRules = urlNormalizationRules == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(urlNormalizationRules);
    }

    public static DynamicAgentConfig defaults() {
        return DEFAULT;
    }

    public static DynamicAgentConfig fromJson(String json) {
        if (json == null || json.isBlank()) {
            return DEFAULT;
        }
        String etag = JsonUtil.extractString(json, "versionEtag");
        Double rate = JsonUtil.extractDouble(json, "samplingRate");
        Long slowMs = JsonUtil.extractLong(json, "slowRequestThresholdMs");
        Boolean captureSql = JsonUtil.extractBoolean(json, "captureSqlParameters");
        List<String> rules = JsonUtil.extractStringArray(json, "urlNormalizationRules");

        return new DynamicAgentConfig(
                etag,
                rate != null ? rate : DEFAULT.samplingRate,
                slowMs != null ? slowMs : DEFAULT.slowRequestThresholdMs,
                captureSql != null ? captureSql : DEFAULT.captureSqlParameters,
                rules);
    }

    private static double clampSamplingRate(double rate) {
        if (Double.isNaN(rate) || rate < 0.0) {
            return 0.0;
        }
        if (rate > 1.0) {
            return 1.0;
        }
        return rate;
    }

    public String versionEtag() {
        return versionEtag;
    }

    public double samplingRate() {
        return samplingRate;
    }

    public long slowRequestThresholdMs() {
        return slowRequestThresholdMs;
    }

    public boolean captureSqlParameters() {
        return captureSqlParameters;
    }

    public List<String> urlNormalizationRules() {
        return urlNormalizationRules;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DynamicAgentConfig)) return false;
        DynamicAgentConfig that = (DynamicAgentConfig) o;
        return Double.compare(that.samplingRate, samplingRate) == 0
                && slowRequestThresholdMs == that.slowRequestThresholdMs
                && captureSqlParameters == that.captureSqlParameters
                && Objects.equals(versionEtag, that.versionEtag)
                && Objects.equals(urlNormalizationRules, that.urlNormalizationRules);
    }

    @Override
    public int hashCode() {
        return Objects.hash(versionEtag, samplingRate, slowRequestThresholdMs, captureSqlParameters, urlNormalizationRules);
    }

    @Override
    public String toString() {
        return "DynamicAgentConfig{" +
                "versionEtag='" + versionEtag + '\'' +
                ", samplingRate=" + samplingRate +
                ", slowRequestThresholdMs=" + slowRequestThresholdMs +
                ", captureSqlParameters=" + captureSqlParameters +
                ", urlNormalizationRules=" + urlNormalizationRules +
                '}';
    }
}
