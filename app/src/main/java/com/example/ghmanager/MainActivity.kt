package com.example.ghmanager

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

val Green = Color(0xFFC8E6C9)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize()) { App(this) } } }
    }
}

@Composable
fun App(ctx: Context) {
    val prefs = remember { ctx.getSharedPreferences("gh", 0) }
    var token by remember { mutableStateOf(prefs.getString("t", "") ?: "") }
    var user by remember { mutableStateOf(prefs.getString("u", "") ?: "") }
    if (token.isEmpty()) {
        LoginScreen { t, u -> prefs.edit().putString("t", t).putString("u", u).apply(); token = t; user = u }
    } else {
        val api = remember(token) { Api(token) }
        var repo by remember { mutableStateOf<Repo?>(null) }
        val r = repo
        if (r == null) ReposScreen(api, user, { repo = it }) { prefs.edit().remove("t").remove("u").apply(); token = "" }
        else RepoScreen(api, r, ctx, prefs) { repo = null }
    }
}

@Composable
fun LoginScreen(onOk: (String, String) -> Unit) {
    var t by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val sc = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center) {
        Text("GitHub Manager", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text("Buat token di github.com/settings/tokens (classic), centang repo, workflow, dan delete_repo, lalu tempel di sini.")
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth(), label = { Text("Personal Access Token") }, singleLine = true)
        Spacer(Modifier.height(12.dp))
        Button(onClick = {
            busy = true; err = ""
            sc.launch {
                try {
                    val u = withContext(Dispatchers.IO) { Api(t.trim()).login() }
                    onOk(t.trim(), u)
                } catch (e: Exception) { err = e.message ?: "Gagal" }
                busy = false
            }
        }, enabled = t.isNotBlank() && !busy) { Text(if (busy) "Memeriksa..." else "Masuk") }
        if (err.isNotEmpty()) Text(err, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun NameDialog(title: String, init: String, showPriv: Boolean, onDismiss: () -> Unit, onOk: (String, Boolean) -> Unit) {
    var n by remember { mutableStateOf(init) }
    var p by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(n, { n = it }, singleLine = true)
                if (showPriv) Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(p, { p = it }); Spacer(Modifier.width(8.dp)); Text("Private")
                }
            }
        },
        confirmButton = { TextButton({ onOk(n.trim(), p) }, enabled = n.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onDismiss) { Text("Batal") } })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ReposScreen(api: Api, user: String, onOpen: (Repo) -> Unit, onLogout: () -> Unit) {
    var repos by remember { mutableStateOf(listOf<Repo>()) }
    var msg by remember { mutableStateOf("Memuat...") }
    var tick by remember { mutableStateOf(0) }
    var create by remember { mutableStateOf(false) }
    var selR by remember { mutableStateOf<Repo?>(null) }
    var ren by remember { mutableStateOf<Repo?>(null) }
    var del by remember { mutableStateOf<Repo?>(null) }
    val sc = rememberCoroutineScope()
    BackHandler(enabled = selR != null) { selR = null }
    fun act(f: () -> Unit) {
        sc.launch {
            try { msg = "Bekerja..."; withContext(Dispatchers.IO) { f() }; selR = null; tick++ }
            catch (e: Exception) { msg = e.message ?: "Gagal" }
        }
    }
    LaunchedEffect(tick) {
        try { repos = withContext(Dispatchers.IO) { api.repos() }; msg = "${repos.size} repository · tahan untuk rename/hapus" }
        catch (e: Exception) { msg = e.message ?: "Gagal" }
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        val s = selR
        if (s == null) {
            Text("@$user", style = MaterialTheme.typography.titleLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button({ create = true }) { Text("Repo baru") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton({ tick++ }) { Text("Muat ulang") }
                Spacer(Modifier.width(8.dp))
                TextButton(onLogout) { Text("Keluar") }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(s.name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
                TextButton({ ren = s }) { Text("Rename") }
                TextButton({ del = s }) { Text("Hapus") }
                TextButton({ selR = null }) { Text("✕") }
            }
        }
        Text(msg, fontSize = 12.sp)
        LazyColumn {
            items(repos) { r ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp).combinedClickable(
                    onClick = { if (selR != null) selR = null else onOpen(r) },
                    onLongClick = { selR = r }),
                    colors = CardDefaults.cardColors(containerColor = if (selR == r) Green else MaterialTheme.colorScheme.surfaceVariant)) {
                    Text((if (r.priv) "🔒 " else "") + r.owner + "/" + r.name, fontSize = 18.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 20.dp))
                }
            }
        }
    }
    if (create) NameDialog("Repo baru", "", true, { create = false }) { n, p -> create = false; act { api.createRepo(n, p) } }
    ren?.let { r -> NameDialog("Rename", r.name, false, { ren = null }) { n, _ -> ren = null; act { api.rename(r, n) } } }
    del?.let { r ->
        AlertDialog(onDismissRequest = { del = null }, title = { Text("Hapus ${r.name}?") },
            text = { Text("Repository dihapus permanen dan tidak bisa dibatalkan.") },
            confirmButton = { TextButton({ del = null; act { api.delete(r) } }) { Text("Hapus") } },
            dismissButton = { TextButton({ del = null }) { Text("Batal") } })
    }
}
