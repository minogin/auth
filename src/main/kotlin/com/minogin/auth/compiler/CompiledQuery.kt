package com.minogin.auth.compiler

/**
 * A compiled access check. [sql] returns a single boolean column `allowed` and uses
 * named parameters `:object_id` and `:subject_id`. Use [NamedParams.toPositional] to bind
 * it to a JDBC [java.sql.PreparedStatement].
 */
data class CompiledQuery(val sql: String) {
    companion object {
        const val OBJECT_ID = "object_id"
        const val SUBJECT_ID = "subject_id"
    }
}

/** Translates `:name` placeholders to positional `?`, preserving binding order. */
object NamedParams {
    private val PLACEHOLDER = Regex(":(\\w+)")

    fun toPositional(sql: String): Pair<String, List<String>> {
        val order = mutableListOf<String>()
        val positional = PLACEHOLDER.replace(sql) { m ->
            order += m.groupValues[1]
            "?"
        }
        return positional to order
    }
}
