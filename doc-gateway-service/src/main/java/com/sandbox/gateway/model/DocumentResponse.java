package com.sandbox.gateway.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record DocumentResponse(
        UUID id,
        String originalFilename,
        String contentType,
        long fileSize,
        String sha256Hash,
        DocumentStatus status,
        Map<String, Object> scanReport,
        boolean downloadable,
        Instant createdAt,
        Instant updatedAt
) {
}