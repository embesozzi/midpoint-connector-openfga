package com.twogenidentity.connectors.openfga.integration;

import com.twogenidentity.connectors.openfga.Fixtures;
import com.twogenidentity.connectors.openfga.OpenFgaConfiguration;
import com.twogenidentity.connectors.openfga.OpenFgaConnector;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientCheckRequest;
import dev.openfga.sdk.api.client.model.ClientReadRequest;
import dev.openfga.sdk.api.client.model.ClientTupleKey;
import dev.openfga.sdk.api.client.model.ClientWriteRequest;
import dev.openfga.sdk.api.configuration.ClientConfiguration;
import dev.openfga.sdk.api.configuration.ClientReadOptions;
import dev.openfga.sdk.api.model.CreateStoreRequest;
import dev.openfga.sdk.api.model.Metadata;
import dev.openfga.sdk.api.model.RelationMetadata;
import dev.openfga.sdk.api.model.RelationReference;
import dev.openfga.sdk.api.model.Tuple;
import dev.openfga.sdk.api.model.TypeDefinition;
import dev.openfga.sdk.api.model.Userset;
import dev.openfga.sdk.api.model.WriteAuthorizationModelRequest;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.api.APIConfiguration;
import org.identityconnectors.framework.api.ConnectorFacade;
import org.identityconnectors.framework.api.ConnectorFacadeFactory;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.exceptions.PermissionDeniedException;
import org.identityconnectors.framework.common.objects.Attribute;
import org.identityconnectors.framework.common.objects.AttributeBuilder;
import org.identityconnectors.framework.common.objects.AttributeDeltaBuilder;
import org.identityconnectors.framework.common.objects.ConnectorObject;
import org.identityconnectors.framework.common.objects.ConnectorObjectReference;
import org.identityconnectors.framework.common.objects.Name;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.OperationOptionsBuilder;
import org.identityconnectors.framework.common.objects.Uid;
import org.identityconnectors.framework.common.objects.filter.FilterBuilder;
import org.identityconnectors.test.common.TestHelpers;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.openfga.OpenFGAContainer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The connector against a real OpenFGA (Testcontainers), through the ConnId facade, as midPoint calls it.
 * Each test gets a new store with the reference model (model.json).
 */
@Testcontainers
class ConnectorOperationsTest {

    static final String IMAGE = System.getProperty("openfga.image", "openfga/openfga:v1.23.0");

    @Container
    static final OpenFGAContainer OPENFGA = new OpenFGAContainer(IMAGE);

    @Container
    static final OpenFGAContainer OPENFGA_WITH_KEY = new OpenFGAContainer(IMAGE)
            .withEnv("OPENFGA_AUTHN_METHOD", "preshared")
            .withEnv("OPENFGA_AUTHN_PRESHARED_KEYS", "test-key");

    private OpenFgaClient fga;
    private String storeName;
    private ConnectorFacade connector;

    @BeforeAll
    static void checkContainers() {
        assertNotNull(OPENFGA.getHttpEndpoint());
    }

    @BeforeEach
    void setUp() throws Exception {
        storeName = "midpoint-" + UUID.randomUUID();
        fga = newStore(OPENFGA.getHttpEndpoint(), null, storeName);
        connector = facade(config());
    }

    private static OpenFgaClient newStore(String apiUrl, String apiKey, String name) throws Exception {
        ClientConfiguration configuration = new ClientConfiguration().apiUrl(apiUrl);
        if (apiKey != null) {
            configuration.credentials(new dev.openfga.sdk.api.configuration.Credentials(
                    new dev.openfga.sdk.api.configuration.ApiToken(apiKey)));
        }
        OpenFgaClient client = new OpenFgaClient(configuration);
        client.setStoreId(client.createStore(new CreateStoreRequest().name(name)).get().getId());
        client.setAuthorizationModelId(client.writeAuthorizationModel(Fixtures.modelRequest()).get().getAuthorizationModelId());
        return client;
    }

    private OpenFgaConfiguration config() {
        OpenFgaConfiguration config = new OpenFgaConfiguration();
        config.setApiUrl(OPENFGA.getHttpEndpoint());
        config.setStoreName(storeName);
        return config;
    }

