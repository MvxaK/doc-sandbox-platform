package com.sandbox.gateway.service;

import com.sandbox.events.proto.DocumentUploadedEvent;
import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.entity.OutboxEventEntity;
import com.sandbox.gateway.entity.UserEntity;
import com.sandbox.gateway.mapper.DocumentEventMapper;
import com.sandbox.gateway.mapper.DocumentMapper;
import com.sandbox.gateway.model.BatchUploadResponse;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.DocumentStatus;
import com.sandbox.gateway.model.DocumentUploadResponse;
import com.sandbox.gateway.model.UserRole;
import com.sandbox.gateway.repository.AuditLogRepository;
import com.sandbox.gateway.repository.DocumentRepository;
import com.sandbox.gateway.repository.OutboxEventRepository;
import com.sandbox.gateway.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {

    private static final List<DocumentStatus> CACHEABLE_STATUSES = List.of(DocumentStatus.RELEASED, DocumentStatus.BLOCKED);
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 128;

    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final AuditLogRepository auditLogRepository;
    private final MinioStorageService minioStorageService;
    private final DocumentMapper documentMapper;
    private final DocumentEventMapper documentEventMapper;
    private final TransactionTemplate transactionTemplate;

    @Value("${app.kafka.topics.uploaded}")
    private String uploadedTopic;

    @Value("${app.upload.max-batch-size:25}")
    private int maxBatchSize;

    public DocumentUploadResponse uploadDocument(MultipartFile file, UUID userId, boolean bypassCache, UUID idempotencyKey) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uploaded file must not be empty");
        }
        byte[] bytes = extractBytes(file);
        String sha256 = calculateSha256(bytes);
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unnamed.bin";
        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
        AtomicReference<String> uploadedQuarantineKey = new AtomicReference<>();

        try {
            return transactionTemplate.execute(status -> {
                UserEntity user = resolveAndAuthorizeUser(userId, bypassCache);
                if (idempotencyKey != null) {
                    Optional<DocumentEntity> existingOpt =
                            documentRepository.findByUploadedByIdAndIdempotencyKey(userId, idempotencyKey);
                    if (existingOpt.isPresent()) {
                        return resolveIdempotentReplay(existingOpt.get(), sha256, idempotencyKey);
                    }
                }
                return persistSingleFile(bytes, sha256, originalFilename, contentType, user, bypassCache, idempotencyKey, uploadedQuarantineKey);
            });
        } catch (DataIntegrityViolationException e) {
            if (idempotencyKey == null) {
                throw e;
            }
            if (uploadedQuarantineKey.get() != null) {
                minioStorageService.removeQuarantineFile(uploadedQuarantineKey.get());
            }
            return transactionTemplate.execute(status -> {
                DocumentEntity existing = documentRepository.findByUploadedByIdAndIdempotencyKey(userId, idempotencyKey)
                        .orElseThrow(() -> e);
                return resolveIdempotentReplay(existing, sha256, idempotencyKey);
            });
        }
    }

    private DocumentUploadResponse resolveIdempotentReplay(DocumentEntity existing, String sha256, UUID idempotencyKey) {
        if (!existing.getSha256Hash().equals(sha256)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key was already used with a different file");
        }
        boolean deduplicated = existing.getScanReport() != null && Boolean.TRUE.equals(existing.getScanReport().get("deduplicated"));
        log.info("Idempotent replay for user={} key={} -> returning existing document {}", existing.getUploadedBy().getId(), idempotencyKey, existing.getId());

        return documentMapper.toUploadResponse(existing, deduplicated);
    }

    @Transactional
    public BatchUploadResponse uploadBatch(List<MultipartFile> files, UUID userId, boolean bypassCache) {
        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one file must be provided");
        }
        if (files.size() > maxBatchSize) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Batch size exceeds maximum allowed limit of " + maxBatchSize);
        }
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Batch contains an empty file");
            }
        }

        UserEntity user = resolveAndAuthorizeUser(userId, bypassCache);
        List<DocumentUploadResponse> items = new ArrayList<>(files.size());
        int deduplicatedCount = 0;

        for (MultipartFile file : files) {
            byte[] bytes = extractBytes(file);
            String sha256 = calculateSha256(bytes);
            String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unnamed.bin";
            String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";

            DocumentUploadResponse response = persistSingleFile(
                    bytes, sha256, originalFilename, contentType, user, bypassCache, null, null
            );
            if (response.deduplicated()) {
                deduplicatedCount++;
            }
            items.add(response);
        }

        int queuedCount = items.size() - deduplicatedCount;
        log.info("Processed batch of {} files for user {} (deduplicated={}, queued={})",
                items.size(), user.getUsername(), deduplicatedCount, queuedCount);

        return documentMapper.toBatchUploadResponse(items, deduplicatedCount, queuedCount);
    }

    private UserEntity resolveAndAuthorizeUser(UUID userId, boolean bypassCache) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + userId));

        if (bypassCache && user.getRole() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only ADMIN role can bypass SHA-256 fast-path cache");
        }

        return user;
    }

    private DocumentUploadResponse persistSingleFile(
            byte[] bytes,
            String sha256,
            String originalFilename,
            String contentType,
            UserEntity user,
            boolean bypassCache,
            UUID idempotencyKey,
            AtomicReference<String> uploadedQuarantineKey
    ) {
        UUID docId = UUID.randomUUID();
        Instant now = Instant.now();

        if (!bypassCache) {
            Optional<DocumentEntity> cachedOpt = documentRepository.findFirstBySha256HashAndStatusInOrderByCreatedAtDesc(sha256, CACHEABLE_STATUSES);

            if (cachedOpt.isPresent()) {
                DocumentEntity cached = cachedOpt.get();
                Map<String, Object> cachedReport = new LinkedHashMap<>(cached.getScanReport());
                cachedReport.put("deduplicated", true);
                cachedReport.put("cachedFromDocumentId", cached.getId().toString());

                DocumentEntity deduplicatedEntity = DocumentEntity.builder()
                        .id(docId)
                        .uploadedBy(user)
                        .originalFilename(originalFilename)
                        .contentType(contentType)
                        .fileSize(bytes.length)
                        .sha256Hash(sha256)
                        .status(cached.getStatus())
                        .quarantineKey(null)
                        .cleanKey(cached.getCleanKey())
                        .idempotencyKey(idempotencyKey)
                        .scanReport(cachedReport)
                        .createdAt(now)
                        .updatedAt(now)
                        .build();

                documentRepository.saveAndFlush(deduplicatedEntity);

                auditLogRepository.save(AuditLogEntity.builder()
                        .id(UUID.randomUUID())
                        .documentId(docId)
                        .serviceName("doc-gateway-service")
                        .action("FAST_PATH_CACHE_HIT")
                        .details(Map.of(
                                "sha256", sha256,
                                "sourceDocumentId", cached.getId().toString(),
                                "resolvedStatus", cached.getStatus().name(),
                                "uploadedBy", user.getUsername()
                        ))
                        .createdAt(now)
                        .build());

                return documentMapper.toUploadResponse(deduplicatedEntity, true);
            }
        }

        String quarantineKey = docId + "/" + originalFilename;
        minioStorageService.putQuarantineFile(quarantineKey, bytes, contentType);
        if (uploadedQuarantineKey != null) {
            uploadedQuarantineKey.set(quarantineKey);
        }

        DocumentEntity entity = DocumentEntity.builder()
                .id(docId)
                .uploadedBy(user)
                .originalFilename(originalFilename)
                .contentType(contentType)
                .fileSize(bytes.length)
                .sha256Hash(sha256)
                .status(DocumentStatus.QUARANTINED)
                .quarantineKey(quarantineKey)
                .idempotencyKey(idempotencyKey)
                .scanReport(Map.of("stage", "QUARANTINED", "deduplicated", false))
                .createdAt(now)
                .updatedAt(now)
                .build();

        documentRepository.saveAndFlush(entity);

        UUID eventId = UUID.randomUUID();
        DocumentUploadedEvent event = documentEventMapper.toUploadedEvent(entity, eventId, now);

        outboxEventRepository.save(OutboxEventEntity.builder()
                .id(eventId)
                .aggregateType("DOCUMENT")
                .aggregateId(docId)
                .topic(uploadedTopic)
                .payload(event.toByteArray())
                .published(false)
                .createdAt(now)
                .build());

        return documentMapper.toUploadResponse(entity, false);
    }

    @Transactional(readOnly = true)
    public DocumentResponse getDocument(UUID id) {
        DocumentEntity entity = documentRepository.findWithUserById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        return documentMapper.toResponse(entity);
    }

    @Transactional(readOnly = true)
    public List<DocumentResponse> getRecentDocuments() {
        return documentRepository.findTop20ByOrderByCreatedAtDesc()
                .stream()
                .map(documentMapper::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public DocumentEntity getDownloadableEntity(UUID id) {
        DocumentEntity entity = documentRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));
        if (entity.getStatus() != DocumentStatus.RELEASED || entity.getCleanKey() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Document is not released yet: " + entity.getStatus());
        }
        return entity;
    }

    @Transactional
    public void deleteDocument(UUID documentId, UUID userId) {
        UserEntity user = userRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "User not found: " + userId));

        DocumentEntity entity = documentRepository.findWithUserById(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Document not found"));

        if (entity.getStatus() == DocumentStatus.DELETED) {
            return;
        }

        boolean isOwner = entity.getUploadedBy().getId().equals(userId);
        if (!isOwner && user.getRole() != UserRole.ADMIN) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only document owner or ADMIN can delete this document");
        }

        if (entity.getStatus() == DocumentStatus.SCANNING) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Document is currently being scanned; try again shortly");
        }

        String quarantineKeyToDelete = entity.getQuarantineKey();
        String cleanKeyToDelete = entity.getCleanKey();
        DocumentStatus previousStatus = entity.getStatus();
        Instant now = Instant.now();

        entity.setStatus(DocumentStatus.DELETED);
        entity.setQuarantineKey(null);
        entity.setCleanKey(null);
        entity.setUpdatedAt(now);
        documentRepository.saveAndFlush(entity);

        boolean shouldDeleteCleanFile = cleanKeyToDelete != null && documentRepository.countByCleanKeyAndStatusNot(cleanKeyToDelete, DocumentStatus.DELETED) == 0;

        auditLogRepository.save(AuditLogEntity.builder()
                .id(UUID.randomUUID())
                .documentId(documentId)
                .serviceName("doc-gateway-service")
                .action("DOCUMENT_DELETED")
                .details(Map.of(
                        "deletedBy", user.getUsername(),
                        "previousStatus", previousStatus.name(),
                        "physicalCleanFileDeleted", shouldDeleteCleanFile
                ))
                .createdAt(now)
                .build());

        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                if (quarantineKeyToDelete != null) {
                    minioStorageService.removeQuarantineFile(quarantineKeyToDelete);
                }
                if (shouldDeleteCleanFile) {
                    minioStorageService.removeCleanFile(cleanKeyToDelete);
                }
            }
        });

        log.info("Deleted document {} by user {} (previousStatus={})", documentId, user.getUsername(), previousStatus);
    }

    public InputStream openCleanStream(String cleanKey) {
        return minioStorageService.getCleanFile(cleanKey);
    }

    private byte[] extractBytes(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unable to read uploaded file", e);
        }
    }

    private String calculateSha256(byte[] content) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}