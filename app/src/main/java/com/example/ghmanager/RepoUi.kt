package com.example.ghmanager

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

fun notifyUser(ctx: Context, ok: Boolean, text: String, toast: Boolean, vib: Boolean) {
    if (toast) Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    if (vib) {
        val v = ctx.getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createWaveform(if (ok) longArrayOf(0, 700) else longArrayOf(0, 200, 150, 200, 150, 200), -1))
    }
}

fun fmtSpeed(bps: Double) = if (bps >= 1048576) "%.1f MB/s".format(bps / 1048576) else "%.0f KB/s".format(bps / 1024)

@Composable
fun ProgressPanel(p: Prog?) {
    if (p == null) return
    val frac = if (p.total == 0L) 1f else (p.done.toFloat() / p.total).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("${p.name} • ${fmtSpeed(p.speed)}", fontSize = 11.sp, maxLines = 1)
        Box(Modifier.fillMaxWidth().height(26.dp)) {
            LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxSize(),
                color = Color(0xFF06B025), trackColor = Color(0xFFDDDDDD))
            Text("${(frac * 100).toInt()}%", Modifier.align(Alignment.Center), fontSize = 14.sp, color = Color.Black)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RepoScreen(api: Api, r: Repo, ctx: Context, prefs: SharedPreferences, onBack: () -> Unit) {
    var tab by remember { mutableStateOf(0) }
    var path by remember { mutableStateOf("") }
    var items by remember { mutableStateOf(listOf<Item>()) }
    var msg by remember { mutableStateOf("") }
    var tick by remember { mutableStateOf(0) }
    var pick by remember { mutableStateOf(false) }
    var prog by remember { mutableStateOf<Prog?>(null) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    var ren by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(listOf<Run>()) }
    var key by remember { mutableStateOf(0) }
    var apk by remember { mutableStateOf<File?>(null) }
    var target by remember { mutableStateOf("build.yml") }
    val seen = remember { mutableMapOf<Long, String>() }
    val sc = rememberCoroutineScope()

    BackHandler {
        when {
            sel.isNotEmpty() -> sel = emptySet()
            tab != 0 -> tab = 0
            path.isNotEmpty() -> path = path.substringBeforeLast('/', "")
            else -> onBack()
        }
    }

    fun download(x: Run) {
        sc.launch {
            try {
                msg = "Mengunduh APK #${x.number}..."
                val f = withContext(Dispatchers.IO) {
                    val dest = File(ctx.getExternalFilesDir("apk"), "${r.name}-${x.number}.apk")
                    val res = api.downloadApk(r, x.id, dest)
                    if (res != null) runCatching {
                        val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                        res.copyTo(File(d, res.name), true)
                    }
                    res
                }
                if (f == null) msg = "APK tidak ditemukan di build ini"
                else {
                    apk = f; msg = "APK tersimpan: ${f.name} (juga di folder Download)"
                    Toast.makeText(ctx, "APK #${x.number} terunduh", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) { msg = e.message ?: "Gagal unduh" }
        }
    }

    fun op(label: String, f: () -> Unit) {
        sc.launch {
            try { msg = "$label..."; withContext(Dispatchers.IO) { f() }; msg = "$label selesai"; sel = emptySet(); tick++ }
            catch (e: Exception) { msg = e.message ?: "Gagal" }
        }
    }

    LaunchedEffect(path, tick) {
        try { items = withContext(Dispatchers.IO) { api.list(r, path) } } catch (e: Exception) { msg = e.message ?: "Gagal" }
    }

    // polling run Actions tiap 10 detik (selama repo terbuka)
    LaunchedEffect(key) {
        while (true) {
            try {
                val l = withContext(Dispatchers.IO) { api.runs(r) }
                runs = l
                for (x in l) {
                    val prev = seen[x.id]
                    if (x.status == "completed" && prev != null && prev != "completed") {
                        val good = x.conclusion == "success"
                        notifyUser(ctx, good, if (good) "Build #${x.number} berhasil ✅" else "Build #${x.number} gagal ❌",
                            prefs.getBoolean("toast", true), prefs.getBoolean("vib", false))
                        if (good && prefs.getBoolean("auto", false)) download(x)
                    }
                    seen[x.id] = x.status
                }
            } catch (e: Exception) { }
            delay(10_000)
        }
    }

    if (pick) {
        Picker({ pick = false }) { files ->
            pick = false
            sc.launch {
                try {
                    withContext(Dispatchers.IO) { api.upload(r, path, files, "Upload via GitHub Manager") { prog = it } }
                    msg = "Upload selesai"; tick++
                } catch (e: Exception) { msg = e.message ?: "Gagal" }
            }
        }
    } else Column(Modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = tab) {
            listOf("File", "Workflow", "Action").forEachIndexed { i, t -> Tab(tab == i, { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> Column(Modifier.fillMaxSize().padding(12.dp)) {
                if (sel.isEmpty()) {
                    Text(r.name + "/" + path, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onBack) { Text("Semua repo") }
                        Spacer(Modifier.width(8.dp))
                        Button({ pick = true }) { Text("Upload") }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${sel.size} dipilih", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (sel.size == 1) TextButton({ ren = true }) { Text("Rename") }
                        TextButton({ del = true }) { Text("Hapus") }
                        TextButton({ sel = emptySet() }) { Text("✕") }
                    }
                }
                LazyColumn(Modifier.weight(1f)) {
                    if (path.isNotEmpty() && sel.isEmpty()) item {
                        Text("📁 ..", fontSize = 18.sp, modifier = Modifier.fillMaxWidth()
                            .clickable { path = path.substringBeforeLast('/', "") }.padding(horizontal = 16.dp, vertical = 18.dp))
                    }
                    items(items, key = { it.path }) { it ->
                        val s = it.path in sel
                        fun toggle() { sel = if (s) sel - it.path else sel + it.path }
                        Text((if (it.dir) "📁 " else "📄 ") + it.name, fontSize = 18.sp,
                            modifier = Modifier.fillMaxWidth().background(if (s) Green else Color.Transparent)
                                .combinedClickable(onClick = { if (sel.isNotEmpty()) toggle() else if (it.dir) path = it.path },
                                    onLongClick = { toggle() })
                                .padding(horizontal = 16.dp, vertical = 18.dp))
                    }
                }
                if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp)
                ProgressPanel(prog)
            }
            1 -> WorkflowTab(api, r, ctx, prefs, target, { target = it }, msg) { msg = it }
            else -> ActionTab(prefs, ctx, runs, msg, apk, { key++ },
                {
                    sc.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                val w = api.workflows(r)
                                val t = w.firstOrNull { it.second.endsWith("/$target") } ?: w.firstOrNull()
                                    ?: throw Exception("Belum ada workflow")
                                api.dispatch(r, t.first)
                            }
                            msg = "Workflow dijalankan"; delay(3000); key++
                        } catch (e: Exception) { msg = e.message ?: "Gagal" }
                    }
                }, { download(it) })
        }
    }

    if (ren) {
        val p0 = sel.firstOrNull() ?: ""
        NameDialog("Rename", p0.substringAfterLast('/'), false, { ren = false }) { n, _ ->
            ren = false
            val np = if (p0.contains('/')) p0.substringBeforeLast('/') + "/" + n else n
            op("Rename") { api.modify(r, listOf(p0), np, "Rename $p0") }
        }
    }
    if (del) {
        val ps = sel.toList()
        AlertDialog(onDismissRequest = { del = false }, title = { Text("Hapus ${ps.size} item?") },
            text = { Text("Isi folder ikut terhapus (dalam satu commit).") },
            confirmButton = { TextButton({ del = false; op("Hapus") { api.modify(r, ps, null, "Hapus ${ps.size} item") } }) { Text("Hapus") } },
            dismissButton = { TextButton({ del = false }) { Text("Batal") } })
    }
}

