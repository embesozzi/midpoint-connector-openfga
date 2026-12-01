package com.twogenidentity.connectors.openfga.client;

import com.twogenidentity.connectors.openfga.OpenFgaConfiguration;
import com.twogenidentity.connectors.openfga.config.CredentialsMethod;
import com.twogenidentity.connectors.openfga.mapping.OpenFgaMapping;
import dev.openfga.sdk.api.client.OpenFgaClient;
import dev.openfga.sdk.api.client.model.ClientListStoresResponse;
import dev.openfga.sdk.api.client.model.ClientReadRequest;
import dev.openfga.sdk.api.client.model.ClientReadResponse;
import dev.openfga.sdk.api.client.model.ClientTupleKey;
import dev.openfga.sdk.api.client.model.ClientTupleKeyWithoutCondition;
import dev.openfga.sdk.api.client.model.ClientWriteRequest;
import dev.openfga.sdk.api.configuration.ApiToken;
import dev.openfga.sdk.api.configuration.ClientConfiguration;
import dev.openfga.sdk.api.configuration.ClientCredentials;
import dev.openfga.sdk.api.configuration.ClientListStoresOptions;
import dev.openfga.sdk.api.configuration.ClientReadOptions;
import dev.openfga.sdk.api.configuration.ClientWriteOptions;
import dev.openfga.sdk.api.configuration.Credentials;
import dev.openfga.sdk.api.model.AuthorizationModel;
import dev.openfga.sdk.api.model.ConsistencyPreference;
import dev.openfga.sdk.api.model.RelationMetadata;
import dev.openfga.sdk.api.model.RelationReference;
import dev.openfga.sdk.api.model.Store;
import dev.openfga.sdk.api.model.Tuple;
import dev.openfga.sdk.api.model.TupleKey;
import dev.openfga.sdk.api.model.TypeDefinition;
import dev.openfga.sdk.api.model.WriteRequestDeletes;
import dev.openfga.sdk.api.model.WriteRequestWrites;
import dev.openfga.sdk.errors.FgaInvalidParameterException;
import org.identityconnectors.common.StringUtil;
import org.identityconnectors.common.logging.Log;
import org.identityconnectors.common.security.GuardedString;
import org.identityconnectors.framework.common.exceptions.ConfigurationException;
import org.identityconnectors.framework.common.exceptions.ConnectorException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * The connector's only door to OpenFGA: resolves the store and the model, reads tuples page by page and writes them
 * idempotently. Every SDK error goes through {@link OpenFgaErrors}.
 */
public class OpenFgaService {

    private static final Log LOG = Log.getLog(OpenFgaService.class);
    private static final int READ_PAGE_SIZE = 100;
    /** A tuple that never exists, deleted with onMissing=ignore to check that the server supports it. */
    static final String PROBE_ID = "midpoint-connector-openfga-probe";

    private final OpenFgaConfiguration config;
    private final OpenFgaClient client;
    private volatile boolean storeResolved;

    public OpenFgaService(OpenFgaConfiguration config) {
        this.config = config;
        try {
            ClientConfiguration clientConfiguration = new ClientConfiguration()
                    .apiUrl(config.getApiUrl().trim())
                    .credentials(credentials(config))
                    .connectTimeout(Duration.ofSeconds(config.getConnectTimeoutSeconds()))
                    .readTimeout(Duration.ofSeconds(config.getReadTimeoutSeconds()));
            if (StringUtil.isNotBlank(config.getStoreId())) {
                clientConfiguration.storeId(config.getStoreId().trim());
                storeResolved = true;
            }
            if (StringUtil.isNotBlank(config.getAuthorizationModelId())) {
                clientConfiguration.authorizationModelId(config.getAuthorizationModelId().trim());
            }
            this.client = new OpenFgaClient(clientConfiguration);
        } catch (FgaInvalidParameterException e) {
            throw new ConfigurationException("Invalid OpenFGA client configuration: " + e.getMessage(), e);
        }
        LOG.ok("OpenFGA client for {0}, credentials method {1}", config.getApiUrl(),
                CredentialsMethod.parse(config.getCredentialsMethod()).value());
    }

    /** Only for tests: a service around a given client. */
    OpenFgaService(OpenFgaConfiguration config, OpenFgaClient client) {
        this.config = config;
        this.client = client;
        this.storeResolved = true;
    }

    static Credentials credentials(OpenFgaConfiguration config) {
        return switch (CredentialsMethod.parse(config.getCredentialsMethod())) {
            case NONE -> new Credentials();
            case API_TOKEN -> new Credentials(new ApiToken(reveal(config.getApiToken())));
            case CLIENT_CREDENTIALS -> new Credentials(new ClientCredentials()
                    .clientId(config.getClientId().trim())
                    .clientSecret(reveal(config.getClientSecret()))
                    .apiTokenIssuer(config.getApiTokenIssuer().trim())
                    .apiAudience(StringUtil.isBlank(config.getApiAudience()) ? null : config.getApiAudience().trim())
                    .scopes(StringUtil.isBlank(config.getScopes()) ? null : config.getScopes().trim()));
        };
    }

