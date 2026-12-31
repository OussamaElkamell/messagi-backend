package com.universal.messenger.organization.web;

import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.organization.internal.InvitationService;
import com.universal.messenger.organization.internal.InvitationService.InvitationPreview;
import com.universal.messenger.organization.internal.InvitationService.InvitationView;
import com.universal.messenger.organization.internal.InvitationService.MyInvitation;
import com.universal.messenger.organization.internal.MemberService;
import com.universal.messenger.organization.internal.MemberService.MemberView;
import com.universal.messenger.organization.internal.OrganizationService;
import com.universal.messenger.organization.internal.OrganizationService.OrganizationView;
import com.universal.messenger.shared.api.ApiResponse;
import com.universal.messenger.shared.security.AuthUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Organizations")
class OrganizationController {

    private static final String SLUG = "^[a-z0-9]+(-[a-z0-9]+)*$";

    private final OrganizationService organizations;
    private final MemberService members;
    private final InvitationService invitations;

    OrganizationController(OrganizationService organizations, MemberService members, InvitationService invitations) {
        this.organizations = organizations;
        this.members = members;
        this.invitations = invitations;
    }

    // ------------------------------------------------------------ organizations

    @GetMapping("/organizations")
    @Operation(summary = "Organizations the current user belongs to, with their role in each")
    ApiResponse<List<OrganizationView>> list(AuthUser user) {
        return ApiResponse.of(organizations.listForUser(user.id()));
    }

    @PostMapping("/organizations")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Create an organization; the caller becomes its owner")
    ApiResponse<OrganizationView> create(AuthUser user, @Valid @RequestBody CreateOrganizationRequest body) {
        return ApiResponse.of(organizations.create(user.id(), body.name(), body.slug()));
    }

    @GetMapping("/organizations/{orgId}")
    ApiResponse<OrganizationView> get(AuthUser user, @PathVariable UUID orgId) {
        return ApiResponse.of(organizations.get(orgId, user.id()));
    }

    @PatchMapping("/organizations/{orgId}")
    @Operation(summary = "Rename an organization or change its URL name (admin or owner)")
    ApiResponse<OrganizationView> update(AuthUser user, @PathVariable UUID orgId,
            @Valid @RequestBody UpdateOrganizationRequest body) {
        return ApiResponse.of(organizations.update(orgId, user.id(), body.name(), body.slug()));
    }

    @DeleteMapping("/organizations/{orgId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Delete an organization (owner only)")
    void delete(AuthUser user, @PathVariable UUID orgId) {
        organizations.delete(orgId, user.id());
    }

    // ------------------------------------------------------------ members

    @GetMapping("/organizations/{orgId}/members")
    ApiResponse<List<MemberView>> members(AuthUser user, @PathVariable UUID orgId) {
        return ApiResponse.of(members.list(orgId, user.id()));
    }

    @PatchMapping("/organizations/{orgId}/members/{memberId}")
    @Operation(summary = "Change a member's role (only for members and roles below your own)")
    ApiResponse<MemberView> changeRole(AuthUser user, @PathVariable UUID orgId, @PathVariable UUID memberId,
            @Valid @RequestBody ChangeRoleRequest body) {
        return ApiResponse.of(members.changeRole(orgId, user.id(), memberId, body.role()));
    }

    @DeleteMapping("/organizations/{orgId}/members/{memberId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Remove a member, or leave the organization when memberId is your own")
    void removeMember(AuthUser user, @PathVariable UUID orgId, @PathVariable UUID memberId) {
        members.remove(orgId, user.id(), memberId);
    }

    // ------------------------------------------------------------ invitations

    @GetMapping("/organizations/{orgId}/invitations")
    ApiResponse<List<InvitationView>> pendingInvitations(AuthUser user, @PathVariable UUID orgId) {
        return ApiResponse.of(invitations.listPending(orgId, user.id()));
    }

    @PostMapping("/organizations/{orgId}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Invite someone by email (admin or owner)")
    ApiResponse<InvitationView> invite(AuthUser user, @PathVariable UUID orgId,
            @Valid @RequestBody InviteRequest body) {
        return ApiResponse.of(invitations.invite(orgId, user.id(), body.email(), body.role()));
    }

    @DeleteMapping("/organizations/{orgId}/invitations/{invitationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeInvitation(AuthUser user, @PathVariable UUID orgId, @PathVariable UUID invitationId) {
        invitations.revoke(orgId, user.id(), invitationId);
    }

    @GetMapping("/invitations/{token}")
    @Operation(summary = "Preview an invitation from its email link (public)")
    ApiResponse<InvitationPreview> previewInvitation(@PathVariable String token) {
        return ApiResponse.of(invitations.preview(token));
    }

    @PostMapping("/invitations/{token}/accept")
    @Operation(summary = "Accept an invitation as the signed-in, verified invitee")
    ApiResponse<OrganizationView> acceptInvitation(AuthUser user, @PathVariable String token) {
        return ApiResponse.of(invitations.accept(token, user.id()));
    }

    @GetMapping("/users/me/invitations")
    @Operation(summary = "Invitations waiting for the current user (empty until their email is verified)")
    ApiResponse<List<MyInvitation>> myInvitations(AuthUser user) {
        return ApiResponse.of(invitations.listForUser(user.id()));
    }

    @PostMapping("/users/me/invitations/{invitationId}/accept")
    @Operation(summary = "Accept one of the current user's invitations")
    ApiResponse<OrganizationView> acceptMyInvitation(AuthUser user, @PathVariable UUID invitationId) {
        return ApiResponse.of(invitations.acceptOwn(invitationId, user.id()));
    }

    record CreateOrganizationRequest(
            @NotBlank @Size(max = 120) String name,
            @Size(min = 2, max = 48) @Pattern(regexp = SLUG, message = "use lowercase letters, digits and dashes") String slug) {
    }

    record UpdateOrganizationRequest(
            @Size(min = 1, max = 120) String name,
            @Size(min = 2, max = 48) @Pattern(regexp = SLUG, message = "use lowercase letters, digits and dashes") String slug) {
    }

    record ChangeRoleRequest(@NotNull OrganizationRole role) {
    }

    record InviteRequest(@NotBlank @Email @Size(max = 320) String email, @NotNull OrganizationRole role) {
    }
}
