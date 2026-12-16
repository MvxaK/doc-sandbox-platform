package com.sandbox.gateway.mapper;

import com.sandbox.events.proto.DocumentUploadedEvent;
import com.sandbox.gateway.entity.DocumentEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import java.time.Instant;
import java.util.UUID;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE)
public interface DocumentEventMapper {

    @Mapping(target = "eventId", source = "eventId")
    @Mapping(target = "documentId", source = "entity.id")
    @Mapping(target = "originalFilename", source = "entity.originalFilename")
    @Mapping(target = "contentType", source = "entity.contentType")
    @Mapping(target = "fileSize", source = "entity.fileSize")
    @Mapping(target = "sha256Hash", source = "entity.sha256Hash")
    @Mapping(target = "quarantineKey", source = "entity.quarantineKey")
    @Mapping(target = "occurredAtEpochMs", source = "occurredAt")
    DocumentUploadedEvent toUploadedEvent(DocumentEntity entity, UUID eventId, Instant occurredAt);

    default String map(UUID value) {
        return value != null ? value.toString() : "";
    }

    default long map(Instant value) {
        return value != null ? value.toEpochMilli() : 0L;
    }
}