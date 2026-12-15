package com.sandbox.gateway.repository;

import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.AuditLogId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface AuditLogRepository extends JpaRepository<AuditLogEntity, AuditLogId> {
}