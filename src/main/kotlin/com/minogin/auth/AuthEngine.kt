package com.minogin.auth

import com.minogin.auth.compiler.CompiledQuery
import com.minogin.auth.compiler.NamedParams
import com.minogin.auth.compiler.PostgresDialect
import com.minogin.auth.compiler.SqlCompiler
import com.minogin.auth.compiler.SqlDialect
import com.minogin.auth.schema.Schema
import java.sql.Connection
import java.util.concurrent.ConcurrentHashMap

/** A typed reference to an object or subject — the equivalent of OpenFGA's `type:id`. */
data class ObjectRef(val type: String, val id: Any)

/**
 * The public facade. Holds a [Schema], compiles checks lazily (and caches them), and runs
 * them against a JDBC [Connection] supplied by the host application.
 *
 * The single primitive mirrors the OpenFGA tuple `object#relation@subject`:
 *
 *     check(conn, subject = ObjectRef("user", 1), relation = "view", obj = ObjectRef("document", 10))
 *
 * `relation` is any define in the schema (a leaf relation or a computed one — there is no
 * separate "permission" concept). Applications are expected to wrap this primitive in a
 * thin, domain-specific facade of their own (e.g. `canView(session, docId)`); the library
 * deliberately ships only the general check.
 *
 * The engine never opens or owns a connection — like cube.js, it queries the database you
 * already have.
 */
class AuthEngine(schema: Schema, dialect: SqlDialect = PostgresDialect) {
    private val compiler = SqlCompiler(schema, dialect)
    private val cache = ConcurrentHashMap<String, CompiledQuery>()

    fun check(conn: Connection, subject: ObjectRef, relation: String, obj: ObjectRef): Boolean {
        val key = "${obj.type}#$relation@${subject.type}"
        val query = cache.getOrPut(key) { compiler.compileCheck(obj.type, relation, subject.type) }

        val (sql, order) = NamedParams.toPositional(query.sql)
        conn.prepareStatement(sql).use { ps ->
            order.forEachIndexed { i, param ->
                val value = when (param) {
                    CompiledQuery.OBJECT_ID -> obj.id
                    CompiledQuery.SUBJECT_ID -> subject.id
                    else -> error("Unknown parameter ':$param' in compiled query")
                }
                ps.setObject(i + 1, value)
            }
            ps.executeQuery().use { rs -> return rs.next() && rs.getBoolean(1) }
        }
    }
}
