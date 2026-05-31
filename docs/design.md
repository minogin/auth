# Design

Authorization modeled as **OpenFGA semantics over your existing SQL** ("model B"): the schema
owns no storage; each construct describes how existing tables encode authorization, and the
compiler turns a check into one boolean SQL query.

## The four constructs

Everything in a schema is one of four kinds. Each maps to an OpenFGA concept and compiles to a
specific SQL shape. A bare name in a rewrite resolves to whichever kind declared it.

| Construct | OpenFGA concept | Rooted on | Declared in |
|-----------|-----------------|-----------|-------------|
| **relation** | a relation, tuples from a column/join | object | `relations` |
| **permission** (computed) | userset rewrite (`or`/`and`/`but not`) | — (composes others) | `relations` (a `define` with no `[...]` body) |
| **userset** | `system:root#name` (global set of subjects) | **subject** | `usersets` |
| **condition** | ABAC `condition` | object | `conditions` |

`from` (single-hop tuple-to-userset) is an operator, not a construct.

### relation

`define owner: [user] as documents.owner_id [via <table> on <cond>]*`

A leaf bound to SQL. `[type]` is the subject type; the subject lives in the column; `via` adds
joins. Object-valued relations (the `[folder]` link `from` traverses) are just leaves whose
`[type]` is an object type. Compiles to an `EXISTS` rooted at the object's table, requiring the
subject column to equal `:subject_id`. Contributes nothing if its subject type ≠ the queried
subject type (→ `FALSE`).

### permission

`define view: owner or orgMember but not banned`

A boolean rewrite over the other kinds. Compiles to `OR`/`AND`/`NOT` over their fragments.

### userset (`usersets` block, on a subject type)

`define admin where role = 'ADMIN'`

A **global set of subjects** defined by a filter over the type's table — OpenFGA's
`system:root#admin`, but with membership derived from a query instead of stored tuples. We never
materialize the `system:root` singleton; a userset compiles **subject-rooted** and
object-independent:

```sql
EXISTS (SELECT 1 FROM users WHERE users.id = :subject_id AND (role = 'ADMIN'))
```

This is what cleanly expresses a *global* role (admin of everything) without the synthetic
singleton + per-object link the OpenFGA pattern needs.

**Polymorphic / union by name.** The same userset name may be declared on several subject types
(`admin` on both `user` and `customer`). Together they form one userset of type `[user, customer]`
with a per-type filter. A check has exactly one subject type, so a reference compiles to the
branch matching that subject type (no match → `FALSE`). Same name = same concept = implicit union.

**Subtyping.** A userset satisfies `[user]` (every admin is a user).

### condition (`conditions` block, on an object type)

`define active where status = 'ACTIVE'`

An **attribute predicate on the object** — OpenFGA's ABAC `condition`, but sourced from a column
rather than request context. Compiles **object-rooted**:

```sql
EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND (status = 'ACTIVE'))
```

## Why usersets and conditions are separate

OpenFGA itself has two decision mechanisms — relationships (ReBAC) and conditions (ABAC) — bolted
together. Subject-side global sets map to **usersets**; object-side attribute checks map to
**conditions**. We keep them as distinct blocks so which OpenFGA concept (and which SQL rooting,
subject vs object) a name maps to is unambiguous from where it is declared.

## Scope of the singleton

One conceptual `system:root` is sufficient: it is a namespace that can host any number of global
usersets as separate names. Anything that needs a *scope* (admin of org 100) is not global — it
hangs off the real object via a relation + `from`, never the singleton. And since usersets compile
subject-rooted, the singleton does not physically exist at runtime.

## Example

```
type user as users
  usersets
    define admin where role = 'ADMIN'        # global userset (subject-rooted)

type document as documents
  conditions
    define active where status = 'ACTIVE'    # object condition (object-rooted)
  relations
    define owner: [user] as documents.owner_id
    define view: (owner or admin) and active
```

`view`, subject type `user`:

```sql
SELECT (
  (    EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND documents.owner_id = :subject_id)
    OR EXISTS (SELECT 1 FROM users     WHERE users.id = :subject_id AND (role = 'ADMIN'))
  )
  AND  EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND (status = 'ACTIVE'))
) AS allowed
```

## Name resolution

A bare name in a rewrite resolves in order: relation, permission, condition (all object-local),
then userset (global). First match wins.
