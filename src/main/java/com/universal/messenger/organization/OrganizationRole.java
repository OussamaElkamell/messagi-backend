package com.universal.messenger.organization;

/**
 * Roles inside an organization, strictly ordered. A member may only act on members ranked
 * below them, and may only grant roles ranked below their own.
 */
public enum OrganizationRole {
    AGENT(10),
    SUPERVISOR(20),
    ADMIN(30),
    OWNER(40);

    private final int rank;

    OrganizationRole(int rank) {
        this.rank = rank;
    }

    public boolean atLeast(OrganizationRole other) {
        return rank >= other.rank;
    }

    public boolean outranks(OrganizationRole other) {
        return rank > other.rank;
    }
}
