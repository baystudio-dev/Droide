package com.baystudio.droide.core

import org.junit.Assert.*
import org.junit.Test

class SyntaxRulesTest {
    private val keywords = setOf(DroideHighlightKind.KEYWORD, DroideHighlightKind.CONTROL, DroideHighlightKind.LANGUAGE)

    /** The kind at the first [word] of [source]. */
    private fun kind(language: String, source: String, word: String): DroideHighlightKind? {
        val at = source.indexOf(word)
        assertTrue("$word in $source", at >= 0)
        val row = source.substring(0, at).count { it == '\n' }
        val column = at - (source.lastIndexOf('\n', at - 1) + 1)
        return DroideSyntaxSemanticEngine.highlight(source, language).spans.firstOrNull { it.line == row && column in it.start until it.end }?.kind
    }

    private fun assertKind(expected: DroideHighlightKind?, language: String, source: String, word: String) =
        assertEquals("$language: $source", expected, kind(language, source, word))

    @Test fun oneQuoteDoesNotColorTheRestOfTheFile() {
        for ((language, source) in listOf(
            "shell" to "cat <<EOF\nit's here\nEOF\nexport after=1",
            "shell" to "cat <<-'END' > out\n\tdon't\n\tEND\nexport after=1",
            "shell" to "echo \\\" \$# \${name#prefix}\nexport after=1",
            "javascript" to "s.replace(/`/g, '')\nconst after = 1",
            "javascript" to "const quoted = /[\"']/\nconst after = 1",
            "typescript" to "return /[/`]/.test(x)\nconst after = 1",
            "react" to "<p>It's `code</p>\nconst after = 1",
            "ruby" to "=begin\nit's a note\n=end\ndef after",
            "ruby" to "line =~ /\"/\ndef after",
            "ruby" to "text = <<~SQL\n  it's\nSQL\ndef after",
            "ruby" to "a = %w[it's b]\ndef after",
            "ruby" to "key = \"a-#{options[\"type\"]}\"\ndef after",
            "perl" to "=head1 NAME\n\nit's\n\n=cut\n\nmy \$after = 1",
            "perl" to "s/'//g; \$n = \$#list;\nmy \$after = 1",
            "perl" to "my @a = qw(it's\n  b);\nmy \$after = 1",
            "php" to "<p>It's</p>\n<?php\nfunction after() {}",
            "php" to "echo <<<HTML\n  it's\n  HTML;\nfunction after() {}",
            "rust" to "fn a<'a>(x: &'a str) {}\nfn after() {}",
            "rust" to "let a = r#\"C:\\\"#;\nfn after() {}",
            "csharp" to "var a = @\"C:\\\";\nclass After { } // after",
            "cpp" to "auto a = R\"x(it\"s)x\";\nclass after;",
            "clojure" to "(def a '(1 2))\n(defn after [])",
            "powershell" to "\$a = @'\nit's\n'@\nfunction after { }",
            "python" to "a = '''it's\n'''\ndef after(): pass",
            "elixir" to "@doc \"\"\"\nit's\n\"\"\"\ndef after, do: 1",
            "erlang" to "a() -> \$\".\n-module(after).",
            "sql" to "-- it's\n# don't\nCREATE TABLE after",
            "cmake" to "#[=[ it's\n\" ]=]\nfunction(after)",
            "makefile" to "ifeq (\$(x),it's)\nendif # after",
        )) {
            val spans = DroideSyntaxSemanticEngine.highlight(source, language).spans
            val last = source.count { it == '\n' }
            assertTrue("$language: $source", spans.any { it.line == last && it.kind in keywords })
            assertFalse("$language: $source", spans.any { it.line == last && it.kind == DroideHighlightKind.STRING })
        }
    }

    @Test fun everyLanguageColorsItsOwnComments() {
        for ((language, comment) in listOf(
            "elixir" to "# note", "terraform" to "# note", "terraform" to "// note", "cmake" to "# note", "graphql" to "# note",
            "haskell" to "-- note", "haskell" to "{- note -}", "erlang" to "% note", "nim" to "# note", "nim" to "#[ note ]#",
            "vim" to "\" note", "latex" to "% note", "clojure" to "; note", "sql" to "/* note */", "php" to "# note", "assembly" to "# note",
            "assembly" to "; note", "powershell" to "<# note #>", "prisma" to "// note", "zig" to "// note", "r" to "# note",
        )) assertKind(DroideHighlightKind.COMMENT, language, comment, "note")
        assertKind(null, "latex", "50\\% off", "off")
        assertKind(null, "erlang", "Size # note", "note")
        assertKind(DroideHighlightKind.STRING, "shell", "echo a#note", "note")
    }

