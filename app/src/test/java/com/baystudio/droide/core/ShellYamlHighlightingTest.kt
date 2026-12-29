package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind.*
import org.junit.Assert.*
import org.junit.Test

class ShellYamlHighlightingTest {
    /** Every colored piece of [source] as `text:KIND`, brackets left out. */
    private fun pieces(source: String, language: String): List<String> {
        val lines = source.split('\n')
        val spans = DroideSyntaxSemanticEngine.highlight(source, language).spans
        for ((a, b) in spans.zipWithNext()) assertTrue("$a $b", a.line < b.line || a.line == b.line && a.end <= b.start)
        return spans.filter { it.kind !in BRACKET_1..BRACKET_3 }.map { lines[it.line].substring(it.start, it.end) + ":" + it.kind }
    }
    private fun shell(source: String, vararg expected: String) = assertEquals(source, expected.toList(), pieces(source, "shell"))
    private fun yaml(source: String, vararg expected: String) = assertEquals(source, expected.toList(), pieces(source, "yaml"))

    @Test fun shellSeparatesCommandsOptionsAndArguments() {
        shell("sudo apt install -y --no-cache=1 git 5 # note", "sudo:PARAMETER", "apt install:STRING", "-y:LANGUAGE", "--no-cache:LANGUAGE", "=1 git:STRING",
            "5:NUMBER", "# note:COMMENT")
        shell("cd /tmp && ./run.sh | grep a; echo b", "cd:FUNCTION", "/tmp:STRING", "./run.sh:PARAMETER", "grep:PARAMETER", "a:STRING", "echo:FUNCTION", "b:STRING")
        shell("A=1 B=two make all", "1:NUMBER", "two:STRING", "make:PARAMETER", "all:STRING")
        shell("npm run a \\\n  if\nnext", "npm:PARAMETER", "run a \\:STRING", "if:STRING", "next:PARAMETER")
        shell("cmd > out 2>&1 < in", "cmd:PARAMETER", "out:STRING", "in:STRING")
    }

    @Test fun shellReadsCodeInsideText() {
        shell("""echo "a ${'$'}USER ${'$'}1 ${'$'}(date +%s) b"""", "echo:FUNCTION", "\"a :STRING", " :STRING", "\$1:CONSTANT", " :STRING", "date:PARAMETER", "+%s:STRING", " b\":STRING")
        shell("""x="${'$'}{a:-"b"}" y='${'$'}z'""", "\":STRING", "\"b\":STRING", "\":STRING", "'\$z':STRING")
        shell("echo \"one\ntwo\" three", "echo:FUNCTION", "\"one:STRING", "two\" three:STRING")
        shell("a=\$(( (1 + b) * 2 ))\nls", "1:NUMBER", "2:NUMBER", "ls:PARAMETER")
    }

    @Test fun shellFollowsItsBlocks() {
        shell("for f in a b; do rm \$f; done", "for:CONTROL", "in:CONTROL", "a b:STRING", "do:CONTROL", "rm:PARAMETER", "done:CONTROL")
        shell("case \$1 in\n  start|stop) run ;;\n  *) exit 1 ;;\nesac\nls", "case:CONTROL", "\$1:PARAMETER", "in:CONTROL", "start:STRING", "stop:STRING", "run:PARAMETER",
            "*:STRING", "exit:FUNCTION", "1:NUMBER", "esac:CONTROL", "ls:PARAMETER")
        shell("build() { local a=1; }\nfunction go {\n  if [[ \$a == b* ]]; then return; fi\n}", "build:FUNCTION", "local:LANGUAGE", "1:NUMBER", "function:KEYWORD", "go:FUNCTION",
            "if:CONTROL", "then:CONTROL", "return:FUNCTION", "fi:CONTROL")
        shell("declare -A m=([a]=1)\nexport P=/x", "declare:LANGUAGE", "-A:LANGUAGE", "a:ATTRIBUTE", "1:STRING", "export:LANGUAGE", "/x:STRING")
    }

    @Test fun shellHeredocKeepsItsTextAndEnds() {
        shell("cat <<EOF > out\nit's \$HOME # text\nEOF\nls", "cat:PARAMETER", "out:STRING", "it's :STRING", " # text:STRING", "ls:PARAMETER")
        shell("cat <<-'X'\n\t\$HOME\n\tX\nls", "cat:PARAMETER", "\t\$HOME:STRING", "ls:PARAMETER")
    }

    @Test fun yamlSeparatesKeysFromTheirValues() {
        yaml("name: CI build # note", "name:PROPERTY", "CI build:STRING", "# note:COMMENT")
        yaml("- a: 1.5\n  b: true\n  c: ~\n  d: 0x1F\n  e: 1.2.3\n  f:", "a:PROPERTY", "1.5:NUMBER", "b:PROPERTY", "true:LANGUAGE", "c:PROPERTY", "~:LANGUAGE", "d:PROPERTY",
            "0x1F:NUMBER", "e:PROPERTY", "1.2.3:STRING", "f:PROPERTY")
        yaml("url: https://a.id:80/#x\n\"k\": 'it''s'", "url:PROPERTY", "https://a.id:80/#x:STRING", "\"k\":PROPERTY", "'it''s':STRING")
        yaml("a: {b: 1, c: [x y, null]}", "a:PROPERTY", "b:PROPERTY", "1:NUMBER", "c:PROPERTY", "x y:STRING", "null:LANGUAGE")
        yaml("---\nbase: &id\n  <<: *id\n  t: !!str 5\n...", "---:CONSTANT", "base:PROPERTY", "&:CONTROL", "<<:LANGUAGE", "*:CONTROL", "t:PROPERTY", "!!str:KEYWORD", "5:NUMBER", "...:CONSTANT")
    }

    @Test fun yamlBlockAndQuotedTextCoverTheirLines() {
        yaml("steps:\n  - run: |\n      echo: 1 # no\n\n      done\n    name: x", "steps:PROPERTY", "run:PROPERTY", "|:CONTROL", "echo: 1 # no:STRING", "done:STRING", "name:PROPERTY", "x:STRING")
        yaml("a: >-\n b\nc: \"one\n  two\" # n", "a:PROPERTY", ">-:CONTROL", "b:STRING", "c:PROPERTY", "\"one:STRING", "two\":STRING", "# n:COMMENT")
        yaml("a: first\n  2000\nb: 1", "a:PROPERTY", "first:STRING", "2000:STRING", "b:PROPERTY", "1:NUMBER")
    }

    @Test fun commentsStillContinueWhenEnterIsPressed() {
        assertTrue(DroideSyntaxSemanticEngine.endsInComment("ls # note", "shell")); assertTrue(DroideSyntaxSemanticEngine.endsInComment("a: b # note", "yaml"))
        assertFalse(DroideSyntaxSemanticEngine.endsInComment("echo a#b", "shell")); assertFalse(DroideSyntaxSemanticEngine.endsInComment("a: b#c", "yaml"))
    }

    @Test(timeout = 20_000) fun hostileInputStaysBounded() {
        for (language in listOf("shell", "yaml")) for (piece in listOf("\$(", "\${", "\"", "`", "((", "[[ ", "<<A ", "{", "- ", "a: ", "|", "'", "case a in ", "(", "&"))
            assertTrue(DroideSyntaxSemanticEngine.highlight(piece.repeat(60_000), language).spans.size <= DroideSyntaxSemanticEngine.MAX_HIGHLIGHT_SPANS)
    }
}
