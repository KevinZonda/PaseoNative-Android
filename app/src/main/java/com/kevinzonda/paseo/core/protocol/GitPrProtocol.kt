package com.kevinzonda.paseo.core.protocol

import com.kevinzonda.paseo.core.network.Json
import com.kevinzonda.paseo.core.network.json
import com.kevinzonda.paseo.core.network.obj
import com.kevinzonda.paseo.core.network.str

internal data class PrAction(val type: String, val method: String? = null, val enabled: Boolean? = null) {
    fun write(pr: Json) = GitWrite(type, json("mergeMethod" to method, "enabled" to enabled), pr = pr)
}

internal fun Json.prActions(checkout: Json, features: Json): List<PrAction> {
    if (!str("state").equals("open", ignoreCase = true) || optBoolean("isMerged") ||
        str("headRefName") != checkout.str("currentBranch") || str("headRefName").isBlank() ||
        str("baseRefName").isBlank() || str("url").isBlank()) return emptyList()

    val facts = optJSONObject("forgeSpecific") ?: obj("github")
    val forge = facts.str("forge", str("forge", "github"))
    val autoRpc = when {
        features.optBoolean("checkoutForgeSetAutoMerge") -> "checkout.forge.set_auto_merge.request"
        forge == "github" && features.optBoolean("checkoutGithubSetAutoMerge") ->
            "checkout.github.set_auto_merge.request"
        else -> null
    }
    if (!facts.isNull("autoMergeRequest") || facts.optBoolean("mergeWhenPipelineSucceeds")) {
        return if (autoRpc != null && (forge == "gitlab" || facts.optBoolean("viewerCanDisableAutoMerge")))
            listOf(PrAction(autoRpc, enabled = false)) else emptyList()
    }
    if (optBoolean("isDraft") || str("mergeable") == "CONFLICTING" ||
        facts.optBoolean("isMergeQueueEnabled") || facts.optBoolean("isInMergeQueue")) return emptyList()

    val policy = facts.optJSONObject("repository")
    val methods = listOf("merge", "squash", "rebase").filter { method ->
        policy == null || policy.optBoolean(if (method == "merge") "mergeCommitAllowed" else method + "MergeAllowed")
    }
    val direct = when {
        forge == "github" && policy != null -> facts.str("mergeStateStatus") in listOf("CLEAN", "HAS_HOOKS")
        forge == "gitlab" -> {
            if (!facts.isNull("detailedMergeStatus")) facts.str("detailedMergeStatus") == "mergeable"
            else facts.str("mergeStatus") == "can_be_merged" && !facts.optBoolean("hasConflicts")
        }
        forge == "gitea" -> facts.optBoolean("mergeable") && !facts.optBoolean("hasMerged")
        else -> str("mergeable") == "MERGEABLE" && checkout.optInt("aheadOfOrigin", -1) == 0 &&
            checkout.optInt("behindOfOrigin", -1) == 0
    }
    val auto = when (forge) {
        "github" -> facts.str("mergeStateStatus") == "BLOCKED" && policy?.optBoolean("autoMergeAllowed") == true &&
            facts.optBoolean("viewerCanEnableAutoMerge")
        "gitlab" -> facts.str("pipelineStatus") in listOf(
            "created", "waiting_for_resource", "preparing", "pending", "running", "canceling", "scheduled"
        )
        else -> false
    }
    return buildList {
        if (direct && !checkout.optBoolean("isDirty") && checkout.obj("aheadBehind").optInt("ahead", 1) > 0)
            methods.forEach { add(PrAction("checkout_pr_merge_request", it)) }
        if (auto && autoRpc != null) methods.forEach { add(PrAction(autoRpc, it, true)) }
    }
}

internal fun GitWrite.matchesPr(latest: Json, checkout: Json, features: Json): Boolean {
    val original = pr ?: return false
    return listOf("forge", "number", "url", "headRefName", "baseRefName", "repoOwner", "repoName")
        .all { original.str(it) == latest.str(it) } &&
        latest.prActions(checkout, features).any { action ->
            action.type == type && action.method == args.opt("mergeMethod") && action.enabled == args.opt("enabled")
        }
}

internal fun Json.prTimelineArgs(cwd: String): Json? {
    if (optInt("number") <= 0 || str("repoOwner").isBlank() || str("repoName").isBlank()) return null
    return json("cwd" to cwd, "prNumber" to optInt("number"),
        "repoOwner" to str("repoOwner"), "repoName" to str("repoName"))
}

internal fun Json.prCheckArgs(cwd: String, check: Json, features: Json): Pair<String, Json>? {
    val github = str("forge", "github") == "github"
    val modern = features.optBoolean("forgeCheckDetails")
    if (!modern && (!github || !features.optBoolean("githubCheckDetails"))) return null
    val run = check.optLong("checkRunId").takeIf { it > 0 }
    val workflow = check.optLong("workflowRunId").takeIf { it > 0 }
    if (run == null && (!modern || workflow == null)) return null
    val args = json("cwd" to cwd, "checkRunId" to run, "workflowRunId" to workflow)
    if (github) {
        if (str("repoOwner").isBlank() || str("repoName").isBlank()) return null
        args.put("repoOwner", str("repoOwner")).put("repoName", str("repoName"))
    }
    if (modern && optInt("number") > 0) args.put("changeRequestNumber", optInt("number"))
    return (if (modern) "checkout.forge.get_check_details.request" else "checkout.github.get_check_details.request") to args
}
