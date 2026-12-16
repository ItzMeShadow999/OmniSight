package dev.shadow.omnisight

import android.app.*
import android.content.*
import android.database.sqlite.*
import android.net.Uri
import android.security.keystore.*
import android.util.Base64
import androidx.work.*
import kotlinx.coroutines.*
import org.json.*
import java.net.*
import java.security.KeyStore
import java.time.Instant
import javax.crypto.*
import javax.crypto.spec.GCMParameterSpec

const val POLL = "Supported with polling"
const val PERM = "Requires additional permissions"
const val PART = "Partially supported"
const val HOOK = "Needs webhook backend (not built yet)"
const val NONE = "Not exposed by GitHub API"

data class Kind(val key: String, val label: String, val group: String, val how: String = POLL, val pri: Int = 1) {
    val live get() = how != HOOK && how != NONE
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
    Kind("run_started", "Workflow queued or running", "Actions", pri = 0),
    Kind("run_success", "Workflow succeeded", "Actions"),
    Kind("run_failure", "Workflow failed", "Actions", pri = 2),
    Kind("run_cancelled", "Workflow cancelled", "Actions"),
    Kind("run_timed_out", "Workflow timed out", "Actions", pri = 2),
    Kind("run_other", "Workflow other result", "Actions"),
    Kind("dependabot", "Dependabot alert", "Security", PERM, 2),
    Kind("inbox", "GitHub notifications inbox", "Account", PERM),
    Kind("follower", "New follower", "Account"),
    Kind("secret_scan", "Secret scanning alert", "Security", "$PERM (not built yet)"),
    Kind("code_scan", "Code scanning alert", "Security", "$PERM (not built yet)"),
    Kind("discussion", "Discussions", "Repository", HOOK),
    Kind("deployment", "Deployments", "Actions", HOOK),
    Kind("reaction", "Issue reactions", "Issues", "$POLL (not built yet)"),
    Kind("security_log", "Personal login / security log", "Security", NONE),
    Kind("token_change", "Token, SSH key, OAuth changes", "Security", NONE),
)

