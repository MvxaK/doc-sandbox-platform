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
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/documents")
@RequiredArgsConstructor
@Tag(name = "Document Sandbox Gateway")
public class DocumentController {

    private final DocumentService documentService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a document with SHA-256 fast-path deduplication")
    public ResponseEntity<DocumentUploadResponse> upload(
            @RequestPart("file") MultipartFile file,
            @Parameter(description = "User UUID")
            @RequestHeader(value = "X-User-Id", defaultValue = "22222222-2222-2222-2222-222222222222") UUID userId,
            @Parameter(description = "Force full sandbox rescan bypassing SHA-256 cache (ADMIN role only)")
            @RequestParam(value = "bypassCache", defaultValue = "false") boolean bypassCache) {
        DocumentUploadResponse response = documentService.uploadDocument(file, userId, bypassCache);
        HttpStatus status = response.deduplicated() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(response);
    }

    @PostMapping(value = "/batch", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Upload a batch of documents atomically with SHA-256 deduplication")
    public ResponseEntity<BatchUploadResponse> uploadBatch(
            @RequestPart("files") List<MultipartFile> files,
            @Parameter(description = "User UUID")
            @RequestHeader(value = "X-User-Id", defaultValue = "22222222-2222-2222-2222-222222222222") UUID userId,
            @Parameter(description = "Force full sandbox rescan bypassing SHA-256 cache (ADMIN role only)")
            @RequestParam(value = "bypassCache", defaultValue = "false") boolean bypassCache) {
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
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"clean_" + entity.getOriginalFilename() + "\"")
                .contentType(MediaType.parseMediaType(entity.getContentType()))
                .body(resource);
    }

    @GetMapping("/cluster-routing-check")
    @Operation(summary = "Verify read routing to PostgreSQL replicas")
    public Map<String, Object> checkRouting() {
        return documentService.checkReadReplicaNode();
    }
}