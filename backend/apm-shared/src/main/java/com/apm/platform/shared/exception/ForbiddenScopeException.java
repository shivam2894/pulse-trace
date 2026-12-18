package com.apm.platform.shared.exception;

public class ForbiddenScopeException extends RuntimeException {
    private final String code;

    public ForbiddenScopeException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
