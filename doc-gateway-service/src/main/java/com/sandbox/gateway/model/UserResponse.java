package com.sandbox.gateway.model;

import java.time.Instant;
import java.util.UUID;

public record UserResponse(
        UUID id,
        String username,
        String email,
        UserRole role,
        Instant createdAt
) {
}