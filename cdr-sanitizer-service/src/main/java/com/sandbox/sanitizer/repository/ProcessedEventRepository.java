package com.sandbox.sanitizer.repository;

import com.sandbox.sanitizer.entity.ProcessedEventEntity;
import com.sandbox.sanitizer.entity.ProcessedEventId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ProcessedEventRepository extends JpaRepository<ProcessedEventEntity, ProcessedEventId> {
}