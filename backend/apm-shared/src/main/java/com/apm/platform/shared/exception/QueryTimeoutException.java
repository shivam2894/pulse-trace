package com.apm.platform.shared.exception;

public class QueryTimeoutException extends RuntimeException {
    private final String code;

    public QueryTimeoutException(String code, String message) {
        super(message);
        this.code = code;
    }

    public QueryTimeoutException(String code, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
