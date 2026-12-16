package com.sandbox.scanner.service;

import com.google.protobuf.InvalidProtocolBufferException;
import com.sandbox.events.proto.DocumentScannedEvent;
import com.sandbox.events.proto.DocumentUploadedEvent;
import com.sandbox.scanner.entity.AuditLogEntity;
import com.sandbox.scanner.entity.DocumentEntity;
import com.sandbox.scanner.entity.OutboxEventEntity;
import com.sandbox.scanner.entity.ProcessedEventEntity;
import com.sandbox.scanner.entity.ProcessedEventId;
import com.sandbox.scanner.mapper.ScanEventMapper;
import com.sandbox.scanner.model.DocumentStatus;
import com.sandbox.scanner.model.ScanResult;
import com.sandbox.scanner.repository.AuditLogRepository;
import com.sandbox.scanner.repository.DocumentRepository;
import com.sandbox.scanner.repository.OutboxEventRepository;
import com.sandbox.scanner.repository.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentScanProcessorService {

    private final DocumentRepository documentRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final AuditLogRepository auditLogRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final MinioQuarantineReaderService minioQuarantineReaderService;
    private final SandboxEngineService sandboxEngineService;
    private final ScanEventMapper scanEventMapper;

    @Value("${app.kafka.consumer-group}")
    private String consumerGroup;

    @Value("${app.kafka.topics.scanned}")
    private String scannedTopic;

    @KafkaListener(topics = "${app.kafka.topics.uploaded}", concurrency = "3")
    @Transactional
    public void onDocumentUploaded(ConsumerRecord<String, byte[]> record) {
        DocumentUploadedEvent event = deserializeEvent(record.value());
        UUID eventId = UUID.fromString(event.getEventId());
        UUID documentId = UUID.fromString(event.getDocumentId());
        ProcessedEventId idempotencyKey = new ProcessedEventId(eventId, consumerGroup);

        if (processedEventRepository.existsById(idempotencyKey)) {
            log.info("Skipping duplicate event {} for document {}", eventId, documentId);
            return;
        }

        DocumentEntity document = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalStateException("Document not found: " + documentId));

        document.setStatus(DocumentStatus.SCANNING);
        document.setUpdatedAt(Instant.now());
        documentRepository.saveAndFlush(document);

        byte[] content = minioQuarantineReaderService.readQuarantinedBytes(event.getQuarantineKey());
        ScanResult result = sandboxEngineService.analyze(
                event.getOriginalFilename(),
                event.getContentType(),
                content
        );

        Instant now = Instant.now();
        DocumentStatus nextStatus = result.clean() ? DocumentStatus.SCANNED_CLEAN : DocumentStatus.BLOCKED;
        document.setStatus(nextStatus);
        document.setScanReport(buildReportMap(result));
        document.setUpdatedAt(now);
        documentRepository.save(document);

        processedEventRepository.save(ProcessedEventEntity.builder()
                .eventId(eventId)
                .consumerGroup(consumerGroup)
                .processedAt(now)
                .build());

        auditLogRepository.save(AuditLogEntity.builder()
                .id(UUID.randomUUID())
                .documentId(document.getId())
                .serviceName("sandbox-scanner-service")
                .action("SANDBOX_SCAN_COMPLETED")
                .details(Map.of(
                        "status", nextStatus.name(),
                        "riskLevel", result.riskLevel().name(),
                        "partition", record.partition(),
                        "offset", record.offset(),
                        "findingsCount", result.findings().size()
                ))
                .createdAt(now)
                .build());

        UUID scannedEventId = UUID.randomUUID();
        DocumentScannedEvent scannedEvent = scanEventMapper.toScannedEvent(
                event,
                result,
                scannedEventId,
                now
        );

        outboxEventRepository.save(OutboxEventEntity.builder()
                .id(scannedEventId)
                .aggregateType("DOCUMENT")
                .aggregateId(document.getId())
                .topic(scannedTopic)
                .payload(scannedEvent.toByteArray())
                .published(false)
                .createdAt(now)
                .build());

        log.info("Scanned document {} on partition {} -> status={}, risk={}", document.getId(), record.partition(), nextStatus, result.riskLevel());
    }

    private Map<String, Object> buildReportMap(ScanResult result) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("stage", "SANDBOX_SCANNED");
        report.put("deduplicated", false);
        report.put("riskLevel", result.riskLevel().name());
        report.put("clean", result.clean());
        report.put("detectedMimeType", result.detectedMimeType());
        report.put("executionTimeMs", result.executionTimeMs());
        report.put("summary", result.summary());
        report.put("findings", result.findings());

        return report;
    }

    private DocumentUploadedEvent deserializeEvent(byte[] rawBytes) {
        try {
            return DocumentUploadedEvent.parseFrom(rawBytes);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException("Malformed DocumentUploadedEvent Protobuf", e);
        }
    }
}