# MidPoint Connector for OpenFGA
[midPoint](https://evolveum.com/midpoint/) Identity Governance and Administration (IGA) manages identities, roles, and organizational assignments throughout their lifecycle.

[OpenFGA](https://openfga.dev/) evaluates access decisions based on relationships between users, roles, groups, and resources. These relationships need to follow the identity lifecycle: access must be provisioned, updated, and revoked as identities and organizational responsibilities change.

This integration connects midPoint with OpenFGA, bridging identity governance with relationship-based authorization.

midPoint governs identity assignments, while the integration provisions and reconciles the corresponding relationship tuples in OpenFGA, keeping runtime authorization aligned with governed access.

This connector is part of the [TwoGenIdentity](https://twogenidentity.com) technology stack, exploring in this case how identity governance with midPoint and fine-grained authorization with OpenFGA can work together.

### Capabilities

- Access provisioning: Synchronize role assignments, group memberships, organization memberships and managers, and role hierarchies.
- Reconciliation: Detect and correct differences between governed assignments and connector-managed relationships in OpenFGA.
- Flexible model mapping: Configure OpenFGA types and relations to match your authorization model.
- Shared store support: Preserve relationships managed by other applications.

### How it works

```mermaid
flowchart LR
    subgraph IGA["Identity Governance (IGA)"]
        MP["midPoint"]
        U["Users"]
        R["Roles"]
        O["Organizations"]
        MP --- U
        MP --- R
        MP --- O
    end

    C["OpenFGA Connector"]

    subgraph FGA["Fine-Grained Authorization (FGA)"]
        F["OpenFGA"]
        T["Relationship Tuples"]
        M["Authorization Model"]
        F --- T
        F --- M
    end

    MP --> C
    C --> F
```

When midPoint assigns the role `catalog-admin` to `anne`, the connector writes:

```
user:anne assignee role:catalog-admin
```

It reads, writes and deletes tuples with the [OpenFGA Java SDK](https://github.com/openfga/java-sdk), and exposes them to midPoint as **native references**.

## Authorization model

By default the connector works with this model ([model.dsl](config/openfga/model.dsl), [JSON](config/openfga/model.json)). Every type and relation name can be changed in the [configuration](#configuration), so your own model works as long as it has the same shape.

```
model
  schema 1.1

type user

type group
  relations
    define assignee: [user]

type organization
  relations
    define member: [user]
    define manager: [user]

type role
  relations
    define assignee: [user] or assignee from parent or assignee from parent_group
    define parent: [role]
    define parent_group: [group]
```

OpenFGA resolves the inheritance: the assignees of a role include the assignees of its parent roles and the members of the groups that have the role.

## Object classes

Each object class stands for an OpenFGA type. Its reference attributes stand for the tuples it is part of.

| Object class | OpenFGA type | midPoint | Reference attribute | Tuple written |
|---|---|---|---|---|
| `user` | `user` | account of a user | `roles` → `role` | `user:anne assignee role:editor` |
| | | | `groups` → `group` | `user:anne assignee group:analysts` |
| | | | `organizations` → `organization` | `user:anne member organization:acme` |
| | | | `managedOrganizations` → `organization` (optional) | `user:anne manager organization:acme` |
| `role` | `role` | entitlement (role) | `parentRoles` → `role` | `role:catalog-admin parent role:catalog-viewer` |
| | | | `groups` → `group` | `group:analysts parent_group role:catalog-viewer` |
| `group` | `group` | entitlement | | |
| `organization` | `organization` | entitlement or generic (org) | | |

`__UID__` and `__NAME__` are both the OpenFGA id: `anne` in `user:anne`. midPoint shows them as one attribute, `ri:id`.

midPoint names the object classes `ri:user`, `ri:role`, `ri:group` and `ri:organization`.

### How objects work

OpenFGA stores tuples, not objects. So in this connector, objects exist virtually:

* **Get** by id always finds the object, with the references it has in OpenFGA (possibly none).
* **Create** writes the object's references. An object without references writes nothing.
* **Update** writes the added references and deletes the removed ones, in one request. A replaced value list writes only the difference.
* **Delete** removes the object's references, on either side (a user's roles; the users who have a role). Tuples of other types or relations, written by other applications in the same store, are kept.
* **Search** by `__UID__` or `__NAME__` reads only that object's tuples. A search without a filter is refused unless `allowFullSearch` is set.

Writes are idempotent: adding a tuple that exists or removing one that is missing is not an error, so midPoint can retry and reconcile safely. Up to `maxTuplesPerWrite` tuples (100, the OpenFGA limit) are written atomically. Larger changes are sent in chunks, one after the other.

## Try it

The [midpoint-openfga-workshop](https://github.com/embesozzi/midpoint-openfga-workshop) runs midPoint and OpenFGA with the connector: assign roles and organizations in midPoint, and check the results in OpenFGA.

## Build

Requires Java 17+ and Maven.

```shell
make build    # mvn clean package -DskipTests
```

The connector bundle is `target/connector-openfga-<version>.jar`, with its dependencies included.

## Evaluate it in your environment

The connector is experimental (see [Considerations](#considerations)): evaluate it in a test environment only.

1. Copy the connector bundle to `icf-connectors` in the midPoint home directory and restart midPoint.
2. Start from the configuration in [config](config), also published with each [release](https://github.com/embesozzi/midpoint-connector-openfga/releases):
   * [config/midpoint](config/midpoint): the OpenFGA resource (set `apiUrl` and the store) and the **OpenFGA Role** and **OpenFGA Organization** archetypes. A role or org with one of these archetypes is provisioned to OpenFGA, and its members get `user:<name> assignee role:<role>` or `user:<name> member organization:<org>`. Org managers also get `user:<name> manager organization:<org>`. A role assigned an OpenFGA role becomes its child (role hierarchy): `role:<parent> parent role:<role>`, and OpenFGA resolves the inheritance.
   * [config/openfga](config/openfga): the authorization model, to create your store with.

In a resource definition, the connector type is `com.twogenidentity.connectors.openfga.OpenFgaConnector` (bundle `com.twogenidentity.connector-openfga`).

## Configuration

| Property | Description | Default |
|---|---|---|
| `apiUrl` | Base URL of the OpenFGA HTTP API | required |
| `storeId` | Store id. Set this or `storeName` | |
| `storeName` | Store name, looked up once. Exactly one store must have it | |
| `authorizationModelId` | Authorization model to use. Pin it outside test environments: see [Deployment guidance](#deployment-guidance) | latest model of the store |
| `connectTimeoutSeconds` | Connection timeout | `10` |
| `readTimeoutSeconds` | Response timeout | `30` |
| `maxTuplesPerWrite` | Tuples per write request, at most 100 | `100` |
| `allowFullSearch` | Allow listing all users or roles. OpenFGA cannot list objects, so this reads every tuple of the store: keep it `false` on large stores and reconcile users instead of the resource | `false` |
| `credentialsMethod` | `none`, `api_token` or `client_credentials` (see below) | `none` |

### Authentication

Use the method that matches your OpenFGA server's [authentication](https://openfga.dev/docs/getting-started/setup-openfga/configure-openfga#configuring-authentication). Secrets are stored encrypted by midPoint and never appear in messages or logs.

| Method | Properties |
|---|---|
| `none` | |
| `api_token` (pre-shared key) | `apiToken` |
| `client_credentials` (OAuth 2.0) | `clientId`, `clientSecret`, `apiTokenIssuer`, and optionally `apiAudience` and `scopes` |

### Model mapping

| Property | Tuple | Default |
|---|---|---|
| `userType` | type of accounts | `user` |
| `roleType` | type of the `role` object class | `role` |
| `groupType` | type of the `group` object class | `group` |
| `organizationType` | type of the `organization` object class | `organization` |
| `userRolesRelation` | `user:<account> <relation> role:<role>` | `assignee` |
| `userGroupsRelation` | `user:<account> <relation> group:<group>` | `assignee` |
| `userOrganizationsRelation` | `user:<account> <relation> organization:<org>` | `member` |
| `roleParentRolesRelation` | `role:<parent> <relation> role:<role>` | `parent` |
| `roleGroupsRelation` | `group:<group> <relation> role:<role>` | `parent_group` |
| `userManagedOrganizationsRelation` | `user:<account> <relation> organization:<org>` (optional) | empty |

Each relation must accept the other type directly in your model, for example `define assignee: [user]` on `role`.

## Compatibility

| | Versions |
|---|---|
| midPoint | 4.10 and later (native references need ConnId 1.6), tested end to end with 4.10.6 |
| ConnId | built against 1.6.0.0, tested with 1.6.0.0 (Java 17) and 1.7.0.0 (Java 21, which ConnId 1.7 requires) |
| OpenFGA | v1.10.0 and later (idempotent writes with `on_duplicate` and `on_missing`), tested with v1.10.0 and v1.23.0 |
| Java | 17 and later |

## Known limitations

* **Ids:** OpenFGA ids cannot contain spaces, `:` or `#`. The connector rejects such values with a clear error; map an identifier without them in midPoint.
* **Rename:** not supported, since it would mean rewriting every tuple of the object.
* **Live sync:** not supported yet.
* **Owner and approver:** not provisioned, since midPoint uses them for governance, not access. Use a role such as `catalog-admin` instead.

## Deployment guidance

Decisions to make before you connect midPoint to an OpenFGA store that applications rely on.

* **Pin the authorization model.** With `authorizationModelId` empty, the connector uses the store's latest model, so a newly written model applies at once. Set `authorizationModelId` to the model you tested with, and change it when you roll out a new model. The resource test warns in the midPoint log while it is empty.
* **Choose compatible identifiers.** OpenFGA IDs cannot contain spaces, : or #. The connector configuration maps midPoint's name attribute, so keep names compatible or map a technical identifier instead, such as a role's identifier.
* **Consider reconciliation scale.** Listing all users or roles reads every tuple in the store. Keep allowFullSearch set to false for large stores, and correct drift using a recomputation task with the reconcile option over midPoint's users, which reads only their own tuples.
* **Define drift management.** Reconciliation removes tuples midPoint did not grant, but it leaves an unlinked shadow for a role unknown to midPoint and does not touch tuples belonging to users unknown to midPoint. If the store must contain only users managed by midPoint, configure an unmatched reaction (for example, deleteResourceObject) on the account type and periodically clean up orphaned shadows.

## Testing

```shell
make test    # unit and integration tests, with OpenFGA in Docker
make e2e     # end-to-end test, with midPoint and OpenFGA in Docker
```

## Considerations

> [!CAUTION]
> **Experimental Version: This software is currently experimental and is provided AS IS without any warranties.**
>
> - Not recommended for production use
> - Issues and feedback should be reported via the GitHub issue tracker
> - Maintenance and response times are not guaranteed
>
> By using this experimental software, you acknowledge and accept these conditions.

## Commercial Support

Enterprise support, SLAs, and commercial features are available via [TwoGenIdentity](https://twogenidentity.com).
Originally designed and implemented by [Martin Besozzi](https://github.com/embesozzi).

## License

Copyright (c) 2026 TwoGenIdentity. Licensed under the [MIT License](LICENSE).
