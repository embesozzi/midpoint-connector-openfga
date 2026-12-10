package com.twogenidentity.connectors.openfga.mapping;

import com.twogenidentity.connectors.openfga.OpenFgaConfiguration;
import dev.openfga.sdk.api.model.TupleKey;
import org.identityconnectors.common.StringUtil;
import org.identityconnectors.framework.common.exceptions.ConnectorException;
import org.identityconnectors.framework.common.exceptions.InvalidAttributeValueException;
import org.identityconnectors.framework.common.objects.ObjectClass;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * How the connector's object classes and reference attributes map to OpenFGA types, relations and tuples.
 * <p>
 * OpenFGA stores tuples ({@code user relation object}), not objects. Each reference attribute of an object class
 * stands for one tuple shape. On {@code user.roles} the subject (the account) is the tuple's user:
 * {@code user:anne assignee role:admin}. On {@code role.parentRoles} the subject (the role) is the tuple's object:
 * {@code role:catalog-admin parent role:catalog-viewer} is a parent role of {@code catalog-viewer}.
 */
public final class OpenFgaMapping {

    public static final String USER = "user";
    public static final String ROLE = "role";
    public static final String GROUP = "group";
    public static final String ORGANIZATION = "organization";

    public static final String ATTR_ROLES = "roles";
    public static final String ATTR_GROUPS = "groups";
    public static final String ATTR_ORGANIZATIONS = "organizations";
    public static final String ATTR_PARENT_ROLES = "parentRoles";
    public static final String ATTR_MANAGED_ORGANIZATIONS = "managedOrganizations";

    /** A connector object class and the OpenFGA type it stands for. */
    public record ClassMapping(ObjectClass objectClass, String fgaType) {

        public String fgaObject(String id) {
            return fgaType + ":" + id;
        }

        /** The id of an OpenFGA object or user of this type, or empty for other types, usersets and wildcards. */
        public Optional<String> idOf(String fgaValue) {
            String prefix = fgaType + ":";
            if (fgaValue == null || !fgaValue.startsWith(prefix)) {
                return Optional.empty();
            }
            String id = fgaValue.substring(prefix.length());
            if (id.isEmpty() || id.equals("*") || id.contains("#")) {
                return Optional.empty();
            }
            return Optional.of(id);
        }
    }

    /**
     * A reference attribute: on objects of {@code subject}, it points to objects of {@code target} through
     * {@code relation}. {@code subjectIsTupleUser} tells which side of the tuple the subject is on.
     */
    public record Reference(String attribute, ClassMapping subject, ClassMapping target, String relation,
                            boolean subjectIsTupleUser) {

        public TupleKey tuple(String subjectId, String targetId) {
            return subjectIsTupleUser
                    ? new TupleKey().user(subject.fgaObject(subjectId)).relation(relation)._object(target.fgaObject(targetId))
                    : new TupleKey().user(target.fgaObject(targetId)).relation(relation)._object(subject.fgaObject(subjectId));
        }

        /** The OpenFGA type that defines the relation. */
        public String modelObjectType() {
            return subjectIsTupleUser ? target.fgaType() : subject.fgaType();
        }

        /** The type the relation must accept as a directly related user type. */
        public String modelUserType() {
            return subjectIsTupleUser ? subject.fgaType() : target.fgaType();
        }

        /** If the tuple has this reference's shape, the subject id and the target id it links. */
        public Optional<String[]> match(TupleKey key) {
            if (!relation.equals(key.getRelation())) {
                return Optional.empty();
            }
            String subjectSide = subjectIsTupleUser ? key.getUser() : key.getObject();
            String targetSide = subjectIsTupleUser ? key.getObject() : key.getUser();
            Optional<String> subjectId = subject.idOf(subjectSide);
            Optional<String> targetId = target.idOf(targetSide);
            if (subjectId.isEmpty() || targetId.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new String[]{subjectId.get(), targetId.get()});
        }
    }

    private final ClassMapping user;
    private final ClassMapping role;
    private final ClassMapping group;
    private final ClassMapping organization;
    private final Map<ObjectClass, List<Reference>> references;

    public OpenFgaMapping(OpenFgaConfiguration config) {
        this.user = new ClassMapping(new ObjectClass(USER), config.getUserType().trim());
        this.role = new ClassMapping(new ObjectClass(ROLE), config.getRoleType().trim());
        this.group = new ClassMapping(new ObjectClass(GROUP), config.getGroupType().trim());
        this.organization = new ClassMapping(new ObjectClass(ORGANIZATION), config.getOrganizationType().trim());
        List<Reference> userReferences = new ArrayList<>(List.of(
                new Reference(ATTR_ROLES, user, role, config.getUserRolesRelation().trim(), true),
                new Reference(ATTR_GROUPS, user, group, config.getUserGroupsRelation().trim(), true),
                new Reference(ATTR_ORGANIZATIONS, user, organization, config.getUserOrganizationsRelation().trim(), true)));
        // Optional reference: only when its relation is configured
        if (StringUtil.isNotBlank(config.getUserManagedOrganizationsRelation())) {
            userReferences.add(new Reference(ATTR_MANAGED_ORGANIZATIONS, user, organization,
                    config.getUserManagedOrganizationsRelation().trim(), true));
        }
        this.references = Map.of(
                user.objectClass(), List.copyOf(userReferences),
                role.objectClass(), List.of(
                        new Reference(ATTR_PARENT_ROLES, role, role, config.getRoleParentRolesRelation().trim(), false),
                        new Reference(ATTR_GROUPS, role, group, config.getRoleGroupsRelation().trim(), false)),
                group.objectClass(), List.of(),
                organization.objectClass(), List.of());
    }

    public List<ClassMapping> classes() {
        return List.of(user, role, group, organization);
    }

    public ClassMapping classMapping(ObjectClass objectClass) {
        for (ClassMapping mapping : classes()) {
            if (mapping.objectClass().equals(objectClass)) {
                return mapping;
            }
        }
        throw new ConnectorException("Unsupported object class " + objectClass.getObjectClassValue());
    }

    public List<Reference> references(ObjectClass objectClass) {
        classMapping(objectClass);
        return references.get(objectClass);
    }

    public Optional<Reference> reference(ObjectClass objectClass, String attribute) {
        return references(objectClass).stream().filter(r -> r.attribute().equals(attribute)).findFirst();
    }

    public List<Reference> allReferences() {
        return references.values().stream().flatMap(List::stream).toList();
    }

    /**
     * Checks that an id can be the id part of an OpenFGA object or user: not blank, no whitespace, ':' or '#'.
     * OpenFGA would reject such ids anyway, but with a message about the tuple rather than the attribute.
     */
    public static String checkId(String id, String what) {
        if (id == null || id.isBlank()) {
            throw new InvalidAttributeValueException(what + " is empty");
        }
        if (!id.matches("[^\\s:#]+")) {
            throw new InvalidAttributeValueException(what + " '" + id
                    + "' is not a valid OpenFGA id: it must not contain spaces, ':' or '#'. Map an identifier without them in midPoint.");
        }
        return id;
    }
}
