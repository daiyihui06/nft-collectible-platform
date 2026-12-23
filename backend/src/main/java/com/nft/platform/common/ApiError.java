package com.nft.platform.common;

import java.time.Instant;

/**
 * 统一错误响应格式：{ code, message, path, timestamp }。
 * 所有 4xx / 5xx 响应（含 Spring Security 过滤器链抛出的 401 / 403）都使用该结构。
 */
public record ApiError(String code, String message, String path, Instant timestamp) {

    public static ApiError of(String code, String message, String path) {
        return new ApiError(code, message, path, Instant.now());
    }
}
