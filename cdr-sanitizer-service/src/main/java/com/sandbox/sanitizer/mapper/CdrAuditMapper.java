package com.sandbox.sanitizer.mapper;

import com.sandbox.events.proto.DocumentScannedEvent;
import com.sandbox.sanitizer.model.CdrAuditMetadata;
import com.sandbox.sanitizer.model.SanitizationResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;
import java.util.UUID;

@Mapper(componentModel = "spring")
public interface CdrAuditMapper {

    @Mapping(target = "documentId", source = "event.documentId")
    @Mapping(target = "originalFilename", source = "event.originalFilename")
    @Mapping(target = "originalSha256", source = "event.sha256Hash")
    @Mapping(target = "sanitizedSha256", source = "result.sanitizedSha256")
    @Mapping(target = "strategy", source = "result.strategy")
    @Mapping(target = "actionsTaken", source = "result.actionsTaken")
    @Mapping(target = "originalSizeBytes", source = "result.originalSizeBytes")
    @Mapping(target = "sanitizedSizeBytes", source = "result.sanitizedSizeBytes")
    @Mapping(target = "releasedAt", source = "releasedAt")
    CdrAuditMetadata toAuditMetadata(DocumentScannedEvent event, SanitizationResult result, Instant releasedAt);

    default UUID map(String value) {
        return value != null && !value.isBlank() ? UUID.fromString(value) : null;
    }
}