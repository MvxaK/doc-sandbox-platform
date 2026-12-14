package com.sandbox.gateway.event;

import java.time.Instant;
import java.util.UUID;

public record DocumentUploadedEvent(
        UUID eventId,
        UUID documentId,
        String originalFilename,
        String contentType,
        long fileSize,
        String sha256Hash,
        String quarantineKey,
        Instant occurredAt
) {
}