package com.sandbox.gateway.model;

import java.util.List;

public record BatchUploadResponse(
        int totalFiles,
        int deduplicatedCount,
        int queuedForScanCount,
        List<DocumentUploadResponse> items
) {
}