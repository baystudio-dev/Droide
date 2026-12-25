package com.baystudio.droide.core

import org.junit.Assert.*
import org.junit.Test

class BuildDiagnosticsTest {
    private fun one(line: String) = GradleProblemParser.parse(line, "/work/app").single()

    /** Lines produced by the Kotlin 2.4 GradleStyleMessageRenderer and by the plugins before it. */
    @Test fun kotlinCompilerLinesReachTheProblemList() {
        assertEquals(BuildDiagnostic("src/A.kt", 14, 63, 1, "Unresolved reference 'foo'.", "Kotlin"),
            one("e: file:///work/app/src/A.kt:14:63 Unresolved reference 'foo'."))
        assertEquals(BuildDiagnostic("src/A.kt", 3, 5, 2, "Variable 'x' is never used", "Kotlin warning"),
            one("w: file:///work/app/src/A.kt:3:5 Variable 'x' is never used"))
        assertEquals("My App/\u00D1am#1 a.kt", one("e: file:///work/app/My%20App/%C3%91am%231%20a.kt:1:2 Broken").path)
        assertEquals(BuildDiagnostic("build.gradle.kts", 7, 1, 1, "Unresolved reference: foo", "Kotlin"),
            one("e: file:///work/app/build.gradle.kts:7:1: Unresolved reference: foo"))
        assertEquals(BuildDiagnostic("src/A.kt", 3, 5, 1, "Expecting '}'", "Kotlin"), one("e: /work/app/src/A.kt: (3, 5): Expecting '}'"))
        assertEquals(BuildDiagnostic("src/Dao.kt", 12, 1, 1, "Cannot find column", "Kotlin"), one("e: [ksp] /work/app/src/Dao.kt:12: Cannot find column"))
        assertEquals(BuildDiagnostic("src/A.kt", 1, 1, 1, "whole file", "Kotlin"), one("e: file:///work/app/src/A.kt whole file"))
    }

    @Test fun otherCompilersAndOrdinaryOutputKeepTheirMeaning() {
        assertEquals(BuildDiagnostic("src/A.java", 9, 1, 1, "';' expected"), one("/work/app/src/A.java:9: error: ';' expected"))
        assertEquals(4, one("\u001B[31me: file:///work/app/src/A.kt:4:1 Colored\u001B[0m").line)
        val output = "> Task :app:compileDebugKotlin FAILED\ne: java.lang.IllegalStateException: broken\nw: some warning without a file\n" +
            "e: file:///work/app/src/A.kt:4:1 Same\ne: file:///work/app/src/A.kt:4:1 Same\nBUILD FAILED in 3s"
        assertEquals(1, GradleProblemParser.parse(output, "/work/app").size)
        assertTrue(GradleProblemParser.parse("e: file:///work/app/../../secret/A.kt:1:1 Escape", "/work/app").isEmpty())
    }
}
