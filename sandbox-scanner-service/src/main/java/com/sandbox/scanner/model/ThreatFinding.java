package com.sandbox.scanner.model;

public record ThreatFinding(
        String ruleCode,
        RiskLevel severity,
        String description
) {
}