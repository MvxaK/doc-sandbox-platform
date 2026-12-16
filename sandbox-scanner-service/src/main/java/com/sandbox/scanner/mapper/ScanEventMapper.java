package com.sandbox.scanner.mapper;

import com.sandbox.events.proto.DocumentScannedEvent;
import com.sandbox.events.proto.DocumentUploadedEvent;
import com.sandbox.scanner.model.ScanResult;
import org.mapstruct.CollectionMappingStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.ReportingPolicy;

import java.time.Instant;
import java.util.UUID;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.IGNORE, collectionMappingStrategy = CollectionMappingStrategy.ADDER_PREFERRED)
public interface ScanEventMapper {

    @Mapping(target = "allFields", ignore = true)
    @Mapping(target = "eventId", source = "newEventId")
    @Mapping(target = "documentId", source = "uploaded.documentId")
    @Mapping(target = "originalFilename", source = "uploaded.originalFilename")
    @Mapping(target = "contentType", source = "uploaded.contentType")
    @Mapping(target = "sha256Hash", source = "uploaded.sha256Hash")
    @Mapping(target = "quarantineKey", source = "uploaded.quarantineKey")
    @Mapping(target = "clean", source = "result.clean")
    @Mapping(target = "riskLevel", source = "result.riskLevel")
    @Mapping(target = "findingsList", source = "result.findings")
    @Mapping(target = "scannedAtEpochMs", source = "scannedAt")
    DocumentScannedEvent toScannedEvent(DocumentUploadedEvent uploaded, ScanResult result, UUID newEventId, Instant scannedAt);

    com.sandbox.events.proto.ThreatFinding toProtoFinding(com.sandbox.scanner.model.ThreatFinding finding);

    default String map(UUID value) {
        return value != null ? value.toString() : "";
    }

    default long map(Instant value) {
        return value != null ? value.toEpochMilli() : 0L;
    }
}