@Composable
fun SwitchRow(label: String, v: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f)); Switch(v, onChange)
    }
}

@Composable
fun ActionTab(prefs: SharedPreferences, ctx: Context, runs: List<Run>, msg: String, apk: File?,
              onRefresh: () -> Unit, onStart: () -> Unit, onDownload: (Run) -> Unit) {
    var auto by remember { mutableStateOf(prefs.getBoolean("auto", false)) }
    var toast by remember { mutableStateOf(prefs.getBoolean("toast", true)) }
    var vib by remember { mutableStateOf(prefs.getBoolean("vib", false)) }
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        item {
            SwitchRow("Auto download APK jika build berhasil", auto) { auto = it; prefs.edit().putBoolean("auto", it).apply() }
            SwitchRow("Notifikasi toast", toast) { toast = it; prefs.edit().putBoolean("toast", it).apply() }
            SwitchRow("Getar saat build selesai", vib) { vib = it; prefs.edit().putBoolean("vib", it).apply() }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(onStart) { Text("Start workflow") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onRefresh) { Text("Refresh") }
            }
            Text("Diperbarui otomatis tiap 10 detik", fontSize = 12.sp)
            if (apk != null) Button({
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fp", apk)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Install APK terunduh") }
            if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
        }
        items(runs) { x ->
            val (label, color) = when {
                x.status != "completed" -> "⏳ Sedang berjalan" to Color(0xFFF9A825)
                x.conclusion == "success" -> "✅ Done — berhasil" to Color(0xFF2E7D32)
                else -> "❌ Gagal build" to Color(0xFFC62828)
            }
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("#${x.number} ${x.title}", fontSize = 16.sp, maxLines = 2)
                    Text(label, color = color, fontSize = 18.sp)
                    if (x.status == "completed" && x.conclusion == "success")
                        TextButton({ onDownload(x) }) { Text("Download APK") }
                }
            }
        }
    }
}

