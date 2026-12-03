package com.peraon.platform.core;

import org.springframework.http.HttpStatus;

public class HttpError extends RuntimeException {
    private final HttpStatus status;

    public HttpError(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    public static HttpError bad(String message) {
        return new HttpError(HttpStatus.BAD_REQUEST, message);
    }

    public static HttpError unauthorized() {
        return new HttpError(HttpStatus.UNAUTHORIZED, "请先登录");
    }

    public static HttpError forbidden() {
        return new HttpError(HttpStatus.FORBIDDEN, "当前账号没有执行此操作的权限");
    }

    public static HttpError notFound() {
        return new HttpError(HttpStatus.NOT_FOUND, "记录不存在或不可访问");
    }

    public static HttpError conflict(String message) {
        return new HttpError(HttpStatus.CONFLICT, message);
    }
}
