package com.twogenidentity.connectors.openfga.mapping;

import com.twogenidentity.connectors.openfga.Fixtures;
import com.twogenidentity.connectors.openfga.OpenFgaConfiguration;
import com.twogenidentity.connectors.openfga.client.OpenFgaService;
import dev.openfga.sdk.api.model.AuthorizationModel;
import dev.openfga.sdk.api.model.TupleKey;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenFgaMappingTest {

    private final OpenFgaMapping mapping = new OpenFgaMapping(Fixtures.config());

    private OpenFgaMapping.Reference reference(ObjectClass objectClass, String attribute) {
        return mapping.reference(objectClass, attribute).orElseThrow();
    }

    private static void assertTuple(String user, String relation, String object, TupleKey tuple) {
        assertEquals(user + " " + relation + " " + object,
                tuple.getUser() + " " + tuple.getRelation() + " " + tuple.getObject());
    }

    @Test
    void accountReferencesPutTheAccountOnTheUserSide() {
        assertTuple("user:anne", "assignee", "role:catalog-admin",
                reference(Fixtures.USER, "roles").tuple("anne", "catalog-admin"));
        assertTuple("user:anne", "assignee", "group:analysts",
                reference(Fixtures.USER, "groups").tuple("anne", "analysts"));
        assertTuple("user:anne", "member", "organization:acme",
                reference(Fixtures.USER, "organizations").tuple("anne", "acme"));
    }

    @Test
    void roleReferencesPutTheRoleOnTheObjectSide() {
        // catalog-admin is a parent role of catalog-viewer: its assignees are catalog-viewer assignees too
        assertTuple("role:catalog-admin", "parent", "role:catalog-viewer",
                reference(Fixtures.ROLE, "parentRoles").tuple("catalog-viewer", "catalog-admin"));
        assertTuple("group:analysts", "parent_group", "role:catalog-viewer",
                reference(Fixtures.ROLE, "groups").tuple("catalog-viewer", "analysts"));
    }

    @Test
    void managedOrganizationsOnlyWhenItsRelationIsSet() {
        assertTrue(mapping.reference(Fixtures.USER, "managedOrganizations").isEmpty(), "off by default");

        OpenFgaConfiguration config = Fixtures.config();
        config.setUserManagedOrganizationsRelation("manager");
        OpenFgaMapping withManager = new OpenFgaMapping(config);
        OpenFgaMapping.Reference managed = withManager.reference(Fixtures.USER, "managedOrganizations").orElseThrow();
        assertTuple("user:anne", "manager", "organization:acme", managed.tuple("anne", "acme"));

        // Same tuple types as organizations: the relation tells them apart
        TupleKey member = new TupleKey().user("user:anne").relation("member")._object("organization:acme");
        assertTrue(managed.match(member).isEmpty());
        assertArrayEquals(new String[]{"anne", "acme"}, managed.match(managed.tuple("anne", "acme")).orElseThrow());
    }

    @Test
    void groupsAndOrganizationsHaveNoReferences() {
        assertTrue(mapping.references(Fixtures.GROUP).isEmpty());
        assertTrue(mapping.references(Fixtures.ORGANIZATION).isEmpty());
    }

    @Test
    void configuredNamesAreUsed() {
        OpenFgaConfiguration config = Fixtures.config();
        config.setUserType("employee");
        config.setRoleType("app_role");
        config.setUserRolesRelation("holder");
        OpenFgaMapping custom = new OpenFgaMapping(config);
        assertTuple("employee:anne", "holder", "app_role:admin",
                custom.reference(Fixtures.USER, "roles").orElseThrow().tuple("anne", "admin"));
    }

    @Test
    void matchReturnsSubjectAndTarget() {
        OpenFgaMapping.Reference parentRoles = reference(Fixtures.ROLE, "parentRoles");
        TupleKey tuple = new TupleKey().user("role:catalog-admin").relation("parent")._object("role:catalog-viewer");
        assertArrayEquals(new String[]{"catalog-viewer", "catalog-admin"}, parentRoles.match(tuple).orElseThrow());

        OpenFgaMapping.Reference roles = reference(Fixtures.USER, "roles");
        assertEquals(Optional.empty(), roles.match(new TupleKey().user("user:anne").relation("owner")._object("role:x")));
        assertEquals(Optional.empty(), roles.match(new TupleKey().user("group:g#assignee").relation("assignee")._object("role:x")));
        assertEquals(Optional.empty(), roles.match(new TupleKey().user("user:*").relation("assignee")._object("role:x")));
    }

    @Test
    void idOfSkipsOtherTypesUsersetsAndWildcards() {
        OpenFgaMapping.ClassMapping role = mapping.classMapping(Fixtures.ROLE);
        assertEquals(Optional.of("admin"), role.idOf("role:admin"));
        assertEquals(Optional.empty(), role.idOf("roles:admin"));
        assertEquals(Optional.empty(), role.idOf("role:admin#assignee"));
        assertEquals(Optional.empty(), role.idOf("role:*"));
        assertEquals(Optional.empty(), role.idOf(null));
    }

    @Test
    void idsMustBeValidOpenFgaIds() {
        assertDoesNotThrow(() -> OpenFgaMapping.checkId("anne@example.org", "x"));
        assertDoesNotThrow(() -> OpenFgaMapping.checkId("Accounts_Manager-2", "x"));
        assertThrows(InvalidAttributeValueException.class, () -> OpenFgaMapping.checkId("Account Manager", "x"));
        assertThrows(InvalidAttributeValueException.class, () -> OpenFgaMapping.checkId("spiffe://x", "x"));
        assertThrows(InvalidAttributeValueException.class, () -> OpenFgaMapping.checkId("a#b", "x"));
        assertThrows(InvalidAttributeValueException.class, () -> OpenFgaMapping.checkId("", "x"));
    }

    @Test
    void referenceModelMatchesTheDefaults() throws Exception {
        assertDoesNotThrow(() -> OpenFgaService.checkModel(Fixtures.model(), mapping));
    }

    @Test
    void modelCheckNamesEveryProblem() throws Exception {
        OpenFgaConfiguration config = Fixtures.config();
        config.setOrganizationType("tenant");
        config.setUserRolesRelation("owner");
        config.setRoleGroupsRelation("parent");
        AuthorizationModel model = Fixtures.model();

        String message = assertThrows(ConfigurationException.class,
                () -> OpenFgaService.checkModel(model, new OpenFgaMapping(config))).getMessage();
        assertTrue(message.contains("type 'tenant' (object class organization) is not in the model"), message);
        assertTrue(message.contains("relation 'owner' (user.roles) is not defined on type 'role'"), message);
        assertTrue(message.contains("relation 'role#parent' (role.groups) does not accept 'group' directly"), message);
    }
}
