package com.baystudio.droide.ui

import com.baystudio.droide.core.ProjectHistoryPolicy
import org.junit.Assert.*
import org.junit.Test

class ExplorerStateHistoryTest {
    @Test fun defaultAndEveryRecentProjectKeepTheirOwnView() {
        val history = ExplorerStateHistory()
        val ids = listOf("default") + List(ProjectHistoryPolicy.MAX_RECENTS) { "p-$it" }
        val views = ids.associateWith { history.forProject(it) }
        for ((id, view) in views) assertSame(view, history.forProject(id))
        assertEquals(ids.size, views.values.distinct().size)
    }

    @Test fun theLeastRecentlyOpenedViewLeavesFirst() {
        val history = ExplorerStateHistory()
        val default = history.forProject("default")
        val oldest = history.forProject("p-0")
        repeat(ProjectHistoryPolicy.MAX_RECENTS - 1) { history.forProject("p-${it + 1}") }
        assertSame(default, history.forProject("default"))
        history.forProject("p-new")
        assertSame(default, history.forProject("default"))
        assertNotSame(oldest, history.forProject("p-0"))
    }
}
