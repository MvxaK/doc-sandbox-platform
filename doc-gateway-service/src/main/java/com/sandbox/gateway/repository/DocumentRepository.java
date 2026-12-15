package com.sandbox.gateway.repository;

import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.DocumentStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<DocumentEntity, UUID> {

    @EntityGraph(attributePaths = "uploadedBy")
    Optional<DocumentEntity> findWithUserById(UUID id);

    @EntityGraph(attributePaths = "uploadedBy")
    List<DocumentEntity> findTop20ByOrderByCreatedAtDesc();

    Optional<DocumentEntity> findFirstBySha256HashAndStatusInOrderByCreatedAtDesc(
            String sha256Hash,
            Collection<DocumentStatus> statuses
    );
}