package com.sandbox.sanitizer.model;

public record ThreatFinding(
        String ruleCode,
        RiskLevel severity,
        String description
) {
}