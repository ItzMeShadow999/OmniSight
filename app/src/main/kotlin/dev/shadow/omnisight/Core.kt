package dev.shadow.omnisight

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.database.sqlite.*
import android.net.Uri
import android.os.Build
import android.security.keystore.*
import android.util.Base64
import androidx.work.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.*
import java.net.*
import java.security.KeyStore
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

const val POLL = "Supported with polling"
const val PERM = "Requires additional permissions"
const val PART = "Partially supported"
const val NONE = "Not exposed by GitHub API"

data class Kind(val key: String, val label: String, val group: String, val how: String = POLL, val pri: Int = 1) {
    val live get() = how != NONE
}

val CATALOGUE = listOf(
    Kind("push", "Push / new commits", "Repository"),
    Kind("branch_new", "Branch created", "Repository"),
    Kind("tag_new", "New tag", "Repository"),
    Kind("ref_deleted", "Branch or tag deleted", "Repository"),
    Kind("release", "Release published", "Repository", pri = 2),
    Kind("fork", "Forked", "Repository", pri = 0),
    Kind("star", "Starred", "Repository", pri = 0),
    Kind("wiki", "Wiki edited", "Repository", pri = 0),
    Kind("member", "Collaborator added", "Repository", PART, 2),
    Kind("public", "Made public", "Repository", pri = 2),
    Kind("commit_comment", "Commit comment", "Repository"),
    Kind("discussion", "Discussions", "Repository"),
    Kind("pr_opened", "PR opened", "Pull requests"),
    Kind("pr_closed", "PR closed", "Pull requests"),
    Kind("pr_merged", "PR merged", "Pull requests"),
    Kind("pr_reopened", "PR reopened", "Pull requests"),
    Kind("pr_other", "Other PR changes", "Pull requests", PART),
    Kind("review", "Review submitted", "Pull requests"),
    Kind("review_approved", "Review approved", "Pull requests"),
    Kind("review_changes", "Changes requested", "Pull requests", pri = 2),
    Kind("review_comment", "Review comment", "Pull requests"),
    Kind("issue_opened", "Issue opened", "Issues"),
    Kind("issue_closed", "Issue closed", "Issues"),
    Kind("issue_reopened", "Issue reopened", "Issues"),
    Kind("issue_other", "Other issue changes", "Issues", PART),
    Kind("comment", "Issue or PR comment", "Issues"),
    Kind("reaction", "Issue reactions", "Issues"),
    Kind("run_started", "Workflow queued or running", "Actions", pri = 0),
    Kind("run_success", "Workflow succeeded", "Actions"),
    Kind("run_failure", "Workflow failed", "Actions", pri = 2),
    Kind("run_cancelled", "Workflow cancelled", "Actions"),
    Kind("run_timed_out", "Workflow timed out", "Actions", pri = 2),
    Kind("run_other", "Workflow other result", "Actions"),
    Kind("deployment", "Deployments", "Actions"),
    Kind("dependabot", "Dependabot alert", "Security", PERM, 2),
    Kind("secret_scan", "Secret scanning alert", "Security", PERM, 2),
    Kind("code_scan", "Code scanning alert", "Security", PERM, 2),
    Kind("inbox", "GitHub notifications inbox", "Account", PERM),
    Kind("follower", "New follower", "Account"),
    Kind("security_log", "Personal login / security log", "Security", NONE),
    Kind("token_change", "Token, SSH key, OAuth changes", "Security", NONE),
)

private val REPO_EVENT_KEYS = setOf(
    "push", "branch_new", "tag_new", "ref_deleted", "release", "fork", "star", "wiki",
    "member", "public", "commit_comment", "discussion", "pr_opened", "pr_closed",
    "pr_merged", "pr_reopened", "pr_other", "review", "review_approved",
    "review_changes", "review_comment", "issue_opened", "issue_closed", "issue_reopened",
    "issue_other", "comment", "deployment"
)
private val RUN_KEYS = setOf("run_started", "run_success", "run_failure", "run_cancelled", "run_timed_out", "run_other")

