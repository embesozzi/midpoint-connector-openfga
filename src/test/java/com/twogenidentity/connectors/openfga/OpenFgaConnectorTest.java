package com.twogenidentity.connectors.openfga;

import com.twogenidentity.connectors.openfga.client.OpenFgaService;
import dev.openfga.sdk.api.model.TupleKey;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.objects.AttributeBuilder;
import org.identityconnectors.framework.common.objects.AttributeDeltaBuilder;
import org.identityconnectors.framework.common.objects.AttributeInfo;
import org.identityconnectors.framework.common.objects.ConnectorObjectReference;
import org.identityconnectors.framework.common.objects.Name;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.ObjectClassInfo;
import org.identityconnectors.framework.common.objects.Schema;
import org.identityconnectors.framework.common.objects.Uid;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OpenFgaConnectorTest {

    private OpenFgaService service;
    private OpenFgaConnector connector;

    @BeforeEach
    void setUp() {
        service = mock(OpenFgaService.class);
        connector = new OpenFgaConnector();
        connector.init(Fixtures.config(), service);
    }

    @SuppressWarnings("unchecked")
    private List<String>[] captureWrite() {
        ArgumentCaptor<List<TupleKey>> writes = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<TupleKey>> deletes = ArgumentCaptor.forClass(List.class);
        verify(service).write(writes.capture(), deletes.capture());
        return new List[]{text(writes.getValue()), text(deletes.getValue())};
    }

    private static List<String> text(List<TupleKey> tuples) {
        return tuples.stream().map(t -> t.getUser() + " " + t.getRelation() + " " + t.getObject()).sorted().toList();
    }

    private static TupleKey tuple(String user, String relation, String object) {
        return new TupleKey().user(user).relation(relation)._object(object);
    }

    @Test
    void schemaHasOneClassPerTypeWithSubjectReferences() {
        Schema schema = connector.schema();
        Map<String, ObjectClassInfo> classes = schema.getObjectClassInfo().stream()
                .collect(Collectors.toMap(ObjectClassInfo::getType, c -> c));
        assertEquals(Set.of("user", "role", "group", "organization"), classes.keySet());

        Map<String, AttributeInfo> account = classes.get("user").getAttributeInfo().stream()
                .collect(Collectors.toMap(AttributeInfo::getName, a -> a));
        assertEquals(Set.of("__UID__", "__NAME__", "roles", "groups", "organizations", "managedOrganizations"), account.keySet());
        AttributeInfo roles = account.get("roles");
        assertEquals(ConnectorObjectReference.class, roles.getType());
        assertTrue(roles.isMultiValued());
        assertEquals("role", roles.getReferencedObjectClassName());
        assertEquals(AttributeInfo.RoleInReference.SUBJECT.toString(), roles.getRoleInReference());
        assertEquals("assignee", roles.getNativeName());
        assertTrue(!account.get("__NAME__").isUpdateable());

        Set<String> role = classes.get("role").getAttributeInfo().stream().map(AttributeInfo::getName).collect(Collectors.toSet());
        assertEquals(Set.of("__UID__", "__NAME__", "parentRoles", "groups"), role);
        Set<String> group = classes.get("group").getAttributeInfo().stream().map(AttributeInfo::getName).collect(Collectors.toSet());
        assertEquals(Set.of("__UID__", "__NAME__"), group);
    }

    @Test
    void createWritesOneTuplePerReference() {
        Uid uid = connector.create(Fixtures.USER, Set.of(
                new Name("anne"),
                AttributeBuilder.build("roles", Fixtures.ref(Fixtures.ROLE, "catalog-admin"), Fixtures.refByName(Fixtures.ROLE, "viewer")),
                AttributeBuilder.build("organizations", Fixtures.ref(Fixtures.ORGANIZATION, "acme"))), null);

        assertEquals("anne", uid.getUidValue());
        List<String>[] written = captureWrite();
        assertEquals(List.of("user:anne assignee role:catalog-admin", "user:anne assignee role:viewer",
                "user:anne member organization:acme"), written[0]);
        assertEquals(List.of(), written[1]);
    }

    @Test
    void createWithoutReferencesWritesNothing() {
        assertEquals("analysts", connector.create(Fixtures.GROUP, Set.of(new Name("analysts")), null).getUidValue());
        assertEquals(List.of(), captureWrite()[0]);
    }

    @Test
    void createRejectsInvalidIdsAndWrongReferences() {
        assertThrows(InvalidAttributeValueException.class,
                () -> connector.create(Fixtures.USER, Set.of(new Name("Anne Smith")), null));
        assertThrows(InvalidAttributeValueException.class, () -> connector.create(Fixtures.USER, Set.of(
                new Name("anne"), AttributeBuilder.build("roles", Fixtures.ref(Fixtures.GROUP, "analysts"))), null));
        assertThrows(InvalidAttributeValueException.class, () -> connector.create(Fixtures.USER, Set.of(
                new Name("anne"), AttributeBuilder.build("email", "anne@example.org")), null));
        verify(service, never()).write(any(), any());
    }

    @Test
    void updateAddsAndRemovesInOneWrite() {
        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(
                AttributeDeltaBuilder.build("roles", List.of(Fixtures.ref(Fixtures.ROLE, "editor")), List.of(Fixtures.ref(Fixtures.ROLE, "viewer"))),
                AttributeDeltaBuilder.build("groups", List.of(Fixtures.ref(Fixtures.GROUP, "analysts")), null)), null);

        List<String>[] written = captureWrite();
        assertEquals(List.of("user:anne assignee group:analysts", "user:anne assignee role:editor"), written[0]);
        assertEquals(List.of("user:anne assignee role:viewer"), written[1]);
    }

    @Test
    void replaceWritesOnlyTheDifference() {
        when(service.read("user:anne", "assignee", "role:")).thenReturn(List.of(
                tuple("user:anne", "assignee", "role:viewer"), tuple("user:anne", "assignee", "role:editor")));

        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build("roles",
                List.of(Fixtures.ref(Fixtures.ROLE, "editor"), Fixtures.ref(Fixtures.ROLE, "admin")))), null);

        List<String>[] written = captureWrite();
        assertEquals(List.of("user:anne assignee role:admin"), written[0]);
        assertEquals(List.of("user:anne assignee role:viewer"), written[1]);
    }

    @Test
    void replaceOnARoleReadsTuplesWhereTheRoleIsTheObject() {
        when(service.read(isNull(), eq("parent"), eq("role:catalog-viewer"))).thenReturn(List.of(
                tuple("role:old-parent", "parent", "role:catalog-viewer")));

        connector.updateDelta(Fixtures.ROLE, new Uid("catalog-viewer"), Set.of(AttributeDeltaBuilder.build("parentRoles",
                List.of(Fixtures.ref(Fixtures.ROLE, "catalog-admin")))), null);

        List<String>[] written = captureWrite();
        assertEquals(List.of("role:catalog-admin parent role:catalog-viewer"), written[0]);
        assertEquals(List.of("role:old-parent parent role:catalog-viewer"), written[1]);
    }

    @Test
    void renameIsNotSupported() {
        assertThrows(UnsupportedOperationException.class, () -> connector.updateDelta(Fixtures.USER, new Uid("anne"),
                Set.of(AttributeDeltaBuilder.build(Name.NAME, "anna")), null));
    }

    @Test
    void settingTheSameNameIsNotARename() {
        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build(Name.NAME, "anne")), null);
        assertEquals(List.of(), captureWrite()[0]);
    }

    @Test
    void unknownObjectClassIsRejected() {
        assertThrows(RuntimeException.class,
                () -> connector.create(new ObjectClass("client"), Set.of(new Name("store-api")), null));
    }
}
