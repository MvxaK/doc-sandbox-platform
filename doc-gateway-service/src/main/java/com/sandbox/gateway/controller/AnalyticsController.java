package com.sandbox.gateway.controller;

import com.sandbox.gateway.model.AuditLogResponse;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.service.AnalyticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/analytics")
@RequiredArgsConstructor
@Tag(name = "Security Analytics")
public class AnalyticsController {
    private static final String DEFAULT_ADMIN_ID = "11111111-1111-1111-1111-111111111111";

    private final AnalyticsService analyticsService;

    @GetMapping("/documents/{documentId}/audit")
    @Operation(summary = "Query partitioned audit_logs table by documentId and optional time window (ADMIN only)")
    public List<AuditLogResponse> getAuditTrail(
            @Parameter(description = "Admin UUID (defaults to seeded ADMIN)") @RequestHeader(value = "X-User-Id", defaultValue = DEFAULT_ADMIN_ID) UUID userId,
            @PathVariable UUID documentId,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to) {
        return analyticsService.getDocumentAuditTrail(userId, documentId, from, to);
    }

    @GetMapping("/threats")
    @Operation(summary = "Search documents by JSONB finding ruleCode using GIN index (ADMIN only)")
    public List<DocumentResponse> searchByThreatRule(
            @Parameter(description = "Admin UUID (defaults to seeded ADMIN)") @RequestHeader(value = "X-User-Id", defaultValue = DEFAULT_ADMIN_ID) UUID userId,
            @Parameter(description = "Rule code, e.g. EICAR_TEST_SIGNATURE, PDF_AUTO_TRIGGER_ACTION, EXECUTABLE_PAYLOAD_DISGUISED") @RequestParam(defaultValue = "EICAR_TEST_SIGNATURE") String ruleCode) {

        return analyticsService.findDocumentsByThreatRule(userId, ruleCode);
    }
}