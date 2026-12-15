package com.sandbox.sanitizer.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CdrAuditMetadata(
        UUID documentId,
        String originalFilename,
        String originalSha256,
        String sanitizedSha256,
        String strategy,
        List<String> actionsTaken,
        long originalSizeBytes,
        long sanitizedSizeBytes,
        Instant releasedAt
) {
}