fun keyOf(type: String, action: String = "", merged: Boolean = false, refType: String = "", state: String = ""): String? = when (type) {
    "PushEvent" -> "push"
    "CreateEvent" -> when (refType) { "branch" -> "branch_new"; "tag" -> "tag_new"; else -> null }
    "DeleteEvent" -> "ref_deleted"
    "PullRequestEvent" -> when {
        action == "merged" || (action == "closed" && merged) -> "pr_merged"
        action in listOf("opened", "closed", "reopened") -> "pr_$action"
        else -> "pr_other"
    }
    "PullRequestReviewEvent" -> when (state.lowercase()) {
        "approved" -> "review_approved"
        "changes_requested" -> "review_changes"
        else -> "review"
    }
    "PullRequestReviewCommentEvent" -> "review_comment"
    "IssuesEvent" -> if (action in listOf("opened", "closed", "reopened")) "issue_$action" else "issue_other"
    "IssueCommentEvent" -> "comment"
    "CommitCommentEvent" -> "commit_comment"
    "DiscussionEvent" -> "discussion"
    "DeploymentEvent", "DeploymentStatusEvent" -> "deployment"
    "ReleaseEvent" -> "release"
    "ForkEvent" -> "fork"
    "WatchEvent" -> "star"
    "GollumEvent" -> "wiki"
    "MemberEvent" -> "member"
    "PublicEvent" -> "public"
    else -> null
}

data class Ev(val id: String, val repo: String, val actor: String, val key: String, val title: String, val url: String, val ts: String, val read: Boolean = false)

fun JSONArray.objs() = (0 until length()).map { getJSONObject(it) }
fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k, "")

class HttpException(val code: Int, val path: String, detail: String) :
    RuntimeException("HTTP $code on ${path.substringBefore('?')}${if (detail.isNotBlank()) ": $detail" else ""}")

class Db private constructor(c: Context) : SQLiteOpenHelper(c.applicationContext, "omni.db", null, 1) {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(d: SQLiteDatabase) = d.execSQL(
        "CREATE TABLE e(id TEXT PRIMARY KEY, repo TEXT, actor TEXT, k TEXT, title TEXT, url TEXT, ts TEXT, read INT DEFAULT 0, hidden INT DEFAULT 0)"
    )

    override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) {}

    fun exists(id: String): Boolean =
        android.database.DatabaseUtils.queryNumEntries(readableDatabase, "e", "id=?", arrayOf(id)) > 0

    fun add(e: Ev, read: Boolean = false) = writableDatabase.insertWithOnConflict("e", null, ContentValues().apply {
        put("id", e.id); put("repo", e.repo); put("actor", e.actor); put("k", e.key)
        put("title", e.title); put("url", e.url); put("ts", e.ts); put("read", if (read) 1 else 0)
    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L

    fun list(q: String, unread: Boolean): List<Ev> {
        val esc = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return readableDatabase.rawQuery(
            "SELECT id, repo, actor, k, title, url, ts, read FROM e WHERE hidden=0 AND " +
                "(COALESCE(repo,'')||' '||COALESCE(actor,'')||' '||COALESCE(title,'')||' '||COALESCE(k,'')) LIKE ? ESCAPE '\\'" +
                (if (unread) " AND read=0" else "") + " ORDER BY ts DESC LIMIT 200",
            arrayOf("%$esc%")
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(
                    Ev(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
                        c.getString(4), c.getString(5), c.getString(6), c.getInt(7) == 1)
                )
            }
        }
    }

    fun count(where: String) = android.database.DatabaseUtils.queryNumEntries(readableDatabase, "e", "hidden=0 AND $where")

    fun exec(sql: String, vararg a: Any) {
        if (a.isEmpty()) writableDatabase.execSQL(sql) else writableDatabase.execSQL(sql, a)
    }

    companion object {
        @Volatile private var inst: Db? = null
        fun get(c: Context): Db = inst ?: synchronized(this) {
            inst ?: Db(c.applicationContext).also { inst = it }
        }
    }
}

