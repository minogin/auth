# auth

A declarative authorization library for the JVM. You describe your authorization model once —
object types, relations, permissions — as a schema, and the library compiles access checks into
SQL that runs against your **existing** database tables. Application code calls a single
primitive:

```kotlin
engine.check(conn, subject = ObjectRef("user", 1), relation = "view", obj = ObjectRef("document", 10))
```

## Why

Authorization logic tends to scatter across an application as ad‑hoc SQL predicates
(`WHERE user_id = ? AND role IN (...)`), duplicated and drifting per query. The relationship-based
model (objects, relations, permissions — as used by Google Zanzibar, OpenFGA, SpiceDB) solves the
modeling problem, but those systems run a **separate permission service with its own data store**:
you must replicate your data into it and keep the two in sync.

This library keeps the same model but **owns no storage**. You declare how your existing tables
encode relationships, and it generates SQL that reads them directly. There is no separate store
and nothing to synchronize.

|                     | OpenFGA / SpiceDB         | this library                 |
| ------------------- | ------------------------- | ---------------------------- |
| Authorization model | relationship-based        | relationship-based           |
| Data store          | dedicated tuple store     | your existing tables         |
| Synchronization     | required                  | none — read live             |
| A check resolves to | a graph walk in the store | one generated SQL query      |

## Status

