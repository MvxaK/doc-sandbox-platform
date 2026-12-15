package com.sandbox.gateway.model;

public record UserCreateRequest(
        String username,
        String email,
        String password,
        UserRole role
) {
}