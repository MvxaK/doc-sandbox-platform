package com.sandbox.sanitizer.model;

import java.util.List;

public record SanitizationResult(
        byte[] sanitizedBytes,
        String sanitizedSha256,
        String strategy,
        List<String> actionsTaken,
        long originalSizeBytes,
        long sanitizedSizeBytes
) {
}