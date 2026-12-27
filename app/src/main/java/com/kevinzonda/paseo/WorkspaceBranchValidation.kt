package com.kevinzonda.paseo

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal suspend fun Daemon.validateBranch(cwd: String, name: String): Json =
    rpc("validate_branch_request", json("cwd" to cwd, "branchName" to name.trim()))

internal fun Json.requireExistingBranch(name: String) {
    check(optBoolean("exists") && str("resolvedRef").isNotBlank()) { ui("分支 {0} 不存在", name) }
}

internal fun Json.requireUnusedLocalBranch(name: String) {
    check(!optBoolean("exists") || optBoolean("isRemote") || str("resolvedRef") != name) {
        ui("本地分支 {0} 已存在", name)
    }
}

// validate_branch looks up local branches first, then origin. It cannot resolve
// arbitrary start points or prove which copy of a qualified remote ref exists.
internal fun Json.branchHint(ref: String, newBranch: Boolean): String {
    val resolved = str("resolvedRef")
    return when {
        newBranch && optBoolean("exists") && optBoolean("isRemote") -> ui("已有同名远端分支")
        newBranch && optBoolean("exists") -> ui("本地分支 {0} 已存在", resolved)
        newBranch -> ui("尚无同名分支")
        !optBoolean("exists") -> ui("未找到同名的本地或 origin 分支")
        ref.startsWith("refs/heads/") && optBoolean("isRemote") -> ui("未找到本地分支 {0}", localBranch(ref))
        ref.startsWith("refs/remotes/") && !optBoolean("isRemote") -> ""
        optBoolean("isRemote") -> ui("远端分支 · {0}", resolved)
        else -> ui("本地分支 · {0}", resolved)
    }
}

@Composable
internal fun WorkspaceBranchHint(
    client: Daemon?,
    cwd: String,
    input: String,
    newBranch: Boolean,
    modifier: Modifier,
) {
    val ref = input.trim()
    if (client == null || ref.isEmpty() || cwd.isBlank()) return
    var hint by remember(client, cwd, ref, newBranch) { mutableStateOf("") }
    LaunchedEffect(client, cwd, ref, newBranch) {
        delay(360)
        hint = try {
            client.validateBranch(cwd, ref).branchHint(ref, newBranch)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.message.orEmpty().ifBlank { ui("分支校验失败") }
        }
    }
    if (hint.isNotBlank()) Hint(hint, modifier)
}
