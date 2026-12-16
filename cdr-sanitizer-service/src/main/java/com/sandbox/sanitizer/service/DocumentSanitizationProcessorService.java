package com.sandbox.sanitizer.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.protobuf.InvalidProtocolBufferException;
import com.sandbox.events.proto.DocumentScannedEvent;
import com.sandbox.sanitizer.entity.AuditLogEntity;
import com.sandbox.sanitizer.entity.DocumentEntity;
import com.sandbox.sanitizer.entity.ProcessedEventEntity;
import com.sandbox.sanitizer.entity.ProcessedEventId;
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
    public void onDocumentScanned(ConsumerRecord<String, byte[]> record) {
        DocumentScannedEvent event = deserializeEvent(record.value());
        UUID eventId = UUID.fromString(event.getEventId());
        UUID documentId = UUID.fromString(event.getDocumentId());
        ProcessedEventId idempotencyKey = new ProcessedEventId(eventId, consumerGroup);

        if (processedEventRepository.existsById(idempotencyKey)) {
            log.info("Skipping duplicate scanned event {} for document {}", eventId, documentId);
            return;
        }

        DocumentEntity document = documentRepository.findById(documentId)
                .orElseThrow(() -> new IllegalStateException("Document not found: " + documentId));

        Instant now = Instant.now();

        if (!event.getClean()) {
            String quarantineKeyToDelete = document.getQuarantineKey() != null ? document.getQuarantineKey() : (event.getQuarantineKey().isBlank() ? null : event.getQuarantineKey());

            document.setStatus(DocumentStatus.BLOCKED);
            document.setQuarantineKey(null);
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
                    .serviceName("cdr-sanitizer-service")
                    .action("CDR_RELEASE_DENIED_MALICIOUS")
                    .details(Map.of(
                            "riskLevel", event.getRiskLevel().name(),
                            "quarantineCleaned", quarantineKeyToDelete != null,
                            "partition", record.partition(),
                            "offset", record.offset()
                    ))
                    .createdAt(now)
                    .build());

            if (quarantineKeyToDelete != null) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        minioCdrStorageService.removeQuarantineFile(quarantineKeyToDelete);
                    }
                });
            }

            log.warn("Blocked document {} confirmed in CDR stage; quarantine file removed", document.getId());
            return;
        }

        byte[] rawBytes = minioCdrStorageService.readQuarantineFile(event.getQuarantineKey());
        SanitizationResult result = cdrSanitizerEngine.sanitize(
                event.getOriginalFilename(),
                event.getContentType(),
                rawBytes
        );

        String cleanKey = document.getId() + "/clean_" + event.getOriginalFilename();
        minioCdrStorageService.writeCleanFile(cleanKey, result.sanitizedBytes(), event.getContentType());

        CdrAuditMetadata auditMetadata = cdrAuditMapper.toAuditMetadata(event, result, now);
        Map<String, Object> updatedReport = new LinkedHashMap<>(document.getScanReport());
        updatedReport.put("stage", "RELEASED");
        updatedReport.put("cdr", objectMapper.convertValue(auditMetadata, new TypeReference<>() {}));

        String quarantineKeyToDelete = event.getQuarantineKey();
        document.setStatus(DocumentStatus.RELEASED);
        document.setQuarantineKey(null);
        document.setCleanKey(cleanKey);
        document.setScanReport(updatedReport);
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

    private DocumentScannedEvent deserializeEvent(byte[] rawBytes) {
        try {
            return DocumentScannedEvent.parseFrom(rawBytes);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException("Malformed DocumentScannedEvent Protobuf", e);
        }
    }
}