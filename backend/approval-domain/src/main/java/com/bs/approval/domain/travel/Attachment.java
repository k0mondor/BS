package com.bs.approval.domain.travel;

/** 存储键即 UUID id；不向接口暴露服务器物理路径。 */
public record Attachment(String id, String applicationId, String originalName,
        String contentType, long sizeBytes, String sha256) {}
