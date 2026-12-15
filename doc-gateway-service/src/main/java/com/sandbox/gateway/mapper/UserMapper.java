package com.sandbox.gateway.mapper;

import com.sandbox.gateway.entity.UserEntity;
import com.sandbox.gateway.model.UserCreateRequest;
import com.sandbox.gateway.model.UserResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;
import java.util.UUID;

@Mapper(componentModel = "spring")
public interface UserMapper {

    UserResponse toResponse(UserEntity entity);

    @Mapping(target = "id", source = "id")
    @Mapping(target = "username", source = "request.username")
    @Mapping(target = "email", source = "request.email")
    @Mapping(target = "passwordHash", source = "passwordHash")
    @Mapping(target = "role", source = "request.role")
    @Mapping(target = "createdAt", source = "createdAt")
    UserEntity toEntity(UserCreateRequest request, UUID id, String passwordHash, Instant createdAt);

}