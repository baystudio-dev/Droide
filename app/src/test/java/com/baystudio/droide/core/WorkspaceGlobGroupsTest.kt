package com.baystudio.droide.core

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.EmptyCoroutineContext
import org.junit.Assert.*
import org.junit.Test

class WorkspaceGlobGroupsTest {
    private fun matches(pattern: String, path: String, ignoreCase: Boolean = false): Boolean {
        val limits = WorkspaceSearchLimits()
        return WorkspaceGlobMatcher(pattern, ignoreCase).matches(path,
            WorkspaceSearchBudget(limits, EmptyCoroutineContext, WorkspaceRequestDeadline(limits.durationNanos, System::nanoTime)))
    }

    @Test fun commaGroupsClassesAndTheCurrentFolderPrefixMatch() {
        for ((pattern, path) in listOf("**/*.{ts,tsx}" to "src/a.tsx", "*.{kt,kts}" to "build.gradle.kts", "{app,lib}/**/*.{java,kt}" to "lib/x/y/A.kt",
            "src/{a,b{1,2}}.txt" to "src/b2.txt", "a{,.test}.js" to "a.js", "a{,.test}.js" to "a.test.js", "**/*.[jt]s" to "x/a.ts",
            "file[0-9].txt" to "file7.txt", "[!a]b" to "cb", "[^a]b" to "cb", "[]x]b" to "]b", "[a-]" to "-", "./src/*.kt" to "src/A.kt", "./a.kt" to "a.kt"))
            assertTrue("$pattern $path", matches(pattern, path))
        for ((pattern, path) in listOf("**/*.{ts,tsx}" to "src/a.js", "[!a]b" to "ab", "[!a]b" to "/b", "file[0-9].txt" to "filex.txt", "{a,b}" to "a,b", "./a.kt" to "b/a.kt"))
            assertFalse("$pattern $path", matches(pattern, path))
        assertTrue(matches("*.[A-C]{X,Y}", "file.bx", ignoreCase = true)); assertFalse(matches("*.[A-C]{X,Y}", "file.bx"))
    }

    @Test fun namesThatContainBracketsOrBracesKeepMatchingThemselves() {
        for (name in listOf("app/[slug]/page.tsx", "app/[...id]/page.tsx", "src/{id}.kt", "a{b,c}.txt", "open{brace", "open[bracket", "[]", "{}", "a}b]"))
            assertTrue(name, matches(name, name))
        assertTrue(matches("app/[slug]/**/*.{ts,tsx}", "app/[slug]/page.tsx")); assertTrue(matches("app/[ab]/*.{ts,tsx}", "app/b/page.tsx"))
    }

    @Test(timeout = 5_000) fun tooManyChoicesAreRefusedInsteadOfAnsweringNothing() {
        for (pattern in listOf("{a,b}".repeat(8), "{,}".repeat(80), "{a,{b,{c,{d,e}}}}".repeat(14))) assertThrows(IllegalArgumentException::class.java) { matches(pattern, "abababab") }
        assertFalse(matches("{".repeat(250), "a")); assertFalse(matches("[".repeat(250), "a"))
        assertTrue(matches("{a,b}".repeat(6), "ababab"))
    }

    @Test fun projectSearchAndSearchFilterUseTheGroups() = runBlocking {
        val root = Files.createTempDirectory("droide-glob-groups-").toFile()
        try {
            for (name in listOf("src/a.ts", "src/b.tsx", "src/c.js")) root.resolve(name).apply { parentFile.mkdirs() }.writeText("needle\n")
            val files = FileRepository(root)
            assertEquals(setOf("src/a.ts", "src/b.tsx"), files.globPage("**/*.{ts,tsx}").paths.toSet())
            assertEquals(setOf("src/a.ts", "src/c.js"), files.globPage("./src/*.[jt]s").paths.toSet())
        } finally { PathSecurity.deleteTreeNoFollow(root) }
    }
}
