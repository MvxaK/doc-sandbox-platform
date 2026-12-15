package com.sandbox.gateway.mapper;

import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.DocumentStatus;
import com.sandbox.gateway.model.DocumentUploadResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface DocumentMapper {

    @Mapping(target = "uploadedBy", source = "entity.uploadedBy.id")
    @Mapping(target = "deduplicated", source = "deduplicated")
    DocumentUploadResponse toUploadResponse(DocumentEntity entity, boolean deduplicated);

    @Mapping(target = "uploadedBy", source = "uploadedBy.id")
    @Mapping(target = "uploadedByUsername", source = "uploadedBy.username")
    @Mapping(target = "downloadable", expression = "java(isDownloadable(entity))")
    @Mapping(target = "deduplicated", expression = "java(isDeduplicated(entity))")
    DocumentResponse toResponse(DocumentEntity entity);

    default boolean isDownloadable(DocumentEntity entity) {
        return entity.getStatus() == DocumentStatus.RELEASED && entity.getCleanKey() != null;
    }

    default boolean isDeduplicated(DocumentEntity entity) {
        return Boolean.TRUE.equals(entity.getScanReport().get("deduplicated"));
    }

}