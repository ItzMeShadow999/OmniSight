package dev.shadow.omnisight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneOffset

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        schedule(this)
        setContent {
            MaterialTheme(
                darkColorScheme(
                    primary = Color(0xFF9D7CFF),
                    secondary = Color(0xFFE5486D),
                    background = Color(0xFF0B0B0F),
                    surface = Color(0xFF15151C)
                )
            ) { App() }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                TabRow(tab, Modifier.statusBarsPadding()) {
                    listOf("Home", "Activity", "Repos", "Catalogue").forEachIndexed { i, n ->
                        Tab(tab == i, { tab = i }, text = {
                            Text(n, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                        })
                    }
                }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).padding(16.dp).fillMaxSize()) {
            when (tab) {
                0 -> Home()
                1 -> Activity()
                2 -> Repos()
                else -> Toggles("*")
            }
        }
    }
}

@Composable
fun Home() {
    val c = LocalContext.current
    val s = remember { Store(c) }
    val db = remember { Db.get(c) }
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var signedIn by remember { mutableStateOf(s.token != null) }
    var checking by remember { mutableStateOf(false) }
    var authErr by remember { mutableStateOf("") }
    val busy by syncingFlow.collectAsState()
    val seq by syncSeq.collectAsState()
    var status by remember(seq) { mutableStateOf(s.p.getString("last", "Never synced")!!) }
    var user by remember(signedIn) { mutableStateOf(s.p.getString("user", "").orEmpty()) }

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!signedIn) {
            Text("Paste a classic token. Scopes: repo, notifications, read:user. 'repo' grants write access too; GitHub has no read-only classic scope for private repos.")
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; authErr = "" },
                label = { Text("Token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            if (authErr.isNotEmpty()) Text(authErr, color = MaterialTheme.colorScheme.secondary)
            Button(
                onClick = {
                    val tok = input.trim()
                    checking = true
                    authErr = ""
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                s.token = tok
                                JSONObject(s.get("/user")).getString("login")
                            }
                        }.onSuccess { login ->
                            s.p.edit().putString("user", login).apply()
                            user = login
                            input = ""
                            signedIn = true
                        }.onFailure { err ->
                            s.token = null
                            authErr = err.message ?: "Sign-in failed"
                        }
                        checking = false
                    }
                },
                enabled = input.isNotBlank() && !checking
            ) { Text(if (checking) "Verifying..." else "Sign in") }
        } else {
            val today = LocalDate.now(ZoneOffset.UTC).toString()
            key(seq, status) {
                if (user.isNotBlank()) Text("Signed in as @$user", fontWeight = FontWeight.SemiBold)
                Text("Repos monitored: ${(s.repos - s.paused).size}")
                Text("Events stored: ${db.count("1")}")
                Text("Events today (UTC): ${db.count("ts >= '$today'")}")
                Text("Unread: ${db.count("read=0")}")
                Text("API calls left this hour: ${s.p.getString("rate", "unknown")}")
                Text("Last sync: $status")
            }
            Text("Background checks run about every 15 minutes. Android may delay them.")
            Button(
                onClick = { scope.launch { status = withContext(Dispatchers.IO) { sync(c) } } },
                enabled = !busy
            ) { Text(if (busy) "Syncing..." else "Sync now") }
            TextButton({ s.logout(); signedIn = false; status = "Never synced" }, enabled = !busy) {
                Text("Log out")
            }
        }
    }
}

