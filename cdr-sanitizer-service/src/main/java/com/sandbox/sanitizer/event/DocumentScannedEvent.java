package com.sandbox.sanitizer.event;

import com.sandbox.sanitizer.model.RiskLevel;
import com.sandbox.sanitizer.model.ThreatFinding;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DocumentScannedEvent(
        UUID eventId,
        UUID documentId,
        String originalFilename,
        String contentType,
        String sha256Hash,
        String quarantineKey,
        boolean clean,
        RiskLevel riskLevel,
        List<ThreatFinding> findings,
        Instant scannedAt
) {
}