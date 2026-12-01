package com.twogenidentity.connectors.openfga.e2e;

import com.twogenidentity.connectors.openfga.Fixtures;
import dev.openfga.sdk.api.client.JsonSerializer;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientCheckRequest;
import dev.openfga.sdk.api.client.model.ClientReadRequest;
import dev.openfga.sdk.api.client.model.ClientTupleKey;
import dev.openfga.sdk.api.client.model.ClientWriteRequest;
import dev.openfga.sdk.api.configuration.ClientConfiguration;
import dev.openfga.sdk.api.model.CreateStoreRequest;
import dev.openfga.sdk.api.model.Tuple;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.openfga.OpenFGAContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End to end: midPoint 4.10 with the packaged connector bundle, the published configuration (config/midpoint) and
 * the test data (src/test/resources/midpoint), and OpenFGA with the reference model (config/openfga). The test acts as a midPoint administrator through the REST API and checks the
 * authorization results in OpenFGA.
 * <p>
 * Slow (midPoint takes one or two minutes to start), so it runs only with {@code mvn verify -Pe2e}.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class MidPointProvisioningTest {

    static final String MIDPOINT_IMAGE = System.getProperty("midpoint.image", "evolveum/midpoint:4.10.6-alpine");
    static final String OPENFGA_IMAGE = System.getProperty("openfga.image", "openfga/openfga:v1.23.0");

    static final String ADMIN_PASSWORD = "Secret.123";
    static final String RESOURCE_OID = "5b0f5c44-7c1f-4b8e-9d6a-0f4a1c2e9a01";
    static final String ROLE_CATALOG_VIEWER = "7d5c2b0e-0000-4000-8000-000000000301";
    static final String ROLE_CATALOG_EDITOR = "7d5c2b0e-0000-4000-8000-000000000302";
    static final String ROLE_CATALOG_ADMIN = "7d5c2b0e-0000-4000-8000-000000000303";
    static final String USER_ANNE = "7d5c2b0e-0000-4000-8000-000000000401";
    static final String ORG_TWOGENIDENTITY_LABS = "7d5c2b0e-0000-4000-8000-000000000501";

    static final Network NETWORK = Network.newNetwork();
    static PostgreSQLContainer postgres;
    static OpenFGAContainer openfga;
    static GenericContainer<?> midpoint;

    static OpenFgaClient fga;
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonSerializer JSON = JsonSerializer.createDefault();
    static String anneOid;

    @BeforeAll
    static void startEnvironment() throws Exception {
        postgres = new PostgreSQLContainer("postgres:17-alpine")
                .withNetwork(NETWORK).withNetworkAliases("midpoint-db")
                .withDatabaseName("midpoint").withUsername("midpoint").withPassword("midpoint");
        openfga = new OpenFGAContainer(OPENFGA_IMAGE).withNetwork(NETWORK).withNetworkAliases("openfga");
        postgres.start();
        openfga.start();

        // The store must exist before midPoint starts: importing the roles provisions them to OpenFGA
        fga = new OpenFgaClient(new ClientConfiguration().apiUrl(openfga.getHttpEndpoint()));
        fga.setStoreId(fga.createStore(new CreateStoreRequest().name("midpoint")).get().getId());
        fga.writeAuthorizationModel(Fixtures.modelRequest()).get();

        File bundle = new File("target/icf-connectors").listFiles((dir, name) -> name.endsWith(".jar"))[0];
        midpoint = new GenericContainer<>(MIDPOINT_IMAGE)
                .withNetwork(NETWORK)
                .withEnv("MP_SET_midpoint_repository_jdbcUsername", "midpoint")
                .withEnv("MP_SET_midpoint_repository_jdbcPassword", "midpoint")
                .withEnv("MP_SET_midpoint_repository_jdbcUrl", "jdbc:postgresql://midpoint-db:5432/midpoint")
                .withEnv("MP_SET_midpoint_repository_database", "postgresql")
                .withEnv("MP_SET_midpoint_administrator_initialPassword", ADMIN_PASSWORD)
                .withEnv("MP_INIT_CFG", "/opt/midpoint/var")
                .withEnv("MP_NO_ENV_COMPAT", "1")
                .withEnv("MP_ENTRY_POINT", "/opt/midpoint-dirs-docker-entrypoint")
                // The connector bundle built by mvn package
                .withCopyFileToContainer(MountableFile.forHostPath(bundle.getPath()),
                        "/opt/midpoint-dirs-docker-entrypoint/icf-connectors/connector-openfga.jar")
                // Create the repository, then start midPoint
                .withCommand("bash", "-c", "cd /opt/midpoint"
                        + " && bin/midpoint.sh init-native"
                        + " && bin/ninja.sh run-sql --create --mode REPOSITORY"
                        + " && bin/ninja.sh run-sql --create --mode AUDIT"
                        + " && exec bin/midpoint.sh container")
                .withExposedPorts(8080)
                .waitingFor(Wait.forHttp("/midpoint/actuator/health").forStatusCode(200)
                        .withStartupTimeout(Duration.ofMinutes(6)));
        importOnStart(midpoint, Path.of("config/midpoint"));
        importOnStart(midpoint, Path.of("src/test/resources/midpoint"));
        midpoint.start();
    }

    /**
     * Imports the objects of a folder when midPoint starts: the published configuration (config/midpoint) and the
     * test data (src/test/resources/midpoint). The test reconciles the whole resource, so it enables allowFullSearch
     * on its copy of the resource (the published configuration leaves it off).
     */
    private static void importOnStart(GenericContainer<?> container, Path folder) throws Exception {
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".xml")).toList()) {
                String xml = Files.readString(file);
                if (file.getFileName().toString().startsWith("100-resource-openfga")) {
                    xml = xml.replace("<cfg:storeName>midpoint</cfg:storeName>",
                            "<cfg:storeName>midpoint</cfg:storeName><cfg:allowFullSearch>true</cfg:allowFullSearch>");
                }
                container.withCopyToContainer(Transferable.of(xml),
                        "/opt/midpoint-dirs-docker-entrypoint/post-initial-objects/" + file.getFileName());
            }
        }
    }

    @AfterAll
    static void stopEnvironment() {
        if (midpoint != null) midpoint.stop();
        if (openfga != null) openfga.stop();
        if (postgres != null) postgres.stop();
        NETWORK.close();
    }

    // midPoint REST API

    private static HttpResponse<String> rest(String method, String path, String json) throws Exception {
        String auth = Base64.getEncoder().encodeToString(("administrator:" + ADMIN_PASSWORD).getBytes(StandardCharsets.UTF_8));
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(
                        "http://" + midpoint.getHost() + ":" + midpoint.getMappedPort(8080) + "/midpoint/ws/rest" + path))
                .header("Authorization", "Basic " + auth)
                .header("Accept", "application/json")
                .header("Content-Type", "application/json")
                .method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> ok(HttpResponse<String> response) {
        assertTrue(response.statusCode() < 300, () -> "midPoint returned " + response.statusCode() + ": " + response.body());
        return response;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> json(HttpResponse<String> response) throws Exception {
        return JSON.readValue(response.body(), Map.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    /** Assigns a role (RoleType) or an org (OrgType) to the user. */
    private static void assign(String userOid, String targetOid, String targetType) throws Exception {
        modifyAssignment(userOid, "add", targetOid, targetType);
    }

    /** Removes the user's assignment to the role (RoleType) or org (OrgType). */
    private static void unassign(String userOid, String targetOid, String targetType) throws Exception {
        modifyAssignment(userOid, "delete", targetOid, targetType);
    }

    /** midPoint REST: PATCH /users/{oid} with an objectModification on "assignment" (docs: "Modify user, assign role"). */
    private static void modifyAssignment(String userOid, String modificationType, String targetOid, String targetType)
            throws Exception {
        Map<String, Object> modification = Map.of("objectModification", Map.of("itemDelta", Map.of(
                "modificationType", modificationType,
                "path", "assignment",
                "value", Map.of("targetRef", Map.of("oid", targetOid, "type", targetType)))));
        ok(rest("PATCH", "/users/" + userOid, new String(JSON.writeValueAsBytes(modification), StandardCharsets.UTF_8)));
    }

    // OpenFGA

    private static Set<String> tuples() throws Exception {
        Set<String> found = new TreeSet<>();
        for (Tuple tuple : fga.read(new ClientReadRequest()).get().getTuples()) {
            found.add(tuple.getKey().getUser() + " " + tuple.getKey().getRelation() + " " + tuple.getKey().getObject());
        }
        return found;
    }

    private static boolean check(String user, String relation, String object) throws Exception {
        return fga.check(new ClientCheckRequest().user(user).relation(relation)._object(object)).get().getAllowed();
    }

    // The flow

    @Test
    @Order(1)
    void resourceTestSucceeds() throws Exception {
        Map<String, Object> result = json(ok(rest("POST", "/resources/" + RESOURCE_OID + "/test", null)));
        Map<String, Object> status = result.containsKey("object") ? map(result.get("object")) : result;
        assertEquals("success", status.get("status"), () -> "Resource test: " + result);
    }

    @Test
    @Order(2)
    void rolesAreProvisionedAsOpenFgaRoles() throws Exception {
        for (String oid : List.of(ROLE_CATALOG_VIEWER, ROLE_CATALOG_EDITOR, ROLE_CATALOG_ADMIN)) {
            Map<String, Object> role = map(json(ok(rest("GET", "/roles/" + oid, null))).get("role"));
            assertNotNull(role.get("linkRef"), () -> role.get("name") + " has no OpenFGA entitlement");
        }
    }

    @Test
    @Order(3)
    void assigningARoleGrantsItInOpenFga() throws Exception {
        // anne is a test user (src/test/resources/midpoint), without roles yet
        anneOid = USER_ANNE;
        assertEquals(Set.of(), tuples());

        assign(anneOid, ROLE_CATALOG_ADMIN, "RoleType");
        assertEquals(Set.of("user:anne assignee role:catalog-admin"), tuples());
        assertTrue(check("user:anne", "assignee", "role:catalog-admin"));
        assertFalse(check("user:anne", "assignee", "role:catalog-editor"));

        assign(anneOid, ROLE_CATALOG_VIEWER, "RoleType");
        assertEquals(Set.of("user:anne assignee role:catalog-admin", "user:anne assignee role:catalog-viewer"), tuples());
    }

    @Test
    @Order(4)
    void unassigningARoleRevokesItInOpenFga() throws Exception {
        unassign(anneOid, ROLE_CATALOG_ADMIN, "RoleType");
        assertEquals(Set.of("user:anne assignee role:catalog-viewer"), tuples());
        assertFalse(check("user:anne", "assignee", "role:catalog-admin"));
    }

    @Test
    @Order(5)
    void reconciliationRemovesWhatMidPointDidNotGrant() throws Exception {
        // Someone grants anne a role directly in OpenFGA
        fga.write(new ClientWriteRequest().writes(List.of(
                new ClientTupleKey().user("user:anne").relation("assignee")._object("role:catalog-editor")))).get();
        assertTrue(check("user:anne", "assignee", "role:catalog-editor"));

        ok(rest("PATCH", "/users/" + anneOid + "?options=reconcile", "{\"objectModification\":{}}"));
        assertEquals(Set.of("user:anne assignee role:catalog-viewer"), tuples());
        assertFalse(check("user:anne", "assignee", "role:catalog-editor"));
    }

    @Test
    @Order(6)
    void resourceReconciliationRemovesWhatMidPointDidNotGrant() throws Exception {
        fga.write(new ClientWriteRequest().writes(List.of(
                new ClientTupleKey().user("user:anne").relation("assignee")._object("role:catalog-admin")))).get();

        // A reconciliation task over the resource's accounts, as midPoint's scheduled reconciliations run
        HttpResponse<String> created = ok(rest("POST", "/tasks", "{\"task\":{\"name\":\"Reconcile OpenFGA accounts\","
                + "\"ownerRef\":{\"oid\":\"00000000-0000-0000-0000-000000000002\",\"type\":\"UserType\"},"
                + "\"executionState\":\"runnable\",\"activity\":{\"work\":{\"reconciliation\":{\"resourceObjects\":{"
                + "\"resourceRef\":{\"oid\":\"" + RESOURCE_OID + "\",\"type\":\"ResourceType\"},"
                + "\"kind\":\"account\",\"intent\":\"default\"}}}}}}"));
        String location = created.headers().firstValue("Location").orElseThrow();
        String taskOid = location.substring(location.lastIndexOf('/') + 1);

        Map<String, Object> task = null;
        for (int i = 0; i < 60; i++) {
            task = map(json(ok(rest("GET", "/tasks/" + taskOid, null))).get("task"));
            if ("closed".equals(task.get("executionState"))) {
                break;
            }
            Thread.sleep(1000);
        }
        Map<String, Object> finished = task;
        assertEquals("closed", finished.get("executionState"), () -> "Reconciliation did not finish: " + finished);
        assertEquals("success", finished.get("resultStatus"), () -> "Reconciliation failed: " + finished);

        assertEquals(Set.of("user:anne assignee role:catalog-viewer"), tuples());
        assertFalse(check("user:anne", "assignee", "role:catalog-admin"));
    }

    @Test
    @Order(7)
    void organizationMembershipIsProvisionedToo() throws Exception {
        Map<String, Object> org = map(json(ok(rest("GET", "/orgs/" + ORG_TWOGENIDENTITY_LABS, null))).get("org"));
        assertNotNull(org.get("linkRef"), "TwoGenIdentityLabs has no OpenFGA entitlement");

        assign(anneOid, ORG_TWOGENIDENTITY_LABS, "OrgType");
        assertEquals(Set.of("user:anne assignee role:catalog-viewer",
                "user:anne member organization:TwoGenIdentityLabs"), tuples());
        assertTrue(check("user:anne", "member", "organization:TwoGenIdentityLabs"));

        unassign(anneOid, ORG_TWOGENIDENTITY_LABS, "OrgType");
        assertEquals(Set.of("user:anne assignee role:catalog-viewer"), tuples());
        assertFalse(check("user:anne", "member", "organization:TwoGenIdentityLabs"));
    }

    @Test
    @Order(8)
    void deletingTheUserRemovesItsTuples() throws Exception {
        ok(rest("DELETE", "/users/" + anneOid, null));
        assertEquals(Set.of(), tuples());
        assertFalse(check("user:anne", "assignee", "role:catalog-viewer"));
    }
}
