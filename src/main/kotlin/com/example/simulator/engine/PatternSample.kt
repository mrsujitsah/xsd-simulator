package com.example.simulator.engine

/** Produces text for the common subset of XSD patterns: literals, classes, groups, | and quantifiers. */
class PatternSample(private val pattern: String) {
    private var pos = 0
    private val printable = (' '..'~').toList()
    private val digits = ('0'..'9').toList()
    private val letters = ('A'..'Z').toList() + ('a'..'z').toList()

    /** @param extra how many repetitions to add above each quantifier's minimum */
    fun generate(extra: Int): String? = try {
        pos = 0
        val result = alternation(extra)
        result.takeIf { pos == pattern.length && Regex(pattern).matches(it) }
    } catch (e: RuntimeException) {
        null
    }

    private fun alternation(extra: Int): String {
        val options = arrayListOf(sequence(extra))
        while (pos < pattern.length && pattern[pos] == '|') { pos++; options.add(sequence(extra)) }
        return options.random()
    }

    private fun sequence(extra: Int): String {
        val out = StringBuilder()
        while (pos < pattern.length && pattern[pos] != '|' && pattern[pos] != ')') {
            val start = pos
            atom(extra)
            val (min, max) = quantifier()
            val end = pos
            val times = min + if (max > min) (0..minOf(extra, max - min)).random() else 0
            require(times <= 1000)
            repeat(times) { pos = start; out.append(atom(extra)) }
            pos = end
        }
        return out.toString()
    }

    private fun atom(extra: Int): String = when (val c = pattern[pos++]) {
        '(' -> alternation(extra).also { require(pattern[pos++] == ')') }
        '[' -> charClass().random().toString()
        '\\' -> escape(pattern[pos++]).random().toString()
        '.' -> letters.random().toString()
        else -> c.toString()
    }

    private fun escape(c: Char): List<Char> = when (c) {
        'd' -> digits
        'w' -> letters + digits
        's' -> listOf(' ')
        'D' -> letters
        'p', 'P', 'i', 'I', 'c', 'C', 'S', 'W' -> throw IllegalArgumentException("unsupported escape")
        'n' -> listOf('\n')
        't' -> listOf('\t')
        else -> listOf(c)
    }

    private fun charClass(): List<Char> {
        val negated = pattern[pos] == '^'
        if (negated) pos++
        val set = ArrayList<Char>()
        while (pattern[pos] != ']') {
            var c = pattern[pos++]
            if (c == '\\') {
                val chars = escape(pattern[pos++])
                if (chars.size > 1) { set.addAll(chars); continue }
                c = chars[0]
            }
            require(c != '[')
            if (pattern[pos] == '-' && pattern[pos + 1] != ']') {
                val end = pattern[pos + 1]
                require(end != '\\' && end != '[')
                set.addAll(c..end)
                pos += 2
            } else set.add(c)
        }
        pos++
        return if (negated) printable - set.toSet() else set
    }

    private fun quantifier(): Pair<Int, Int> {
        if (pos >= pattern.length) return 1 to 1
        return when (pattern[pos]) {
            '?' -> { pos++; 0 to 1 }
            '*' -> { pos++; 0 to 1000 }
            '+' -> { pos++; 1 to 1000 }
            '{' -> {
                val end = pattern.indexOf('}', pos)
                val body = pattern.substring(pos + 1, end)
                pos = end + 1
                val min = body.substringBefore(',').toInt()
                val max = if (',' in body) body.substringAfter(',').toIntOrNull() ?: 1000 else min
                min to max
            }
            else -> 1 to 1
        }
    }
}
