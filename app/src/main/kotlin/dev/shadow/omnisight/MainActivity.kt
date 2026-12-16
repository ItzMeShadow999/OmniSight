package dev.shadow.omnisight

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import android.os.Build
import android.os.Bundle
import androidx.activity.*
import androidx.activity.compose.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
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
            OmniTheme { App() }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    val names = listOf("Home", "Activity", "Repos", "Catalogue")
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .background(Brush.radialGradient(listOf(Accent.copy(alpha = .16f), Color.Transparent), Offset(200f, 0f), 900f))
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            topBar = {
                Column(Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("OmniSight", style = MaterialTheme.typography.titleLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        names.forEachIndexed { i, n ->
                            val sel = tab == i
                            Surface(
                                { tab = i }, Modifier.weight(1f).heightIn(min = 44.dp), shape = CircleShape,
                                color = if (sel) Accent.copy(alpha = .16f) else Color.Transparent,
                                border = BorderStroke(1.dp, Accent.copy(alpha = if (sel) .45f else .12f))
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        n, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = if (sel) Accent else MaterialTheme.colorScheme.onSurfaceVariant,
                                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { pad ->
            Box(Modifier.padding(pad).padding(horizontal = 16.dp).padding(top = 8.dp).fillMaxSize()) {
                when (tab) {
                    0 -> Home()
                    1 -> Activity()
                    2 -> Repos()
                    else -> Toggles("*")
                }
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

    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (!signedIn) {
            Panel {
                Text("Connect GitHub", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Dim("Paste a classic token. Scopes: repo, notifications, read:user. 'repo' grants write access too; GitHub has no read-only classic scope for private repos.")
            }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it; authErr = "" },
                label = { Text("Token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            if (authErr.isNotEmpty()) Text(authErr, color = MaterialTheme.colorScheme.secondary, style = MaterialTheme.typography.bodyMedium)
            PrimaryButton(if (checking) "Verifying..." else "Sign in", input.isNotBlank() && !checking) {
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
            }
        } else {
            var allowed by remember {
                mutableStateOf(Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
            }
            val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
            val today = LocalDate.now(ZoneOffset.UTC).toString()
            key(seq, status) {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(CircleShape).background(Accent.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
                            Text(user.take(1).uppercase(), color = Accent, fontWeight = FontWeight.SemiBold)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(if (user.isNotBlank()) "@$user" else "Signed in", fontWeight = FontWeight.SemiBold)
                            Dim("Last sync: $status")
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Stat("Unread", "${db.count("read=0")}", Modifier.weight(1f), hot = true)
                    Stat("Events today (UTC)", "${db.count("ts >= '$today'")}", Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Stat("Events stored", "${db.count("1")}", Modifier.weight(1f))
                    Stat("Repos monitored", "${(s.repos - s.paused).size}", Modifier.weight(1f))
                }
                Dim("API calls left this hour: ${s.p.getString("rate", "unknown")}")
            }
            Panel {
                Text("Notifications", fontWeight = FontWeight.SemiBold)
                Dim(if (allowed) "Allowed. Only events that arrive after a repo's first sync trigger one." else "Blocked. Allow them or nothing will ever show.")
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!allowed) Button({ ask.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Allow") }
                    else OutlinedButton({ testNotify(c) }) { Text("Send test") }
                    TextButton({
                        runCatching { c.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
                    }) { Text("Battery settings") }
                }
            }
            Dim("Background checks run about every 15 minutes. Android may delay them.")
            PrimaryButton(if (busy) "Syncing..." else "Sync now", !busy) {
                scope.launch { status = withContext(Dispatchers.IO) { sync(c) } }
            }
            TextButton({ s.logout(); signedIn = false; status = "Never synced" }, enabled = !busy) {
                Text("Log out", color = MaterialTheme.colorScheme.secondary)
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

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = q,
            onValueChange = { q = it },
            label = { Text("Search repo, actor, type") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(unread, { unread = !unread }, { Text("Unread") })
            Spacer(Modifier.weight(1f))
            TextButton({ db.exec("UPDATE e SET read=1"); rev++ }) { Text("Mark all read") }
            TextButton({ db.exec("UPDATE e SET hidden=1"); rev++ }) { Text("Clear") }
        }
        if (items.isEmpty()) {
            Panel {
                Text(if (q.isNotBlank() || unread) "No matching events" else "All quiet", fontWeight = FontWeight.SemiBold)
                Dim(if (q.isNotBlank() || unread) "Try a different search or clear the filter." else "Nothing here yet. Add repos, then sync.")
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(items, key = { it.id }) { e ->
                Panel(onClick = {
                    db.exec("UPDATE e SET read=1 WHERE id=?", e.id)
                    rev++
                    if (e.url.isNotBlank()) {
                        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url))) }
                    }
                }) {
                    Row {
                        if (!e.read) Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(Accent))
                        else Spacer(Modifier.width(8.dp))
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                e.title,
                                fontWeight = if (e.read) FontWeight.Normal else FontWeight.SemiBold,
                                color = if (e.read) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(4.dp))
                            val meta = listOf(e.repo, e.actor, e.ts.take(16).replace('T', ' '))
                                .filter { it.isNotBlank() }
                                .joinToString("  •  ")
                            Dim(meta)
                        }
                    }
                }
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

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("owner/repo or GitHub URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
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
            ) { Text("Add", style = MaterialTheme.typography.labelLarge) }
            OutlinedButton(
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
            ) { Text(if (busy) "Working..." else "Import all mine", style = MaterialTheme.typography.labelLarge) }
        }
        if (msg.isNotEmpty()) Dim(msg)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(repos.sorted(), key = { it }) { r ->
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(r, Modifier.weight(1f).clickable { open = r }, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (r in paused) Pill("Paused")
                    }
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
                        }) { Text("Remove", color = MaterialTheme.colorScheme.secondary) }
                    }
                }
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

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
            items(list, key = { it.key }) { k ->
                var on by remember(repo, rev) { mutableStateOf(s.on(repo, k.key)) }
                val overridden = remember(repo, rev, on) { s.isOverridden(repo, k.key) }
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(k.label)
                            Dim(if (overridden) "${k.group}. ${k.how} (custom for repo)" else "${k.group}. ${k.how}")
                        }
                        Spacer(Modifier.width(12.dp))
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
}