    private static ConnectorFacade facade(OpenFgaConfiguration config) {
        APIConfiguration api = TestHelpers.createTestConfiguration(OpenFgaConnector.class, config);
        return ConnectorFacadeFactory.getInstance().newInstance(api);
    }

    // OpenFGA, read directly

    private Set<String> tuples() throws Exception {
        Set<String> found = new TreeSet<>();
        String token = null;
        do {
            ClientReadOptions options = new ClientReadOptions().pageSize(100);
            if (token != null) options.continuationToken(token);
            var response = fga.read(new ClientReadRequest(), options).get();
            for (Tuple tuple : response.getTuples()) {
                found.add(tuple.getKey().getUser() + " " + tuple.getKey().getRelation() + " " + tuple.getKey().getObject());
            }
            token = response.getContinuationToken() == null || response.getContinuationToken().isEmpty() ? null : response.getContinuationToken();
        } while (token != null);
        return found;
    }

    private void writeTuple(String user, String relation, String object) throws Exception {
        fga.write(new ClientWriteRequest().writes(List.of(new ClientTupleKey().user(user).relation(relation)._object(object)))).get();
    }

    private boolean check(String user, String relation, String object) throws Exception {
        return fga.check(new ClientCheckRequest().user(user).relation(relation)._object(object)).get().getAllowed();
    }

    // Connector objects

    private ConnectorObject get(ObjectClass objectClass, String id) {
        return connector.getObject(objectClass, new Uid(id), null);
    }

    private static Set<String> refIds(ConnectorObject object, String attribute) {
        Attribute values = object.getAttributeByName(attribute);
        assertNotNull(values, attribute + " is missing");
        return values.getValue().stream()
                .map(v -> ((ConnectorObjectReference) v).getValue().getAttributeByName(Uid.NAME).getValue().get(0).toString())
                .collect(Collectors.toCollection(TreeSet::new));
    }

    private static Attribute refs(String attribute, ObjectClass target, String... ids) {
        List<Object> values = new ArrayList<>();
        for (String id : ids) values.add(Fixtures.ref(target, id));
        return AttributeBuilder.build(attribute, values);
    }

    // TestOp and SchemaOp

    @Test
    void testPassesAgainstTheReferenceModel() {
        connector.test();
    }

    @Test
    void testFailsForAMissingStore() {
        OpenFgaConfiguration config = config();
        config.setStoreName("no-such-store");
        assertThrows(ConfigurationException.class, () -> facade(config).test());
    }

    @Test
    void testFailsWhenTheModelDoesNotMatch() {
        OpenFgaConfiguration config = config();
        config.setUserOrganizationsRelation("owner");
        ConfigurationException e = assertThrows(ConfigurationException.class, () -> facade(config).test());
        assertTrue(e.getMessage().contains("relation 'owner'"), e.getMessage());
    }

    @Test
    void schemaHasTheFourObjectClasses() {
        Set<String> classes = connector.schema().getObjectClassInfo().stream().map(c -> c.getType()).collect(Collectors.toSet());
        assertEquals(Set.of("user", "role", "group", "organization"), classes);
    }

    // Create, get, update, delete

    @Test
    void createWritesTheAccountTuples() throws Exception {
        Uid uid = connector.create(Fixtures.USER, Set.of(new Name("anne"),
                refs("roles", Fixtures.ROLE, "catalog-admin"),
                refs("groups", Fixtures.GROUP, "analysts"),
                refs("organizations", Fixtures.ORGANIZATION, "acme")), null);

        assertEquals("anne", uid.getUidValue());
        assertEquals(Set.of("user:anne assignee role:catalog-admin", "user:anne assignee group:analysts",
                "user:anne member organization:acme"), tuples());

        ConnectorObject anne = get(Fixtures.USER, "anne");
        assertEquals("anne", anne.getName().getNameValue());
        assertEquals(Set.of("catalog-admin"), refIds(anne, "roles"));
        assertEquals(Set.of("analysts"), refIds(anne, "groups"));
        assertEquals(Set.of("acme"), refIds(anne, "organizations"));
    }

