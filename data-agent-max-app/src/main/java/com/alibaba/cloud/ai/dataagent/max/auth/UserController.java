package com.alibaba.cloud.ai.dataagent.max.auth;

import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserService userService;

    UserController(UserService userService) {
        this.userService = userService;
    }

    @GetMapping
    public ApiResponse<List<UserService.UserView>> list() {
        AuthContext.requireAdmin();
        return ApiResponse.ok(userService.listUsers());
    }

    @PostMapping
    public ApiResponse<UserService.UserView> create(@RequestBody CreateUserRequest request) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(userService.createUser(new UserService.CreateUserCommand(request.username(),
                request.displayName(), request.password(), request.role(), request.regionScope(), request.enabled())));
    }

    @PutMapping("/{id}")
    public ApiResponse<UserService.UserView> update(@PathVariable long id, @RequestBody UpdateUserRequest request) {
        AuthContext.requireAdmin();
        return ApiResponse.ok(userService.updateUser(id, new UserService.UpdateUserCommand(request.displayName(),
                request.password(), request.role(), request.regionScope(), request.enabled())));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Map<String, Boolean>> delete(@PathVariable long id) {
        CurrentUser currentUser = AuthContext.requireAdmin();
        userService.deleteUser(id, currentUser);
        return ApiResponse.ok(Map.of("deleted", true));
    }

    public record CreateUserRequest(String username, String displayName, String password, String role,
            String regionScope, Boolean enabled) {
    }

    public record UpdateUserRequest(String displayName, String password, String role, String regionScope,
            Boolean enabled) {
    }

}
