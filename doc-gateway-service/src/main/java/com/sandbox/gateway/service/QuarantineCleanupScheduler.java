package com.sandbox.gateway.service;

import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.DocumentStatus;
import com.sandbox.gateway.repository.AuditLogRepository;
import com.sandbox.gateway.repository.DocumentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class QuarantineCleanupScheduler {

    private final DocumentRepository documentRepository;
    private final AuditLogRepository auditLogRepository;
    private final MinioStorageService minioStorageService;

    @Value("${app.quarantine.retention-days}")
    private long retentionDays;

    @Scheduled(cron = "${app.quarantine.cleanup-cron}")
    @Transactional
    public void cleanupExpiredQuarantine() {
        Instant now = Instant.now();
        Instant threshold = now.minus(retentionDays, ChronoUnit.DAYS);

        List<DocumentEntity> expiredDocs = documentRepository.findByQuarantineKeyIsNotNullAndCreatedAtBefore(threshold);
        for (DocumentEntity doc : expiredDocs) {
            String key = doc.getQuarantineKey();
            minioStorageService.removeQuarantineFile(key);

            doc.setQuarantineKey(null);
            if (doc.getStatus() == DocumentStatus.QUARANTINED || doc.getStatus() == DocumentStatus.SCANNING) {
                doc.setStatus(DocumentStatus.DELETED);
            }
            doc.setUpdatedAt(now);
            documentRepository.save(doc);

            auditLogRepository.save(AuditLogEntity.builder()
                    .id(UUID.randomUUID())
                    .documentId(doc.getId())
                    .serviceName("doc-gateway-service")
                    .action("QUARANTINE_TTL_EXPIRED")
                    .details(Map.of(
                            "retentionDays", retentionDays,
                            "removedKey", key
                    ))
                    .createdAt(now)
                    .build());
        }

        int orphanedRemoved = minioStorageService.purgeExpiredQuarantineObjects(threshold);

        if (!expiredDocs.isEmpty() || orphanedRemoved > 0) {
            log.info("Quarantine TTL cleanup finished: expiredDbRecords={}, orphanedMinioObjects={}", expiredDocs.size(), orphanedRemoved);
        }
    }
}