package com.twogenidentity.connectors.openfga;

import com.twogenidentity.connectors.openfga.client.OpenFgaService;
import com.twogenidentity.connectors.openfga.mapping.OpenFgaMapping.ClassMapping;
import com.twogenidentity.connectors.openfga.mapping.OpenFgaMapping.Reference;
import com.twogenidentity.connectors.openfga.mapping.OpenFgaMapping;
import com.twogenidentity.connectors.openfga.search.OpenFgaFilterTranslator;
import dev.openfga.sdk.api.model.AuthorizationModel;
import dev.openfga.sdk.api.model.TupleKey;
import org.identityconnectors.common.StringUtil;
import org.identityconnectors.common.logging.Log;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.objects.Attribute;
import org.identityconnectors.framework.common.objects.AttributeDelta;
import org.identityconnectors.framework.common.objects.AttributeInfo;
import org.identityconnectors.framework.common.objects.AttributeInfoBuilder;
import org.identityconnectors.framework.common.objects.BaseConnectorObject;
import org.identityconnectors.framework.common.objects.ConnectorObject;
import org.identityconnectors.framework.common.objects.ConnectorObjectBuilder;
import org.identityconnectors.framework.common.objects.ConnectorObjectIdentification;
import org.identityconnectors.framework.common.objects.ConnectorObjectReference;
import org.identityconnectors.framework.common.objects.Name;
import org.identityconnectors.framework.common.objects.ObjectClass;
import org.identityconnectors.framework.common.objects.ObjectClassInfo;
import org.identityconnectors.framework.common.objects.ObjectClassInfoBuilder;
import org.identityconnectors.framework.common.objects.OperationOptions;
import org.identityconnectors.framework.common.objects.ResultsHandler;
import org.identityconnectors.framework.common.objects.Schema;
import org.identityconnectors.framework.common.objects.SchemaBuilder;
import org.identityconnectors.framework.common.objects.Uid;
import org.identityconnectors.framework.common.objects.filter.FilterTranslator;
import org.identityconnectors.framework.spi.Configuration;
import org.identityconnectors.framework.spi.ConnectorClass;
import org.identityconnectors.framework.spi.PoolableConnector;
import org.identityconnectors.framework.spi.operations.CreateOp;
import org.identityconnectors.framework.spi.operations.DeleteOp;
import org.identityconnectors.framework.spi.operations.SchemaOp;
import org.identityconnectors.framework.spi.operations.SearchOp;
import org.identityconnectors.framework.spi.operations.TestOp;
import org.identityconnectors.framework.spi.operations.UpdateDeltaOp;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * midPoint connector for OpenFGA.
 * <p>
 * OpenFGA stores relationship tuples, not objects, so objects exist virtually: an object of any id can be read,
 * and its reference attributes are the tuples it is part of. Creating an object writes its references, updating it
 * adds and removes tuples, and deleting it removes its references and the references to it, never other tuples.
 * A search without a filter lists only the objects that appear in at least one tuple. Renaming is not supported:
 * it would mean rewriting every tuple.
 */
