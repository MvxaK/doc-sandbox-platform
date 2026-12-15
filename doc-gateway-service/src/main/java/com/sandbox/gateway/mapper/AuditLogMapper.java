package com.sandbox.gateway.mapper;

import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.model.AuditLogResponse;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface AuditLogMapper {
    AuditLogResponse toResponse(AuditLogEntity entity);
}