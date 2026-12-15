package com.sandbox.gateway.repository;

import com.sandbox.gateway.entity.UserEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface UserRepository extends JpaRepository<UserEntity, UUID> {
    boolean existsByUsernameOrEmail(String username, String email);
}