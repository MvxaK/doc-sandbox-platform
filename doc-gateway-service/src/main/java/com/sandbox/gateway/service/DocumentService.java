package com.sandbox.gateway.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.entity.OutboxEventEntity;
import com.sandbox.gateway.event.DocumentUploadedEvent;
import com.sandbox.gateway.mapper.DocumentMapper;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.DocumentStatus;
import com.sandbox.gateway.model.DocumentUploadResponse;
import com.sandbox.gateway.repository.DocumentRepository;
import com.sandbox.gateway.repository.OutboxEventRepository;
import lombok.RequiredArgsConstructor;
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
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DocumentService {

    private final DocumentRepository documentRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final MinioStorageService minioStorageService;
    private final DocumentMapper documentMapper;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    @Value("${app.kafka.topics.uploaded}")
    private String uploadedTopic;

    @Transactional
    public DocumentUploadResponse uploadDocument(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Uploaded file must not be empty");
        }

        byte[] bytes = extractBytes(file);
        String sha256 = calculateSha256(bytes);
        UUID docId = UUID.randomUUID();
        String originalFilename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "unnamed.bin";
        String contentType = file.getContentType() != null ? file.getContentType() : "application/octet-stream";
        String quarantineKey = docId + "/" + originalFilename;
        Instant now = Instant.now();

        minioStorageService.putQuarantineFile(quarantineKey, bytes, contentType);

        DocumentEntity entity = DocumentEntity.builder()
                .id(docId)
                .originalFilename(originalFilename)
                .contentType(contentType)
                .fileSize(bytes.length)
                .sha256Hash(sha256)
                .status(DocumentStatus.QUARANTINED)
                .quarantineKey(quarantineKey)
                .scanReport(Map.of("stage", "QUARANTINED"))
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

        OutboxEventEntity outboxEvent = OutboxEventEntity.builder()
                .id(event.eventId())
                .aggregateType("DOCUMENT")
                .aggregateId(docId)
                .topic(uploadedTopic)
                .payload(serializeEvent(event))
                .published(false)
                .createdAt(now)
                .build();

        outboxEventRepository.save(outboxEvent);

        return documentMapper.toUploadResponse(entity);
    }

    @Transactional(readOnly = true)
    public DocumentResponse getDocument(UUID id) {
        DocumentEntity entity = documentRepository.findById(id)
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