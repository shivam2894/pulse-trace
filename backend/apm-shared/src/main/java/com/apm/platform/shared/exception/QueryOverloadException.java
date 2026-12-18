package com.apm.platform.shared.exception;

public class QueryOverloadException extends RuntimeException {
    private final String code;
    private final int status;

    public QueryOverloadException(String code, int status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public String getCode() {
        return code;
    }

    public int getStatus() {
        return status;
    }
}
