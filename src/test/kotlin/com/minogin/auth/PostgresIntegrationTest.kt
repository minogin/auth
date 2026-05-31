package com.minogin.auth

import com.minogin.auth.demo.SAMPLE_SCHEMA
import com.minogin.auth.demo.SampleData
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End-to-end proof: the compiled SQL runs against a real PostgreSQL instance seeded with
 * the sample dataset and returns correct allow/deny decisions.
 *
 * Defaults to the local `auth_test` database (user/pass `auth_test`); override via env
 * AUTH_TEST_JDBC_URL / AUTH_TEST_JDBC_USER / AUTH_TEST_JDBC_PASSWORD.
 */
class PostgresIntegrationTest {
    private lateinit var conn: Connection
    private val engine = AuthEngine(SAMPLE_SCHEMA)

    @BeforeTest
    fun setUp() {
        conn = DriverManager.getConnection(
            System.getenv("AUTH_TEST_JDBC_URL") ?: "jdbc:postgresql://localhost:5432/auth_test",
            System.getenv("AUTH_TEST_JDBC_USER") ?: "auth_test",
            System.getenv("AUTH_TEST_JDBC_PASSWORD") ?: "auth_test",
        )
        SampleData.seed(conn)
    }

    @AfterTest
    fun tearDown() {
        if (::conn.isInitialized) conn.close()
    }

    private fun canView(userId: Int) = engine.check(conn, ObjectRef("user", userId), "view", ObjectRef("document", 10))
    private fun canEdit(userId: Int) = engine.check(conn, ObjectRef("user", userId), "edit", ObjectRef("document", 10))

    @Test
    fun `owner can view and edit`() {
        assertTrue(canView(1))
        assertTrue(canEdit(1))
    }

    @Test
    fun `plain org member can view but not edit`() {
        assertTrue(canView(2))
        assertFalse(canEdit(2))
    }

    @Test
    fun `org admin can view and edit`() {
        assertTrue(canView(3))
        assertTrue(canEdit(3))
    }

    @Test
    fun `unrelated user is denied`() {
        assertFalse(canView(4))
        assertFalse(canEdit(4))
    }

    @Test
    fun `org-level permission resolves through membership`() {
        assertTrue(engine.check(conn, ObjectRef("user", 2), "view", ObjectRef("organization", 100)))
        assertFalse(engine.check(conn, ObjectRef("user", 4), "view", ObjectRef("organization", 100)))
    }

    @Test
    fun `leaf relation can be checked directly`() {
        assertTrue(engine.check(conn, ObjectRef("user", 1), "owner", ObjectRef("document", 10)))
        assertFalse(engine.check(conn, ObjectRef("user", 2), "owner", ObjectRef("document", 10)))
    }

    @Test
    fun `from inherits access from the parent folder`() {
        // User 4 owns folder 500 (document 10's parent) but is otherwise unrelated to the doc.
        assertFalse(canView(4), "no direct access")
        assertTrue(
            engine.check(conn, ObjectRef("user", 4), "viewWithParent", ObjectRef("document", 10)),
            "should inherit view via the parent folder",
        )
        // Owner still passes via the non-inherited branch.
        assertTrue(engine.check(conn, ObjectRef("user", 1), "viewWithParent", ObjectRef("document", 10)))
    }

    @Test
    fun `mismatched subject type is denied`() {
        // 'view' relations bind [user]; an organization subject can never satisfy them.
        assertFalse(engine.check(conn, ObjectRef("organization", 100), "view", ObjectRef("document", 10)))
    }
}
