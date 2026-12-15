package com.sandbox.gateway.service;

import com.sandbox.gateway.entity.UserEntity;
import com.sandbox.gateway.mapper.UserMapper;
import com.sandbox.gateway.model.UserCreateRequest;
import com.sandbox.gateway.model.UserResponse;
import com.sandbox.gateway.model.UserRole;
import com.sandbox.gateway.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final UserMapper userMapper;

    @Transactional
    public UserResponse createUser(UserCreateRequest request) {
        if (request.username() == null || request.username().isBlank()
                || request.email() == null || request.email().isBlank()
                || request.password() == null || request.password().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Username, email and password are required");
        }
        if (userRepository.existsByUsernameOrEmail(request.username(), request.email())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "User with this username or email already exists");
        }

        UserRole role = request.role() != null ? request.role() : UserRole.USER;
        UserCreateRequest normalized = new UserCreateRequest(request.username(), request.email(), request.password(), role);
        String passwordHash = "$sha256$" + hashPassword(request.password());

        UserEntity entity = userMapper.toEntity(normalized, UUID.randomUUID(), passwordHash, Instant.now());
        userRepository.save(entity);
        return userMapper.toResponse(entity);
    }

    @Transactional(readOnly = true)
    public List<UserResponse> getAllUsers() {
        return userRepository.findAll()
                .stream()
                .map(userMapper::toResponse)
                .toList();
    }

    private String hashPassword(String rawPassword) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawPassword.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }
}