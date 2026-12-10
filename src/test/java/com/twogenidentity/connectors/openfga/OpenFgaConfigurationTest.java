package com.twogenidentity.connectors.openfga;

import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.junit.jupiter.api.Test;

import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenFgaConfigurationTest {

    private static String invalid(Consumer<OpenFgaConfiguration> change) {
        OpenFgaConfiguration config = Fixtures.config();
        change.accept(config);
        return assertThrows(ConfigurationException.class, config::validate).getMessage();
    }

    @Test
    void defaultsAreValid() {
        OpenFgaConfiguration config = Fixtures.config();
        assertDoesNotThrow(config::validate);
        assertEquals("none", config.getCredentialsMethod());
        assertEquals(100, config.getMaxTuplesPerWrite());
        assertFalse(config.isAllowFullSearch(), "full search is refused unless enabled");
        assertEquals("user", config.getUserType());
        assertEquals("assignee", config.getUserRolesRelation());
        assertEquals("member", config.getUserOrganizationsRelation());
        assertEquals("parent", config.getRoleParentRolesRelation());
        assertEquals("parent_group", config.getRoleGroupsRelation());
    }

    @Test
    void managedOrganizationsRelationIsOptional() {
        assertEquals(null, Fixtures.config().getUserManagedOrganizationsRelation());

        OpenFgaConfiguration config = Fixtures.config();
        config.setUserManagedOrganizationsRelation("manager");
        assertDoesNotThrow(config::validate);

        assertTrue(invalid(c -> c.setUserManagedOrganizationsRelation("org#manager"))
                .startsWith("userManagedOrganizationsRelation must not contain"));
        assertEquals("userManagedOrganizationsRelation must differ from userOrganizationsRelation",
                invalid(c -> c.setUserManagedOrganizationsRelation("member")));
    }

    @Test
    void apiUrlIsRequiredAndMustBeHttp() {
        assertEquals("Missing setting apiUrl", invalid(c -> c.setApiUrl(" ")));
        assertTrue(invalid(c -> c.setApiUrl("ftp://openfga")).contains("http or https"));
        assertTrue(invalid(c -> c.setApiUrl("not a url")).startsWith("apiUrl"));
    }

    @Test
    void storeIdOrStoreNameButNotBoth() {
        assertEquals("Set storeId or storeName", invalid(c -> c.setStoreName(null)));
        assertEquals("Set storeId or storeName, not both", invalid(c -> c.setStoreId("01HSTORE")));
    }

    @Test
    void limits() {
        assertTrue(invalid(c -> c.setMaxTuplesPerWrite(101)).contains("between 1 and 100"));
        assertTrue(invalid(c -> c.setMaxTuplesPerWrite(0)).contains("between 1 and 100"));
        assertTrue(invalid(c -> c.setConnectTimeoutSeconds(0)).contains("connectTimeoutSeconds"));
        assertTrue(invalid(c -> c.setReadTimeoutSeconds(0)).contains("readTimeoutSeconds"));
    }

    @Test
    void credentialsMethodSettingsAreRequired() {
        assertTrue(invalid(c -> c.setCredentialsMethod("basic")).contains("none, api_token or client_credentials"));
        assertEquals("Missing setting apiToken, required by credentialsMethod api_token",
                invalid(c -> c.setCredentialsMethod("api_token")));

        String message = invalid(c -> {
            c.setCredentialsMethod("client_credentials");
            c.setClientId("midpoint");
            c.setApiTokenIssuer("issuer.example.org");
        });
        assertEquals("Missing setting clientSecret, required by credentialsMethod client_credentials", message);

        OpenFgaConfiguration config = Fixtures.config();
        config.setCredentialsMethod("CLIENT_CREDENTIALS");
        config.setClientId("midpoint");
        config.setClientSecret(new GuardedString("s3cr3t".toCharArray()));
        config.setApiTokenIssuer("issuer.example.org");
        assertDoesNotThrow(config::validate);
    }

    @Test
    void secretsNeverAppearInMessages() {
        String message = invalid(c -> {
            c.setCredentialsMethod("client_credentials");
            c.setClientSecret(new GuardedString("s3cr3t".toCharArray()));
        });
        assertFalse(message.contains("s3cr3t"));
    }

    @Test
    void typeAndRelationNamesMustBeValidOpenFgaNames() {
        assertEquals("Missing setting roleType", invalid(c -> c.setRoleType("")));
        assertTrue(invalid(c -> c.setUserRolesRelation("assignee#x")).startsWith("userRolesRelation must not contain"));
        assertTrue(invalid(c -> c.setGroupType("my group")).startsWith("groupType must not contain"));
    }
}
