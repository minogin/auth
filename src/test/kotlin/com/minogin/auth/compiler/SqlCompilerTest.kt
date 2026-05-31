package com.minogin.auth.compiler

import com.minogin.auth.demo.SAMPLE_SCHEMA
import com.minogin.auth.schema.SchemaParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SqlCompilerTest {
    private val compiler = SqlCompiler(SAMPLE_SCHEMA)

    private fun sql(type: String, relation: String, subjectType: String = "user") =
        compiler.compileCheck(type, relation, subjectType).sql

    @Test
    fun `direct foreign-key relation`() {
        assertTrue(
            sql("document", "edit").contains(
                "EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND documents.owner_id = :subject_id)"
            ),
            "owner branch should be a plain EXISTS on the base table with the FK column",
        )
    }

    @Test
    fun `anyOf combines relations with OR`() {
        val s = sql("document", "view")
        assertTrue(s.startsWith("SELECT ("))
        assertTrue(s.endsWith(") AS allowed"))
        assertEquals(2, Regex(" OR ").findAll(s).count(), "view has three relations => two ORs")
        assertEquals(3, Regex("EXISTS \\(").findAll(s).count())
    }

    @Test
    fun `join relation emits JOIN and qualified subject column`() {
        val s = sql("document", "view")
        assertTrue(
            s.contains("JOIN org_members ON org_members.org_id = documents.org_id WHERE documents.id = :object_id AND org_members.user_id = :subject_id"),
            "orgMember relation should join org_members and match its user_id; was:\n$s",
        )
    }

    @Test
    fun `a leaf relation can be compiled directly`() {
        assertEquals(
            "SELECT (EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id " +
                "AND documents.owner_id = :subject_id)) AS allowed",
            sql("document", "owner"),
        )
    }

    @Test
    fun `mismatched subject type compiles every leaf to FALSE`() {
        // 'view' relations all bind [user]; an 'organization' subject satisfies none.
        assertEquals("SELECT ((FALSE OR FALSE OR FALSE)) AS allowed", sql("document", "view", "organization"))
    }

    @Test
    fun `relation referencing another relation is inlined`() {
        val schema = SchemaParser.parse(
            """
            type document as documents
              relations
                define owner: [user] as documents.owner_id
                define view: owner
                define comment: view
            """.trimIndent()
        )
        val s = SqlCompiler(schema).compileCheck("document", "comment", "user").sql
        // comment -> view -> owner; both are single-term computed defines (no extra parens).
        assertEquals(
            "SELECT (EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id " +
                "AND documents.owner_id = :subject_id)) AS allowed",
            s,
        )
    }

    @Test
    fun `from hops into the linked object correlated by the link column`() {
        val s = sql("document", "viewWithParent")
        assertTrue(
            s.contains(
                "EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND " +
                    "EXISTS (SELECT 1 FROM folders WHERE folders.id = documents.folder_id AND folders.owner_id = :subject_id))"
            ),
            "viewer-from-parent should nest a folders EXISTS correlated to documents.folder_id; was:\n$s",
        )
    }

    @Test
    fun `userset compiles subject-rooted, condition compiles object-rooted`() {
        val schema = SchemaParser.parse(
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
        val s = SqlCompiler(schema).compileCheck("document", "view", "user").sql
        assertTrue(s.contains("EXISTS (SELECT 1 FROM users WHERE users.id = :subject_id AND (role = 'ADMIN'))"), s)
        assertTrue(s.contains("EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND (status = 'ACTIVE'))"), s)
    }

    @Test
    fun `userset is polymorphic by subject type`() {
        val schema = SchemaParser.parse(
            """
            type user as users
              usersets
                define admin where role = 'ADMIN'
            type customer as customers
              usersets
                define admin where tier = 'GOLD'
            type ticket as tickets
              relations
                define view: admin
            """.trimIndent()
        )
        val compiler = SqlCompiler(schema)
        assertEquals(
            "SELECT (EXISTS (SELECT 1 FROM users WHERE users.id = :subject_id AND (role = 'ADMIN'))) AS allowed",
            compiler.compileCheck("ticket", "view", "user").sql,
        )
        assertEquals(
            "SELECT (EXISTS (SELECT 1 FROM customers WHERE customers.id = :subject_id AND (tier = 'GOLD'))) AS allowed",
            compiler.compileCheck("ticket", "view", "customer").sql,
        )
        // No admin userset for this subject type => FALSE branch.
        assertEquals("SELECT (FALSE) AS allowed", compiler.compileCheck("ticket", "view", "guest").sql)
    }

    @Test
    fun `but not compiles to AND NOT`() {
        val schema = SchemaParser.parse(
            """
            type document as documents
              relations
                define owner: [user] as documents.owner_id
                define banned: [user] as documents.banned_id
                define edit: owner but not banned
            """.trimIndent()
        )
        val s = SqlCompiler(schema).compileCheck("document", "edit", "user").sql
        assertEquals(
            "SELECT ((EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND documents.owner_id = :subject_id) " +
                "AND (NOT EXISTS (SELECT 1 FROM documents WHERE documents.id = :object_id AND documents.banned_id = :subject_id)))) AS allowed",
            s,
        )
    }

    @Test
    fun `relation cycle is rejected`() {
        val schema = SchemaParser.parse(
            """
            type document as documents
              relations
                define owner: [user] as documents.owner_id
                define a: b
                define b: a
            """.trimIndent()
        )
        val ex = assertFailsWith<IllegalStateException> {
            SqlCompiler(schema).compileCheck("document", "a", "user")
        }
        assertTrue(ex.message!!.contains("cycle"), ex.message)
    }

    @Test
    fun `unknown relation fails with helpful message`() {
        val ex = assertFailsWith<IllegalArgumentException> { sql("document", "nope") }
        assertTrue(ex.message!!.contains("no relation 'nope'"), ex.message)
    }

    @Test
    fun `named params translate to positional in binding order`() {
        val (positional, order) = NamedParams.toPositional(sql("document", "edit"))
        assertTrue('?' in positional && ':' !in positional)
        // Each EXISTS contributes object_id then subject_id.
        assertEquals(listOf("object_id", "subject_id", "object_id", "subject_id"), order)
    }
}
