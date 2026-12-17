package com.sandbox.gateway.controller;

import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.BatchUploadResponse;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.DocumentUploadResponse;
import com.sandbox.gateway.service.DocumentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/documents")
@RequiredArgsConstructor
@Tag(name = "Document Sandbox Gateway")
public class DocumentController {
    private static final String DEFAULT_USER_ID = "22222222-2222-2222-2222-222222222222";

    private final DocumentService documentService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a document with per-user idempotency key and SHA-256 fast-path deduplication")
    public ResponseEntity<DocumentUploadResponse> upload(
            @RequestPart("file") MultipartFile file,
            @Parameter(description = "User UUID") @RequestHeader(value = "X-User-Id", defaultValue = DEFAULT_USER_ID) UUID userId,
            @Parameter(description = "Force full sandbox rescan bypassing SHA-256 cache (ADMIN role only)") @RequestParam(value = "bypassCache", defaultValue = "false") boolean bypassCache,
            @Parameter(description = "Optional client UUID to make retries idempotent per user") @RequestHeader(value = "Idempotency-Key", required = false) UUID idempotencyKey) {
        DocumentUploadResponse response = documentService.uploadDocument(file, userId, bypassCache, idempotencyKey);
        HttpStatus status = response.deduplicated() ? HttpStatus.OK : HttpStatus.ACCEPTED;

        return ResponseEntity.status(status).body(response);
    }

    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a batch of documents atomically with SHA-256 deduplication")
    public ResponseEntity<BatchUploadResponse> uploadBatch(
            @RequestPart("files") List<MultipartFile> files,
            @Parameter(description = "User UUID") @RequestHeader(value = "X-User-Id", defaultValue = DEFAULT_USER_ID) UUID userId,
            @Parameter(description = "Force full sandbox rescan bypassing SHA-256 cache (ADMIN role only)") @RequestParam(value = "bypassCache", defaultValue = "false") boolean bypassCache) {
        BatchUploadResponse response = documentService.uploadBatch(files, userId, bypassCache);
        HttpStatus status = response.queuedForScanCount() == 0 ? HttpStatus.OK : HttpStatus.ACCEPTED;

        return ResponseEntity.status(status).body(response);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get document status and sandbox scan report")
    public DocumentResponse getById(@PathVariable UUID id) {
        return documentService.getDocument(id);
    }

    @GetMapping
    @Operation(summary = "List recent documents")
    public List<DocumentResponse> listRecent() {
        return documentService.getRecentDocuments();
    }

    @GetMapping("/{id}/download")
    @Operation(summary = "Download sanitized clean document")
    public ResponseEntity<InputStreamResource> downloadClean(@PathVariable UUID id) {
        DocumentEntity entity = documentService.getDownloadableEntity(id);
        InputStreamResource resource = new InputStreamResource(documentService.openCleanStream(entity.getCleanKey()));

        ContentDisposition disposition = ContentDisposition.attachment()
                .filename("clean_" + entity.getOriginalFilename(), StandardCharsets.UTF_8)
                .build();

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .contentType(MediaType.parseMediaType(entity.getContentType()))
                .body(resource);
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Soft-delete document and purge MinIO artifacts")
    public ResponseEntity<Void> deleteDocument(
            @PathVariable UUID id,
            @Parameter(description = "User UUID (owner or ADMIN)") @RequestHeader(value = "X-User-Id", defaultValue = DEFAULT_USER_ID) UUID userId) {
        documentService.deleteDocument(id, userId);

        return ResponseEntity.noContent().build();
    }
}