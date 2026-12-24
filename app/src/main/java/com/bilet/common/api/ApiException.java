package com.bilet.common.api;

import java.time.Duration;
import java.util.Map;

public class ApiException extends RuntimeException {
    private final ErrorCode code;
    private final transient Map<String, Object> fields;
    private final Duration retryAfter;

    public ApiException(ErrorCode code) { this(code, Map.of(), null); }

    public ApiException(ErrorCode code, Map<String, Object> fields) { this(code, fields, null); }

    public ApiException(ErrorCode code, Duration retryAfter) { this(code, Map.of(), retryAfter); }

    private ApiException(ErrorCode code, Map<String, Object> fields, Duration retryAfter) {
        super(code.name());
        this.code = code;
        this.fields = Map.copyOf(fields);
        this.retryAfter = retryAfter;
    }

    public ErrorCode code() { return code; }

    public Map<String, Object> fields() { return fields; }

    public Duration retryAfter() { return retryAfter; }
}
