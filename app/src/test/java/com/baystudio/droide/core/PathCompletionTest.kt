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
        assertNull(detect("javascript", "const a = \"hello"))
        // A plain string that starts with ./ is a path, but not a module specifier.
        assertEquals(PathCompletionSyntax.STRING, detect("javascript", "const a = \"./")!!.syntax)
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
        // ES and CommonJS module files keep their own extensions: `.mts` is not a `.ts` file.
        assertEquals(setOf("lib.mjs", "old.cjs", "a.mjs", "b.cjs"), PathCompletion.suggestions(emitted, "src/index.ts", "src",
            entries("lib.mjs", "old.cjs", "a.mts", "b.cts")).map { it.insertText }.toSet())
        assertEquals(setOf("lib.mjs", "old.cjs"), PathCompletion.suggestions(minimal, "src/index.ts", "src",
            entries("lib.mjs", "old.cjs")).map { it.insertText }.toSet())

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

    @Test fun includeDirectivesFollowEachLanguage() {
        val c = detect("c", "#include \"", "\"", document = "src/main.c")!!
        assertEquals(PathCompletionSyntax.INCLUDE, c.syntax)
        assertEquals("src", PathCompletion.resolveDirectory("src/main.c", c))
        assertTrue(".h" in c.preferredExtensions)
        assertNull(detect("c", "#include <std", document = "src/main.c"))
        assertEquals(PathCompletionSyntax.INCLUDE, detect("objectivec", "#import \"Views/", "\"", document = "App/App.m")!!.syntax)

        val dart = detect("dart", "import 'src/", "';", document = "lib/main.dart")!!
        assertEquals("lib/src", PathCompletion.resolveDirectory("lib/main.dart", dart))
        assertNull(detect("dart", "import 'package:flutter/", document = "lib/main.dart"))
        assertNull(detect("dart", "import 'pa", document = "lib/main.dart"))

        val ruby = detect("ruby", "require_relative \"lib/", "\"", document = "app.rb")!!
        assertEquals(listOf("helper", "README.md"), PathCompletion.suggestions(ruby, "app.rb", "lib",
            entries("helper.rb", "README.md")).map { it.insertText })

        val rust = detect("rust", "let map = include_str!(\"../assets/", "\");", document = "src/main.rs")!!
        assertEquals("assets", PathCompletion.resolveDirectory("src/main.rs", rust))

        val rooted = detect("php", "<?php\nrequire_once __DIR__ . '/inc/", "';", document = "public/index.php")!!
        assertTrue(rooted.rootedFromDocument)
        assertEquals("public/inc", PathCompletion.resolveDirectory("public/index.php", rooted))
        val include = detect("php", "<?php include 'partials/", "';", document = "public/index.php")!!
        assertEquals("public/partials", PathCompletion.resolveDirectory("public/index.php", include))

        val chapter = detect("latex", "\\input{chapters/", "}", document = "thesis/main.tex")!!
        assertEquals("thesis/chapters", PathCompletion.resolveDirectory("thesis/main.tex", chapter))
        assertEquals(listOf("intro", "fig.png"), PathCompletion.suggestions(chapter, "thesis/main.tex", "thesis/chapters",
            entries("intro.tex", "fig.png")).map { it.insertText })
        val figure = detect("latex", "\\includegraphics[width=\\linewidth]{figures/", "}", document = "thesis/main.tex")!!
        assertTrue(".png" in figure.preferredExtensions)
        assertEquals("lit/", detect("latex", "\\bibliography{refs,lit/", "}", document = "main.tex")!!.valueBeforeCursor)

        val zig = detect("zig", "const data = @embedFile(\"assets/", "\");", document = "src/main.zig")!!
        assertEquals("src/assets", PathCompletion.resolveDirectory("src/main.zig", zig))

        val make = detect("makefile", "include config/", document = "Makefile")!!
        assertEquals("config", PathCompletion.resolveDirectory("Makefile", make))
        assertNull(detect("makefile", "-include $(DEPS)/", document = "Makefile"))
    }

    @Test fun shellAndDockerfileSourcesStayInsideTheWorkspace() {
        val source = detect("shell", "source ./lib/", document = "scripts/run.sh")!!
        assertEquals(PathCompletionSyntax.INCLUDE, source.syntax)
        assertEquals("scripts/lib", PathCompletion.resolveDirectory("scripts/run.sh", source))
        assertEquals(listOf("my\\ file.sh"), PathCompletion.suggestions(source, "scripts/run.sh", "scripts/lib",
            entries("my file.sh")).map { it.insertText })
        assertNull(detect("shell", ". \"\$HOME/", document = "scripts/run.sh"))
        assertNull(detect("shell", "cp ~/", document = "scripts/run.sh"))
        assertNull(detect("shell", "rm ./build/*", document = "scripts/run.sh"))

        val copy = detect("dockerfile", "COPY ./app/", " /srv/app", document = "docker/Dockerfile")!!
        assertEquals("docker/app", PathCompletion.resolveDirectory("docker/Dockerfile", copy))
        val contextRoot = detect("dockerfile", "ADD /config/", document = "docker/Dockerfile")!!
        assertEquals("docker/config", PathCompletion.resolveDirectory("docker/Dockerfile", contextRoot))
        assertNull(detect("dockerfile", "COPY --from=build /out/", document = "Dockerfile"))
        assertNull(detect("dockerfile", "ADD https://example.com/", document = "Dockerfile"))
    }

    @Test fun commentsGetNoPathSuggestions() {
        for ((language, line) in listOf("python" to "# see './da", "luau" to "-- require('./mo", "shell" to "echo a # ./li", "yaml" to "a: b # ./sr",
            "ini" to "; path = ./da", "c" to "x(); // \"./sr", "kotlin" to "/* \"./sr", "makefile" to "# ./sr", "lua" to "--[[ './mo"))
            assertNull("$language $line", detect(language, "first\n$line", document = "a/file"))
        for ((language, line) in listOf("python" to "a = '#' + './da", "shell" to "echo \$# ./li", "yaml" to "a: ./sr", "c" to "s = \"//\"; t = \"./sr", "ini" to "path = ./da"))
            assertTrue("$language $line", detect(language, "# './x\n$line", document = "a/file") != null)
    }

    @Test fun stringsThatStartWithDotSlashAreFilesInEveryLanguage() {
        val python = detect("python", "with open(\"./data/", "\") as f:", document = "tools/run.py")!!
        assertEquals(PathCompletionSyntax.STRING, python.syntax)
        assertEquals('"', python.quote)
        assertEquals("tools/data", PathCompletion.resolveDirectory("tools/run.py", python))
        val single = detect("python", "p = Path('../config/", "')", document = "tools/run.py")!!
        assertEquals("config", PathCompletion.resolveDirectory("tools/run.py", single))

        val json = detect("json", "  \"main\": \"./src/", "\",", document = "package.json")!!
        assertEquals("src", PathCompletion.resolveDirectory("package.json", json))
        assertEquals(PathCompletionSyntax.STRING, detect("javascript", "fetch('./api/", "')", document = "web/app.js")!!.syntax)

        // Interpolated, prose and finished strings are not paths.
        assertNull(detect("kotlin", "val f = File(\"./\$name/", document = "app/A.kt"))
        assertNull(detect("python", "f\"./{name}/", document = "a.py"))
        assertNull(detect("plaintext", "see \"./notes/", document = "a.txt"))
        assertNull(detect("python", "x = \"./a\" + ./", document = "a.py"))
        assertNull(detect("python", "x = \"data/", document = "a.py"))

        // Escapes and quote rules differ per language.
        val escaped = detect("c", "puts(\"a\\\"b\"); load(\"./maps/", "\");", document = "game/main.c")!!
        assertEquals("game/maps", PathCompletion.resolveDirectory("game/main.c", escaped))
        val windows = detect("powershell", "\$p = \"C:\\temp\\\"; . \"./lib/", document = "scripts/a.ps1")!!
        assertEquals("scripts/lib", PathCompletion.resolveDirectory("scripts/a.ps1", windows))
        val lifetimes = detect("rust", "fn f<'a>(x: &'a str) { std::fs::read(\"./data/", "\") }", document = "src/main.rs")!!
        assertEquals("src/data", PathCompletion.resolveDirectory("src/main.rs", lifetimes))
        val primes = detect("haskell", "f x' = readFile \"./data/", document = "app/Main.hs")!!
        assertEquals("app/data", PathCompletion.resolveDirectory("app/Main.hs", primes))
    }

    @Test fun hiddenEntriesWaitForADotAndALoneDotIsNotAFolderYet() {
        val plain = detect("python", "open(\"./", "\")", document = "a.py")!!
        assertEquals(listOf("src/"), PathCompletion.suggestions(plain, "a.py", "",
            entries(".env", "src/", ".github/")).map { it.label })
        val dotted = detect("python", "open(\"./.", "\")", document = "a.py")!!
        assertEquals(listOf(".github/", ".env"), PathCompletion.suggestions(dotted, "a.py", "",
            entries(".env", "src/", ".github/")).map { it.label })
        assertNull(detect("html", "<img src=\".", "\">"))
        assertNull(detect("html", "<img src=\"..", "\">"))
        assertEquals("../", detect("html", "<img src=\"../", "\">", document = "a/b.html")!!.valueBeforeCursor)
    }

    @Test fun unquotedWordsInScriptsAndConfiguration() {
        val compose = detect("yaml", "    build: ./services/", document = "deploy/compose.yml")!!
        assertEquals(PathCompletionSyntax.WORD, compose.syntax)
        assertEquals("deploy/services", PathCompletion.resolveDirectory("deploy/compose.yml", compose))
        // Names with spaces cannot be written in an unquoted YAML word.
        assertEquals(listOf("ok/"), PathCompletion.suggestions(compose, "deploy/compose.yml", "deploy/services",
            entries("my dir/", "ok/")).map { it.label })

        val action = detect("yaml", "      - uses: ./.github/actions/", document = ".github/workflows/ci.yml")!!
        assertEquals(".github/actions", PathCompletion.resolveDirectory(".github/workflows/ci.yml", action))
        val script = detect("yaml", "        run: bash \"./scripts/", "\"", document = ".github/workflows/ci.yml")!!
        assertEquals("scripts", PathCompletion.resolveDirectory(".github/workflows/ci.yml", script))

        val ini = detect("ini", "root=./public/", document = "conf/site.ini")!!
        assertEquals("conf/public", PathCompletion.resolveDirectory("conf/site.ini", ini))
        val shell = detect("shell", "cp ./assets/", " dist/", document = "build.sh")!!
        assertEquals(PathCompletionSyntax.WORD, shell.syntax)
        assertTrue(shell.escapeShell)
        assertNull(detect("yaml", "name: Build docs", document = "a.yml"))
        assertNull(detect("python", "path = ./", document = "a.py"))
    }

    @Test fun hostileLongLinesStayLinearAndNeverThrow() {
        val cases = listOf(
            Triple("markdown", "[".repeat(8000), ""),
            Triple("makefile", "include " + "x ".repeat(3995), ""),
            Triple("dockerfile", "COPY " + "--chown=1 ".repeat(790), ""),
            Triple("shell", buildString { while (length < 8000) append("./a ") }, ""),
            Triple("latex", "\\input{".repeat(1100), "}"),
            Triple("python", "\"".repeat(7999) + "./", ""),
            Triple("html", "<a ".repeat(2666), ""),
            Triple("javascript", buildString { while (length < 8000) append("import a from\"./m\";f('./z');") } + "fetch('./", "')"),
        )
        fun runAll() = cases.forEach { (language, before, after) -> detect(language, before, after, document = "a/b.txt") }
        runAll()
        val start = System.nanoTime()
        runAll()
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertTrue("8000-character lines took $elapsedMs ms", elapsedMs < 250)

        // The rewritten detectors still read ordinary lines.
        assertEquals("img/", detect("markdown", "a [b] ![logo](img/", ")", document = "README.md")!!.valueBeforeCursor)
        assertTrue(".png" in detect("markdown", "![logo](img/", ")", document = "README.md")!!.preferredExtensions)
        assertNull(detect("markdown", "[a]b](img/", ")", document = "README.md"))
        assertEquals("rules/", detect("makefile", "-include common.mk  rules/", document = "Makefile")!!.valueBeforeCursor)
        assertEquals("src/", detect("dockerfile", "COPY --chown=app:app  src/", document = "Dockerfile")!!.valueBeforeCursor)
        assertNull(detect("dockerfile", "COPY a.txt dest/", document = "Dockerfile"))
    }
}
