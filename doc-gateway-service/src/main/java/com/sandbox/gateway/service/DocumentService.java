package com.sandbox.gateway.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sandbox.gateway.entity.AuditLogEntity;
import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.entity.OutboxEventEntity;
import com.sandbox.gateway.entity.UserEntity;
import com.sandbox.gateway.event.DocumentUploadedEvent;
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
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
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

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentService {

    private static final List<DocumentStatus> CACHEABLE_STATUSES =
            List.of(DocumentStatus.RELEASED, DocumentStatus.BLOCKED);

    private final DocumentRepository documentRepository;
    private final UserRepository userRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final AuditLogRepository auditLogRepository;
    private final MinioStorageService minioStorageService;
    private final DocumentMapper documentMapper;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    @Value("${app.kafka.topics.uploaded}")
    private String uploadedTopic;

    @Value("${app.upload.max-batch-size:25}")
    private int maxBatchSize;

    @Transactional
    public DocumentUploadResponse uploadDocument(MultipartFile file, UUID userId, boolean bypassCache) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uploaded file must not be empty");
        }
        UserEntity user = resolveAndAuthorizeUser(userId, bypassCache);
        return processSingleFile(file, user, bypassCache);
    }

    @Transactional
    public BatchUploadResponse uploadBatch(List<MultipartFile> files, UUID userId, boolean bypassCache) {
        if (files == null || files.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one file must be provided");
        }
        if (files.size() > maxBatchSize) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Batch size exceeds maximum allowed limit of " + maxBatchSize
            );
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
            DocumentUploadResponse response = processSingleFile(file, user, bypassCache);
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

    private DocumentUploadResponse processSingleFile(MultipartFile file, UserEntity user, boolean bypassCache) {
        byte[] bytes = extractBytes(file);
        String sha256 = calculateSha256(bytes);
        UUID docId = UUID.randomUUID();
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unnamed.bin";
        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
        Instant now = Instant.now();

        if (!bypassCache) {
            Optional<DocumentEntity> cachedOpt =
                    documentRepository.findFirstBySha256HashAndStatusInOrderByCreatedAtDesc(sha256, CACHEABLE_STATUSES);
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
                        .scanReport(cachedReport)
                        .createdAt(now)
                        .updatedAt(now)
                        .build();

                documentRepository.save(deduplicatedEntity);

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

        DocumentEntity entity = DocumentEntity.builder()
                .id(docId)
                .uploadedBy(user)
                .originalFilename(originalFilename)
                .contentType(contentType)
                .fileSize(bytes.length)
                .sha256Hash(sha256)
                .status(DocumentStatus.QUARANTINED)
                .quarantineKey(quarantineKey)
                .scanReport(Map.of("stage", "QUARANTINED", "deduplicated", false))
                .createdAt(now)
                .updatedAt(now)
                .build();

        documentRepository.save(entity);

        DocumentUploadedEvent event = new DocumentUploadedEvent(
                UUID.randomUUID(),
                docId,
                originalFilename,
                contentType,
                bytes.length,
                sha256,
                quarantineKey,
                now
        );

        outboxEventRepository.save(OutboxEventEntity.builder()
                .id(event.eventId())
                .aggregateType("DOCUMENT")
                .aggregateId(docId)
                .topic(uploadedTopic)
                .payload(serializeEvent(event))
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

    @Transactional(readOnly = true)
    public Map<String, Object> checkReadReplicaNode() {
        Boolean inRecovery = jdbcTemplate.queryForObject("SELECT pg_is_in_recovery()", Boolean.class);
        Integer port = jdbcTemplate.queryForObject("SELECT inet_server_port()", Integer.class);
        String addr = jdbcTemplate.queryForObject("SELECT inet_server_addr()::text", String.class);
        return Map.of(
                "isReplica", Boolean.TRUE.equals(inRecovery),
                "serverAddress", addr != null ? addr : "unknown",
                "internalPort", port != null ? port : 0
        );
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

    private String serializeEvent(DocumentUploadedEvent event) {
        try {
            return objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize event", e);
        }
    }
}