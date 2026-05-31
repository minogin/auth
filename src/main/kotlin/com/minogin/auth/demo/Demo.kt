package com.minogin.auth.demo

import com.minogin.auth.AuthEngine
import com.minogin.auth.ObjectRef
import com.minogin.auth.compiler.SqlCompiler
import java.sql.Connection

/**
 * A thin, domain-specific facade like an application would write on top of the general
 * [AuthEngine.check] primitive. The library ships no such facade — this is the intended
 * *usage pattern*: name methods in your domain's language, fix the object/subject types,
 * and pull the subject id from the session (here just passed in).
 */
class DocsAuthz(private val engine: AuthEngine, private val conn: Connection) {
    fun canView(userId: Int, docId: Int) = check(
        userId = userId,
        relation = "view",
        objType = "document",
        objId = docId
    )
    fun canViewWithParent(userId: Int, docId: Int) = check(userId, "viewWithParent", "document", docId)
    fun canEdit(userId: Int, docId: Int) = check(userId, "edit", "document", docId)
    fun isOwner(userId: Int, docId: Int) = check(userId, "owner", "document", docId)   // a leaf relation, not a "permission"
    fun canViewOrg(userId: Int, orgId: Int) = check(userId, "view", "organization", orgId)

    private fun check(userId: Int, relation: String, objType: String, objId: Int) =
        engine.check(conn, ObjectRef("user", userId), relation, ObjectRef(objType, objId))
}

/**
 * Playground. Connects to the local `auth` database, seeds the sample tables, and exercises
 * checks via the [DocsAuthz] facade. Edit `resources/sample.auth`, `resources/sample-data.sql`,
 * or the calls below, then re-run with `./gradlew run`.
 *
 * Connection (override via env): AUTH_JDBC_URL / AUTH_JDBC_USER / AUTH_JDBC_PASSWORD.
 */
fun main() {
    val url = System.getenv("AUTH_JDBC_URL") ?: "jdbc:postgresql://localhost:5432/auth"
    val user = System.getenv("AUTH_JDBC_USER") ?: "auth"
    val password = System.getenv("AUTH_JDBC_PASSWORD") ?: "auth"

    java.sql.DriverManager.getConnection(url, user, password).use { conn ->
        SampleData.seed(conn)
        println("Seeded sample data into $url\n")

        println("Generated SQL for document.view (subject type 'user'):")
        println("  " + SqlCompiler(SAMPLE_SCHEMA).compileCheck("document", "view", "user").sql + "\n")

        val authz = DocsAuthz(AuthEngine(SAMPLE_SCHEMA), conn)

        fun row(label: String, allowed: Boolean) = println("  [${if (allowed) "ALLOW" else "deny "}] $label")

        println("Checks via DocsAuthz facade:")
        row("user 1 view doc 10", authz.canView(1, 10))
        row("user 1 edit doc 10", authz.canEdit(1, 10))
        row("user 1 isOwner doc 10", authz.isOwner(1, 10))
        row("user 2 view doc 10", authz.canView(2, 10))
        row("user 2 edit doc 10", authz.canEdit(2, 10))
        row("user 2 isOwner doc 10", authz.isOwner(2, 10))
        row("user 3 edit doc 10", authz.canEdit(3, 10))
        row("user 4 view doc 10", authz.canView(4, 10))
        row("user 4 viewWithParent doc 10 (owns parent folder)", authz.canViewWithParent(4, 10))
        row("user 2 view org 100", authz.canViewOrg(2, 100))
        row("user 4 view org 100", authz.canViewOrg(4, 100))
    }
}