class Store(private val c: Context) {
    val p: SharedPreferences = c.getSharedPreferences("omni", 0)
    val repos get() = p.getStringSet("repos", emptySet())!!.toSet()
    val paused get() = p.getStringSet("paused", emptySet())!!.toSet()
    fun put(name: String, v: Set<String>) = p.edit().putStringSet(name, v).apply()

    fun on(repo: String, key: String): Boolean {
        val kind = CATALOGUE.firstOrNull { it.key == key }
        if (kind != null && !kind.live) return false
        return p.getBoolean("on:$repo:$key", p.getBoolean("on:*:$key", true))
    }

    fun isOverridden(repo: String, key: String) = repo != "*" && p.contains("on:$repo:$key")
    fun hasOverrides(repo: String) = repo != "*" && p.all.keys.any { it.startsWith("on:$repo:") }
    fun set(repo: String, key: String, v: Boolean) = p.edit().putBoolean("on:$repo:$key", v).apply()

    fun clearOverrides(repo: String) {
        val ed = p.edit()
        p.all.keys.filter { it.startsWith("on:$repo:") }.forEach { ed.remove(it) }
        ed.apply()
    }

    fun clearRepoState(repo: String) {
        val ed = p.edit()
        p.all.keys.filter {
            it.startsWith("on:$repo:") || it.endsWith(":$repo") || it.startsWith("etag:/repos/$repo/")
        }.forEach { ed.remove(it) }
        ed.apply()
        put("paused", paused - repo)
    }

    fun logout() {
        val ed = p.edit()
        p.all.keys.filter {
            it == "tok" || it == "user" || it == "rate" || it == "last" ||
                it.startsWith("seen:") || it.startsWith("etag:")
        }.forEach { ed.remove(it) }
        ed.apply()
    }

    private fun secret(reset: Boolean = false): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (reset) runCatching { ks.deleteEntry("omni") }
        (ks.getKey("omni", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder("omni", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes("GCM").setEncryptionPaddings("NoPadding").setKeySize(256).build()
            )
        }.generateKey()
    }

    private fun encryptToken(v: String, key: SecretKey): String {
        val x = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key) }
        return listOf(x.iv, x.doFinal(v.toByteArray())).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    var token: String?
        get() = runCatching {
            val (iv, data) = p.getString("tok", null)!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val x = Cipher.getInstance("AES/GCM/NoPadding")
            x.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
            String(x.doFinal(data))
        }.getOrNull()
        set(v) {
            if (v == null) { p.edit().remove("tok").apply(); return }
            val enc = try {
                encryptToken(v, secret())
            } catch (_: Exception) {
                encryptToken(v, secret(reset = true))
            }
            p.edit().putString("tok", enc).apply()
        }

    private fun request(path: String, useEtag: Boolean): String? {
        val tok = token ?: error("Not signed in")
        val h = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        h.connectTimeout = 15000
        h.readTimeout = 15000
        h.setRequestProperty("Authorization", "Bearer $tok")
        h.setRequestProperty("Accept", "application/vnd.github+json")
        h.setRequestProperty("User-Agent", "OmniSight-Android")
        h.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (useEtag) p.getString("etag:$path", null)?.let { h.setRequestProperty("If-None-Match", it) }
        try {
            val code = h.responseCode
            h.getHeaderField("X-RateLimit-Remaining")?.let { p.edit().putString("rate", it).apply() }
            if (useEtag && code == HttpURLConnection.HTTP_NOT_MODIFIED) return null
            if (code !in 200..299) {
                val body = runCatching { h.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
                val msg = runCatching { JSONObject(body).str("message") }.getOrDefault("")
                throw HttpException(code, path, msg)
            }
            if (useEtag) h.getHeaderField("ETag")?.let { p.edit().putString("etag:$path", it).apply() }
            return h.inputStream.bufferedReader().readText()
        } finally {
            h.disconnect()
        }
    }

    fun get(path: String): String = request(path, false)!!
    fun getConditional(path: String): String? = request(path, true)

    fun pages(path: String): List<JSONObject> = buildList {
        var n = 1
        val sep = if ('?' in path) '&' else '?'
        do {
            val a = JSONArray(get("$path${sep}per_page=100&page=${n++}")).objs()
            addAll(a)
        } while (a.size == 100)
    }

    companion object {
        private val keyLock = Any()
    }
}

