package com.sandbox.scanner.model;

import java.util.List;

public record ScanResult(
        RiskLevel riskLevel,
        boolean clean,
        String detectedMimeType,
        List<ThreatFinding> findings,
        long executionTimeMs,
        String summary
) {
}