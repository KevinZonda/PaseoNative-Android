package com.kevinzonda.paseo.feature.tools

import androidx.compose.runtime.*
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.feature.composer.RequestTimeout
import com.kevinzonda.paseo.ui
import kotlinx.coroutines.CancellationException

internal enum class ScheduleResult { Pending, Saved, Failed, Unconfirmed }

// Belongs to the host session. Closing a sheet or switching screens must not cancel a write.
internal class ScheduleSave(val form: ScheduleForm, val original: Json?) {
    var result by mutableStateOf(ScheduleResult.Pending)
        private set
    var detail by mutableStateOf("")
        private set

    val blocksSave get() = result == ScheduleResult.Pending || result == ScheduleResult.Unconfirmed

    suspend fun submit(
        lifecycle: Boolean,
        disconnected: () -> Boolean,
        send: suspend (String, Json) -> Json,
    ) {
        try {
            val args = form.request(original, lifecycle)
            val reply = send(if (original == null) "schedule/create" else "schedule/update", args)
            if (scheduleConfirmed(args, reply.obj("schedule"))) result = ScheduleResult.Saved
            else {
                detail = ui("主机未确认全部计划设置，请核对刷新后的任务")
                result = ScheduleResult.Unconfirmed
            }
        } catch (e: CancellationException) {
            result = ScheduleResult.Unconfirmed
            throw e
        } catch (e: Exception) {
            if (e is RequestTimeout || disconnected()) result = ScheduleResult.Unconfirmed
            else {
                detail = e.message.orEmpty()
                result = ScheduleResult.Failed
            }
        }
    }
}

internal fun PaseoModel.saveSchedule(
    daemon: Daemon, form: ScheduleForm, original: Json?, lifecycle: Boolean,
): ScheduleSave? {
    val owner = activeSession ?: return null
    if (owner.daemon !== daemon || owner.scheduleSave?.blocksSave == true ||
        !owner.info.schedulePermission("automation.manage")) return null
    val save = ScheduleSave(form, original)
    owner.scheduleSave = save
    hostAction(owner) { client ->
        save.submit(lifecycle, { owner.daemon !== client || client.closed.isCompleted }) { method, args ->
            client.rpc(method, args)
        }
    }
    return save
}
