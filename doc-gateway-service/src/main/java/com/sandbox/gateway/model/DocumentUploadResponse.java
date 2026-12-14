package com.sandbox.gateway.model;

import java.time.Instant;
import java.util.UUID;

public record DocumentUploadResponse(
        UUID id,
        String originalFilename,
        String sha256Hash,
        DocumentStatus status,
        Instant createdAt
) {
}