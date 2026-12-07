package com.universal.messenger.organization;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class OrganizationRoleTest {

    @Test
    void rolesAreStrictlyOrdered() {
        assertThat(OrganizationRole.OWNER.outranks(OrganizationRole.ADMIN)).isTrue();
        assertThat(OrganizationRole.ADMIN.outranks(OrganizationRole.SUPERVISOR)).isTrue();
        assertThat(OrganizationRole.SUPERVISOR.outranks(OrganizationRole.AGENT)).isTrue();
        assertThat(OrganizationRole.ADMIN.outranks(OrganizationRole.ADMIN)).isFalse();
        assertThat(OrganizationRole.AGENT.atLeast(OrganizationRole.AGENT)).isTrue();
        assertThat(OrganizationRole.AGENT.atLeast(OrganizationRole.SUPERVISOR)).isFalse();
    }
}