    private static String reveal(GuardedString secret) {
        StringBuilder sb = new StringBuilder();
        secret.access(chars -> sb.append(chars));
        return sb.toString();
    }

    // Store and model

    /** Resolves storeName to a store id once. Fails if no store or more than one store has that name. */
    public void ensureStore() {
        if (storeResolved) {
            return;
        }
        synchronized (this) {
            if (storeResolved) {
                return;
            }
            String name = config.getStoreName().trim();
            List<Store> matches = new ArrayList<>();
            String token = null;
            do {
                ClientListStoresOptions options = new ClientListStoresOptions().pageSize(READ_PAGE_SIZE);
                if (token != null) {
                    options.continuationToken(token);
                }
                ClientListStoresResponse response = call("list stores", () -> client.listStores(options));
                for (Store store : response.getStores()) {
                    if (name.equals(store.getName())) {
                        matches.add(store);
                    }
                }
                token = StringUtil.isBlank(response.getContinuationToken()) ? null : response.getContinuationToken();
            } while (token != null);

            if (matches.isEmpty()) {
                throw new ConfigurationException("No OpenFGA store named '" + name + "'");
            }
            if (matches.size() > 1) {
                throw new ConfigurationException(matches.size() + " OpenFGA stores are named '" + name
                        + "': set storeId instead");
            }
            client.setStoreId(matches.get(0).getId());
            storeResolved = true;
            LOG.ok("Store ''{0}'' is {1}", name, matches.get(0).getId());
        }
    }

    /** The configured authorization model, or the latest one when none is configured. */
    public AuthorizationModel readModel() {
        ensureStore();
        AuthorizationModel model = StringUtil.isNotBlank(config.getAuthorizationModelId())
                ? call("read authorization model", client::readAuthorizationModel).getAuthorizationModel()
                : call("read latest authorization model", client::readLatestAuthorizationModel).getAuthorizationModel();
        if (model == null) {
            throw new ConfigurationException("The OpenFGA store has no authorization model");
        }
        return model;
    }

    /**
     * Checks the model against the mapping: every configured type exists, and every relation exists on its type and
     * accepts the other side directly (for example {@code role#assignee} accepts {@code user}).
     */
    public static void checkModel(AuthorizationModel model, OpenFgaMapping mapping) {
        List<String> problems = new ArrayList<>();
        LOG.ok("Model {0}: checking the connector mapping", model.getId());
        for (OpenFgaMapping.ClassMapping classMapping : mapping.classes()) {
            if (typeDefinition(model, classMapping.fgaType()) == null) {
                problems.add("type '" + classMapping.fgaType() + "' (object class "
                        + classMapping.objectClass().getObjectClassValue() + ") is not in the model");
            } else {
                LOG.ok("Model: type {0} found, for the object class {1}", classMapping.fgaType(),
                        classMapping.objectClass().getObjectClassValue());
            }
        }
        for (OpenFgaMapping.Reference reference : mapping.allReferences()) {
            TypeDefinition type = typeDefinition(model, reference.modelObjectType());
            if (type == null) {
                continue;
            }
            String where = reference.subject().objectClass().getObjectClassValue() + "." + reference.attribute();
            if (type.getRelations() == null || !type.getRelations().containsKey(reference.relation())) {
                problems.add("relation '" + reference.relation() + "' (" + where + ") is not defined on type '"
                        + type.getType() + "'");
                continue;
            }
            Map<String, RelationMetadata> metadata = type.getMetadata() != null ? type.getMetadata().getRelations() : null;
            RelationMetadata relation = metadata != null ? metadata.get(reference.relation()) : null;
            boolean accepted = relation != null && relation.getDirectlyRelatedUserTypes() != null
                    && relation.getDirectlyRelatedUserTypes().stream().anyMatch(r -> directly(r, reference.modelUserType()));
            if (!accepted) {
                problems.add("relation '" + type.getType() + "#" + reference.relation() + "' (" + where
                        + ") does not accept '" + reference.modelUserType() + "' directly");
            } else {
                LOG.ok("Model: relation {0}#{1} accepts {2}, for {3}", type.getType(), reference.relation(),
                        reference.modelUserType(), where);
            }
        }
        if (!problems.isEmpty()) {
            LOG.error("Model {0} does not match the connector mapping: {1}", model.getId(), String.join("; ", problems));
            throw new ConfigurationException("The OpenFGA model does not match the connector configuration: "
                    + String.join("; ", problems));
        }
    }

    private static boolean directly(RelationReference reference, String userType) {
        return userType.equals(reference.getType()) && reference.getRelation() == null && reference.getWildcard() == null;
    }

    private static TypeDefinition typeDefinition(AuthorizationModel model, String type) {
        return model.getTypeDefinitions().stream().filter(t -> type.equals(t.getType())).findFirst().orElse(null);
    }