    @Test fun everyLanguageColorsItsOwnKeywords() {
        for ((language, source, word) in listOf(
            Triple("dockerfile", "FROM alpine AS build", "FROM"), Triple("dockerfile", "FROM alpine AS build", "AS"), Triple("dockerfile", "  run make", "run"),
            Triple("terraform", "resource \"a\" \"b\" {", "resource"), Triple("proto", "message User {", "message"), Triple("prisma", "model User {", "model"),
            Triple("solidity", "contract Token {", "contract"), Triple("nim", "proc run() =", "proc"), Triple("clojure", "(defn- f [])", "defn-"),
            Triple("makefile", "ifeq (a,b)", "ifeq"), Triple("makefile", "-include local.mk", "include"), Triple("graphql", "union A = B", "union"),
            Triple("haskell", "newtype A = A", "newtype"), Triple("erlang", "-module(a).", "module"), Triple("c", "#  include <a.h>", "include"),
            Triple("cpp", "template<class T> T a();", "template"), Triple("sql", "Create Table a", "Table"), Triple("perl", "my \$a = 1;", "my"),
            Triple("swift", "guard let a else { return }", "guard"), Triple("powershell", "ForEach (\$a in \$b) {}", "ForEach"),
            Triple("shell", "for a in b; do", "in"), Triple("shell", "if true; then", "then"), Triple("objectivec", "@interface A : B", "interface"),
            Triple("elixir", "def a, do: 1", "do"), Triple("vim", "setlocal expandtab", "setlocal"), Triple("latex", "\\begin{document}", "begin"),
            Triple("kotlin", "data class A(val b: Int)", "data"), Triple("typescript", "type A = string | number", "type"),
            Triple("python", "match value:", "match"), Triple("javascript", "import a from 'b'", "from"),
        )) assertTrue("$language: $source", kind(language, source, word) in keywords)
        assertKind(DroideHighlightKind.TYPE, "typescript", "let a: string = b", "string")
        assertKind(DroideHighlightKind.STRING, "c", "#include <stdio.h>", "stdio")
    }

    @Test fun ordinaryNamesAreNotKeywords() {
        for ((language, source, word) in listOf(
            Triple("javascript", "const data = object.type", "data"), Triple("javascript", "const data = object.type", "object"),
            Triple("javascript", "a.default = 1", "default"), Triple("python", "type = data[0]", "type"), Triple("python", "type = data[0]", "data"),
            Triple("python", "match = 1", "match"), Triple("kotlin", "val data = value", "data"), Triple("java", "int type = record;", "type"),
            Triple("ruby", "a = { class: 1 }", "class"), Triple("ruby", "send :end", "end"), Triple("ruby", "nil? && a", "nil"),
            Triple("perl", "\$self = \$my", "self"), Triple("php", "\$class = 1", "class"), Triple("go", "class := 1", "class"),
            Triple("shell", "git add if", "if"), Triple("sql", "where t.order = 1", "order"), Triple("typescript", "const string = 1", "string"),
            Triple("rust", "let new = data", "new"), Triple("c", "int data;", "data"),
        )) assertFalse("$language: $source", kind(language, source, word) in keywords)
    }

    @Test fun wordsAreColoredByTheirRole() {
        for ((language, source, expected) in listOf(
            Triple("kotlin", "private fun a(): Int = if (b) return null else this", listOf("private" to DroideHighlightKind.LANGUAGE, "fun" to DroideHighlightKind.KEYWORD,
                "if" to DroideHighlightKind.CONTROL, "return" to DroideHighlightKind.CONTROL, "null" to DroideHighlightKind.LANGUAGE, "else" to DroideHighlightKind.CONTROL,
                "this" to DroideHighlightKind.CONSTANT, "Int" to DroideHighlightKind.TYPE)),
            Triple("java", "import a.B; static int c = MAX_SIZE;", listOf("import" to DroideHighlightKind.CONTROL, "static" to DroideHighlightKind.LANGUAGE,
                "int" to DroideHighlightKind.TYPE, "MAX_SIZE" to DroideHighlightKind.CONSTANT)),
            Triple("python", "class Shop:\n  LIMIT = not True", listOf("class" to DroideHighlightKind.KEYWORD, "Shop" to DroideHighlightKind.TYPE,
                "LIMIT" to DroideHighlightKind.CONSTANT, "not" to DroideHighlightKind.LANGUAGE, "True" to DroideHighlightKind.LANGUAGE)),
            Triple("c", "#include <a.h>\nstruct point p; char b;", listOf("include" to DroideHighlightKind.CONTROL, "point" to DroideHighlightKind.TYPE, "char" to DroideHighlightKind.KEYWORD)),
            Triple("rust", "let v = vec![1]; println!(\"a\"); if a != b {}", listOf("vec" to DroideHighlightKind.FUNCTION, "println" to DroideHighlightKind.FUNCTION, "a !=" to null)),
            Triple("ruby", "class Shop\n  @name = nil", listOf("Shop" to DroideHighlightKind.TYPE, "@name" to null, "nil" to DroideHighlightKind.LANGUAGE)),
            Triple("typescript", "let a: URL = b as URL", listOf("URL" to DroideHighlightKind.TYPE)),
            Triple("sql", "SELECT a FROM b WHERE c IS NULL", listOf("SELECT" to DroideHighlightKind.KEYWORD, "FROM" to DroideHighlightKind.KEYWORD, "NULL" to DroideHighlightKind.LANGUAGE)),
            Triple("json", "{\"a\": true}", listOf("\"a\"" to DroideHighlightKind.PROPERTY, "true" to DroideHighlightKind.LANGUAGE)),
        )) for ((word, kind) in expected) assertKind(kind, language, source, word)
    }

