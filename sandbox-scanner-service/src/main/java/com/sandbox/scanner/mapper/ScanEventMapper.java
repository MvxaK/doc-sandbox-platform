package com.sandbox.scanner.mapper;

import com.sandbox.scanner.event.DocumentScannedEvent;
import com.sandbox.scanner.event.DocumentUploadedEvent;
import com.sandbox.scanner.model.ScanResult;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;
import java.util.UUID;

@Mapper(componentModel = "spring")
public interface ScanEventMapper {

    @Mapping(target = "eventId", source = "newEventId")
    @Mapping(target = "documentId", source = "uploaded.documentId")
    @Mapping(target = "originalFilename", source = "uploaded.originalFilename")
    @Mapping(target = "contentType", source = "uploaded.contentType")
    @Mapping(target = "sha256Hash", source = "uploaded.sha256Hash")
    @Mapping(target = "quarantineKey", source = "uploaded.quarantineKey")
    @Mapping(target = "clean", source = "result.clean")
    @Mapping(target = "riskLevel", source = "result.riskLevel")
    @Mapping(target = "findings", source = "result.findings")
    @Mapping(target = "scannedAt", source = "scannedAt")
    DocumentScannedEvent toScannedEvent(DocumentUploadedEvent uploaded, ScanResult result, UUID newEventId, Instant scannedAt);

}