/** Maps a GitHub Events API entry to a catalogue key. */
fun keyOf(type: String, action: String = "", merged: Boolean = false, refType: String = "", state: String = ""): String? = when (type) {
    "PushEvent" -> "push"
    "CreateEvent" -> when (refType) { "branch" -> "branch_new"; "tag" -> "tag_new"; else -> null }
    "DeleteEvent" -> "ref_deleted"
    "PullRequestEvent" -> when {
        action == "merged" || (action == "closed" && merged) -> "pr_merged"
        action in listOf("opened", "closed", "reopened") -> "pr_$action"
        else -> "pr_other"
    }
    "PullRequestReviewEvent" -> when (state) { "approved" -> "review_approved"; "changes_requested" -> "review_changes"; else -> "review" }
    "PullRequestReviewCommentEvent" -> "review_comment"
    "IssuesEvent" -> if (action in listOf("opened", "closed", "reopened")) "issue_$action" else "issue_other"
    "IssueCommentEvent" -> "comment"
    "CommitCommentEvent" -> "commit_comment"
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

class Db(c: Context) : SQLiteOpenHelper(c, "omni.db", null, 1) {
    override fun onCreate(d: SQLiteDatabase) = d.execSQL(
        "CREATE TABLE e(id TEXT PRIMARY KEY, repo TEXT, actor TEXT, k TEXT, title TEXT, url TEXT, ts TEXT, read INT DEFAULT 0, hidden INT DEFAULT 0)")
    override fun onUpgrade(d: SQLiteDatabase, a: Int, b: Int) {}
    /** False if already stored; this is the whole deduplication. */
    fun add(e: Ev) = writableDatabase.insertWithOnConflict("e", null, ContentValues().apply {
        put("id", e.id); put("repo", e.repo); put("actor", e.actor); put("k", e.key)
        put("title", e.title); put("url", e.url); put("ts", e.ts)
    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
    fun list(q: String, unread: Boolean): List<Ev> = readableDatabase.rawQuery(
        "SELECT * FROM e WHERE hidden=0 AND (repo||' '||actor||' '||title||' '||k) LIKE ?" +
            (if (unread) " AND read=0" else "") + " ORDER BY ts DESC LIMIT 200", arrayOf("%$q%")
    ).use { c -> buildList { while (c.moveToNext()) add(Ev(c.getString(0), c.getString(1), c.getString(2), c.getString(3),
        c.getString(4), c.getString(5), c.getString(6), c.getInt(7) == 1)) } }
    fun count(where: String) = android.database.DatabaseUtils.queryNumEntries(readableDatabase, "e", "hidden=0 AND $where")
    fun exec(sql: String, vararg a: Any) = writableDatabase.execSQL(sql, a)
}

class Store(private val c: Context) {
    val p: SharedPreferences = c.getSharedPreferences("omni", 0)
    val repos get() = p.getStringSet("repos", emptySet())!!.toSet()
    val paused get() = p.getStringSet("paused", emptySet())!!.toSet()
    fun put(name: String, v: Set<String>) = p.edit().putStringSet(name, v).apply()
    /** Repo override first, then global, then on. Global changes never overwrite overrides. */
    fun on(repo: String, key: String) = p.getBoolean("on:$repo:$key", p.getBoolean("on:*:$key", true))
    fun set(repo: String, key: String, v: Boolean) = p.edit().putBoolean("on:$repo:$key", v).apply()

    private fun secret(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("omni", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("omni", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    var token: String?
        get() = runCatching {
            val (iv, data) = p.getString("tok", null)!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
            val x = Cipher.getInstance("AES/GCM/NoPadding")
            x.init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, iv))
            String(x.doFinal(data))
        }.getOrNull()
        set(v) {
            if (v == null) return p.edit().remove("tok").apply()
            val x = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
            val enc = listOf(x.iv, x.doFinal(v.toByteArray())).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) }
            p.edit().putString("tok", enc).apply()
        }

    fun get(path: String): String {
        val h = URL("https://api.github.com$path").openConnection() as HttpURLConnection
        h.connectTimeout = 15000; h.readTimeout = 15000
        h.setRequestProperty("Authorization", "Bearer $token")
        h.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val code = h.responseCode
            h.getHeaderField("X-RateLimit-Remaining")?.let { p.edit().putString("rate", it).apply() }
            if (code != 200) error("HTTP $code on ${path.substringBefore('?')}")
            return h.inputStream.bufferedReader().readText()
        } finally { h.disconnect() }
    }
    fun pages(path: String): List<JSONObject> = buildList {
        var n = 1
        do { val a = JSONArray(get("$path?per_page=100&page=${n++}")).objs(); addAll(a) } while (a.size == 100)
    }
}

// ponytail: first page only and no ETags. Add both if busy repos drop events or the rate limit bites.
private fun repoEvents(s: Store, r: String) = JSONArray(s.get("/repos/$r/events?per_page=100")).objs().mapNotNull { e ->
    val pl = e.getJSONObject("payload")
    val pr = pl.optJSONObject("pull_request")
    val issue = pl.optJSONObject("issue")
    val k = keyOf(e.getString("type"), pl.optString("action"), pr?.optBoolean("merged") == true,
        pl.optString("ref_type"), pl.optJSONObject("review")?.optString("state").orEmpty()) ?: return@mapNotNull null
    val who = e.getJSONObject("actor").getString("login")
    val tail = when {
        pr != null -> "/pull/${pr.optInt("number")}"
        issue != null -> "/issues/${issue.optInt("number")}"
        k == "release" -> "/releases"
        else -> ""
    }
    val detail = issue?.optString("title") ?: pl.optString("ref").removePrefix("refs/heads/")
    Ev(e.getString("id"), r, who, k, "${CATALOGUE.first { it.key == k }.label}: $detail".removeSuffix(": "),
        "https://github.com/$r$tail", e.getString("created_at"))
}

private fun runs(s: Store, r: String) = JSONObject(s.get("/repos/$r/actions/runs?per_page=30")).getJSONArray("workflow_runs").objs().map {
    val result = if (it.getString("status") != "completed") "started" else it.optString("conclusion")
    val k = "run_" + if (result in listOf("started", "success", "failure", "cancelled", "timed_out")) result else "other"
    Ev("run:${it.getLong("id")}:${it.optInt("run_attempt")}:$result", r, it.optJSONObject("actor")?.optString("login").orEmpty(),
        k, "${it.optString("name")}: $result", it.getString("html_url"), it.getString("updated_at"))
}

private fun alerts(s: Store, r: String) = JSONArray(s.get("/repos/$r/dependabot/alerts?state=open&per_page=100")).objs().map {
    val a = it.getJSONObject("security_advisory")
    Ev("dep:$r:${it.getInt("number")}", r, "dependabot", "dependabot", "${a.optString("severity")}: ${a.optString("summary")}",
        it.getString("html_url"), it.getString("created_at"))
}

private fun inbox(s: Store) = JSONArray(s.get("/notifications?per_page=50")).objs().map {
    val sub = it.getJSONObject("subject")
    val r = it.getJSONObject("repository").getString("full_name")
    val url = if (sub.isNull("url")) "https://github.com/$r" else
        sub.getString("url").replace("api.github.com/repos", "github.com").replace("/pulls/", "/pull/")
    Ev("in:${it.getString("id")}:${it.getString("updated_at")}", r, "", "inbox",
        "${it.getString("reason")}: ${sub.getString("title")}", url, it.getString("updated_at"))
}

private fun followers(s: Store) = s.pages("/user/followers").map {
    val who = it.getString("login")
    Ev("follow:$who", "account", who, "follower", "$who followed you", it.getString("html_url"), Instant.now().toString())
}

private val lock = Any()

fun sync(c: Context): String = synchronized(lock) {
    val s = Store(c)
    if (s.token == null) return "Not signed in"
    val db = Db(c)
    val errors = mutableListOf<String>()
    fun source(name: String, fetch: () -> List<Ev>) = runCatching {
        val seen = s.p.getBoolean("seen:$name", false) // first fetch is a silent baseline
        fetch().forEach { if (db.add(it) && seen && s.on(it.repo, it.key)) notify(c, it) }
        s.p.edit().putBoolean("seen:$name", true).apply()
    }.onFailure { errors += it.message ?: it.toString() }

    (s.repos - s.paused).forEach { r ->
        source("ev:$r") { repoEvents(s, r) }
        source("run:$r") { runs(s, r) }
        source("dep:$r") { alerts(s, r) }
    }
    source("inbox") { inbox(s) }
    source("followers") { followers(s) }
    db.close()
    val msg = "${Instant.now().toString().take(19)}Z, " +
        if (errors.isEmpty()) "all sources OK" else "${errors.size} failed, first: ${errors[0]}"
    s.p.edit().putString("last", msg).apply()
    msg
}

private fun notify(c: Context, e: Ev) {
    val nm = c.getSystemService(NotificationManager::class.java)
    // Sound and vibration per level are set by the user in Android's channel settings.
    listOf("Low", "Normal", "High").forEachIndexed { i, n ->
        nm.createNotificationChannel(NotificationChannel("p$i", "$n priority", i + 2))
    }
    val open = PendingIntent.getActivity(c, e.id.hashCode(), Intent(Intent.ACTION_VIEW, Uri.parse(e.url)), PendingIntent.FLAG_IMMUTABLE)
    nm.notify(e.id.hashCode(), Notification.Builder(c, "p${CATALOGUE.first { it.key == e.key }.pri}")
        .setSmallIcon(android.R.drawable.stat_notify_sync).setContentTitle(e.repo).setContentText(e.title)
        .setContentIntent(open).setAutoCancel(true).setGroup(e.repo).build())
}

class SyncWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork() = withContext(Dispatchers.IO) { sync(applicationContext); Result.success() }
}

fun schedule(c: Context) = WorkManager.getInstance(c).enqueueUniquePeriodicWork(
    "sync", ExistingPeriodicWorkPolicy.KEEP,
    PeriodicWorkRequestBuilder<SyncWorker>(15, java.util.concurrent.TimeUnit.MINUTES)
        .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED)).build())
