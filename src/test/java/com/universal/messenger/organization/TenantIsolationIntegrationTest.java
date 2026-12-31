package com.universal.messenger.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.universal.messenger.shared.security.Tokens;
import com.universal.messenger.support.IntegrationTest;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

class TenantIsolationIntegrationTest extends IntegrationTest {

    private UUID createOrg(Session owner, String name) throws Exception {
        MvcResult res = mvc.perform(post("/api/v1/organizations").header("Authorization", owner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("name", name))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.myRole").value("OWNER"))
                .andReturn();
        return UUID.fromString(body(res).get("data").get("id").asString());
    }

    /** Creates an invitation directly (the raw token would normally arrive by email). */
    private String invite(UUID orgId, String email, String role, UUID invitedBy) {
        String raw = Tokens.generate();
        jdbc.update("""
                insert into organization_invitations (id, organization_id, email, role, token_hash, invited_by_user_id,
                  expires_at, created_at, updated_at, version)
                values (?, ?, ?, ?, ?, ?, now() + interval '1 day', now(), now(), 0)""",
                UUID.randomUUID(), orgId, email, role, Tokens.sha256Hex(raw), invitedBy);
        return raw;
    }

    private UUID memberIdOf(UUID orgId, UUID userId) {
        return jdbc.queryForObject("select id from organization_members where organization_id = ? and user_id = ?",
                UUID.class, orgId, userId);
    }

    @Test
    void anotherTenantsOrganizationIsInvisible() throws Exception {
        Session acmeOwner = register("AcmeOwner");
        Session globexOwner = register("GlobexOwner");
        UUID acme = createOrg(acmeOwner, "Acme");
        UUID globex = createOrg(globexOwner, "Globex");

        // Each owner only sees their own organization.
        mvc.perform(get("/api/v1/organizations").header("Authorization", acmeOwner.bearer()))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(acme.toString()));

        // Guessing another tenant's id yields 404 everywhere, never data and never 403.
        for (String path : new String[] {"", "/members", "/invitations", "/audit-logs"}) {
            mvc.perform(get("/api/v1/organizations/" + globex + path).header("Authorization", acmeOwner.bearer()))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("organization_not_found"));
        }
        mvc.perform(patch("/api/v1/organizations/" + globex).header("Authorization", acmeOwner.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("name", "Hacked"))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/organizations/" + globex).header("Authorization", acmeOwner.bearer()))
                .andExpect(status().isNotFound());

        // A member id from one tenant cannot be manipulated through another tenant's path.
        UUID globexOwnerMember = memberIdOf(globex, globexOwner.userId());
        mvc.perform(delete("/api/v1/organizations/" + acme + "/members/" + globexOwnerMember)
                        .header("Authorization", acmeOwner.bearer()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("member_not_found"));

        String name = jdbc.queryForObject("select name from organizations where id = ?", String.class, globex);
        assertThat(name).isEqualTo("Globex");
    }

    @Test
    void invitationRequiresMatchingVerifiedEmailAndGrantsTheInvitedRole() throws Exception {
        Session owner = register("Owner");
        UUID org = createOrg(owner, "Northwind");
        Session agent = register("Agent");
        Session stranger = register("Stranger");
        String token = invite(org, agent.email(), "AGENT", owner.userId());

        mvc.perform(get("/api/v1/invitations/" + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.organizationName").value("Northwind"))
                .andExpect(jsonPath("$.data.role").value("AGENT"));

        verifyEmailOf(stranger);
        mvc.perform(post("/api/v1/invitations/" + token + "/accept").header("Authorization", stranger.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("invitation_email_mismatch"));

        mvc.perform(post("/api/v1/invitations/" + token + "/accept").header("Authorization", agent.bearer()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("email_not_verified"));

        verifyEmailOf(agent);
        mvc.perform(post("/api/v1/invitations/" + token + "/accept").header("Authorization", agent.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.myRole").value("AGENT"));

        // Single use.
        mvc.perform(post("/api/v1/invitations/" + token + "/accept").header("Authorization", agent.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations/" + org + "/members").header("Authorization", agent.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    @Test
    void anInvitedPersonFindsTheirInvitationOnceTheirEmailIsVerified() throws Exception {
        Session owner = register("Owner");
        UUID org = createOrg(owner, "Northwind");
        UUID deleted = createOrg(owner, "Closed");
        Session agent = register("Agent");
        Session stranger = register("Stranger");
        invite(org, agent.email(), "AGENT", owner.userId());
        invite(deleted, agent.email(), "AGENT", owner.userId());
        mvc.perform(delete("/api/v1/organizations/" + deleted).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());
        UUID id = jdbc.queryForObject("select id from organization_invitations where organization_id = ?", UUID.class, org);
        String mine = "/api/v1/users/me/invitations";
        String accept = mine + "/" + id + "/accept";

        // Nothing is revealed or accepted before the address is proven.
        mvc.perform(get(mine)).andExpect(status().isUnauthorized());
        mvc.perform(get(mine).header("Authorization", agent.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(post(accept).header("Authorization", agent.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("email_not_verified"));

        verifyEmailOf(agent);
        verifyEmailOf(stranger);
        mvc.perform(get(mine).header("Authorization", agent.bearer()))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(id.toString()))
                .andExpect(jsonPath("$.data[0].organizationName").value("Northwind"));

        // Someone else neither sees it nor can use its id.
        mvc.perform(get(mine).header("Authorization", stranger.bearer())).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(post(accept).header("Authorization", stranger.bearer())).andExpect(status().isNotFound());

        mvc.perform(post(accept).header("Authorization", agent.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(org.toString()))
                .andExpect(jsonPath("$.data.myRole").value("AGENT"));
        mvc.perform(get(mine).header("Authorization", agent.bearer())).andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(post(accept).header("Authorization", agent.bearer())).andExpect(status().isNotFound());
    }

    @Test
    void roleHierarchyIsEnforced() throws Exception {
        Session owner = register("Owner");
        UUID org = createOrg(owner, "Initech");
        Session admin = register("Admin");
        Session agent = register("Agent");
        verifyEmailOf(admin);
        verifyEmailOf(agent);
        mvc.perform(post("/api/v1/invitations/" + invite(org, admin.email(), "ADMIN", owner.userId()) + "/accept")
                .header("Authorization", admin.bearer())).andExpect(status().isOk());
        mvc.perform(post("/api/v1/invitations/" + invite(org, agent.email(), "AGENT", owner.userId()) + "/accept")
                .header("Authorization", agent.bearer())).andExpect(status().isOk());
        UUID ownerMember = memberIdOf(org, owner.userId());
        UUID adminMember = memberIdOf(org, admin.userId());
        UUID agentMember = memberIdOf(org, agent.userId());

        // Agents cannot manage members or invite.
        mvc.perform(patch("/api/v1/organizations/" + org + "/members/" + adminMember).header("Authorization", agent.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("role", "AGENT"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("insufficient_role"));
        mvc.perform(post("/api/v1/organizations/" + org + "/invitations").header("Authorization", agent.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(toJson(Map.of("email", uniqueEmail("x"), "role", "AGENT"))))
                .andExpect(status().isForbidden());

        // Admins cannot touch the owner, cannot create peers, but can manage agents.
        mvc.perform(delete("/api/v1/organizations/" + org + "/members/" + ownerMember).header("Authorization", admin.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/organizations/" + org + "/members/" + agentMember).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("role", "ADMIN"))))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/organizations/" + org + "/members/" + agentMember).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("role", "SUPERVISOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.role").value("SUPERVISOR"));
        mvc.perform(patch("/api/v1/organizations/" + org + "/members/" + agentMember).header("Authorization", admin.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content(toJson(Map.of("role", "OWNER"))))
                .andExpect(status().isBadRequest());

        // Only the owner deletes the organization; the owner cannot simply leave.
        mvc.perform(delete("/api/v1/organizations/" + org).header("Authorization", admin.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/organizations/" + org + "/members/" + ownerMember).header("Authorization", owner.bearer()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("owner_cannot_leave"));

        // A removed member loses access immediately (roles are not cached in the token).
        mvc.perform(delete("/api/v1/organizations/" + org + "/members/" + agentMember).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/organizations/" + org).header("Authorization", agent.bearer()))
                .andExpect(status().isNotFound());

        // Audit trail recorded and paginated by cursor.
        MvcResult page1 = mvc.perform(get("/api/v1/organizations/" + org + "/audit-logs?limit=2")
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.meta.nextCursor").isNotEmpty())
                .andReturn();
        String cursor = body(page1).get("meta").get("nextCursor").asString();
        mvc.perform(get("/api/v1/organizations/" + org + "/audit-logs?limit=50&cursor=" + cursor)
                        .header("Authorization", owner.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value(not(
                        body(page1).get("data").get(0).get("id").asString())));
    }

    @Test
    void deletedOrganizationDisappearsForEveryone() throws Exception {
        Session owner = register("Owner");
        UUID org = createOrg(owner, "Umbrella");
        mvc.perform(delete("/api/v1/organizations/" + org).header("Authorization", owner.bearer()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/organizations/" + org).header("Authorization", owner.bearer()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/organizations").header("Authorization", owner.bearer()))
                .andExpect(jsonPath("$.data.length()").value(0));
    }
}
