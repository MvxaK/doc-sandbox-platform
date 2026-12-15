package com.sandbox.gateway.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.UserEntity;
import com.sandbox.gateway.mapper.AuditLogMapper;
import com.sandbox.gateway.mapper.DocumentMapper;
import com.sandbox.gateway.model.AuditLogResponse;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.UserRole;
import com.sandbox.gateway.repository.AuditLogRepository;
import com.sandbox.gateway.repository.DocumentRepository;
import com.sandbox.gateway.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AnalyticsService {

    private final AuditLogRepository auditLogRepository;
    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final AuditLogMapper auditLogMapper;
    private final DocumentMapper documentMapper;
    private final ObjectMapper objectMapper;

    @Transactional(readOnly = true)
    public List<AuditLogResponse> getDocumentAuditTrail(UUID userId, UUID documentId, Instant from, Instant to) {
        authorizeAdmin(userId);
        List<AuditLogEntity> logs = (from != null && to != null)
                ? auditLogRepository.findByDocumentIdAndCreatedAtBetweenOrderByCreatedAtAsc(documentId, from, to)
                : auditLogRepository.findByDocumentIdOrderByCreatedAtAsc(documentId);
        return logs.stream().map(auditLogMapper::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public List<DocumentResponse> findDocumentsByThreatRule(UUID userId, String ruleCode) {
        authorizeAdmin(userId);
        String filterJson = buildRuleFilterJson(ruleCode);
        return documentRepository.findByScanReportContainment(filterJson)
                .stream()
                .map(documentMapper::toResponse)
                .toList();
    }

    private void authorizeAdmin(UUID userId) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + userId));
        if (user.getRole() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only ADMIN role can access security analytics");
        }
    }

    private String buildRuleFilterJson(String ruleCode) {
        try {
            return objectMapper.writeValueAsString(
                    Map.of("findings", List.of(Map.of("ruleCode", ruleCode)))
            );
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Invalid ruleCode filter", e);
        }
    }
}