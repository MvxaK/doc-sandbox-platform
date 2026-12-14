package com.sandbox.scanner.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sandbox.scanner.entity.AuditLogEntity;
import com.sandbox.scanner.entity.DocumentEntity;
import com.sandbox.scanner.entity.OutboxEventEntity;
import com.sandbox.scanner.entity.ProcessedEventEntity;
import com.sandbox.scanner.entity.ProcessedEventId;
import com.sandbox.scanner.event.DocumentScannedEvent;
import com.sandbox.scanner.event.DocumentUploadedEvent;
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
    private final ObjectMapper objectMapper;

    @Value("${app.kafka.consumer-group}")
    private String consumerGroup;

    @Value("${app.kafka.topics.scanned}")
    private String scannedTopic;

    @KafkaListener(topics = "${app.kafka.topics.uploaded}", concurrency = "3")
    @Transactional
    public void onDocumentUploaded(ConsumerRecord<String, String> record) {
        DocumentUploadedEvent event = deserializeEvent(record.value());
        ProcessedEventId idempotencyKey = new ProcessedEventId(event.eventId(), consumerGroup);

        if (processedEventRepository.existsById(idempotencyKey)) {
            log.info("Skipping duplicate event {} for document {}", event.eventId(), event.documentId());
            return;
        }

        DocumentEntity document = documentRepository.findById(event.documentId())
                .orElseThrow(() -> new IllegalStateException("Document not found: " + event.documentId()));

        document.setStatus(DocumentStatus.SCANNING);
        document.setUpdatedAt(Instant.now());
        documentRepository.saveAndFlush(document);

        byte[] content = minioQuarantineReaderService.readQuarantinedBytes(event.quarantineKey());
        ScanResult result = sandboxEngineService.analyze(
                event.originalFilename(),
                event.contentType(),
                content
        );

        Instant now = Instant.now();
        DocumentStatus nextStatus = result.clean() ? DocumentStatus.SCANNED_CLEAN : DocumentStatus.BLOCKED;
        document.setStatus(nextStatus);
        document.setScanReport(buildReportMap(result, record.partition(), record.offset()));
        document.setUpdatedAt(now);
        documentRepository.save(document);

        processedEventRepository.save(ProcessedEventEntity.builder()
                .eventId(event.eventId())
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

        DocumentScannedEvent scannedEvent = scanEventMapper.toScannedEvent(
                event,
                result,
                UUID.randomUUID(),
                now
        );

        outboxEventRepository.save(OutboxEventEntity.builder()
                .id(scannedEvent.eventId())
                .aggregateType("DOCUMENT")
                .aggregateId(document.getId())
                .topic(scannedTopic)
                .payload(serializeEvent(scannedEvent))
                .published(false)
                .createdAt(now)
                .build());

        log.info("Scanned document {} on partition {} -> status={}, risk={}", document.getId(), record.partition(), nextStatus, result.riskLevel());
    }

    private Map<String, Object> buildReportMap(ScanResult result, int partition, long offset) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("stage", "SANDBOX_SCANNED");
        report.put("riskLevel", result.riskLevel().name());
        report.put("clean", result.clean());
        report.put("detectedMimeType", result.detectedMimeType());
        report.put("executionTimeMs", result.executionTimeMs());
        report.put("summary", result.summary());
        report.put("findings", result.findings());
        report.put("kafkaPartition", partition);
        report.put("kafkaOffset", offset);

        return report;
    }

    private DocumentUploadedEvent deserializeEvent(String rawJson) {
        try {
            return objectMapper.readValue(rawJson, DocumentUploadedEvent.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Malformed DocumentUploadedEvent JSON", e);
        }
    }

    private String serializeEvent(DocumentScannedEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize DocumentScannedEvent", e);
        }
    }
}