# midPoint Connector for OpenFGA

Identity governance for fine-grained authorization: a [ConnId](https://connid.tirasa.net/) connector that extends [midPoint](https://evolveum.com/midpoint/) to govern relationship-based access in [OpenFGA](https://openfga.dev/).

## Overview

Fine-grained authorization platforms such as OpenFGA, based on Google's Zanzibar, decide whether a user may act on a resource from relationships: *anne is an assignee of the role catalog-admin*. Applications and APIs ask OpenFGA for those decisions at runtime. The relationships themselves still need governance: who grants them, on which policy, who reviews them, and who removes them when a person changes role or leaves.

This connector brings OpenFGA under Identity Governance and Administration (IGA). midPoint stays the source of truth for who should have which access, and the connector provisions that access to OpenFGA as relationship tuples: role assignments, group and organization memberships, and role hierarchies (parent roles). Reconciliation keeps OpenFGA aligned with midPoint, restoring missing relationships and removing the ones midPoint did not grant.

This connector is part of [TwoGenIdentity](https://twogenidentity.com) Research, exploring how identity governance with midPoint and fine-grained authorization with OpenFGA can work together.

### Capabilities

- **Govern access in OpenFGA**: roles, groups and organizations assigned in midPoint become OpenFGA relationships, and are removed when the access is revoked.
- **Keep OpenFGA aligned**: reconciliation removes access that midPoint did not grant and restores what is missing.
- **Fit your authorization model**: the OpenFGA types and relations are configurable.
- **Coexist with your applications**: the connector only changes its own relationships in a shared store.

### How it works

```mermaid
flowchart LR
    midpoint["midPoint (IGA)<br/>users, roles and organizations"]
    connector["OpenFGA connector"]
    openfga["OpenFGA (ReBAC)<br/>authorization model:<br/>user, role, group, organization"]
    midpoint --> connector --> openfga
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
   * [config/midpoint](config/midpoint): the OpenFGA resource (set `apiUrl` and the store) and the **OpenFGA Role** and **OpenFGA Organization** archetypes. A role or org with one of these archetypes is provisioned to OpenFGA, and its members get `user:<name> assignee role:<role>` or `user:<name> member organization:<org>`.
   * [config/openfga](config/openfga): the authorization model, to create your store with.

In a resource definition, the connector type is `com.twogenidentity.connectors.openfga.OpenFgaConnector` (bundle `com.twogenidentity.connector-openfga`).

## Configuration

| Property | Description | Default |
|---|---|---|
| `apiUrl` | Base URL of the OpenFGA HTTP API | required |
| `storeId` | Store id. Set this or `storeName` | |
| `storeName` | Store name, looked up once. Exactly one store must have it | |
| `authorizationModelId` | Authorization model to use | latest model of the store |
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

Each relation must accept the other type directly in your model, for example `define assignee: [user]` on `role`.

## Compatibility

| | Versions |
|---|---|
| midPoint | 4.10 and later (native references need ConnId 1.6), tested end to end with 4.10.6 |
| ConnId | built against 1.6.0.0, tested with 1.6.0.0 and 1.7.0.0 |
| OpenFGA | v1.10.0 and later (idempotent writes with `on_duplicate` and `on_missing`), tested with v1.10.0 and v1.23.0 |
| Java | 17 and later |

## Known limitations

* **Ids:** OpenFGA ids cannot contain spaces, `:` or `#`. The connector rejects such values with a clear error; map an identifier without them in midPoint.
* **Rename:** not supported, since it would mean rewriting every tuple of the object.
* **Live sync:** not supported yet.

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
