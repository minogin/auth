package com.minogin.auth.compiler

/**
 * SQL dialect seam. Kept intentionally thin for the spike — PostgreSQL is the only
 * target and the compiler emits plain SQL. This exists so MySQL/SQLite can be added
 * later without touching the compiler core.
 *
 * Note: the spike does not quote identifiers, because joins and subject columns are
 * authored as raw SQL in the schema. Identifier quoting is a future hardening step.
 */
interface SqlDialect {
    val name: String
}

object PostgresDialect : SqlDialect {
    override val name = "postgresql"
}