Working spike, verified end-to-end against PostgreSQL. Not yet production-ready — see
[Limitations](#limitations).

## Concepts

A schema (a `.auth` file) declares object types and, under each, four kinds of construct. A check
asks: *does this subject have this relation to this object?* — and `relation` may be any of them.

| Construct      | Declared in  | Meaning                                              |
| -------------- | ------------ | ---------------------------------------------------- |
| **relation**   | `relations`  | a leaf bound to SQL — a foreign-key column or a join |
| **permission** | `relations`  | a boolean rewrite over other constructs              |
| **userset**    | `usersets`   | a global set of subjects defined by a filter         |
| **condition**  | `conditions` | an attribute predicate on the object                 |

```
model
  schema 1.1

type user as users
  usersets
    define admin where role = 'ADMIN'            # global subject set (e.g. a platform admin)

type organization as organizations
  relations
    define member: [user] as org_members.user_id
      via org_members on org_members.org_id = organizations.id
    define view: member

type document as documents
  conditions
    define active where status = 'ACTIVE'        # attribute predicate on the document
  relations
    define owner:  [user]   as documents.owner_id          # FK column
    define org:    [organization] as documents.org_id      # FK to another object
    define parent: [folder] as documents.folder_id         # FK to another object
    define orgMember: member from org                      # inherit org membership
    define view: (owner or orgMember or admin) and active
    define edit: owner or admin
```

### relations

`define <name>: [<subjectType>] as <column> [via <table> on <condition>]*`

A leaf bound to SQL. The subject id lives in `<column>`; each `via` adds a join. When `[<type>]`
names another object type (one with a table), the relation is an object link that `from` can
traverse. A relation contributes only when the subject's type matches `[<subjectType>]`.

### permissions

`define <name>: <expr>` where `<expr>` combines other constructs with `or`, `and`, `but not`,
parentheses, and `<relation> from <link>`.

`from` is a single-hop traversal: `viewer from parent` means "viewer of the object that `parent`
links to" — used for inheritance (a document inherits from its folder, an organization, etc.).

### usersets

`define <name> where <filter>`, declared on a subject type.

A global set of subjects whose membership is the filter applied to the type's table — for example,
a platform-wide admin (`role = 'ADMIN'`). It is object-independent and compiles to a check against
the subject, so referencing it in any permission grants access without per-object wiring.

A userset name may be declared on several subject types (e.g. `admin` over both `user` and
`customer`); together they form one set, and a check resolves to the branch matching the subject's
type. A userset satisfies a `[user]` restriction.

### conditions

`define <name> where <filter>`, declared on an object type.

An attribute predicate on the object being accessed (e.g. `status = 'ACTIVE'`). It compiles to a
check against the object's row and is typically combined with `and` to gate a relation
(`view: owner and active`).

## API

```kotlin
data class ObjectRef(val type: String, val id: Any)

class AuthEngine(schema: Schema, dialect: SqlDialect = PostgresDialect) {
    fun check(conn: Connection, subject: ObjectRef, relation: String, obj: ObjectRef): Boolean
}
```

`check` answers "does `subject` have `relation` to `obj`?" `relation` is any construct in the
schema. The engine never opens or owns a connection — you pass a JDBC `Connection` and it queries
your database. Compiled SQL is cached per `(objectType, relation, subjectType)`.

```kotlin
val engine = AuthEngine(SchemaParser.parseResource("/schema.auth"))
engine.check(conn, ObjectRef("user", 1), "view", ObjectRef("document", 10))   // true / false
```

Expose it to your application through a thin facade in your own vocabulary, pulling the subject id
from the session:

```kotlin
class DocsAuthz(private val engine: AuthEngine, private val conn: Connection) {
    fun canView(userId: Int, docId: Int) = engine.check(conn, ObjectRef("user", userId), "view", ObjectRef("document", docId))
    fun canEdit(userId: Int, docId: Int) = engine.check(conn, ObjectRef("user", userId), "edit", ObjectRef("document", docId))
}
```

## Generated SQL

A check compiles to a single boolean query. Each relation becomes an `EXISTS` rooted at the
object's table; `or` / `and` / `but not` become `OR` / `AND` / `AND NOT`; usersets are rooted at
the subject; conditions at the object. For `document.view` above (subject type `user`):

```sql
SELECT (
  (    EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND documents.owner_id = :subject_id)
    OR EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id
                 AND EXISTS (SELECT 1 FROM organizations JOIN org_members ON org_members.org_id = organizations.id
                             WHERE organizations.id = documents.org_id AND org_members.user_id = :subject_id))
    OR EXISTS (SELECT 1 FROM users WHERE users.id = :subject_id AND (role = 'ADMIN'))
  )
  AND EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND (status = 'ACTIVE'))
) AS allowed;
```

## Running

Requires JDK 21 and PostgreSQL.

**Demo / playground** — seeds sample tables into the `auth` database and runs live checks:

```sql
-- one-time, as the postgres superuser:
CREATE USER auth WITH PASSWORD 'auth';
CREATE DATABASE auth OWNER auth;
\connect auth
GRANT ALL ON SCHEMA public TO auth;
```

```bash
./gradlew run
```

Edit `src/main/resources/sample.auth` (schema), `src/main/resources/sample-data.sql` (data), or the
checks in `Demo.kt`, then re-run. Override the connection with `AUTH_JDBC_URL`, `AUTH_JDBC_USER`,
`AUTH_JDBC_PASSWORD`.

**Tests** — unit tests plus an end-to-end suite against the `auth_test` database:

```sql
CREATE USER auth_test WITH PASSWORD 'auth_test';
CREATE DATABASE auth_test OWNER auth_test;
\connect auth_test
GRANT ALL ON SCHEMA public TO auth_test;
```

```bash
./gradlew test
```

Override with `AUTH_TEST_JDBC_URL`, `AUTH_TEST_JDBC_USER`, `AUTH_TEST_JDBC_PASSWORD`.

## Project layout

```
src/main/kotlin/com/minogin/auth/
  AuthEngine.kt            # public facade: ObjectRef + check()
  schema/
    Schema.kt              # model: Schema, ObjectType, Relation, Permission, Userset, Condition
    SchemaParser.kt        # .auth grammar -> model
  compiler/
    SqlCompiler.kt         # model -> boolean SQL
    SqlDialect.kt          # dialect seam (PostgreSQL)
    CompiledQuery.kt       # SQL + named-parameter binding
src/main/resources/
  sample.auth              # sample schema
  sample-data.sql          # sample dataset
docs/design.md             # the construct model and its mapping to relationship-based authz
```

## Limitations

- **Recursive `from`** — traversal is single-hop. Arbitrarily nested hierarchies (folder → parent
  folder → …) require recursive SQL and are not yet supported.
- **`listObjects`** — only single-object checks exist. Compiling a permission to a `WHERE` filter
  ("which documents can this user view?") is planned.
- **Raw SQL bindings** — join, column, and filter expressions are raw SQL with hardcoded table
  names. This blocks table aliasing and identifier quoting; bindings will move to a structured
  form.
- **PostgreSQL only** — the dialect seam exists, but no other databases are implemented.
