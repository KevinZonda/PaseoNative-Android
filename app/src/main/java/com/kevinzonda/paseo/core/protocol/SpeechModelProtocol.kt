package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Daemon
import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.str
import com.kevinzonda.paseo.core.network.values
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui

internal enum class SpeechModelAction(val type: String) {
    Download("speech.local_models.download.request"),
    Delete("speech.local_models.delete.request"),
}

internal data class LocalSpeechModel(
    val id: String,
    val kind: String,
    val label: String,
    val description: String,
    val languages: List<String>,
    val downloadSizeBytes: Long,
    val isDefault: Boolean,
    val inUse: Boolean,
    val status: String,
    val percent: Int?,
    val error: String,
) {
    val busy get() = status == "downloading" || status == "extracting"
    val action get() = when (status) {
        "not_installed", "failed" -> SpeechModelAction.Download
        "installed" -> if (inUse) null else SpeechModelAction.Delete
        else -> null
    }
}

private fun Json.speechModel(): LocalSpeechModel {
    val status = getString("status")
    val total = optLong("totalBytes", 0)
    val percent = if (status == "downloading" && total > 0) {
        val received = optLong("receivedBytes", 0).coerceIn(0L, total)
        (received * 100.0 / total).toInt()
    } else null
    val id = getString("id").also { check(it.isNotBlank()) { ui("主机消息格式无效") } }
    return LocalSpeechModel(
        id, getString("kind"), str("label", id), str("description"), values("languages"),
        getLong("downloadSizeBytes"), getBoolean("isDefault"), getBoolean("inUse"),
        status, percent, str("error"),
    )
}

internal class SpeechModelsUnavailable : java.io.IOException(ui("这台主机没有提供本地语音模型库。"))

internal class SpeechModelCatalog(
    private val info: () -> Json,
    private val rpc: suspend (String, Json) -> Json,
) {
    private fun verify(write: Boolean) {
        val current = info()
        check(current.hostAllows("daemon.read") && (!write || current.hostAllows("daemon.manage"))) {
            ui("此设备没有所需的主机权限")
        }
    }

    suspend fun list(): List<LocalSpeechModel> {
        verify(write = false)
        val models = try {
            rpc("speech.local_models.list.request", Json()).getJSONArray("models")
        } catch (e: java.io.IOException) {
            if (e.message == "Local speech models are unavailable on this daemon") throw SpeechModelsUnavailable()
            throw e
        }
        val entries = List(models.length()) { models.getJSONObject(it).speechModel() }
        check(entries.distinctBy { it.id }.size == entries.size) { ui("主机消息格式无效") }
        return entries
    }

    suspend fun change(confirmed: LocalSpeechModel) {
        verify(write = true)
        val action = confirmed.action
        // The host may have enabled the model or started a download during confirmation.
        check(action != null && confirmed in list()) { ui("语音模型状态已变化，请重新确认。") }
        verify(write = true)
        rpc(action.type, json("modelId" to confirmed.id))
    }
}

internal fun Daemon.speechModelCatalog(info: () -> Json) =
    SpeechModelCatalog(info) { type, fields -> rpc(type, fields) }
