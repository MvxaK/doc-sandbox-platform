package com.sandbox.sanitizer.repository;

import com.sandbox.sanitizer.entity.AuditLogEntity;
import com.sandbox.sanitizer.entity.AuditLogId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, AuditLogId> {
}