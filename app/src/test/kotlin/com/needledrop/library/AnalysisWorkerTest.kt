package com.needledrop.library

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class AnalysisWorkerTest {
    @Test
    fun unreadableSongsDoNotBlockTheRest() = runTest {
        val pending = (1L..25L).toMutableList()  // lowest ids first, as the DAO returns them
        val analyzed = mutableListOf<Long>()
        AnalysisWorker.drainPending(stopped = { false }, pending = { pending.take(it) }) { id ->
            if (id <= 20) null  // file can't be opened: no row written, so it stays pending
            else id.also { analyzed += it; pending.remove(it) }
        }
        assertEquals((21L..25L).toList(), analyzed)
    }
}
