package com.sandbox.scanner.repository;

import com.sandbox.scanner.entity.AuditLogEntity;
import com.sandbox.scanner.entity.AuditLogId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, AuditLogId> {
}