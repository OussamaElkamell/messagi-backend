package com.universal.messenger.organization.internal;

import com.universal.messenger.organization.OrganizationRole;
import com.universal.messenger.shared.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.util.UUID;

/** Links a user to an organization. References other aggregates by id only, to keep modules decoupled. */
@Entity
@Table(name = "organization_members")
public class OrganizationMember extends BaseEntity {

    @Column(name = "organization_id", nullable = false, updatable = false)
    private UUID organizationId;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OrganizationRole role;

    protected OrganizationMember() {
    }

    public OrganizationMember(UUID organizationId, UUID userId, OrganizationRole role) {
        this.organizationId = organizationId;
        this.userId = userId;
        this.role = role;
    }

    public void changeRole(OrganizationRole role) {
        this.role = role;
    }

    public UUID getOrganizationId() {
        return organizationId;
    }

    public UUID getUserId() {
        return userId;
    }

    public OrganizationRole getRole() {
        return role;
    }
}
