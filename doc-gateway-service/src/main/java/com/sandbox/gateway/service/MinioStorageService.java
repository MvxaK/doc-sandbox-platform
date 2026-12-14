package com.sandbox.gateway.service;

import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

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
            minioClient.putObject(
                    PutObjectArgs.builder()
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
            return minioClient.getObject(
                    GetObjectArgs.builder()
                            .bucket(cleanBucket)
                            .object(objectKey)
                            .build()
            );
        } catch (Exception e) {
            throw new IllegalStateException("Failed to download clean file from storage", e);
        }
    }
}