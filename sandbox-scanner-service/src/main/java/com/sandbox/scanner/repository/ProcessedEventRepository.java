package com.sandbox.scanner.repository;

import com.sandbox.scanner.entity.ProcessedEventEntity;
import com.sandbox.scanner.entity.ProcessedEventId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEventEntity, ProcessedEventId> {
}