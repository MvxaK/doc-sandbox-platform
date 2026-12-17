package com.sandbox.gateway.repository;

import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.DocumentStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<DocumentEntity, UUID> {

    @EntityGraph(attributePaths = "uploadedBy")
    Optional<DocumentEntity> findWithUserById(UUID id);

    @EntityGraph(attributePaths = "uploadedBy")
    List<DocumentEntity> findTop20ByOrderByCreatedAtDesc();

    Optional<DocumentEntity> findFirstBySha256HashAndStatusInOrderByCreatedAtDesc(String sha256Hash, Collection<DocumentStatus> statuses);

    @Query(
            value = "SELECT * FROM documents WHERE scan_report @> CAST(:jsonFilter AS jsonb) ORDER BY created_at DESC LIMIT 50",
            nativeQuery = true
    )
    List<DocumentEntity> findByScanReportContainment(@Param("jsonFilter") String jsonFilter);

    long countByCleanKeyAndStatusNot(String cleanKey, DocumentStatus status);

    List<DocumentEntity> findByQuarantineKeyIsNotNullAndCreatedAtBefore(Instant threshold);

    @EntityGraph(attributePaths = "uploadedBy")
    Optional<DocumentEntity> findByUploadedByIdAndIdempotencyKey(UUID uploadedById, UUID idempotencyKey);

}