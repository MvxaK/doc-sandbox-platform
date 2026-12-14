package com.sandbox.scanner.service;

import io.minio.GetObjectArgs;
import io.minio.MinioClient;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.InputStream;

@Service
@RequiredArgsConstructor
public class MinioQuarantineReaderService {

    private final MinioClient minioClient;

    @Value("${app.minio.quarantine-bucket}")
    private String quarantineBucket;

    public byte[] readQuarantinedBytes(String objectKey) {
        try (InputStream stream = minioClient.getObject(
                GetObjectArgs.builder()
                        .bucket(quarantineBucket)
                        .object(objectKey)
                        .build()
        )) {
            return stream.readAllBytes();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to read quarantined file: " + objectKey, e);
        }
    }

}