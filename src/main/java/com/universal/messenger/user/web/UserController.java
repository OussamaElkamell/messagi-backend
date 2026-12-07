package com.universal.messenger.user.web;

import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import com.universal.messenger.user.UserAccount;
import com.universal.messenger.user.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
@Tag(name = "Users")
class UserController {

    private final UserService users;

    UserController(UserService users) {
        this.users = users;
    }

    @GetMapping("/me")
    @Operation(summary = "Current user's account")
    ApiResponse<UserAccount> me(AuthUser user) {
        return ApiResponse.of(users.getAccount(user.id()));
    }

    @PatchMapping("/me")
    @Operation(summary = "Update the current user's profile")
    ApiResponse<UserAccount> updateMe(AuthUser user, @Valid @RequestBody UpdateProfileRequest body) {
        return ApiResponse.of(users.updateProfile(user.id(), body.displayName(), body.avatarUrl()));
    }

    @GetMapping("/me/blocks")
    @Operation(summary = "People the current user has blocked")
    ApiResponse<List<UserService.BlockedUser>> blocks(AuthUser user) {
        return ApiResponse.of(users.listBlocked(user.id()));
    }

    @PutMapping("/{userId}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Block a user: they can no longer send you direct messages")
    void block(AuthUser user, @PathVariable UUID userId) {
        users.block(user.id(), userId);
    }

    @DeleteMapping("/{userId}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Unblock a user")
    void unblock(AuthUser user, @PathVariable UUID userId) {
        users.unblock(user.id(), userId);
    }

    record UpdateProfileRequest(
            @NotBlank @Size(max = 80) String displayName,
            @Size(max = 1024) @Pattern(regexp = "^https://\\S+$", message = "must be an https URL") String avatarUrl) {
    }
}
