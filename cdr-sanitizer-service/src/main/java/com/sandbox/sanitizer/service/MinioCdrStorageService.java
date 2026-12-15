package com.sandbox.sanitizer.service;

import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import io.minio.RemoveObjectArgs;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

@Slf4j
@Service
@RequiredArgsConstructor
public class MinioCdrStorageService {

    private final MinioClient minioClient;

    @Value("${app.minio.quarantine-bucket}")
    private String quarantineBucket;

    @Value("${app.minio.clean-bucket}")
    private String cleanBucket;

    public byte[] readQuarantineFile(String objectKey) {
        try (InputStream stream = minioClient.getObject(
                GetObjectArgs.builder()
                        .bucket(quarantineBucket)
                        .object(objectKey)
                        .build()
        )) {
            return stream.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read quarantine object: " + objectKey, e);
        }
    }

    public void writeCleanFile(String objectKey, byte[] content, String contentType) {
        try (InputStream stream = new ByteArrayInputStream(content)) {
            minioClient.putObject(
                    PutObjectArgs.builder()
                            .bucket(cleanBucket)
                            .object(objectKey)
                            .stream(stream, content.length, -1)
                            .contentType(contentType)
                            .build()
            );
        } catch (Exception e) {
            throw new IllegalStateException("Failed to write clean object: " + objectKey, e);
        }
    }

    public void removeQuarantineFile(String objectKey) {
        if (objectKey == null) {
            return;
        }
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(quarantineBucket)
                    .object(objectKey)
                    .build()
            );
        } catch (Exception e) {
            log.warn("Failed to delete quarantine object {}: {}", objectKey, e.getMessage());
        }
    }
}