@ConnectorClass(displayNameKey = "connector.display", configurationClass = OpenFgaConfiguration.class)
public class OpenFgaConnector implements PoolableConnector, TestOp, SchemaOp, CreateOp, UpdateDeltaOp, DeleteOp,
        SearchOp<String> {

    private static final Log LOG = Log.getLog(OpenFgaConnector.class);

    private OpenFgaConfiguration configuration;
    private OpenFgaMapping mapping;
    private OpenFgaService service;

    @Override
    public Configuration getConfiguration() {
        return configuration;
    }

    @Override
    public void init(Configuration configuration) {
        this.configuration = (OpenFgaConfiguration) configuration;
        this.mapping = new OpenFgaMapping(this.configuration);
        this.service = new OpenFgaService(this.configuration);
    }

    /** Only for tests: a connector around a given service. */
    void init(OpenFgaConfiguration configuration, OpenFgaService service) {
        this.configuration = configuration;
        this.mapping = new OpenFgaMapping(configuration);
        this.service = service;
    }

    @Override
    public void dispose() {
        // The SDK's HTTP client holds no resources that need closing
    }

    @Override
    public void checkAlive() {
        // Pooled instances stay usable: every call reports its own errors, and the store id never changes
    }

    // TestOp

    @Override
    public void test() {
        configuration.validate();
        service.ensureStore();
        AuthorizationModel model = service.readModel();
        OpenFgaService.checkModel(model, mapping);
        service.checkIdempotentWrites(mapping.references(new ObjectClass(OpenFgaMapping.USER)).get(0));
        if (StringUtil.isBlank(configuration.getAuthorizationModelId())) {
            // Not an error: the latest model is fine to start with, but a new model would apply at once
            LOG.warn("authorizationModelId is empty: using the store''s latest model {0}. "
                    + "Set authorizationModelId to pin it, so that a new model applies only when you change it",
                    model.getId());
        }
        LOG.ok("Test passed: store, model {0} and idempotent writes", model.getId());
    }

    // SchemaOp

    @Override
    public Schema schema() {
        SchemaBuilder builder = new SchemaBuilder(OpenFgaConnector.class);
        for (ClassMapping classMapping : mapping.classes()) {
            ObjectClassInfo info = objectClassInfo(classMapping);
            LOG.ok("Schema {0} (OpenFGA type {1}): {2}",
                    classMapping.objectClass().getObjectClassValue(), classMapping.fgaType(), info);
            builder.defineObjectClass(info);
        }
        return builder.build();
    }

    /** One object class: the OpenFGA id, and one reference attribute per configured relation. */
    private ObjectClassInfo objectClassInfo(ClassMapping classMapping) {
        String objectClass = classMapping.objectClass().getObjectClassValue();
        ObjectClassInfoBuilder builder = new ObjectClassInfoBuilder().setType(objectClass);

        // __UID__: the OpenFGA id (anne in user:anne). Optional: it is not present for create operations
        builder.addAttributeInfo(new AttributeInfoBuilder(Uid.NAME, String.class)
                .setNativeName("id").setRequired(false).setCreateable(false).setUpdateable(false).build());

        // __NAME__: the same OpenFGA id. Not updatable: a rename would rewrite every tuple
        builder.addAttributeInfo(new AttributeInfoBuilder(Name.NAME, String.class)
                .setNativeName("id").setRequired(true).setUpdateable(false).build());

        // References: one per configured relation, e.g. user.roles = the roles in user:<id> assignee role:<role>
        for (Reference reference : mapping.references(classMapping.objectClass())) {
            String target = reference.target().objectClass().getObjectClassValue();
            LOG.ok("Schema {0}.{1} -> {2} (relation {3})",
                    objectClass, reference.attribute(), target, reference.relation());
            builder.addAttributeInfo(new AttributeInfoBuilder(reference.attribute(), ConnectorObjectReference.class)
                    .setNativeName(reference.relation())
                    .setMultiValued(true)
                    .setReferencedObjectClassName(target)
                    .setRoleInReference(AttributeInfo.RoleInReference.SUBJECT.toString())
                    .build());
        }
        return builder.build();
    }

    // CreateOp

    @Override
    public Uid create(ObjectClass objectClass, Set<Attribute> attributes, OperationOptions options) {
        mapping.classMapping(objectClass);
        String id = null;
        for (Attribute attribute : attributes) {
            if (attribute.is(Name.NAME) || attribute.is(Uid.NAME)) {
                id = single(attribute);
            }
        }
        OpenFgaMapping.checkId(id, Name.NAME);

        List<TupleKey> writes = new ArrayList<>();
        for (Attribute attribute : attributes) {
            if (attribute.is(Name.NAME) || attribute.is(Uid.NAME)) {
                continue;
            }
            Reference reference = reference(objectClass, attribute.getName());
            for (String target : targetIds(reference, attribute.getValue())) {
                writes.add(reference.tuple(id, target));
            }
        }
        LOG.ok("Create {0} {1}: {2} tuples", objectClass.getObjectClassValue(), id, writes.size());
        service.write(writes, List.of());
        return new Uid(id);
    }

    // UpdateDeltaOp

    @Override
    public Set<AttributeDelta> updateDelta(ObjectClass objectClass, Uid uid, Set<AttributeDelta> deltas,
                                           OperationOptions options) {
        mapping.classMapping(objectClass);
        String id = OpenFgaMapping.checkId(uid.getUidValue(), Uid.NAME);

        List<TupleKey> writes = new ArrayList<>();
        List<TupleKey> deletes = new ArrayList<>();
        for (AttributeDelta delta : deltas) {
            if (delta.is(Name.NAME) || delta.is(Uid.NAME)) {
                List<Object> replace = delta.getValuesToReplace();
                if (replace != null && !(replace.size() == 1 && id.equals(String.valueOf(replace.get(0))))) {
                    throw new UnsupportedOperationException("Renaming is not supported: OpenFGA has no objects to rename, only tuples");
                }
                continue;
            }
            Reference reference = reference(objectClass, delta.getName());
            if (delta.getValuesToReplace() != null) {
                Set<String> wanted = targetIds(reference, delta.getValuesToReplace());
                Set<String> current = currentTargets(reference, id);
                wanted.stream().filter(t -> !current.contains(t)).forEach(t -> writes.add(reference.tuple(id, t)));
                current.stream().filter(t -> !wanted.contains(t)).forEach(t -> deletes.add(reference.tuple(id, t)));
            }
            if (delta.getValuesToAdd() != null) {
                targetIds(reference, delta.getValuesToAdd()).forEach(t -> writes.add(reference.tuple(id, t)));
            }
            if (delta.getValuesToRemove() != null) {
                targetIds(reference, delta.getValuesToRemove()).forEach(t -> deletes.add(reference.tuple(id, t)));
            }
        }
        LOG.ok("Update {0} {1}: write {2}, delete {3} tuples", objectClass.getObjectClassValue(), id, writes.size(), deletes.size());
        service.write(writes, deletes);
        return Set.of();
    }

    // DeleteOp

    /**
     * Deletes the tuples of the object that the connector manages: those with the shape of a reference, where the
     * object is the subject (its own references, e.g. a user's roles) or the target (references to it, e.g. the
     * users who have a role). Any other tuple of the object, written by another application with another type or
     * relation (user:anne owner document:x), is left untouched.
     */
    @Override
    public void delete(ObjectClass objectClass, Uid uid, OperationOptions options) {
        mapping.classMapping(objectClass);
        String id = OpenFgaMapping.checkId(uid.getUidValue(), Uid.NAME);

        Set<TupleKey> deletes = new LinkedHashSet<>();
        for (Reference reference : mapping.allReferences()) {
            if (reference.subject().objectClass().equals(objectClass)) {
                deletes.addAll(tuples(reference, id, true));
            }
            if (reference.target().objectClass().equals(objectClass)) {
                deletes.addAll(tuples(reference, id, false));
            }
        }

        LOG.ok("Delete {0} {1}: {2} tuples", objectClass.getObjectClassValue(), id, deletes.size());
        service.write(List.of(), new ArrayList<>(deletes));
    }

    // SearchOp

    @Override
    public FilterTranslator<String> createFilterTranslator(ObjectClass objectClass, OperationOptions options) {
        mapping.classMapping(objectClass);
        return new OpenFgaFilterTranslator();
    }

    @Override
    public void executeQuery(ObjectClass objectClass, String id, ResultsHandler handler, OperationOptions options) {
        ClassMapping classMapping = mapping.classMapping(objectClass);
        List<Reference> references = requested(objectClass, options);

        if (id != null) {
            // Objects exist virtually: an id that is valid in OpenFGA always finds its object
            if (isValidId(id)) {
                Map<String, Set<String>> values = new TreeMap<>();
                for (Reference reference : references) {
                    values.put(reference.attribute(), currentTargets(reference, id));
                }
                LOG.ok("Get {0} {1}: {2}", objectClass.getObjectClassValue(), id, values);
                handler.handle(connectorObject(classMapping, id, references, values));
            } else {
                LOG.ok("Get {0} {1}: not a valid OpenFGA id, no object", objectClass.getObjectClassValue(), id);
            }
            return;
        }

        // No filter: OpenFGA cannot list the objects of a type, so this means reading every tuple of the store
        if (!configuration.isAllowFullSearch()) {
            throw new UnsupportedOperationException("Listing all " + objectClass.getObjectClassValue()
                    + " objects reads every tuple of the OpenFGA store and is disabled. Search by name, reconcile users"
                    + " instead of the resource, or set allowFullSearch to true.");
        }
        // One pass over every tuple of the store collects the objects of this class and their references
        LOG.ok("Search {0}: reading every tuple of the store", objectClass.getObjectClassValue());
        Map<String, Map<String, Set<String>>> objects = new TreeMap<>();
        service.read(null, null, null, tuple -> {
            classMapping.idOf(tuple.getUser()).ifPresent(found -> objects.computeIfAbsent(found, k -> new TreeMap<>()));
            classMapping.idOf(tuple.getObject()).ifPresent(found -> objects.computeIfAbsent(found, k -> new TreeMap<>()));
            for (Reference reference : references) {
                reference.match(tuple).ifPresent(ids -> objects.computeIfAbsent(ids[0], k -> new TreeMap<>())
                        .computeIfAbsent(reference.attribute(), k -> new TreeSet<>()).add(ids[1]));
            }
        });
        LOG.ok("Search {0}: {1} objects found", objectClass.getObjectClassValue(), objects.size());
        for (Map.Entry<String, Map<String, Set<String>>> entry : objects.entrySet()) {
            LOG.ok("Found {0} {1}: {2}", objectClass.getObjectClassValue(), entry.getKey(), entry.getValue());
            if (!handler.handle(connectorObject(classMapping, entry.getKey(), references, entry.getValue()))) {
                return;
            }
        }
    }

    private List<Reference> requested(ObjectClass objectClass, OperationOptions options) {
        List<Reference> references = mapping.references(objectClass);
        if (options == null || options.getAttributesToGet() == null) {
            return references;
        }
        Set<String> wanted = Set.of(options.getAttributesToGet());
        return references.stream().filter(r -> wanted.contains(r.attribute())).toList();
    }

    private ConnectorObject connectorObject(ClassMapping classMapping, String id, List<Reference> references,
                                            Map<String, Set<String>> values) {
        ConnectorObjectBuilder builder = new ConnectorObjectBuilder()
                .setObjectClass(classMapping.objectClass())
                .setUid(id)
                .setName(id);
        for (Reference reference : references) {
            List<Object> refs = new ArrayList<>();
            for (String target : values.getOrDefault(reference.attribute(), Set.of())) {
                refs.add(new ConnectorObjectReference(new ConnectorObjectIdentification(
                        reference.target().objectClass(), Set.of(new Uid(target), new Name(target)))));
            }
            builder.addAttribute(reference.attribute(), refs);
        }
        return builder.build();
    }

    // Helpers

    private Reference reference(ObjectClass objectClass, String attribute) {
        return mapping.reference(objectClass, attribute).orElseThrow(() -> new InvalidAttributeValueException(
                "Unknown attribute " + attribute + " on " + objectClass.getObjectClassValue()));
    }

    /** The ids of the objects a reference currently points to, read from OpenFGA. */
    private Set<String> currentTargets(Reference reference, String id) {
        Set<String> targets = new TreeSet<>();
        for (TupleKey tuple : tuples(reference, id, true)) {
            reference.match(tuple).ifPresent(ids -> targets.add(ids[1]));
        }
        return targets;
    }

    /**
     * The tuples with the reference's shape where the object with this id is the subject (asSubject) or the target.
     * One read, on the side of the tuple where the object is: the Read API needs the user, or the full object.
     */
    private List<TupleKey> tuples(Reference reference, String id, boolean asSubject) {
        ClassMapping side = asSubject ? reference.subject() : reference.target();
        ClassMapping other = asSubject ? reference.target() : reference.subject();
        boolean onUserSide = asSubject == reference.subjectIsTupleUser();
        List<TupleKey> tuples = onUserSide
                ? service.read(side.fgaObject(id), reference.relation(), other.fgaType() + ":")
                : service.read(null, reference.relation(), side.fgaObject(id));
        int index = asSubject ? 0 : 1;
        return tuples.stream()
                .filter(tuple -> reference.match(tuple).map(ids -> ids[index].equals(id)).orElse(false))
                .toList();
    }

    /** The target ids of reference values: references sent by midPoint, or plain ids. */
    private static Set<String> targetIds(Reference reference, Collection<Object> values) {
        Set<String> ids = new LinkedHashSet<>();
        if (values == null) {
            return ids;
        }
        for (Object value : values) {
            String id;
            if (value instanceof ConnectorObjectReference ref) {
                BaseConnectorObject target = ref.getValue();
                ObjectClass expected = reference.target().objectClass();
                if (target.getObjectClass() != null && !expected.equals(target.getObjectClass())) {
                    throw new InvalidAttributeValueException(reference.attribute() + " references "
                            + expected.getObjectClassValue() + " objects, not " + target.getObjectClass().getObjectClassValue());
                }
                Attribute identifier = target.getAttributeByName(Uid.NAME) != null
                        ? target.getAttributeByName(Uid.NAME) : target.getAttributeByName(Name.NAME);
                if (identifier == null) {
                    throw new InvalidAttributeValueException(reference.attribute() + " has a value without __UID__ or __NAME__");
                }
                id = single(identifier);
            } else if (value instanceof String s) {
                id = s;
            } else {
                throw new InvalidAttributeValueException(reference.attribute() + " values must be references");
            }
            ids.add(OpenFgaMapping.checkId(id, reference.attribute() + " value"));
        }
        return ids;
    }

    private static String single(Attribute attribute) {
        List<Object> values = attribute.getValue();
        if (values == null || values.size() != 1 || values.get(0) == null) {
            throw new InvalidAttributeValueException(attribute.getName() + " must have exactly one value");
        }
        return values.get(0).toString();
    }

    private static boolean isValidId(String id) {
        return id != null && id.matches("[^\\s:#]+");
    }
}
