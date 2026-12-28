package com.kevinzonda.paseo

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.feature.composer.RequestTimeout
import com.kevinzonda.paseo.feature.tools.ScheduleForm
import com.kevinzonda.paseo.feature.tools.ScheduleResult
import com.kevinzonda.paseo.feature.tools.ScheduleSave
import java.io.IOException
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ScheduleSaveTest {
    private val form = ScheduleForm(prompt = "check", agentId = "agent")
    private fun saved() = form.request(null, true).put("id", "schedule")

    @Test fun delayedConfirmationIsTrackedAfterEditorLeaves() = runBlocking {
        val save = ScheduleSave(form, null)
        val receipt = CompletableDeferred<Json>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            save.submit(true, { false }) { type, args ->
                assertEquals("schedule/create", type)
                assertFalse(args.getBoolean("runOnCreate"))
                receipt.await()
            }
        }
        assertEquals(ScheduleResult.Pending, save.result)
        assertTrue(save.blocksSave)
        receipt.complete(json("schedule" to saved()))
        job.join()
        assertEquals(ScheduleResult.Saved, save.result)
        assertFalse(save.blocksSave)
    }

    @Test fun timeoutDisconnectAndIncompleteReplyRequireReviewWithoutResending() = runBlocking {
        for (case in listOf("timeout", "disconnect", "incomplete")) {
            val save = ScheduleSave(form, null)
            var calls = 0
            save.submit(true, { case == "disconnect" }) { type, _ ->
                calls++
                when (case) {
                    "timeout" -> throw RequestTimeout(type)
                    "disconnect" -> throw IOException("closed")
                    else -> json("schedule" to saved().put("prompt", "different"))
                }
            }
            assertEquals(1, calls)
            assertEquals(ScheduleResult.Unconfirmed, save.result)
            assertTrue(save.blocksSave)
        }
    }

    @Test fun rejectedEditKeepsTheAttemptAndAllowsCorrection() = runBlocking {
        val edit = form.copy(prompt = "updated")
        val save = ScheduleSave(edit, saved())
        save.submit(true, { false }) { type, args ->
            assertEquals("schedule/update", type)
            assertEquals("schedule", args.str("scheduleId"))
            throw IOException("rejected")
        }
        assertEquals(ScheduleResult.Failed, save.result)
        assertEquals("rejected", save.detail)
        assertEquals(edit, save.form)
        assertFalse(save.blocksSave)
    }
}
