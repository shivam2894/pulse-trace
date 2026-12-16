package com.apm.platform.shared.otlp;

public final class OtlpContractConstants {
    public static final int OTLP_GRPC_PORT = 4317;
    public static final int OTLP_HTTP_PORT = 4318;
    public static final String API_KEY_HEADER = "X-APM-API-Key";
    public static final String ATTR_SERVICE_NAME = "service.name";
    public static final String ATTR_DEPLOYMENT_ENV = "deployment.environment.name";
    public static final String ATTR_SERVICE_INSTANCE_ID = "service.instance.id";
    public static final int MAX_SPANS_PER_BATCH = 10_000;
    public static final int MAX_ATTRIBUTES_PER_SPAN = 64;

    private OtlpContractConstants() {
    }
}
