package com.minogin.auth

import com.minogin.auth.schema.SchemaParser
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * End-to-end proof for usersets (global subject set from `users.role`) and conditions (object
 * attribute from `documents.status`), against real PostgreSQL. Defaults to the `auth_test` db.
 */
class UsersetConditionIntegrationTest {
    private val schema = SchemaParser.parse(
        """
        type user as users
          usersets
            define admin where role = 'ADMIN'

        type document as documents
          conditions
            define active where status = 'ACTIVE'
          relations
            define owner: [user] as documents.owner_id
            define view: (owner or admin) and active
        """.trimIndent()
    )
    private val engine = AuthEngine(schema)
    private lateinit var conn: Connection

    @BeforeTest
    fun setUp() {
        conn = DriverManager.getConnection(
            System.getenv("AUTH_TEST_JDBC_URL") ?: "jdbc:postgresql://localhost:5432/auth_test",
            System.getenv("AUTH_TEST_JDBC_USER") ?: "auth_test",
            System.getenv("AUTH_TEST_JDBC_PASSWORD") ?: "auth_test",
        )
        conn.createStatement().use {
            it.execute(
                """
                DROP TABLE IF EXISTS documents, users;
                CREATE TABLE users (id INT PRIMARY KEY, role TEXT);
                CREATE TABLE documents (id INT PRIMARY KEY, owner_id INT, status TEXT);
                INSERT INTO users VALUES (1, 'ADMIN'), (2, 'USER'), (3, 'USER');
                INSERT INTO documents VALUES (10, 2, 'ACTIVE'), (11, 2, 'ARCHIVED'), (12, 3, 'ACTIVE');
                """.trimIndent()
            )
        }
    }

    @AfterTest
    fun tearDown() {
        if (::conn.isInitialized) conn.close()
    }

    private fun canView(userId: Int, docId: Int) =
        engine.check(conn, ObjectRef("user", userId), "view", ObjectRef("document", docId))

    @Test
    fun `admin sees any active document via the userset`() {
        assertTrue(canView(1, 10))   // admin, active
        assertTrue(canView(1, 12))   // admin, active, owned by someone else
    }

    @Test
    fun `condition gates even the admin`() {
        assertFalse(canView(1, 11))  // admin, but document is ARCHIVED
    }

    @Test
    fun `owner sees own active document`() {
        assertTrue(canView(2, 10))
    }

    @Test
    fun `non-owner non-admin is denied an active document`() {
        assertFalse(canView(2, 12))  // user 2 is neither owner of 12 nor admin
    }
}
