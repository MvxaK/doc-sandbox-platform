package com.sandbox.sanitizer.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sandbox.sanitizer.entity.AuditLogEntity;
import com.sandbox.sanitizer.entity.DocumentEntity;
import com.sandbox.sanitizer.entity.ProcessedEventEntity;
import com.sandbox.sanitizer.entity.ProcessedEventId;
import com.sandbox.sanitizer.event.DocumentScannedEvent;
import com.sandbox.sanitizer.mapper.CdrAuditMapper;
import com.sandbox.sanitizer.model.CdrAuditMetadata;
import com.sandbox.sanitizer.model.DocumentStatus;
import com.sandbox.sanitizer.model.SanitizationResult;
import com.sandbox.sanitizer.repository.AuditLogRepository;
import com.sandbox.sanitizer.repository.DocumentRepository;
import com.sandbox.sanitizer.repository.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentSanitizationProcessorService {

    private final DocumentRepository documentRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final AuditLogRepository auditLogRepository;
    private final MinioCdrStorageService minioCdrStorageService;
    private final CdrSanitizerEngine cdrSanitizerEngine;
    private final CdrAuditMapper cdrAuditMapper;
    private final ObjectMapper objectMapper;

    @Value("${app.kafka.consumer-group}")
    private String consumerGroup;

    @KafkaListener(topics = "${app.kafka.topics.scanned}", concurrency = "3")
    @Transactional
    public void onDocumentScanned(ConsumerRecord<String, String> record) {
        DocumentScannedEvent event = deserializeEvent(record.value());
        ProcessedEventId idempotencyKey = new ProcessedEventId(event.eventId(), consumerGroup);

        if (processedEventRepository.existsById(idempotencyKey)) {
            log.info("Skipping duplicate scanned event {} for document {}", event.eventId(), event.documentId());
            return;
        }

        DocumentEntity document = documentRepository.findById(event.documentId())
                .orElseThrow(() -> new IllegalStateException("Document not found: " + event.documentId()));

        Instant now = Instant.now();

        if (!event.clean()) {
            document.setStatus(DocumentStatus.BLOCKED);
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
                    .serviceName("cdr-sanitizer-service")
                    .action("CDR_RELEASE_DENIED_MALICIOUS")
                    .details(Map.of(
                            "riskLevel", event.riskLevel().name(),
                            "partition", record.partition(),
                            "offset", record.offset()
                    ))
                    .createdAt(now)
                    .build());

            log.warn("Blocked document {} confirmed in CDR stage; release denied", document.getId());
            return;
        }

        byte[] rawBytes = minioCdrStorageService.readQuarantineFile(event.quarantineKey());
        SanitizationResult result = cdrSanitizerEngine.sanitize(
                event.originalFilename(),
                event.contentType(),
                rawBytes
        );

        String cleanKey = document.getId() + "/clean_" + event.originalFilename();
        minioCdrStorageService.writeCleanFile(cleanKey, result.sanitizedBytes(), event.contentType());

        CdrAuditMetadata auditMetadata = cdrAuditMapper.toAuditMetadata(event, result, now);
        Map<String, Object> updatedReport = new LinkedHashMap<>(document.getScanReport());
        updatedReport.put("stage", "RELEASED");
        updatedReport.put("cdr", objectMapper.convertValue(auditMetadata, new TypeReference<>() {}));

        String quarantineKeyToDelete = event.quarantineKey();
        document.setStatus(DocumentStatus.RELEASED);
        document.setQuarantineKey(null);
        document.setCleanKey(cleanKey);
        document.setScanReport(updatedReport);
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
                .serviceName("cdr-sanitizer-service")
                .action("CDR_SANITIZED_AND_RELEASED")
                .details(Map.of(
                        "strategy", result.strategy(),
                        "actionsTaken", result.actionsTaken(),
                        "sanitizedSha256", result.sanitizedSha256(),
                        "partition", record.partition(),
                        "offset", record.offset()
                ))
                .createdAt(now)
                .build());

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                minioCdrStorageService.removeQuarantineFile(quarantineKeyToDelete);
            }
        });

        log.info("Sanitized and released document {} via strategy {} on partition {}",
                document.getId(), result.strategy(), record.partition());
    }

    private DocumentScannedEvent deserializeEvent(String rawJson) {
        try {
            return objectMapper.readValue(rawJson, DocumentScannedEvent.class);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Malformed DocumentScannedEvent JSON", e);
        }
    }
}