@Composable
fun Activity() {
    val c = LocalContext.current
    val db = remember { Db.get(c) }
    val seq by syncSeq.collectAsState()
    var q by remember { mutableStateOf("") }
    var unread by remember { mutableStateOf(false) }
    var rev by remember { mutableIntStateOf(0) }
    val items = remember(q, unread, rev, seq) { db.list(q, unread) }

    Column {
        OutlinedTextField(
            value = q,
            onValueChange = { q = it },
            label = { Text("Search repo, actor, type") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(unread, { unread = !unread }, { Text("Unread") })
            TextButton({ db.exec("UPDATE e SET read=1"); rev++ }) { Text("Mark all read") }
            TextButton({ db.exec("UPDATE e SET hidden=1"); rev++ }) { Text("Clear") }
        }
        if (items.isEmpty()) {
            Text(if (q.isNotBlank() || unread) "No matching events." else "Nothing here yet. Add repos, then sync.")
        }
        LazyColumn {
            items(items, key = { it.id }) { e ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            db.exec("UPDATE e SET read=1 WHERE id=?", e.id)
                            rev++
                            if (e.url.isNotBlank()) {
                                runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url))) }
                            }
                        }
                        .padding(vertical = 8.dp)
                ) {
                    Text(e.title, fontWeight = if (e.read) FontWeight.Normal else FontWeight.Bold)
                    val meta = listOf(e.repo, e.actor, e.ts.take(16).replace('T', ' '))
                        .filter { it.isNotBlank() }
                        .joinToString("  •  ")
                    Text(meta, style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
}

private fun parseRepoInput(raw: String): String? {
    val trimmed = raw.trim()
    val cleaned = when {
        "github.com/" in trimmed -> trimmed.substringAfter("github.com/")
        "github.com:" in trimmed -> trimmed.substringAfter("github.com:")
        else -> trimmed
    }.trim('/').removeSuffix(".git")
    val parts = cleaned.split('/').filter { it.isNotBlank() }
    if (parts.size < 2) return null
    val candidate = "${parts[0]}/${parts[1]}"
    return if (Regex("[\\w.-]+/[\\w.-]+").matches(candidate)) candidate else null
}

@Composable
fun Repos() {
    val c = LocalContext.current
    val s = remember { Store(c) }
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var repos by remember { mutableStateOf(s.repos) }
    var paused by remember { mutableStateOf(s.paused) }
    var open by remember { mutableStateOf<String?>(null) }
    var msg by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun add(list: List<String>) {
        val existingLower = repos.map { it.lowercase() }.toMutableSet()
        val added = list.filter { existingLower.add(it.lowercase()) }
        repos = repos + added
        s.put("repos", repos)
    }

    open?.let { r ->
        BackHandler { open = null }
        Column {
            TextButton({ open = null }) { Text("Back from $r") }
            Toggles(r)
        }
        return
    }

    Column {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("owner/repo or GitHub URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row {
            TextButton(
                enabled = !busy && input.isNotBlank(),
                onClick = {
                    val r = parseRepoInput(input)
                    if (r != null) {
                        busy = true
                        scope.launch {
                            runCatching {
                                withContext(Dispatchers.IO) {
                                    JSONObject(s.get("/repos/$r")).getString("full_name")
                                }
                            }.onSuccess { full ->
                                add(listOf(full))
                                input = ""
                                msg = "Added $full"
                            }.onFailure { msg = it.message.orEmpty() }
                            busy = false
                        }
                    } else {
                        msg = "Use owner/repo or a GitHub URL"
                    }
                }
            ) { Text("Add") }
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) { s.pages("/user/repos").map { it.getString("full_name") } }
                        }.onSuccess {
                            add(it)
                            msg = "Imported ${it.size} repos"
                        }.onFailure { msg = it.message.orEmpty() }
                        busy = false
                    }
                }
            ) { Text(if (busy) "Working..." else "Import all mine") }
        }
        if (msg.isNotEmpty()) Text(msg)
        LazyColumn {
            items(repos.sorted(), key = { it }) { r ->
                Column(Modifier.fillMaxWidth()) {
                    Text(r, Modifier.clickable { open = r }.fillMaxWidth().padding(top = 12.dp))
                    Row {
                        TextButton({ open = r }) { Text("Configure") }
                        TextButton({
                            paused = if (r in paused) paused - r else paused + r
                            s.put("paused", paused)
                        }) { Text(if (r in paused) "Resume" else "Pause") }
                        TextButton({
                            repos = repos - r
                            paused = paused - r
                            s.put("repos", repos)
                            s.clearRepoState(r)
                        }) { Text("Remove") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun Toggles(repo: String) {
    val c = LocalContext.current
    val s = remember { Store(c) }
    var q by remember { mutableStateOf("") }
    var rev by remember(repo) { mutableIntStateOf(0) }
    val list = remember(repo, q) {
        CATALOGUE.filter {
            (repo == "*" || (it.key != "follower" && it.live)) &&
                "${it.group} ${it.label}".contains(q, true)
        }
    }

    Column {
        OutlinedTextField(
            value = q,
            onValueChange = { q = it },
            label = { Text("Search notifications") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (repo != "*" && s.hasOverrides(repo)) {
            TextButton({ s.clearOverrides(repo); rev++ }) { Text("Reset repo overrides to Catalogue defaults") }
        }
        LazyColumn {
            items(list, key = { it.key }) { k ->
                var on by remember(repo, rev) { mutableStateOf(s.on(repo, k.key)) }
                val overridden = remember(repo, rev, on) { s.isOverridden(repo, k.key) }
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(k.label)
                        val note = if (overridden) "${k.group}. ${k.how} (custom for repo)" else "${k.group}. ${k.how}"
                        Text(note, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(
                        checked = on && k.live,
                        onCheckedChange = {
                            on = it
                            s.set(repo, k.key, it)
                        },
                        enabled = k.live
                    )
                }
            }
        }
    }
}
