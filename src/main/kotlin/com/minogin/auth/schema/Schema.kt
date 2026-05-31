package com.minogin.auth.schema

/**
 * An authorization schema: a set of object types, each describing how an existing
 * database table relates objects to subjects (users) and what permissions those
 * relations grant.
 *
 * This is the "model B" approach (the cube.js analogy): the schema does not own any
 * tables. It *describes* how your existing tables already encode relationships, and
 * the compiler turns that description into SQL against those tables.
 */
data class Schema(
    val types: Map<String, ObjectType>,
    /** Global usersets, keyed by name then by subject type (one name may span several subject types). */
    val usersets: Map<String, Map<String, Userset>> = emptyMap(),
) {
    fun type(name: String): ObjectType =
        types[name] ?: error("Unknown object type '$name'. Known: ${types.keys}")
}

/**
 * An object type. [table] is the base table checks resolve against; it is null for
 * subject-only types (e.g. `user`) that are never the object of a check. [idColumn] is
 * the primary key used to locate a single object by id during a check.
 */
data class ObjectType(
    val name: String,
    val table: String?,
    val idColumn: String,
    val relations: Map<String, Relation>,
    val permissions: Map<String, Permission>,
    val conditions: Map<String, Condition> = emptyMap(),
)

/**
 * A global set of subjects (OpenFGA's `system:root#name`) defined by a SQL [filter] over the
 * subject type's [table]. Object-independent; compiles subject-rooted against [idColumn].
 */
data class Userset(
    val name: String,
    val subjectType: String,
    val table: String,
    val idColumn: String,
    val filter: String,
)

/** An attribute predicate on an object (OpenFGA's ABAC condition); [filter] is raw SQL on the object's table. */
data class Condition(val name: String, val filter: String)

/**
 * A relation connects an object to a subject (ultimately a user) by walking from the
 * object's base table through zero or more [joins] and comparing [subjectColumn] to
 * the queried user id.
 *
 * Example — `orgMember` on `document`:
 *   joins         = [ Join("org_members", "org_members.org_id = documents.org_id") ]
 *   subjectColumn = "org_members.user_id"
 */
data class Relation(
    val name: String,
    val subjectType: String,
    val joins: List<Join>,
    val subjectColumn: String,
)

/** A single SQL join step. [on] is a raw SQL boolean expression written against the schema's tables. */
data class Join(val table: String, val on: String)

/** A permission is a boolean rewrite [expr] over relations and other permissions. */
data class Permission(val name: String, val expr: PermExpr)

/** Permission rewrite expression (Zanzibar-style userset rewrite, expressed in SQL boolean terms). */
sealed interface PermExpr

/** A reference to a relation or another permission on the same object type, resolved at compile time. */
data class Ref(val name: String) : PermExpr

/** True if any term holds (compiles to `OR`). */
data class AnyOf(val terms: List<PermExpr>) : PermExpr

/** True if all terms hold (compiles to `AND`). */
data class AllOf(val terms: List<PermExpr>) : PermExpr

/** Negation (compiles to `NOT`). */
data class Not(val term: PermExpr) : PermExpr

/**
 * Tuple-to-userset (OpenFGA's `relation from link`): evaluate [relation] on the object that
 * this object's object-valued relation [link] points to. E.g. `viewer from parent` — "viewer
 * of the folder that is this document's parent". Single-hop.
 */
data class From(val relation: String, val link: String) : PermExpr
