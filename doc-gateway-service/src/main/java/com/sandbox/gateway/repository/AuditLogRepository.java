package com.sandbox.gateway.repository;

import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.AuditLogId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, AuditLogId> {

    List<AuditLogEntity> findByDocumentIdOrderByCreatedAtAsc(UUID documentId);

    List<AuditLogEntity> findByDocumentIdAndCreatedAtBetweenOrderByCreatedAtAsc(
            UUID documentId,
            Instant from,
            Instant to
    );
}