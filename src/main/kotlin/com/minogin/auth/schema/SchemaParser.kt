package com.minogin.auth.schema

/**
 * Parser for the OpenFGA-style authorization grammar, extended with the SQL binding
 * OpenFGA lacks: `as` binds a type to its table (`type t as <table>`) and a relation to
 * its subject column (`define r: [user] as <column>`), and `via <table> on <condition>`
 * adds joins. Note `as` is used instead of `from`, since `from` is reserved for
 * OpenFGA's tuple-to-userset.
 *
 * Grammar (line-oriented, indentation is cosmetic, `#` starts a comment):
 *
 *     model
 *       schema 1.1
 *
 *     type user
 *
 *     type document as documents [id <idColumn>]
 *       relations
 *         define owner: [user] as documents.owner_id
 *         define orgMember: [user] as org_members.user_id
 *           via org_members on org_members.org_id = documents.org_id
 *         define view: owner or orgMember          # computed => permission
 *         define edit: owner but not suspended
 *
 * A `define` whose body starts with `[type]` is a **relation** (a leaf bound to SQL);
 * any other body is a **permission** (a boolean rewrite over relations/permissions
 * using `or` / `and` / `but not`, parentheses, and `<relation> from <link>` for a
 * single-hop tuple-to-userset, where `<link>` is an object-valued relation — a leaf whose
 * `[type]` is another object type, e.g. `define parent: [folder] as documents.folder_id`).
 */
object SchemaParser {

    /** Parses a schema from a classpath resource, e.g. `parseResource("/sample.auth")`. */
    fun parseResource(path: String): Schema {
        val text = SchemaParser::class.java.getResource(path)?.readText()
            ?: throw IllegalArgumentException("Schema resource not found on classpath: $path")
        return parse(text)
    }

    fun parse(source: String): Schema {
        val types = mutableMapOf<String, TypeAccumulator>()
        var current: TypeAccumulator? = null

        for (raw in source.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue

            val (keyword, rest) = line.splitFirstToken()
            when (keyword) {
                "model" -> {}
                "schema" -> require(rest == "1.1") { "Unsupported schema version '$rest' (expected 1.1)" }

                "type" -> current = parseType(rest, types, line)

                "relations" -> (current ?: parseError("'relations' outside a type", line)).block = Block.RELATIONS
                "usersets" -> (current ?: parseError("'usersets' outside a type", line)).block = Block.USERSETS
                "conditions" -> (current ?: parseError("'conditions' outside a type", line)).block = Block.CONDITIONS

                "define" -> {
                    val type = current ?: parseError("'define' outside a type", line)
                    when (type.block) {
                        Block.RELATIONS -> parseDefine(type, rest, line)
                        Block.USERSETS -> parseUserset(type, rest, line)
                        Block.CONDITIONS -> parseCondition(type, rest, line)
                        null -> parseError("'define' outside a relations/usersets/conditions block", line)
                    }
                }

                "via" -> {
                    val type = current ?: parseError("'via' outside a type", line)
                    val rel = type.lastRelation ?: parseError("'via' with no preceding leaf relation", line)
                    rel.joins += parseVia(rest, line)
                }

                else -> parseError("Unexpected '$keyword'", line)
            }
        }

        return Schema(types.mapValues { it.value.build() }, buildUsersets(types))
    }

    /** Aggregates per-type userset declarations into the global, polymorphic registry. */
    private fun buildUsersets(types: Map<String, TypeAccumulator>): Map<String, Map<String, Userset>> {
        val out = mutableMapOf<String, MutableMap<String, Userset>>()
        for (acc in types.values) {
            for ((name, filter) in acc.usersets) {
                val table = acc.table
                    ?: throw IllegalArgumentException("Userset '$name' needs a table; declare '${acc.name}' as 'type ${acc.name} as <table>'")
                val byType = out.getOrPut(name) { mutableMapOf() }
                require(acc.name !in byType) { "Duplicate userset '$name' for subject type '${acc.name}'" }
                byType[acc.name] = Userset(name, acc.name, table, acc.idColumn, filter)
            }
        }
        return out
    }