    @Test fun bracketPairsShareAColorThatFollowsTheirDepth() {
        fun brackets(source: String, language: String = "kotlin") = DroideSyntaxSemanticEngine.highlight(source, language).spans
            .filter { it.kind in DroideHighlightKind.BRACKET_1..DroideHighlightKind.BRACKET_3 }.joinToString("") { it.kind.name.takeLast(1) }
        assertEquals("1221", brackets("{(a)}")); assertEquals("123321", brackets("[({b})]")); assertEquals("12311321", brackets("a[b(c{d[e]f})]"))
        assertEquals("Depth continues on the next line", "1221", brackets("{\n  b()\n}"))
        assertEquals("Text and comments do not count", "11", brackets("(\"}])\" /* ( */ + ')')"))
        assertEquals("A stray closing bracket stays plain", "11", brackets(")]}(a)"))
        assertEquals("An unclosed bracket does not shift the block around it", "12111", brackets("{(a}(b)"))
        assertEquals("1221", brackets("{\"a\": [1]}", "json"))
        assertEquals("Hostile depth stays bounded", 128, brackets("(".repeat(5_000)).length)
    }

    @Test fun textContinuesOnlyWhileItsLinesEndWithABackslash() {
        for ((language, source) in listOf(
            "luau" to "local a = \"one\\\ntwo\"\nlocal b",
            "c" to "char *a = \"one\\\ntwo\";\nint b;",
            "javascript" to "a = 'one\\\ntwo'\nlet b",
        )) {
            assertKind(DroideHighlightKind.STRING, language, source, "two")
            val spans = DroideSyntaxSemanticEngine.highlight(source, language).spans
            assertTrue(source, spans.any { it.line == 2 && it.kind in keywords })
        }
        assertKind(DroideHighlightKind.KEYWORD, "c", "char *a = \"one\\\ntwo\nint b;", "int")
        assertKind(DroideHighlightKind.KEYWORD, "c", "char *a = \"one\nint b;", "int")
        assertKind(DroideHighlightKind.TYPE, "java", "a = \"C:\\\\\";\nint b;", "int")
    }

    @Test fun unfinishedOrShiftedHeredocsStayCode() {
        assertKind(DroideHighlightKind.LANGUAGE, "shell", "echo \$((1 << a))\nexport b=1", "export")
        assertKind(DroideHighlightKind.LANGUAGE, "shell", "cat <<EOF\nexport b=1", "export")
        assertKind(DroideHighlightKind.KEYWORD, "ruby", "list <<ITEM\ndef b", "def")
        assertKind(DroideHighlightKind.NUMBER, "javascript", "a = b / 2 / c", "2")
        assertKind(null, "react", "<br />after", "after")
        assertKind(null, "javascript", "/> </div>", "> <")
    }

    @Test fun aLongFileGivesUpPunctuationBeforeWordsAndText() {
        fun spans(lines: Int) = DroideSyntaxSemanticEngine.highlight((1..lines).joinToString("\n") { "val a$it = f(b[0], \"text\").c()" }, "kotlin").spans
        val short = spans(1_000)
        assertTrue(short.any { it.line == 999 && it.kind.isMark })

        val long = spans(4_000)
        val last = long.filter { it.line == 3_999 }.map { it.kind }
        assertTrue(last.toString(), last.containsAll(listOf(DroideHighlightKind.KEYWORD, DroideHighlightKind.STRING, DroideHighlightKind.FUNCTION)))
        assertFalse(long.any { it.kind.isMark })
        assertEquals(long.sortedWith(compareBy({ it.line }, { it.start })), long)

        assertEquals(DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS, spans(30_000).size)
    }

    @Test(timeout = 20_000) fun hostileLinesStayLinear() {
        val pieces = listOf("/[", "<<A", "%(", "in ", "= any ", "`", "'", "\"", "#", "R\"", "'\\", "qw(", "~r", "=> `", "$", "\\", "@'", "[[", "((", "= <a ", "= <a{", "<a>", "= <a>(", "= <a<", "{(}")
        for (language in LanguageRegistry.all.map { it.id } - setOf("batch", "goose", "ini")) for (piece in pieces) {
            DroideSyntaxSemanticEngine.highlight(piece.repeat(40_000), language)
            DroideSyntaxSemanticEngine.highlight((0 until 3_000).joinToString("\n") { "$piece$it" }, language)
        }
    }
}