    @Test
    void objectsExistVirtually() throws Exception {
        ConnectorObject nobody = get(Fixtures.USER, "nobody");
        assertEquals("nobody", nobody.getUid().getUidValue());
        assertEquals(Set.of(), refIds(nobody, "roles"));

        connector.create(Fixtures.GROUP, Set.of(new Name("empty-group")), null);
        assertEquals(Set.of(), tuples());
        assertNotNull(get(Fixtures.GROUP, "empty-group"));
    }

    @Test
    void roleHierarchyGrantsThroughParentRolesAndGroups() throws Exception {
        connector.create(Fixtures.ROLE, Set.of(new Name("catalog-viewer"),
                refs("parentRoles", Fixtures.ROLE, "catalog-admin"),
                refs("groups", Fixtures.GROUP, "analysts")), null);
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "catalog-admin")), null);
        connector.create(Fixtures.USER, Set.of(new Name("bob"), refs("groups", Fixtures.GROUP, "analysts")), null);

        assertTrue(tuples().containsAll(Set.of("role:catalog-admin parent role:catalog-viewer",
                "group:analysts parent_group role:catalog-viewer")));
        // OpenFGA resolves the hierarchy: anne through her parent role, bob through his group
        assertTrue(check("user:anne", "assignee", "role:catalog-viewer"));
        assertTrue(check("user:bob", "assignee", "role:catalog-viewer"));
        assertFalse(check("user:bob", "assignee", "role:catalog-admin"));

        ConnectorObject viewer = get(Fixtures.ROLE, "catalog-viewer");
        assertEquals(Set.of("catalog-admin"), refIds(viewer, "parentRoles"));
        assertEquals(Set.of("analysts"), refIds(viewer, "groups"));
    }

    @Test
    void managedOrganizationsAreKeptApartFromMembership() throws Exception {
        OpenFgaConfiguration config = config();
        config.setUserManagedOrganizationsRelation("manager");
        connector = facade(config);

        connector.create(Fixtures.USER, Set.of(new Name("bob"),
                refs("organizations", Fixtures.ORGANIZATION, "acme"),
                refs("managedOrganizations", Fixtures.ORGANIZATION, "acme")), null);
        assertEquals(Set.of("user:bob member organization:acme", "user:bob manager organization:acme"), tuples());

        ConnectorObject bob = get(Fixtures.USER, "bob");
        assertEquals(Set.of("acme"), refIds(bob, "organizations"));
        assertEquals(Set.of("acme"), refIds(bob, "managedOrganizations"));

        // No longer manager: the membership stays
        connector.updateDelta(Fixtures.USER, new Uid("bob"), Set.of(AttributeDeltaBuilder.build("managedOrganizations",
                List.of(), List.of(Fixtures.ref(Fixtures.ORGANIZATION, "acme")))), null);
        assertEquals(Set.of("user:bob member organization:acme"), tuples());

        // Manager again, then deleting the account removes both shapes
        connector.updateDelta(Fixtures.USER, new Uid("bob"), Set.of(AttributeDeltaBuilder.build("managedOrganizations",
                List.of(Fixtures.ref(Fixtures.ORGANIZATION, "acme")), List.of())), null);
        connector.delete(Fixtures.USER, new Uid("bob"), null);
        assertEquals(Set.of(), tuples());
    }

    @Test
    void managedOrganizationsIsNotInTheSchemaByDefault() {
        assertTrue(connector.schema().findObjectClassInfo("user").getAttributeInfo().stream()
                .noneMatch(a -> a.getName().equals("managedOrganizations")));
    }

    @Test
    void updateAddsRemovesAndReplaces() throws Exception {
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "viewer", "editor")), null);

        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build("roles",
                List.of(Fixtures.ref(Fixtures.ROLE, "admin")), List.of(Fixtures.ref(Fixtures.ROLE, "viewer")))), null);
        assertEquals(Set.of("admin", "editor"), refIds(get(Fixtures.USER, "anne"), "roles"));

        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build("roles",
                List.of(Fixtures.ref(Fixtures.ROLE, "editor"), Fixtures.ref(Fixtures.ROLE, "auditor")))), null);
        assertEquals(Set.of("auditor", "editor"), refIds(get(Fixtures.USER, "anne"), "roles"));

        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build("roles", List.of())), null);
        assertEquals(Set.of(), tuples());
    }

    @Test
    void writesAreIdempotent() throws Exception {
        writeTuple("user:anne", "assignee", "role:editor");

        // Adding a tuple that exists and removing one that is missing are not errors
        connector.updateDelta(Fixtures.USER, new Uid("anne"), Set.of(AttributeDeltaBuilder.build("roles",
                List.of(Fixtures.ref(Fixtures.ROLE, "editor")), List.of(Fixtures.ref(Fixtures.ROLE, "never-assigned")))), null);
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "editor")), null);

        assertEquals(Set.of("user:anne assignee role:editor"), tuples());
    }

    @Test
    void moreThanOneWriteRequestOfTuples() throws Exception {
        String[] roles = IntStream.range(0, 250).mapToObj(i -> "role-" + i).toArray(String[]::new);
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, roles)), null);
        assertEquals(250, tuples().size());
        assertEquals(250, refIds(get(Fixtures.USER, "anne"), "roles").size());

        connector.delete(Fixtures.USER, new Uid("anne"), null);
        assertEquals(Set.of(), tuples());
    }

    @Test
    void deleteRemovesEveryTupleOfTheObject() throws Exception {
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "catalog-viewer")), null);
        connector.create(Fixtures.ROLE, Set.of(new Name("catalog-viewer"), refs("parentRoles", Fixtures.ROLE, "catalog-admin")), null);
        connector.create(Fixtures.ROLE, Set.of(new Name("reports"), refs("parentRoles", Fixtures.ROLE, "catalog-viewer")), null);

        // catalog-viewer is on the object side of two tuples and on the user side of one
        connector.delete(Fixtures.ROLE, new Uid("catalog-viewer"), null);
        assertEquals(Set.of(), tuples());

        // Deleting an object without tuples is not an error
        connector.delete(Fixtures.ROLE, new Uid("catalog-viewer"), null);
    }

    @Test
    void deleteKeepsTuplesTheConnectorDoesNotManage() throws Exception {
        // Another application shares the store: its type, document, is not mapped by the connector
        WriteAuthorizationModelRequest model = Fixtures.modelRequest().addTypeDefinitionsItem(new TypeDefinition()
                .type("document")
                .relations(Map.of("owner", new Userset()._this(Map.of())))
                .metadata(new Metadata().relations(Map.of("owner", new RelationMetadata().directlyRelatedUserTypes(
                        List.of(new RelationReference().type("user"), new RelationReference().type("role")))))));
        fga.setAuthorizationModelId(fga.writeAuthorizationModel(model).get().getAuthorizationModelId());

        connector.create(Fixtures.USER, Set.of(new Name("anne"),
                refs("roles", Fixtures.ROLE, "catalog-viewer"), refs("groups", Fixtures.GROUP, "analysts")), null);
        connector.create(Fixtures.USER, Set.of(new Name("bob"), refs("roles", Fixtures.ROLE, "catalog-viewer")), null);
        connector.create(Fixtures.ROLE, Set.of(new Name("catalog-viewer"), refs("parentRoles", Fixtures.ROLE, "catalog-admin")), null);
        writeTuple("user:anne", "owner", "document:roadmap");
        writeTuple("role:catalog-viewer", "owner", "document:roadmap");

        // The account's references go; the application's tuple stays
        connector.delete(Fixtures.USER, new Uid("anne"), null);
        assertEquals(Set.of(
                "user:bob assignee role:catalog-viewer",
                "role:catalog-admin parent role:catalog-viewer",
                "user:anne owner document:roadmap",
                "role:catalog-viewer owner document:roadmap"), tuples());

        // The role's references go, and so do the references to it (bob's assignment); the application's tuple stays
        connector.delete(Fixtures.ROLE, new Uid("catalog-viewer"), null);
        assertEquals(Set.of(
                "user:anne owner document:roadmap",
                "role:catalog-viewer owner document:roadmap"), tuples());
    }

    @Test
    void renameIsRejected() {
        assertThrows(UnsupportedOperationException.class, () -> connector.updateDelta(Fixtures.USER, new Uid("anne"),
                Set.of(AttributeDeltaBuilder.build(Name.NAME, "anna")), null));
    }

    @Test
    void invalidIdsAreRejectedBeforeOpenFga() {
        assertThrows(InvalidAttributeValueException.class, () -> connector.create(Fixtures.USER,
                Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "Account Manager")), null));
    }

    // SearchOp

    @Test
    void fullSearchIsRefusedByDefault() throws Exception {
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "editor")), null);

        UnsupportedOperationException e = assertThrows(UnsupportedOperationException.class,
                () -> connector.search(Fixtures.USER, null, o -> true, null));
        assertTrue(e.getMessage().contains("allowFullSearch"), e.getMessage());

        // Searches for one object still work
        List<ConnectorObject> found = new ArrayList<>();
        connector.search(Fixtures.USER, FilterBuilder.equalTo(new Name("anne")), found::add, null);
        assertEquals(Set.of("editor"), refIds(found.get(0), "roles"));
    }

    @Test
    void searchListsTheObjectsFoundInTuples() throws Exception {
        OpenFgaConfiguration config = config();
        config.setAllowFullSearch(true);
        connector = facade(config);
        connector.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "editor")), null);
        connector.create(Fixtures.USER, Set.of(new Name("bob"), refs("organizations", Fixtures.ORGANIZATION, "acme")), null);
        connector.create(Fixtures.ROLE, Set.of(new Name("editor"), refs("parentRoles", Fixtures.ROLE, "admin")), null);
        // Written outside midPoint: found by search too
        writeTuple("user:carol", "member", "organization:public");

        List<ConnectorObject> accounts = new ArrayList<>();
        connector.search(Fixtures.USER, null, accounts::add, null);
        assertEquals(List.of("anne", "bob", "carol"), accounts.stream().map(o -> o.getUid().getUidValue()).toList());
        assertEquals(Set.of("editor"), refIds(accounts.get(0), "roles"));
        assertEquals(Set.of("acme"), refIds(accounts.get(1), "organizations"));

        List<ConnectorObject> roles = new ArrayList<>();
        connector.search(Fixtures.ROLE, null, roles::add, null);
        assertEquals(List.of("admin", "editor"), roles.stream().map(o -> o.getUid().getUidValue()).toList());
        assertEquals(Set.of("admin"), refIds(roles.get(1), "parentRoles"));

        List<ConnectorObject> organizations = new ArrayList<>();
        connector.search(Fixtures.ORGANIZATION, null, organizations::add, null);
        assertEquals(List.of("acme", "public"), organizations.stream().map(o -> o.getUid().getUidValue()).toList());
    }

    @Test
    void searchByNameAndAttributesToGet() throws Exception {
        connector.create(Fixtures.USER, Set.of(new Name("anne"),
                refs("roles", Fixtures.ROLE, "editor"), refs("groups", Fixtures.GROUP, "analysts")), null);

        List<ConnectorObject> found = new ArrayList<>();
        connector.search(Fixtures.USER, FilterBuilder.equalTo(new Name("anne")), found::add,
                new OperationOptionsBuilder().setAttributesToGet("roles").build());
        assertEquals(1, found.size());
        assertEquals(Set.of("editor"), refIds(found.get(0), "roles"));
        assertEquals(null, found.get(0).getAttributeByName("groups"));
    }

    // Authentication

    @Test
    void apiTokenAuthentication() throws Exception {
        String name = "midpoint-" + UUID.randomUUID();
        newStore(OPENFGA_WITH_KEY.getHttpEndpoint(), "test-key", name);
        OpenFgaConfiguration config = new OpenFgaConfiguration();
        config.setApiUrl(OPENFGA_WITH_KEY.getHttpEndpoint());
        config.setStoreName(name);

        assertThrows(PermissionDeniedException.class, () -> facade(config).test());

        config.setCredentialsMethod("api_token");
        config.setApiToken(new GuardedString("test-key".toCharArray()));
        ConnectorFacade authenticated = facade(config);
        authenticated.test();
        authenticated.create(Fixtures.USER, Set.of(new Name("anne"), refs("roles", Fixtures.ROLE, "editor")), null);
        assertEquals(Set.of("editor"), refIds(authenticated.getObject(Fixtures.USER, new Uid("anne"), null), "roles"));
    }
}
