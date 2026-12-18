package com.baystudio.droide.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PathCompletionTest {
    private fun detect(language: String, before: String, after: String = "", document: String = "web/index.html", sample: String = "") =
        PathCompletion.detect(language, document, before, after) { sample }

    private fun entries(vararg names: String) = names.map { PathEntry(it.removeSuffix("/"), it.endsWith("/")) }

    @Test fun stylesheetHrefResolvesAgainstTheDocumentFolderAndPrefersStyles() {
        val context = detect("html", "<head>\n  <link rel=\"stylesheet\" href=\"src/frontend/", "\" />\n</head>")!!
        assertEquals(PathCompletionSyntax.HTML_ATTRIBUTE, context.syntax)
        assertEquals("src/frontend/", context.directoryPart)
        assertEquals("", context.fragment)
        assertEquals("", context.valueAfterCursor)
        assertEquals('"', context.quote)
        assertEquals("web/src/frontend", PathCompletion.resolveDirectory("web/index.html", context))
        assertTrue(".css" in context.preferredExtensions)

        val listed = PathCompletion.suggestions(context, "web/index.html", "web/src/frontend",
            entries("main.js", "components/", "app.css", ".cache/", "theme.scss"))
        assertEquals(listOf("app.css", "theme.scss", "components/", "main.js"), listed.map { it.label })
        assertEquals("components/", listed[2].insertText)
        assertTrue(listed[2].isDirectory)
    }

    @Test fun relationAfterTheValueAndMultiLineTagsAreRead() {
        val late = detect("html", "<link href=\"", "\" rel=\"stylesheet\">")!!
        assertTrue(".css" in late.preferredExtensions)
        val image = detect("html", "<img\n  alt=\"a > b\"\n  src='assets/lo", "go.png' />")!!
        assertEquals("assets/", image.directoryPart)
        assertEquals("lo", image.fragment)
        assertEquals("go.png", image.valueAfterCursor)
        assertTrue(".png" in image.preferredExtensions)
        val script = detect("vue", "<template><script src=\"./", "\"></script>", document = "src/App.vue")!!
        assertTrue(".js" in script.preferredExtensions)
    }

    @Test fun nonPathValuesUrlsAndClosedTagsAreNotPaths() {
        assertNull(detect("html", "<div class=\"main"))
        assertNull(detect("vue", "<img :src=\"logo"))
        assertNull(detect("html", "<img src=\"https://"))
        assertNull(detect("html", "<a href=\"#top"))
        assertNull(detect("html", "<a href=\"mailto:"))
        assertNull(detect("html", "<img src=\"{{ asset }}/"))
        assertNull(detect("html", "<a href=\"x\">text "))
        assertNull(detect("javascript", "const a = \"./"))
    }

    @Test fun cssUrlAndImportsIncludingHtmlStyleAttributes() {
        val unquoted = detect("css", "body { background: url(img/b", ") }", document = "css/site.css")!!
        assertEquals(PathCompletionSyntax.CSS_URL, unquoted.syntax)
        assertNull(unquoted.quote)
        assertEquals("css/img", PathCompletion.resolveDirectory("css/site.css", unquoted))
        val escaped = PathCompletion.suggestions(unquoted, "css/site.css", "css/img", entries("bg (1).png"))
        assertEquals("bg\\ \\(1\\).png", escaped.single().insertText)

        val quoted = detect("less", "@import url(\"../", "\");", document = "a/b.less")!!
        assertEquals('"', quoted.quote)
        assertEquals("", PathCompletion.resolveDirectory("a/b.less", quoted))

        val inline = detect("html", "<div style=\"background:url(img/", ")\">")!!
        assertEquals(PathCompletionSyntax.CSS_URL, inline.syntax)
        assertNull(detect("css", "a { background: url(data:image/png"))

        val partial = detect("scss", "@use \"partials/", "\";", document = "styles/main.scss")!!
        assertEquals(PathCompletionSyntax.CSS_IMPORT, partial.syntax)
        val names = PathCompletion.suggestions(partial, "styles/main.scss", "styles/partials",
            entries("_vars.scss", "_mixins.scss", "grid.css"))
        assertEquals(listOf("mixins", "vars", "grid.css"), names.map { it.insertText })
    }

    @Test fun onlyRelativeModuleSpecifiersListFiles() {
        assertNull(detect("javascript", "import React from 'rea", document = "src/a.js"))
        assertNull(detect("typescript", "import x from '@/comp", document = "src/a.ts"))
        val esm = detect("javascript", "import { snake } from './", "';", document = "game/main.js")!!
        assertEquals(PathCompletionSyntax.MODULE, esm.syntax)
        assertEquals(ModuleSpecifierEnding.KEEP, esm.moduleEnding)
        assertEquals(listOf("snake.js"), PathCompletion.suggestions(esm, "game/main.js", "game",
            entries("main.js", "snake.js")).map { it.insertText })
        val required = detect("javascript", "const db = require(\"../lib/", "\")", document = "app/server.js")!!
        assertEquals("lib", PathCompletion.resolveDirectory("app/server.js", required))
        val dynamic = detect("react", "const Page = lazy(() => import(`./pages/", "`))", document = "src/App.tsx")!!
        assertEquals('`', dynamic.quote)
        val inline = detect("html", "<script type=\"module\">\nimport \"./", "\";")!!
        assertEquals(PathCompletionSyntax.MODULE, inline.syntax)
    }

    @Test fun moduleEndingsFollowTheDocumentThenTheLanguage() {
        val minimal = detect("typescript", "import { a } from './", "'", document = "src/index.ts")!!
        assertEquals(ModuleSpecifierEnding.MINIMAL, minimal.moduleEnding)
        val listed = PathCompletion.suggestions(minimal, "src/index.ts", "src",
            entries("util.ts", "util.js", "types.d.ts", "View.tsx", "data.json", "style.css", "index.ts"))
        assertEquals(setOf("util", "types", "View", "data.json", "style.css"), listed.map { it.insertText }.toSet())

        val emitted = detect("typescript", "import { a } from './", "'", document = "src/index.ts",
            sample = "import { b } from './b.js'\nimport { c } from './c.js'\n")!!
        assertEquals(ModuleSpecifierEnding.JS, emitted.moduleEnding)
        assertEquals(listOf("util.js"), PathCompletion.suggestions(emitted, "src/index.ts", "src",
            entries("util.ts")).map { it.insertText })

        assertEquals(ModuleSpecifierEnding.MINIMAL,
            PathCompletion.moduleEnding("javascript", "src/a.js", "import a from './a'\nimport b from '../b'"))
        assertEquals(ModuleSpecifierEnding.KEEP,
            PathCompletion.moduleEnding("typescript", "src/a.ts", "import a from './a.ts'"))
        assertEquals(ModuleSpecifierEnding.JS, PathCompletion.moduleEnding("typescript", "src/a.mts", ""))
    }

    @Test fun markdownLinksAndImages() {
        val image = detect("markdown", "Logo: ![logo](assets/", ")", document = "docs/README.md")!!
        assertEquals(PathCompletionSyntax.MARKDOWN_LINK, image.syntax)
        assertTrue(".png" in image.preferredExtensions)
        assertEquals("docs/assets", PathCompletion.resolveDirectory("docs/README.md", image))
        val page = detect("markdown", "See [guide](../guides/se", "tup.md) now", document = "docs/README.md")!!
        assertEquals("tup.md", page.valueAfterCursor)
        val reference = detect("markdown", "[logo]: ./img/", document = "README.md")!!
        assertEquals("./img/", reference.directoryPart)
        assertNull(detect("markdown", "[site](https://", document = "README.md"))
        assertNull(detect("markdown", "[top](#intro", document = "README.md"))
    }

    @Test fun foldersResolveInsideTheWorkspaceOnly() {
        fun dir(document: String, before: String) = PathCompletion.resolveDirectory(document, detect("html", before, "\"", document)!!)
        assertEquals("a", dir("a/b/page.html", "<a href=\"../"))
        assertEquals("", dir("a/b/page.html", "<a href=\"../../"))
        assertNull(dir("a/b/page.html", "<a href=\"../../../"))
        assertEquals("assets/img", dir("a/b/page.html", "<img src=\"/assets/img/"))
        assertEquals("a/b/my dir", dir("a/b/page.html", "<img src=\"my%20dir/"))
        assertEquals("a/b", dir("a/b/page.html", "<img src=\"./"))
    }

    @Test fun fragmentsFilterAndOrderByMatchQuality() {
        val context = detect("html", "<link rel=\"stylesheet\" href=\"sty", "\">")!!
        val listed = PathCompletion.suggestions(context, "web/index.html", "web",
            entries("index.html", "Styles/", "style.css", "my-style.css", "setup.yml", "sty\"le.css"))
        assertEquals(listOf("style.css", "Styles/", "my-style.css", "setup.yml"), listed.map { it.label })

        val self = detect("html", "<a href=\"", "\">", document = "index.html")!!
        assertEquals(listOf("about.html"), PathCompletion.suggestions(self, "index.html", "",
            entries("index.html", "about.html")).map { it.label })
    }
}
