package com.jarvis.agent.agentic

import android.content.Context
import com.jarvis.agent.data.MarcusApiClient
import com.jarvis.agent.data.MarcusConfig
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Voice-driven GitHub dev agent: Saif speaks → Marcus builds on the Brain with
 * code_search / dev_sandbox → explicit phone Allow → prefixed branch commit →
 * PR → Allow + green CI → merge. Server token never touches the phone.
 *
 * Pure [GithubLogic] is JVM-testable; [GithubAgent] only enforces Allow and
 * formats honest receipts.
 */
object GithubLogic {
    val statusRx = Regex("""^(?:github|git)\s+(?:status|ready|setup|kaise)$""", RegexOption.IGNORE_CASE)
    val prsRx = Regex("""^(?:github|git)\s+(?:prs?|pull\s+requests?)(?:\s+(?:list|dekho))?$""", RegexOption.IGNORE_CASE)
    val mergeRx = Regex("""^(?:github|git)\s+(?:pr\s+)?merge\s+#?(\d+)$""", RegexOption.IGNORE_CASE)
    val featureRx = Regex(
        """^(?:github\s+pe|github\s+me|repo\s+me)?\s*(?:feature\s+banao|feature\s+bnao|new\s+feature|banao\s+aur\s+push\s+karo|push\s+karo|voice\s+se\s+feature)(?:\s*[:,-]\s*(.+))?$""",
        RegexOption.IGNORE_CASE
    )

    fun suggestBranch(goal: String, now: Long = System.currentTimeMillis()): String {
        val slug = goal.lowercase().replace(Regex("""[^a-z0-9]+"""), "-").trim('-').take(28).ifBlank { "change" }
        val stamp = SimpleDateFormat("MMdd-HHmm", Locale.US).format(Date(now))
        return "arena/marcus-$slug-$stamp"
    }

    fun formatStatus(o: JSONObject): String {
        if (!o.optBoolean("ok", false)) return "GitHub status nahi mila: ${o.optString("error", "Brain se connect check karo").take(180)}"
        val repo = o.optString("repo", "?")
        return if (o.optBoolean("configured")) {
            "Voice dev agent ready: $repo · prefix ${o.optString("branchPrefix")}. Har push/PR/merge se pehle phone par Allow aayega, aur merge se pehle CI green hona zaroori hai."
        } else {
            "GitHub repo set hai ($repo), par Brain server par JARVIS_GITHUB_TOKEN nahi hai — abhi koi push/merge nahi hoga. ${o.optString("setupHint")}"
        }
    }

    fun formatPrs(o: JSONObject): String {
        if (!o.optBoolean("ok", false)) return "PR list nahi mila: ${o.optString("error", "unknown").take(180)}"
        val arr = o.optJSONArray("pulls") ?: JSONArray()
        if (arr.length() == 0) return "${o.optString("repo")} par koi open PR nahi hai."
        return "Open PRs (${o.optString("repo")}):\n" + (0 until arr.length()).joinToString("\n") { i ->
            val p = arr.optJSONObject(i) ?: return@joinToString ""
            "- #${p.optInt("number")} ${p.optString("title").take(80)} [${p.optString("head")} → ${p.optString("base")}]"
        }
    }

    fun formatCommit(o: JSONObject): String {
        if (!o.optBoolean("ok", false)) return "GitHub push nahi hua: ${o.optString("error", "unknown").take(220)}"
        val files = o.optJSONArray("files")?.let { (0 until it.length()).joinToString(", ") { i -> it.optString(i) } }.orEmpty()
        return "GitHub pe push ho gaya: ${o.optString("repo")} · branch ${o.optString("branch")} · commit ${o.optString("commit").take(10)} · files: ${files.take(140)} (PR kholne ke liye bolo 'github pr banao')."
    }

    fun formatMerge(o: JSONObject): String {
        if (!o.optBoolean("ok", false)) return "Merge nahi hua: ${o.optString("error", "unknown").take(220)} (CI aur Allow dono zaroori hain)."
        return "PR #${o.optInt("number")} merge ho gaya (${o.optString("repo")}, CI green thi)."
    }
}

object GithubAgent {
    private fun api(c: Context) = MarcusApiClient(MarcusConfig(c.applicationContext))

    suspend fun status(c: Context): String = runCatching { GithubLogic.formatStatus(api(c).githubStatus()) }
        .getOrElse { "GitHub status check fail: ${it.message?.take(140)}" }

    suspend fun prs(c: Context): String = runCatching { GithubLogic.formatPrs(api(c).githubPullRequests()) }
        .getOrElse { "PR list fail: ${it.message?.take(140)}" }

    /** Hands a feature goal to the Harness so the Brain plans, builds and uses the GitHub tools. */
    suspend fun feature(c: Context, goal: String): String {
        val clean = goal.trim().take(600)
        if (clean.length < 3) return "Kya feature banana hai, thoda detail me batao."
        val prompt = "GitHub dev task for Saif's repo: $clean. " +
            "Use github_status, code_search and dev_sandbox (with Allow) to make and verify a real change, " +
            "then ask Allow via github_push on a prefixed branch, open github_pr, and DO NOT merge unless Saif explicitly says 'github merge <number>'. " +
            "Report real branch/files/PR number or honestly say if setup is missing."
        val h = HarnessAgent.run(c.applicationContext, prompt, "Hinglish")
        return h.text
    }

    suspend fun push(c: Context, branch: String, message: String, files: JSONArray, base: String = ""): String {
        val app = c.applicationContext
        val preview = (0 until files.length()).mapNotNull { files.optJSONObject(it)?.optString("path") }.take(8).joinToString(", ")
        if (!AgentApprovals.ask(app, "GitHub pe push karun?", "Repo: Saif's configured GitHub repo\nBranch: $branch\nFiles: ${preview.take(220)}\nCommit: ${message.take(140)}")) {
            return "GitHub push nahi kiya — Allow nahi mila."
        }
        return runCatching { GithubLogic.formatCommit(api(app).githubCommit(branch, message, files, base)) }
            .getOrElse { "GitHub push fail: ${it.message?.take(180)}" }
    }

    suspend fun openPr(c: Context, branch: String, title: String, body: String = "", base: String = ""): String {
        val app = c.applicationContext
        if (!AgentApprovals.ask(app, "GitHub PR kholun?", "Branch: $branch\nTitle: ${title.take(140)}")) {
            return "PR nahi khola — Allow nahi mila."
        }
        return runCatching {
            val o = api(app).githubPr(branch, title, body, base)
            if (!o.optBoolean("ok", false)) "PR nahi khul paaya: ${o.optString("error", "unknown").take(220)}"
            else "PR #${o.optInt("number")} khul gaya: ${o.optString("url")} (merge ke liye CI green + alag Allow chahiye)."
        }.getOrElse { "PR fail: ${it.message?.take(180)}" }
    }

    suspend fun merge(c: Context, number: Int, sha: String = ""): String {
        val app = c.applicationContext
        if (!AgentApprovals.ask(app, "GitHub PR #$number merge karun?", "CI check runs green honi chahiye; main yaad se force-push ya direct main write nahi karunga.")) {
            return "Merge nahi kiya — Allow nahi mila."
        }
        return runCatching { GithubLogic.formatMerge(api(app).githubMerge(number, sha)) }
            .getOrElse { "Merge fail: ${it.message?.take(180)}" }
    }
}