    private enum class Block { RELATIONS, USERSETS, CONDITIONS }

    /** Parses `type <name> [as <table> [id <idColumn>]]`. A bare `type <name>` is subject-only. */
    private fun parseType(rest: String, types: MutableMap<String, TypeAccumulator>, line: String): TypeAccumulator {
        val parts = rest.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val name = parts.firstOrNull() ?: parseError("'type' requires a name", line)
        require(name !in types) { "Duplicate type '$name'" }

        val type = TypeAccumulator(name)
        if (parts.size >= 3 && parts[1] == "as") {
            type.table = parts[2]
            if (parts.size >= 5 && parts[3] == "id") type.idColumn = parts[4]
        } else if (parts.size > 1) {
            parseError("expected 'type <name>' or 'type <name> as <table> [id <col>]'", line)
        }
        types[name] = type
        return type
    }

    private fun parseDefine(type: TypeAccumulator, rest: String, line: String) {
        val colon = rest.indexOf(':')
        if (colon < 0) parseError("'define' requires '<name>: <body>'", line)
        val name = rest.substring(0, colon).trim()
        val body = rest.substring(colon + 1).trim()
        require(name.isNotEmpty()) { "'define' requires a name" }

        if (body.startsWith("[")) {
            // Leaf relation bound to SQL: [subjectType] from <column>
            val m = LEAF.matchEntire(body)
                ?: parseError("relation body must be '[<type>] as <column>'", line)
            val rel = RelationAccumulator(
                name = name,
                subjectType = m.groupValues[1],
                subjectColumn = m.groupValues[2].trim(),
            )
            type.relations += rel
            type.lastRelation = rel
        } else {
            // Permission: boolean rewrite expression.
            type.permissions += Permission(name, ExprParser(body, line).parse())
            type.lastRelation = null
        }
    }

    /** `define <name> where <filter>` — a global subject userset on the current type. */
    private fun parseUserset(type: TypeAccumulator, rest: String, line: String) {
        val (name, filter) = parseWhere(rest, line, "userset")
        type.usersets += name to filter
        type.lastRelation = null
    }

    /** `define <name> where <filter>` — an attribute condition on the current object type. */
    private fun parseCondition(type: TypeAccumulator, rest: String, line: String) {
        val (name, filter) = parseWhere(rest, line, "condition")
        type.conditions += Condition(name, filter)
        type.lastRelation = null
    }

    private fun parseWhere(rest: String, line: String, what: String): Pair<String, String> {
        val m = WHERE.find(rest) ?: parseError("$what requires '<name> where <filter>'", line)
        val name = rest.substring(0, m.range.first).trim()
        val filter = rest.substring(m.range.last + 1).trim()
        require(name.isNotEmpty()) { "$what requires a name" }
        require(filter.isNotEmpty()) { "$what '$name' requires a 'where' filter" }
        return name to filter
    }

    private val WHERE = Regex("\\bwhere\\b")

    private fun parseVia(rest: String, line: String): Join {
        val onIdx = Regex("\\bon\\b").find(rest)
            ?: parseError("'via' requires '<table> on <condition>'", line)
        val table = rest.substring(0, onIdx.range.first).trim()
        val condition = rest.substring(onIdx.range.last + 1).trim()
        require(table.isNotEmpty()) { "'via' requires a table" }
        require(condition.isNotEmpty()) { "'via' requires an 'on' condition" }
        return Join(table, condition)
    }

    private val LEAF = Regex("""\[(\w+)]\s+as\s+(.+)""")

    private fun String.splitFirstToken(): Pair<String, String> {
        val idx = indexOfFirst { it.isWhitespace() }
        return if (idx < 0) this to "" else substring(0, idx) to substring(idx + 1).trim()
    }

