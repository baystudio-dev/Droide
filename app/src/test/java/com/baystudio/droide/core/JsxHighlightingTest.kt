package com.baystudio.droide.core

import com.baystudio.droide.core.DroideHighlightKind as Kind
import org.junit.Assert.*
import org.junit.Test

/** Markup inside scripts. Spans never overlap, so [tokens] also checks their order. */
class JsxHighlightingTest {
    private fun tokens(text: String, language: String = "react"): List<Pair<String, Kind>> {
        val lines = text.split('\n')
        var row = -1
        var column = 0
        return DroideSyntaxSemanticEngine.highlight(text, language).spans.map {
            assertTrue(it.line > row || it.line == row && it.start >= column)
            row = it.line
            column = it.end
            lines[it.line].substring(it.start, it.end) to it.kind
        }
    }
    private fun List<Pair<String, Kind>>.of(kind: Kind) = filter { it.second == kind }.map { it.first }

    @Test fun tagsAttributesAndTextHaveTheirOwnColors() {
        val result = tokens("return <Menu.Item className=\"a\" on-click={() => go(1)} disabled>It's `if` {count + 1} left</Menu.Item>;")
        assertEquals(listOf("Menu.Item", "Menu.Item"), result.of(Kind.TAG))
        assertEquals(listOf("<", ">", "</", ">"), result.of(Kind.TAG_MARK))
        assertEquals(listOf("className", "on-click", "disabled"), result.of(Kind.ATTRIBUTE))
        assertEquals(listOf("\"a\""), result.of(Kind.STRING))
        assertEquals(listOf("return"), result.of(Kind.CONTROL))
        assertEquals(listOf("go"), result.of(Kind.FUNCTION)); assertEquals(listOf("1", "1"), result.of(Kind.NUMBER))
    }

    @Test fun markupContinuesAcrossLinesAndReturnsToCode() {
        val result = tokens("""const view = (
            |  <>
            |    {/* if */}
            |    {items.map(item => (
            |      <Row
            |        title='two
            |lines' // note
            |        style={{ width: 4 }}
            |      />
            |    ))}
            |    {open ? <b>on</b> : <i>off</i>}
            |    < br />
            |  </>
            |);
            |const after = "x" < y""".trimMargin())
        assertEquals(listOf("Row", "b", "b", "i", "i", "br"), result.of(Kind.TAG))
        assertEquals(listOf("title", "style"), result.of(Kind.ATTRIBUTE))
        assertEquals(listOf("/* if */", "// note"), result.of(Kind.COMMENT))
        assertEquals(listOf("'two", "lines'", "\"x\""), result.of(Kind.STRING))
        assertEquals(listOf("const", "const"), result.of(Kind.KEYWORD))
        assertEquals(Kind.BRACKET_1, result.last { it.first == ")" }.second)
    }

    @Test fun comparisonsAndTypeParametersStayCode() {
        for (source in listOf("if (a <b) c()", "x = 5 <y", "f(\"a\" <b)", "const f = <T,>(x: T) => x", "const f = <T extends A>(x: T) => x", "const f = <const T,>(x: T) => x",
            "const f = <T>(x) => x", "useState<string>(a)", "const m = new Map<string, Foo<Bar>>()", "a = b\n  < c", "for (; i <n;) {}"))
            assertEquals(source, emptyList<String>(), (tokens("$source\nconst end = 1").of(Kind.TAG)))
        assertEquals(listOf("List", "List"), tokens("a = <List<Item, () => void> items={b}>c</List>").of(Kind.TAG))
        assertEquals(listOf("Item", "void"), tokens("a = <List<Item, () => void> items={b} />").of(Kind.TYPE))
    }

    @Test fun aLineBreakAnywhereKeepsTheRestColored() {
        assertEquals(listOf("List"), tokens("const view = <List<Item\n> /\n>;\nconst end = 1").of(Kind.TAG))
        assertEquals(listOf("const", "const"), tokens("const view = <List<Item\n>\n/>;\nconst end = 1").of(Kind.KEYWORD))
        val source = "const view = <List<Item, () => void> a='b' {...c} d={e => <i>{`f`}</i>}>g {/* h */} <br/></List>; // i"
        for (at in 0..source.length) for (language in listOf("react", "javascript")) tokens(source.substring(0, at) + "\n" + source.substring(at), language)
        for (at in 0..source.length) tokens(source.toList().withIndex().joinToString("") { (i, c) -> if (i % 7 == at % 7) "\n$c" else "$c" }.take(at + 20))
    }

    @Test fun onlyLanguagesWithMarkupReadIt() {
        assertEquals(listOf("div", "div"), tokens("return <div>a</div>", "javascript").of(Kind.TAG))
        assertEquals(listOf("App"), tokens("<script type=\"text/babel\">render(<App />)</script>", "html").of(Kind.TAG).filter { it != "script" })
        for (language in listOf("typescript", "kotlin", "java", "cpp")) assertTrue(language, tokens("return <div>a</div>", language).of(Kind.TAG).isEmpty())
    }

    @Test fun anUnfinishedElementNeverHidesTheEndOfAScript() {
        val result = tokens("<script>const a = <b title=\"x</script><p id=\"after\">y</p>", "html")
        assertEquals("p", result.of(Kind.TAG).last()); assertTrue("id" to Kind.ATTRIBUTE in result)
    }
}
