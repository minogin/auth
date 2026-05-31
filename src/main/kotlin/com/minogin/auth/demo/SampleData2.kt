package com.minogin.auth.demo

import java.sql.Connection

/** Seeds the sample dataset (`resources/sample-data.sql`) into a connection. */
object SampleData2 {
    private val SEED_SQL: String = SampleData2::class.java.getResource("/sample-data2.sql")!!.readText()

    fun seed(conn: Connection) = conn.createStatement().use { it.execute(SEED_SQL) }
}
