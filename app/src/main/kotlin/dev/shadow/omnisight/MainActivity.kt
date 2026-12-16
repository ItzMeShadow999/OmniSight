package dev.shadow.omnisight

import android.content.Intent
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.ZoneOffset

class MainActivity : ComponentActivity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        schedule(this)
        setContent {
            MaterialTheme(darkColorScheme(primary = Color(0xFF9D7CFF), secondary = Color(0xFFE5486D),
                background = Color(0xFF0B0B0F), surface = Color(0xFF15151C))) { App() }
        }
    }
}

@Composable
fun App() {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(topBar = {
        TabRow(tab, Modifier.statusBarsPadding()) {
            listOf("Home", "Activity", "Repos", "Catalogue").forEachIndexed { i, n ->
                Tab(tab == i, { tab = i }, text = { Text(n, maxLines = 1) })
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad).padding(16.dp).fillMaxSize()) {
            when (tab) { 0 -> Home(); 1 -> Activity(); 2 -> Repos(); else -> Toggles("*") }
        }
    }
}

@Composable
fun Home() {
    val c = LocalContext.current
    val s = remember { Store(c) }
    val db = remember { Db(c) }
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var signedIn by remember { mutableStateOf(s.token != null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(s.p.getString("last", "Never synced")!!) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!signedIn) {
            Text("Paste a classic token. Scopes: repo, notifications, read:user. 'repo' grants write access too; GitHub has no read-only classic scope for private repos.")
            OutlinedTextField(input, { input = it }, label = { Text("Token") }, visualTransformation = PasswordVisualTransformation())
            Button({ s.token = input.trim(); input = ""; signedIn = true }, enabled = input.isNotBlank()) { Text("Sign in") }
        } else {
            val today = LocalDate.now(ZoneOffset.UTC).toString()
            key(status) {
                Text("Repos monitored: ${(s.repos - s.paused).size}")
                Text("Events stored: ${db.count("1")}")
                Text("Events today (UTC): ${db.count("ts >= '$today'")}")
                Text("Unread: ${db.count("read=0")}")
                Text("API calls left this hour: ${s.p.getString("rate", "unknown")}")
                Text("Last sync: $status")
            }
            Text("Background checks run about every 15 minutes. Android may delay them.")
            Button({ busy = true; scope.launch { status = withContext(Dispatchers.IO) { sync(c) }; busy = false } }, enabled = !busy) {
                Text(if (busy) "Syncing" else "Sync now")
            }
            TextButton({ s.token = null; signedIn = false }) { Text("Log out") }
        }
    }
}

@Composable
fun Activity() {
    val c = LocalContext.current
    val db = remember { Db(c) }
    var q by remember { mutableStateOf("") }
    var unread by remember { mutableStateOf(false) }
    var rev by remember { mutableIntStateOf(0) }
    val items = remember(q, unread, rev) { db.list(q, unread) }
    Column {
        OutlinedTextField(q, { q = it }, label = { Text("Search repo, actor, type") }, modifier = Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilterChip(unread, { unread = !unread }, { Text("Unread") })
            TextButton({ db.exec("UPDATE e SET read=1"); rev++ }) { Text("Mark all read") }
            TextButton({ db.exec("UPDATE e SET hidden=1"); rev++ }) { Text("Clear") }
        }
        if (items.isEmpty()) Text("Nothing here yet. Add repos, then sync.")
        LazyColumn {
            items(items, key = { it.id }) { e ->
                Column(Modifier.fillMaxWidth().clickable {
                    db.exec("UPDATE e SET read=1 WHERE id=?", e.id); rev++
                    c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(e.url)))
                }.padding(vertical = 8.dp)) {
                    Text(e.title, fontWeight = if (e.read) FontWeight.Normal else FontWeight.Bold)
                    Text("${e.repo}  ${e.actor}  ${e.ts.take(16).replace('T', ' ')}", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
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
    fun add(list: List<String>) { repos = s.repos + list; s.put("repos", repos) }
    open?.let { r ->
        BackHandler { open = null }
        Column { TextButton({ open = null }) { Text("Back from $r") }; Toggles(r) }
        return
    }
    Column {
        OutlinedTextField(input, { input = it }, label = { Text("owner/repo or GitHub URL") }, modifier = Modifier.fillMaxWidth())
        Row {
            TextButton({
                val r = input.trim().substringAfter("github.com/").removeSuffix("/").removeSuffix(".git")
                if (Regex("[\\w.-]+/[\\w.-]+").matches(r)) scope.launch {
                    runCatching { withContext(Dispatchers.IO) { s.get("/repos/$r") } }
                        .onSuccess { add(listOf(r)); input = ""; msg = "Added $r" }
                        .onFailure { msg = it.message.orEmpty() }
                } else msg = "Use owner/repo"
            }) { Text("Add") }
            TextButton({
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { s.pages("/user/repos").map { it.getString("full_name") } } }
                        .onSuccess { add(it); msg = "Imported ${it.size}" }
                        .onFailure { msg = it.message.orEmpty() }
                }
            }) { Text("Import all mine") }
        }
        if (msg.isNotEmpty()) Text(msg)
        LazyColumn {
            items(repos.sorted(), key = { it }) { r ->
                Column(Modifier.fillMaxWidth()) {
                    Text(r, Modifier.clickable { open = r }.fillMaxWidth().padding(top = 12.dp))
                    Row {
                        TextButton({ open = r }) { Text("Configure") }
                        TextButton({ paused = if (r in paused) paused - r else paused + r; s.put("paused", paused) }) {
                            Text(if (r in paused) "Resume" else "Pause")
                        }
                        TextButton({ repos = repos - r; s.put("repos", repos) }) { Text("Remove") }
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
    Column {
        OutlinedTextField(q, { q = it }, label = { Text("Search notifications") }, modifier = Modifier.fillMaxWidth())
        LazyColumn {
            items(CATALOGUE.filter { "${it.group} ${it.label}".contains(q, true) }, key = { it.key }) { k ->
                var on by remember(repo) { mutableStateOf(s.on(repo, k.key)) }
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(k.label)
                        Text("${k.group}. ${k.how}", style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(on && k.live && !k.how.endsWith("(not built yet)"), { on = it; s.set(repo, k.key, it) },
                        enabled = k.live && !k.how.endsWith("(not built yet)"))
                }
            }
        }
    }
}