private fun repoEvents(s: Store, db: Db, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/events?per_page=100") ?: return null
    return JSONArray(body).objs().mapNotNull { e ->
        val evId = e.str("id").ifBlank { return@mapNotNull null }
        val type = e.str("type")
        val pl = e.optJSONObject("payload") ?: JSONObject()
        val pr = pl.optJSONObject("pull_request")
        val issue = pl.optJSONObject("issue")
        val comment = pl.optJSONObject("comment")
        val review = pl.optJSONObject("review")
        val release = pl.optJSONObject("release")
        val discussion = pl.optJSONObject("discussion")
        val forkee = pl.optJSONObject("forkee")
        val member = pl.optJSONObject("member")
        val action = pl.str("action")
        val prNum = pr?.optInt("number")?.takeIf { it > 0 } ?: pl.optInt("number")

        var merged = pr?.optBoolean("merged") == true
        var prTitle = pr?.str("title").orEmpty()
        if (type == "PullRequestEvent" && action == "closed" && pr != null && !pr.has("merged") && prNum > 0 && !db.exists(evId)) {
            runCatching { JSONObject(s.get("/repos/$r/pulls/$prNum")) }.onSuccess { fullPr ->
                merged = fullPr.optBoolean("merged", false)
                if (prTitle.isBlank()) prTitle = fullPr.str("title")
            }
        }

        val k = keyOf(type, action, merged, pl.str("ref_type"), review?.str("state").orEmpty()) ?: return@mapNotNull null
        val who = e.optJSONObject("actor")?.str("login").orEmpty()
        val htmlUrl = listOfNotNull(
            comment?.str("html_url")?.takeIf { it.isNotBlank() },
            review?.str("html_url")?.takeIf { it.isNotBlank() },
            release?.str("html_url")?.takeIf { it.isNotBlank() },
            discussion?.str("html_url")?.takeIf { it.isNotBlank() },
            forkee?.str("html_url")?.takeIf { it.isNotBlank() },
            pl.optJSONArray("pages")?.optJSONObject(0)?.str("html_url")?.takeIf { it.isNotBlank() },
            when {
                prNum > 0 -> "https://github.com/$r/pull/$prNum"
                issue != null && issue.optInt("number") > 0 -> "https://github.com/$r/issues/${issue.optInt("number")}"
                k == "release" -> "https://github.com/$r/releases"
                else -> "https://github.com/$r"
            }
        ).first()

        val refName = pl.str("ref").removePrefix("refs/heads/").removePrefix("refs/tags/")
        val detail = listOf(
            issue?.str("title"),
            prTitle.ifBlank { if (prNum > 0) "#$prNum" else "" },
            discussion?.str("title"),
            release?.let { it.str("name").ifBlank { it.str("tag_name") } },
            forkee?.str("full_name"),
            member?.str("login"),
            pl.optJSONArray("pages")?.optJSONObject(0)?.str("page_name"),
            refName,
            pl.optJSONObject("deployment")?.str("environment")
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty()

        val label = CATALOGUE.firstOrNull { it.key == k }?.label ?: k
        val title = if (detail.isNotBlank()) "$label: $detail" else label
        Ev(evId, r, who, k, title, htmlUrl, e.str("created_at"))
    }
}

private fun runs(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/actions/runs?per_page=30") ?: return null
    return JSONObject(body).getJSONArray("workflow_runs").objs().map {
        val result = if (it.str("status") != "completed") "started" else it.str("conclusion").ifBlank { "other" }
        val k = "run_" + if (result in listOf("started", "success", "failure", "cancelled", "timed_out")) result else "other"
        Ev("run:${it.getLong("id")}:${it.optInt("run_attempt")}:$result", r, it.optJSONObject("actor")?.str("login").orEmpty(),
            k, "${it.str("name")}: $result", it.str("html_url"), it.str("updated_at"))
    }
}

private fun deployments(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/deployments?per_page=30") ?: return null
    return JSONArray(body).objs().map {
        val env = it.str("environment").ifBlank { "deployment" }
        val desc = it.str("description")
        val title = if (desc.isNotBlank()) "Deployment ($env): $desc" else "Deployment: $env"
        Ev("deploy:$r:${it.getLong("id")}", r, it.optJSONObject("creator")?.str("login").orEmpty(),
            "deployment", title, "https://github.com/$r/deployments", it.str("created_at"))
    }
}

private fun reactions(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/issues?state=all&sort=updated&direction=desc&per_page=20") ?: return null
    return JSONArray(body).objs().mapNotNull {
        val count = it.optJSONObject("reactions")?.optInt("total_count", 0) ?: 0
        if (count <= 0) return@mapNotNull null
        Ev("react:$r:${it.getLong("id")}:$count", r, "", "reaction",
            "Reactions ($count) on #${it.optInt("number")}: ${it.str("title")}",
            it.str("html_url"), it.str("updated_at"))
    }
}

private fun alerts(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/dependabot/alerts?state=open&per_page=100") ?: return null
    return JSONArray(body).objs().map {
        val a = it.optJSONObject("security_advisory") ?: JSONObject()
        val sev = a.str("severity").ifBlank { "alert" }
        Ev("dep:$r:${it.getInt("number")}", r, "dependabot", "dependabot", "$sev: ${a.str("summary")}",
            it.str("html_url"), it.str("created_at"))
    }
}

private fun secretAlerts(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/secret-scanning/alerts?state=open&per_page=100") ?: return null
    return JSONArray(body).objs().map {
        val kind = it.str("secret_type_display_name").ifBlank { it.str("secret_type").ifBlank { "Secret" } }
        Ev("sec:$r:${it.getInt("number")}", r, "secret-scanning", "secret_scan",
            "Secret exposed (#${it.getInt("number")}): $kind", it.str("html_url"), it.str("created_at"))
    }
}

private fun codeAlerts(s: Store, r: String): List<Ev>? {
    val body = s.getConditional("/repos/$r/code-scanning/alerts?state=open&per_page=100") ?: return null
    return JSONArray(body).objs().map {
        val rule = it.optJSONObject("rule") ?: JSONObject()
        val tool = it.optJSONObject("tool")?.str("name").orEmpty().ifBlank { "code-scanning" }
        val sev = rule.str("security_severity_level").ifBlank { rule.str("severity").ifBlank { "alert" } }
        val desc = rule.str("description").ifBlank { rule.str("id") }
        Ev("code:$r:${it.getInt("number")}", r, tool, "code_scan",
            "$sev (#${it.getInt("number")}): $desc", it.str("html_url"), it.str("created_at"))
    }
}

private fun inbox(s: Store): List<Ev>? {
    val body = s.getConditional("/notifications?per_page=50") ?: return null
    return JSONArray(body).objs().map {
        val sub = it.getJSONObject("subject")
        val r = it.getJSONObject("repository").getString("full_name")
        val rawUrl = sub.str("url")
        val url = when {
            rawUrl.isBlank() -> "https://github.com/$r"
            "/releases/" in rawUrl -> "https://github.com/$r/releases"
            else -> rawUrl.replace("api.github.com/repos", "github.com")
                .replace("/pulls/", "/pull/")
                .replace("/commits/", "/commit/")
        }
        Ev("in:${it.getString("id")}:${it.getString("updated_at")}", r, "", "inbox",
            "${it.getString("reason")}: ${sub.getString("title")}", url, it.getString("updated_at"))
    }
}

private fun followers(s: Store): List<Ev> = s.pages("/user/followers").map {
    val who = it.getString("login")
    Ev("follow:$who", "account", who, "follower", "$who followed you", it.getString("html_url"), Instant.now().toString())
}

private val lock = Any()
val syncingFlow = MutableStateFlow(false)
val syncSeq = MutableStateFlow(0)

fun sync(c: Context): String = synchronized(lock) {
    val s = Store(c)
    if (s.token == null) return "Not signed in"
    syncingFlow.value = true
    try {
        val db = Db.get(c)
        val errors = mutableListOf<String>()
        var skipped = 0

        fun source(name: String, optionalFeature: Boolean = false, fetch: () -> List<Ev>?) {
            runCatching {
                val events = fetch() ?: return
                val seen = s.p.getBoolean("seen:$name", false)
                events.forEach { ev ->
                    if (db.add(ev, read = !seen) && seen && s.on(ev.repo, ev.key)) notify(c, ev)
                }
                s.p.edit().putBoolean("seen:$name", true).apply()
            }.onFailure { err ->
                val rateLeft = s.p.getString("rate", "")
                val benign = optionalFeature && err is HttpException &&
                    (err.code == 404 || (err.code == 403 && rateLeft != "0"))
                if (benign) skipped++ else errors += err.message ?: err.toString()
            }
        }

        val activeRepos = s.repos - s.paused
        activeRepos.forEach { r ->
            if (REPO_EVENT_KEYS.any { s.on(r, it) }) source("ev:$r") { repoEvents(s, db, r) }
            if (RUN_KEYS.any { s.on(r, it) }) source("run:$r", optionalFeature = true) { runs(s, r) }
            if (s.on(r, "deployment")) source("deploy:$r", optionalFeature = true) { deployments(s, r) }
            if (s.on(r, "reaction")) source("react:$r", optionalFeature = true) { reactions(s, r) }
            if (s.on(r, "dependabot")) source("dep:$r", optionalFeature = true) { alerts(s, r) }
            if (s.on(r, "secret_scan")) source("sec:$r", optionalFeature = true) { secretAlerts(s, r) }
            if (s.on(r, "code_scan")) source("code:$r", optionalFeature = true) { codeAlerts(s, r) }
        }
        if (s.on("*", "inbox") || activeRepos.any { s.on(it, "inbox") }) source("inbox") { inbox(s) }
        if (s.on("*", "follower")) source("followers") { followers(s) }

        val summary = when {
            errors.isNotEmpty() -> "${errors.size} failed, first: ${errors[0]}"
            skipped > 0 -> "all OK ($skipped unavailable)"
            else -> "all sources OK"
        }
        val msg = "${Instant.now().toString().take(19)}Z, $summary"
        s.p.edit().putString("last", msg).apply()
        syncSeq.value++
        msg
    } finally {
        syncingFlow.value = false
    }
}

private fun notify(c: Context, e: Ev) {
    if (Build.VERSION.SDK_INT >= 33 &&
        c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return
    val nm = c.getSystemService(NotificationManager::class.java)
    if (nm.getNotificationChannel("p0") == null) {
        listOf("Low", "Normal", "High").forEachIndexed { i, n ->
            nm.createNotificationChannel(NotificationChannel("p$i", "$n priority", i + 2))
        }
    }
    val intent = if (e.url.isNotBlank()) Intent(Intent.ACTION_VIEW, Uri.parse(e.url))
    else Intent(c, MainActivity::class.java)
    val open = PendingIntent.getActivity(
        c, e.id.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
    val pri = CATALOGUE.firstOrNull { it.key == e.key }?.pri ?: 1
    nm.notify(
        e.id.hashCode(),
        Notification.Builder(c, "p$pri")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(e.repo)
            .setContentText(e.title)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setGroup(e.repo)
            .build()
    )
}

fun testNotify(c: Context) = notify(
    c, Ev("test:${System.currentTimeMillis()}", "OmniSight", "", "inbox", "Test notification: it works", "", Instant.now().toString())
)

class SyncWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        runCatching { sync(applicationContext) }
            .fold(onSuccess = { Result.success() }, onFailure = { Result.retry() })
    }
}

fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork(
    "sync", ExistingPeriodicWorkPolicy.KEEP,
    PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
        .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build()
)