    private fun parseError(message: String, line: String): Nothing =
        throw IllegalArgumentException("Schema parse error: $message\n  at: $line")

    // --- mutable accumulators -----------------------------------------------------

    private class TypeAccumulator(val name: String) {
        var table: String? = null
        var idColumn: String = "id"
        var block: Block? = null
        val relations = mutableListOf<RelationAccumulator>()
        val permissions = mutableListOf<Permission>()
        val conditions = mutableListOf<Condition>()
        val usersets = mutableListOf<Pair<String, String>>()   // name to filter
        var lastRelation: RelationAccumulator? = null

        fun build() = ObjectType(
            name = name,
            table = table,
            idColumn = idColumn,
            relations = relations.associate { it.name to it.build() },
            permissions = permissions.associateBy { it.name },
            conditions = conditions.associateBy { it.name },
        )
    }

    private class RelationAccumulator(val name: String, val subjectType: String, val subjectColumn: String) {
        val joins = mutableListOf<Join>()
        fun build() = Relation(name, subjectType, joins.toList(), subjectColumn)
    }

    /**
     * Recursive-descent parser for permission expressions.
     * Precedence (loosest first): `or` < `and` < `but not`.
     */
    private class ExprParser(body: String, private val line: String) {
        private val tokens = tokenize(body)
        private var pos = 0

        fun parse(): PermExpr {
            val expr = parseOr()
            check(pos == tokens.size) { "Schema parse error: trailing tokens in expression\n  at: $line" }
            return expr
        }

        private fun parseOr(): PermExpr {
            val terms = mutableListOf(parseAnd())
            while (peek() == "or") { pos++; terms += parseAnd() }
            return if (terms.size == 1) terms[0] else AnyOf(terms)
        }

        private fun parseAnd(): PermExpr {
            val terms = mutableListOf(parseDiff())
            while (peek() == "and") { pos++; terms += parseDiff() }
            return if (terms.size == 1) terms[0] else AllOf(terms)
        }

        private fun parseDiff(): PermExpr {
            val terms = mutableListOf(parseFrom())
            while (peek() == "but") {
                pos++
                require(peek() == "not") { err("expected 'not' after 'but'") }
                pos++
                terms += Not(parseFrom())
            }
            return if (terms.size == 1) terms[0] else AllOf(terms)
        }

        /** `<relation> from <link>` — binds tighter than and/or/but-not. Single-hop (no chaining). */
        private fun parseFrom(): PermExpr {
            val left = parsePrimary()
            if (peek() != "from") return left
            require(left is Ref) { err("'from' must follow a relation name") }
            pos++
            val link = peek() ?: err("expected a link relation after 'from'")
            require(link !in RESERVED) { err("expected a link relation after 'from', got '$link'") }
            pos++
            require(peek() != "from") { err("chained 'from' is not supported (single-hop only)") }
            return From(left.name, link)
        }

        private fun parsePrimary(): PermExpr {
            val t = peek() ?: err("unexpected end of expression")
            return when (t) {
                "(" -> {
                    pos++
                    val e = parseOr()
                    require(peek() == ")") { err("expected ')'") }
                    pos++
                    e
                }
                ")", "or", "and", "but", "not" -> err("unexpected '$t'")
                else -> { pos++; Ref(t) }
            }
        }

        private fun peek(): String? = tokens.getOrNull(pos)
        private fun err(msg: String): Nothing =
            throw IllegalArgumentException("Schema parse error: $msg\n  at: $line")

        private val RESERVED = setOf("or", "and", "but", "not", "from", "(", ")")

        private fun tokenize(s: String): List<String> {
            val out = mutableListOf<String>()
            val word = StringBuilder()
            fun flush() { if (word.isNotEmpty()) { out += word.toString(); word.clear() } }
            for (c in s) when {
                c == '(' || c == ')' -> { flush(); out += c.toString() }
                c.isWhitespace() -> flush()
                else -> word.append(c)
            }
            flush()
            return out
        }
    }
}
