package com.alibaba.cloud.ai.dataagent.max.auth;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_.-]{3,64}");
    private static final Set<String> ROLES = Set.of("ADMIN", "ANALYST", "VIEWER", "DATA_ENGINEER", "DATA_STEWARD");

    private final AuthRepository repository;
    private final PasswordEncoder passwordEncoder;

    UserService(AuthRepository repository, PasswordEncoder passwordEncoder) {
        this.repository = repository;
        this.passwordEncoder = passwordEncoder;
    }

    public List<UserView> listUsers() {
        return repository.findAll().stream().map(UserService::toView).toList();
    }

    public UserView createUser(CreateUserCommand command) {
        String username = requireText(command.username(), "username", 64);
        if (!USERNAME.matcher(username).matches()) {
            throw AuthException.badRequest("username must be 3-64 letters, digits, dots, underscores or hyphens");
        }
        String displayName = requireText(command.displayName(), "displayName", 100);
        String password = validatePassword(command.password());
        String role = normalizeRole(command.role());
        String regionScope = normalizeRegionScope(command.regionScope());
        try {
            return toView(repository.insert(username, displayName, passwordEncoder.encode(password), role, regionScope,
                    command.enabled() == null || command.enabled()));
        }
        catch (DuplicateKeyException exception) {
            throw AuthException.conflict("Username already exists");
        }
    }

    @Transactional
    public UserView updateUser(long id, UpdateUserCommand command) {
        AuthRepository.UserRecord existing = repository.findById(id)
                .orElseThrow(() -> AuthException.notFound("User not found"));
        String displayName = command.displayName() == null ? existing.displayName()
                : requireText(command.displayName(), "displayName", 100);
        String role = command.role() == null ? existing.role() : normalizeRole(command.role());
        String regionScope = command.regionScope() == null ? existing.regionScope()
                : normalizeRegionScope(command.regionScope());
        String passwordHash = existing.passwordHash();
        if (command.password() != null) {
            passwordHash = passwordEncoder.encode(validatePassword(command.password()));
        }
        boolean enabled = command.enabled() == null ? existing.enabled() : command.enabled();
        repository.update(id, displayName, passwordHash, role, regionScope, enabled);
        if (!enabled || command.password() != null) {
            repository.deleteSessionsForUser(id);
        }
        return toView(repository.findById(id).orElseThrow());
    }

    @Transactional
    public void deleteUser(long id, CurrentUser currentUser) {
        AuthRepository.UserRecord existing = repository.findById(id)
                .orElseThrow(() -> AuthException.notFound("User not found"));
        if (existing.id() == currentUser.id()) {
            throw AuthException.badRequest("Cannot delete the current user");
        }
        if ("admin".equalsIgnoreCase(existing.username())) {
            throw AuthException.badRequest("Cannot delete the default administrator");
        }
        // Soft delete preserves chats, reports and audit ownership while revoking access immediately.
        repository.deleteSessionsForUser(id);
        repository.update(id, existing.displayName(), existing.passwordHash(), existing.role(), existing.regionScope(), false);
    }

    private static UserView toView(AuthRepository.UserRecord user) {
        return new UserView(user.id(), user.username(), user.displayName(), user.role(), user.regionScope(),
                user.enabled(), user.createdAt());
    }

    private static String requireText(String value, String field, int maximumLength) {
        if (value == null || value.isBlank() || value.length() > maximumLength) {
            throw AuthException.badRequest(field + " is required and must not exceed " + maximumLength + " characters");
        }
        return value.trim();
    }

    private static String validatePassword(String password) {
        if (password == null || password.length() < 8 || password.length() > 100) {
            throw AuthException.badRequest("password must contain 8-100 characters");
        }
        return password;
    }

    private static String normalizeRole(String role) {
        String normalized = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);
        if (!ROLES.contains(normalized)) {
            throw AuthException.badRequest("role must be ADMIN, ANALYST, VIEWER, DATA_ENGINEER or DATA_STEWARD");
        }
        return normalized;
    }

    private static String normalizeRegionScope(String regionScope) {
        return regionScope == null || regionScope.isBlank() ? "*" : requireText(regionScope, "regionScope", 255);
    }

    public record CreateUserCommand(String username, String displayName, String password, String role,
            String regionScope, Boolean enabled) {
    }

    public record UpdateUserCommand(String displayName, String password, String role, String regionScope,
            Boolean enabled) {
    }

    public record UserView(Long id, String username, String displayName, String role, String regionScope,
            boolean enabled, Instant createdAt) {
    }

}
