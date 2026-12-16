package com.sandbox.gateway.service;

import io.minio.*;
import io.minio.messages.Item;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.time.Instant;

@Slf4j
@Service
@RequiredArgsConstructor
public class MinioStorageService {

    private final MinioClient minioClient;

    @Value("${app.minio.quarantine-bucket}")
    private String quarantineBucket;

    @Value("${app.minio.clean-bucket}")
    private String cleanBucket;

    public void putQuarantineFile(String objectKey, byte[] content, String contentType) {
        try (InputStream stream = new ByteArrayInputStream(content)) {
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(quarantineBucket)
                    .object(objectKey)
                    .stream(stream, content.length, -1)
                    .contentType(contentType)
                    .build()
            );
        } catch (Exception e) {
            throw new IllegalStateException("Failed to upload file to quarantine storage", e);
        }
    }

    public InputStream getCleanFile(String objectKey) {
        try {
            return minioClient.getObject(GetObjectArgs.builder()
                    .bucket(cleanBucket)
                    .object(objectKey)
                    .build()
            );
        } catch (Exception e) {
            throw new IllegalStateException("Failed to download clean file from storage", e);
        }
    }

    public void removeQuarantineFile(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(quarantineBucket)
                    .object(objectKey)
                    .build()
            );
        } catch (Exception e) {
            log.error("Failed to remove quarantine object {}", objectKey, e);
        }
    }

    public void removeCleanFile(String objectKey) {
        if (objectKey == null || objectKey.isBlank()) {
            return;
        }
        try {
            minioClient.removeObject(RemoveObjectArgs.builder()
                    .bucket(cleanBucket)
                    .object(objectKey)
                    .build()
            );
        } catch (Exception e) {
            log.error("Failed to remove clean object {}", objectKey, e);
        }
    }

    public int purgeExpiredQuarantineObjects(Instant olderThan) {
        int removedCount = 0;
        try {
            Iterable<Result<Item>> results = minioClient.listObjects(ListObjectsArgs.builder()
                    .bucket(quarantineBucket)
                    .recursive(true)
                    .build()
            );

            for (Result<Item> result : results) {
                Item item = result.get();
                if (!item.isDir() && item.lastModified().toInstant().isBefore(olderThan)) {
                    removeQuarantineFile(item.objectName());
                    removedCount++;
                }
            }
        } catch (Exception e) {
            log.error("Failed to sweep expired objects in quarantine bucket", e);
        }

        return removedCount;
    }
}