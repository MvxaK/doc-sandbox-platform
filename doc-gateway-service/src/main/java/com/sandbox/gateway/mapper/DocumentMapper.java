package com.sandbox.gateway.mapper;

import com.sandbox.gateway.entity.DocumentEntity;
import com.sandbox.gateway.model.DocumentResponse;
import com.sandbox.gateway.model.DocumentStatus;
import com.sandbox.gateway.model.DocumentUploadResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface DocumentMapper {

    DocumentUploadResponse toUploadResponse(DocumentEntity entity);

    @Mapping(target = "downloadable", expression = "java(isDownloadable(entity))")
    DocumentResponse toResponse(DocumentEntity entity);

    default boolean isDownloadable(DocumentEntity entity) {
        return entity.getStatus() == DocumentStatus.RELEASED && entity.getCleanKey() != null;
    }
}