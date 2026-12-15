package com.sandbox.gateway.model;

import java.time.Instant;
import java.util.UUID;

public record DocumentUploadResponse(
        UUID id,
        UUID uploadedBy,
        String originalFilename,
        String sha256Hash,
        DocumentStatus status,
        boolean deduplicated,
        Instant createdAt
) {
}