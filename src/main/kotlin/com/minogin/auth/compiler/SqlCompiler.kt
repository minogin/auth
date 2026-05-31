package com.minogin.auth.compiler

import com.minogin.auth.schema.AllOf
import com.minogin.auth.schema.AnyOf
import com.minogin.auth.schema.Condition
import com.minogin.auth.schema.From
import com.minogin.auth.schema.Not
import com.minogin.auth.schema.ObjectType
import com.minogin.auth.schema.PermExpr
import com.minogin.auth.schema.Ref
import com.minogin.auth.schema.Relation
import com.minogin.auth.schema.Schema
import com.minogin.auth.schema.Userset

/**
 * Compiles a check — "does subject of type S have relation R to object O?" — into a single
 * boolean SQL query against the existing tables described by [schema].
 *
 * `relation` may be any define: a leaf relation (SQL-bound) or a computed one. Leaf
 * relations become `EXISTS (...)` subqueries rooted at the object's base table, walking
 * their joins and requiring the subject column to equal `:subject_id`. A leaf only
 * contributes if its declared subject type matches the queried subject type; otherwise it
 * is `FALSE` (its column holds ids of a different type). Computed relations combine the
 * branches with `OR` / `AND` / `NOT`, and `from` hops into a related object.
 *
 * The object whose access is being tested is identified by an *object-id expression*,
 * threaded through compilation: `:object_id` at the top level, or a link column (e.g.
 * `documents.folder_id`) inside a `from` hop.
 */
class SqlCompiler(
    private val schema: Schema,
    @Suppress("unused") private val dialect: SqlDialect = PostgresDialect,
) {
    private val objectIdParam = ":${CompiledQuery.OBJECT_ID}"

    fun compileCheck(objectType: String, relation: String, subjectType: String): CompiledQuery {
        val type = schema.type(objectType)
        require(relation in type.relations || relation in type.permissions || relation in type.conditions) {
            "Object type '$objectType' has no relation '$relation'. " +
                "Relations: ${type.relations.keys}, permissions: ${type.permissions.keys}, conditions: ${type.conditions.keys}"
        }
        val predicate = compileRef(type, relation, objectIdParam, subjectType, ArrayDeque())
        return CompiledQuery("SELECT ($predicate) AS allowed")
    }

    private fun compileExpr(type: ObjectType, expr: PermExpr, objectId: String, subjectType: String, path: ArrayDeque<String>): String =
        when (expr) {
            is Ref -> compileRef(type, expr.name, objectId, subjectType, path)
            is AnyOf -> expr.terms.joinToString(" OR ", "(", ")") { compileExpr(type, it, objectId, subjectType, path) }
            is AllOf -> expr.terms.joinToString(" AND ", "(", ")") { compileExpr(type, it, objectId, subjectType, path) }
            is Not -> "(NOT ${compileExpr(type, expr.term, objectId, subjectType, path)})"
            is From -> compileFrom(type, expr, objectId, subjectType, path)
        }

    private fun compileRef(type: ObjectType, name: String, objectId: String, subjectType: String, path: ArrayDeque<String>): String {
        // Resolution order: object-local (relation, permission, condition) then global userset.
        type.relations[name]?.let { return relationExists(type, it, objectId, subjectType) }
        type.permissions[name]?.let { perm ->
            val key = "${type.name}#$name"
            check(key !in path) { "Relation cycle / unsupported recursion: ${(path + key).joinToString(" -> ")}" }
            path.addLast(key)
            val sql = compileExpr(type, perm.expr, objectId, subjectType, path)
            path.removeLast()
            return sql
        }
        type.conditions[name]?.let { return conditionExists(type, it, objectId) }
        schema.usersets[name]?.let { byType -> return usersetExists(byType[subjectType]) }
        error("'$name' is not a relation, permission, condition, or userset usable on object type '${type.name}'")
    }

    /** An object condition (ABAC): the object (identified by [objectId]) satisfies the filter. */
    private fun conditionExists(type: ObjectType, condition: Condition, objectId: String): String {
        val table = type.table ?: error("Object type '${type.name}' has no table; cannot compile conditions against it")
        return "EXISTS (SELECT 1 FROM $table WHERE $table.${type.idColumn} = $objectId AND (${condition.filter}))"
    }

    /** A userset: the subject (`:subject_id`) is a member of the global set. Null = no branch for this subject type. */
    private fun usersetExists(userset: Userset?): String {
        if (userset == null) return "FALSE"
        return "EXISTS (SELECT 1 FROM ${userset.table} " +
            "WHERE ${userset.table}.${userset.idColumn} = :${CompiledQuery.SUBJECT_ID} AND (${userset.filter}))"
    }

    /** A leaf relation: the object (identified by [objectId]) is directly related to `:subject_id`. */
    private fun relationExists(type: ObjectType, relation: Relation, objectId: String, subjectType: String): String {
        // A leaf binds one subject type; a mismatch (incl. object-valued relations used as a
        // terminal) can never grant access.
        if (relation.subjectType != subjectType) return "FALSE"

        val table = type.table ?: error("Object type '${type.name}' has no table; cannot compile checks against it")
        return buildString {
            append("EXISTS (SELECT 1 FROM ").append(table)
            for (join in relation.joins) {
                append(" JOIN ").append(join.table).append(" ON ").append(join.on)
            }
            append(" WHERE ").append(table).append('.').append(type.idColumn).append(" = ").append(objectId)
            append(" AND ").append(relation.subjectColumn).append(" = :").append(CompiledQuery.SUBJECT_ID).append(')')
        }
    }

    /** A `from` hop: evaluate `from.relation` on the object that `from.link` points to. */
    private fun compileFrom(type: ObjectType, from: From, objectId: String, subjectType: String, path: ArrayDeque<String>): String {
        val link = type.relations[from.link]
            ?: error("'${from.link}' is not a relation on object type '${type.name}' (required by 'from')")
        val target = schema.types[link.subjectType]
            ?: error("'from' link '${from.link}' on '${type.name}' points to unknown type '${link.subjectType}'")
        requireNotNull(target.table) {
            "'from' link '${from.link}' must point to an object type with a table, but '${target.name}' has none"
        }
        val table = type.table ?: error("Object type '${type.name}' has no table; cannot compile checks against it")

        // The related object's id lives in the link's subject column (a column reachable from
        // this object's table). Anchor the inner check there; the outer EXISTS keeps this
        // object's table in scope so the correlation resolves.
        val inner = compileRef(target, from.relation, link.subjectColumn, subjectType, path)
        return buildString {
            append("EXISTS (SELECT 1 FROM ").append(table)
            for (join in link.joins) {
                append(" JOIN ").append(join.table).append(" ON ").append(join.on)
            }
            append(" WHERE ").append(table).append('.').append(type.idColumn).append(" = ").append(objectId)
            append(" AND ").append(inner).append(')')
        }
    }
}