@Composable
fun WorkflowTab(api: Api, r: Repo, ctx: Context, prefs: SharedPreferences, target: String,
                onTarget: (String) -> Unit, msg: String, setMsg: (String) -> Unit) {
    var wfs by remember { mutableStateOf(listOf<Item>()) }
    var tick by remember { mutableStateOf(0) }
    val slots = remember {
        mutableStateListOf(
            prefs.getString("s1", null) ?: ctx.assets.open("universal.yml").bufferedReader().readText(),
            prefs.getString("s2", null) ?: ctx.assets.open("build.yml").bufferedReader().readText())
    }
    var edit by remember { mutableStateOf(-1) }
    var apply by remember { mutableStateOf(-1) }
    val sc = rememberCoroutineScope()
    LaunchedEffect(tick) {
        try {
            wfs = withContext(Dispatchers.IO) { api.list(r, ".github/workflows") }.filter { !it.dir }
            if (wfs.isNotEmpty() && wfs.none { it.name == target }) onTarget(wfs.first().name)
        } catch (e: Exception) { }
    }
    fun title(s: String) = Regex("(?m)^name:\\s*(.+)$").find(s)?.groupValues?.get(1) ?: "(tanpa nama)"
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        item { Text("Workflow di repo (ketuk untuk pilih target)", style = MaterialTheme.typography.titleMedium) }
        items(wfs) { w ->
            Text("📄 " + w.name + if (w.name == target) "   ← target" else "", fontSize = 18.sp,
                modifier = Modifier.fillMaxWidth().background(if (w.name == target) Green else Color.Transparent)
                    .clickable { onTarget(w.name) }.padding(16.dp))
        }
        if (wfs.isEmpty()) item { Text("Belum ada workflow. Akan dibuat: $target") }
        item { Spacer(Modifier.height(16.dp)); Text("Workflow tersimpan (pin)", style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(slots) { i, s ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("📌 Slot ${i + 1}: ${title(s)}", fontSize = 16.sp)
                    Row {
                        Button({ apply = i }) { Text("Timpa") }
                        TextButton({ edit = i }) { Text("Edit") }
                        TextButton({
                            sc.launch {
                                val g = withContext(Dispatchers.IO) { runCatching { api.getFile(r, ".github/workflows/$target") }.getOrNull() }
                                if (g == null) setMsg("File $target tidak ada di repo")
                                else { slots[i] = g.first; prefs.edit().putString("s${i + 1}", g.first).apply(); setMsg("Disimpan ke Slot ${i + 1}") }
                            }
                        }) { Text("Ambil dari repo") }
                    }
                }
            }
        }
        item { if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp) }
    }
    if (apply >= 0) AlertDialog(onDismissRequest = { apply = -1 }, title = { Text("Timpa $target?") },
        text = { Text("Isi .github/workflows/$target di repo diganti dengan Slot ${apply + 1}.") },
        confirmButton = {
            TextButton({
                val i = apply; apply = -1
                sc.launch {
                    try {
                        setMsg("Menimpa workflow...")
                        withContext(Dispatchers.IO) { api.putFile(r, ".github/workflows/$target", slots[i], "Ganti workflow") }
                        setMsg("Workflow $target diganti"); tick++
                    } catch (e: Exception) { setMsg(e.message ?: "Gagal") }
                }
            }) { Text("Timpa") }
        },
        dismissButton = { TextButton({ apply = -1 }) { Text("Batal") } })
    if (edit >= 0) {
        var d by remember(edit) { mutableStateOf(slots[edit]) }
        AlertDialog(onDismissRequest = { edit = -1 }, title = { Text("Edit Slot ${edit + 1}") },
            text = { OutlinedTextField(d, { d = it }, Modifier.fillMaxWidth().height(320.dp)) },
            confirmButton = {
                TextButton({ slots[edit] = d; prefs.edit().putString("s${edit + 1}", d).apply(); edit = -1 }) { Text("Simpan") }
            },
            dismissButton = { TextButton({ edit = -1 }) { Text("Batal") } })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Picker(onCancel: () -> Unit, onDone: (List<Pair<String, File>>) -> Unit) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    val root = remember { Environment.getExternalStorageDirectory() }
    var cur by remember { mutableStateOf(root) }
    var sel by remember { mutableStateOf(listOf<File>()) }
    BackHandler { if (sel.isNotEmpty()) sel = emptyList() else if (cur.path != root.path) cur = cur.parentFile ?: root else onCancel() }
    if (!ok) {
        Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center) {
            Text("Butuh izin akses semua file untuk memilih folder.")
            Button({
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}")))
            }) { Text("Buka pengaturan izin") }
            Button({ ok = Environment.isExternalStorageManager() }) { Text("Sudah saya izinkan") }
            TextButton(onCancel) { Text("Batal") }
        }
    } else {
        val list = remember(cur) {
            (cur.listFiles()?.toList() ?: emptyList()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        }
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onCancel) { Text("Batal") }
                Spacer(Modifier.width(8.dp))
                Button({
                    val files = sel.flatMap { f ->
                        if (f.isDirectory) f.walkTopDown().filter { it.isFile }
                            .map { (f.name + "/" + it.relativeTo(f).path.replace('\\', '/')) to it }.toList()
                        else listOf(f.name to f)
                    }.filter { it.second.length() <= 50L * 1024 * 1024 }
                    onDone(files)
                }, enabled = sel.isNotEmpty()) { Text("Upload (${sel.size})") }
            }
            Text(cur.path.removePrefix(root.path).ifEmpty { "/" }, style = MaterialTheme.typography.titleMedium)
            Text("Tahan untuk memilih. Ketuk › untuk membuka folder.", fontSize = 12.sp)
            LazyColumn {
                if (cur.path != root.path) item {
                    Text("📁 ..", fontSize = 18.sp, modifier = Modifier.fillMaxWidth()
                        .clickable { cur = cur.parentFile ?: root }.padding(horizontal = 16.dp, vertical = 18.dp))
                }
                items(list, key = { it.path }) { f ->
                    val s = f in sel
                    fun toggle() { sel = if (s) sel - f else sel + f }
                    Row(Modifier.fillMaxWidth().background(if (s) Green else Color.Transparent)
                        .combinedClickable(onClick = { if (sel.isNotEmpty()) toggle() else if (f.isDirectory) cur = f },
                            onLongClick = { toggle() }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text((if (f.isDirectory) "📁 " else "📄 ") + f.name, fontSize = 18.sp,
                            modifier = Modifier.weight(1f).padding(horizontal = 16.dp, vertical = 18.dp))
                        if (f.isDirectory) TextButton({ cur = f }) { Text("›", fontSize = 28.sp) }
                    }
                }
            }
        }
    }
}
