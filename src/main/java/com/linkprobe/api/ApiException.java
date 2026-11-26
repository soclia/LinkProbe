package com.linkprobe.api;

import org.springframework.http.HttpStatus;

/** 可预期的接口错误，交给全局处理器转换为统一 JSON 响应。 */
public class ApiException extends RuntimeException {
    private final HttpStatus status;
    private final String code;
    // 建议重试等待秒数；没有合理等待时间的错误（如批次超出桶容量）保持 null。
    private final Integer retryAfter;

    public ApiException(HttpStatus status, String code, String message) {
        this(status, code, message, null);
    }

    public ApiException(HttpStatus status, String code, String message, Integer retryAfter) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryAfter = retryAfter;
    }

    public HttpStatus status() { return status; }
    public String code() { return code; }
    public Integer retryAfter() { return retryAfter; }
}
