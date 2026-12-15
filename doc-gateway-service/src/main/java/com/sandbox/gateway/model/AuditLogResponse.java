package com.sandbox.gateway.model;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record AuditLogResponse(
        UUID id,
        UUID documentId,
        String serviceName,
        String action,
        Map<String, Object> details,
        Instant createdAt
) {
}