    /**
     * Checks that the server ignores the deletion of a missing tuple when asked to (onMissing=ignore, in recent
     * OpenFGA versions). It deletes a tuple that never exists, so it changes nothing.
     */
    public void checkIdempotentWrites(OpenFgaMapping.Reference reference) {
        TupleKey probe = reference.tuple(PROBE_ID, PROBE_ID);
        try {
            write(List.of(), List.of(probe));
        } catch (RuntimeException e) {
            throw new ConfigurationException("The OpenFGA server does not support idempotent writes "
                    + "(on_duplicate/on_missing). Upgrade OpenFGA. Cause: " + e.getMessage(), e);
        }
    }

    // Tuples

    /** Every tuple matching the filter, page by page. With an empty filter, every tuple in the store. */
    public void read(String user, String relation, String object, Consumer<TupleKey> consumer) {
        ensureStore();
        ClientReadRequest request = new ClientReadRequest().user(user).relation(relation)._object(object);
        String token = null;
        int tuples = 0;
        int pages = 0;
        do {
            ClientReadOptions options = new ClientReadOptions()
                    .pageSize(READ_PAGE_SIZE)
                    .consistency(ConsistencyPreference.HIGHER_CONSISTENCY);
            if (token != null) {
                options.continuationToken(token);
            }
            ClientReadResponse response = call("read tuples", () -> client.read(request, options));
            for (Tuple tuple : response.getTuples()) {
                consumer.accept(tuple.getKey());
                tuples++;
            }
            pages++;
            token = StringUtil.isBlank(response.getContinuationToken()) ? null : response.getContinuationToken();
        } while (token != null);
        LOG.ok("Read tuples (user={0}, relation={1}, object={2}): {3} tuples, {4} pages",
                user == null ? "*" : user, relation == null ? "*" : relation, object == null ? "*" : object, tuples, pages);
    }

    public List<TupleKey> read(String user, String relation, String object) {
        List<TupleKey> tuples = new ArrayList<>();
        read(user, relation, object, tuples::add);
        return tuples;
    }

    /**
     * Writes and deletes tuples idempotently: writing a tuple that exists or deleting one that is missing is not an
     * error. Up to maxTuplesPerWrite tuples go in one atomic request; more are sent in chunks of that size, one
     * after the other, and the first failing chunk throws (retrying is safe, since writes are idempotent).
     */
    public void write(List<TupleKey> writes, List<TupleKey> deletes) {
        if (writes.isEmpty() && deletes.isEmpty()) {
            return;
        }
        ensureStore();
        int max = config.getMaxTuplesPerWrite();
        List<Object> all = new ArrayList<>(writes.size() + deletes.size());
        all.addAll(writes.stream().map(t -> new ClientTupleKey().user(t.getUser()).relation(t.getRelation())._object(t.getObject())).toList());
        all.addAll(deletes.stream().map(t -> new ClientTupleKeyWithoutCondition().user(t.getUser()).relation(t.getRelation())._object(t.getObject())).toList());

        for (int from = 0; from < all.size(); from += max) {
            List<Object> chunk = all.subList(from, Math.min(all.size(), from + max));
            List<ClientTupleKey> chunkWrites = new ArrayList<>();
            List<ClientTupleKeyWithoutCondition> chunkDeletes = new ArrayList<>();
            for (Object tuple : chunk) {
                if (tuple instanceof ClientTupleKey w) {
                    chunkWrites.add(w);
                } else {
                    chunkDeletes.add((ClientTupleKeyWithoutCondition) tuple);
                }
            }
            ClientWriteRequest request = new ClientWriteRequest();
            if (!chunkWrites.isEmpty()) {
                request.writes(chunkWrites);
            }
            if (!chunkDeletes.isEmpty()) {
                request.deletes(chunkDeletes);
            }
            ClientWriteOptions options = new ClientWriteOptions()
                    .onDuplicate(WriteRequestWrites.OnDuplicateEnum.IGNORE)
                    .onMissing(WriteRequestDeletes.OnMissingEnum.IGNORE);
            call("write tuples", () -> client.write(request, options));
            for (ClientTupleKey t : chunkWrites) {
                LOG.ok("Wrote tuple {0} {1} {2}", t.getUser(), t.getRelation(), t.getObject());
            }
            for (ClientTupleKeyWithoutCondition t : chunkDeletes) {
                LOG.ok("Deleted tuple {0} {1} {2}", t.getUser(), t.getRelation(), t.getObject());
            }
        }
    }

    // SDK calls

    @FunctionalInterface
    interface SdkCall<T> {
        CompletableFuture<T> call() throws FgaInvalidParameterException;
    }

    private static <T> T call(String operation, SdkCall<T> call) {
        try {
            return call.call().get();
        } catch (ConnectorException e) {
            throw e;
        } catch (Exception e) {
            throw OpenFgaErrors.map(operation, e);
        }
    }
}
