package com.example.ghmanager

import android.content.ClipData
import android.content.ClipboardManager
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun notifyUser(ctx: Context, ok: Boolean, text: String, toast: Boolean, vib: Boolean) {
    if (toast) Toast.makeText(ctx, text, Toast.LENGTH_LONG).show()
    if (vib) {
        val v = ctx.getSystemService(Vibrator::class.java)
        v?.vibrate(VibrationEffect.createWaveform(if (ok) longArrayOf(0, 700) else longArrayOf(0, 200, 150, 200, 150, 200), -1))
    }
}

fun fmtSpeed(bps: Double) = if (bps >= 1048576) "%.1f MB/s".format(bps / 1048576) else "%.0f KB/s".format(bps / 1024)

fun ago(now: Long, t: Long): String {
    val s = (now - t) / 1000
    return when {
        s < 60 -> "baru saja"
        s < 3600 -> "${s / 60} menit yang lalu"
        s < 86400 -> "${s / 3600} jam yang lalu"
        else -> "${s / 86400} hari yang lalu"
    }
}

fun dur(sec: Long): String { val s = maxOf(0L, sec); return if (s >= 60) "${s / 60}m ${s % 60}s" else "${s}s" }

@Composable
fun ProgressPanel(p: Prog?, eta: Boolean = false) {
    if (p == null) return
    val frac = if (p.total == 0L) 0f else (p.done.toFloat() / p.total).coerceIn(0f, 1f)
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text("${p.name} • ${fmtSpeed(p.speed)}" + (if (eta && p.speed > 0) " • sisa ${dur(((p.total - p.done) / p.speed).toLong())}" else ""), fontSize = 11.sp, maxLines = 1)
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
    var pickMode by remember { mutableStateOf("up") }
    var upDir by remember { mutableStateOf("") }
    var prog by remember { mutableStateOf<Prog?>(null) }
    var relTag by remember { mutableStateOf("v1.0") }
    var rels by remember { mutableStateOf(listOf<Rel>()) }
    var relProg by remember { mutableStateOf<Prog?>(null) }
    var relBusy by remember { mutableStateOf(false) }
    var sel by remember { mutableStateOf(setOf<String>()) }
    var ren by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(listOf<Run>()) }
    var key by remember { mutableStateOf(0) }
    var apk by remember { mutableStateOf<File?>(null) }
    var target by remember { mutableStateOf("${r.name}.yml") }
    var pin by remember { mutableStateOf(loadPin(ctx, prefs)) }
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
        if (Dl.state == "running" || Dl.state == "paused") { msg = "Masih ada unduhan berjalan"; return }
        val dir = if (Environment.isExternalStorageManager())
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        else (ctx.getExternalFilesDir("apk") ?: ctx.filesDir)
        sc.launch {
            Dl.name = r.name + ".apk"; Dl.done = 0; Dl.total = 0; Dl.speed = 0.0
            Dl.pause = false; Dl.cancel = false; Dl.state = "running"
            Notif.show(ctx)
            val t0 = System.nanoTime()
            var last = 0L
            val tmp = File(ctx.cacheDir, "dl.zip.part")
            try {
                val f = withContext(Dispatchers.IO) {
                    api.downloadApk(r, x.id, tmp, dir, r.name) { d, t ->
                        Dl.done = d; Dl.total = t
                        val s = (System.nanoTime() - t0) / 1e9
                        Dl.speed = if (s > 0) d / s else 0.0
                        val now = System.currentTimeMillis()
                        if (now - last > 700) { last = now; Notif.show(ctx) }
                    }
                }
                if (f == null) { Dl.state = "failed"; msg = "APK tidak ditemukan di build ini" }
                else {
                    apk = f; Dl.name = f.name; Dl.state = "done"; msg = "Tersimpan: ${f.path}"
                    Toast.makeText(ctx, "Terunduh: ${f.name}", Toast.LENGTH_LONG).show()
                }
            } catch (e: DlCancelled) {
                Dl.state = "cancelled"; msg = "Unduhan dibatalkan"; tmp.delete()
            } catch (e: Exception) {
                Dl.state = "failed"; msg = e.message ?: "Gagal unduh"
            }
            Notif.show(ctx)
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

    LaunchedEffect(tab, tick) {
        if (tab == 2) try { rels = withContext(Dispatchers.IO) { api.releases(r) } } catch (e: Exception) { msg = e.message ?: "Gagal" }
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

    fun startPick(mode: String, dir: String) { pickMode = mode; upDir = dir; pick = true }

    if (pick) {
        Picker(if (pickMode == "wf") "Pilih" else "Upload", { pick = false }) { files ->
            pick = false
            when (pickMode) {
                "wf" -> {
                    val f = files.firstOrNull { it.first.endsWith(".yml") || it.first.endsWith(".yaml") }
                    if (f == null) msg = "Pilih file .yml atau .yaml"
                    else {
                        val t = f.second.readText(); pin = t
                        prefs.edit().putString("pin", t).apply(); msg = "Workflow pin diganti dari ${f.first}"
                    }
                }
                "rel" -> {
                    val fl = files.filter { !it.first.contains('/') }.map { it.second }
                    if (fl.isEmpty()) msg = "Pilih file (bukan folder)"
                    else sc.launch {
                        relBusy = true; RelUp.cancel = false
                        try {
                            withContext(Dispatchers.IO) { api.uploadToRelease(r, relTag.trim(), fl) { relProg = it } }
                            msg = "Upload ke Release selesai"; tick++
                        } catch (e: DlCancelled) { msg = "Upload dibatalkan"; relProg = null }
                        catch (e: Exception) { msg = e.message ?: "Gagal" }
                        relBusy = false
                    }
                }
                else -> sc.launch {
                    try {
                        withContext(Dispatchers.IO) { api.upload(r, upDir, files, "Upload via GitHub Manager") { prog = it } }
                        msg = "Upload selesai"; tick++
                    } catch (e: Exception) { msg = e.message ?: "Gagal" }
                }
            }
        }
    } else Column(Modifier.fillMaxSize()) {
        ScrollableTabRow(selectedTabIndex = tab, edgePadding = 8.dp) {
            listOf("File", "Upload", "Release", "Workflow", "Action").forEachIndexed { i, t ->
                Tab(tab == i, { tab = i }, text = { Text(t, fontSize = 13.sp, maxLines = 1) })
            }
        }
        when (tab) {
            0 -> Column(Modifier.fillMaxSize().padding(12.dp)) {
                if (sel.isEmpty()) {
                    Text(r.name + "/" + path, style = MaterialTheme.typography.titleMedium)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onBack) { Text("Semua repo") }
                        Spacer(Modifier.width(8.dp))
                        Button({ startPick("up", path) }) { Text("Upload") }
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
            1 -> Column(Modifier.fillMaxSize().padding(12.dp)) {
                Text("Upload ke repository", style = MaterialTheme.typography.titleMedium)
                Text("Folder tujuan saat ini: ${r.name}/$path", fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                Button({ startPick("up", path) }, Modifier.fillMaxWidth()) { Text("Pilih file / folder → upload ke folder ini") }
                Spacer(Modifier.height(8.dp))
                OutlinedButton({ startPick("up", "") }, Modifier.fillMaxWidth()) { Text("Upload ZIP ke root repo (auto-unzip)") }
                Text("File manager dibuka di folder Download. Tahan untuk memilih.", fontSize = 12.sp)
                Spacer(Modifier.weight(1f))
                if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp)
                ProgressPanel(prog)
            }
            2 -> Column(Modifier.fillMaxSize().padding(12.dp)) {
                Text("Upload ke Release", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(relTag, { relTag = it }, Modifier.fillMaxWidth(),
                    label = { Text("Tag release (baru atau yang sudah ada)") }, singleLine = true)
                Text(if (rels.any { it.tag == relTag.trim() }) "Akan ditambahkan ke release yang sudah ada" else "Release baru akan dibuat",
                    fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Button({ startPick("rel", "") }, Modifier.weight(1f), enabled = relTag.isNotBlank() && !relBusy) {
                        Text("Pilih file → upload")
                    }
                    if (relBusy) {
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({ RelUp.cancel = true }) { Text("Batal") }
                    }
                }
                Text("Ketuk release di bawah untuk memakai tagnya. Nama file kembar otomatis diberi -1, -2.", fontSize = 12.sp)
                LazyColumn(Modifier.weight(1f)) {
                    items(rels, key = { it.id }) { x ->
                        Text("🏷 " + x.tag, fontSize = 18.sp,
                            modifier = Modifier.fillMaxWidth().background(if (x.tag == relTag.trim()) Green else Color.Transparent)
                                .clickable { relTag = x.tag }.padding(16.dp))
                    }
                }
                if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp)
                ProgressPanel(relProg, eta = true)
            }
            3 -> WorkflowTab(api, r, target, { target = it }, pin, { pin = it; prefs.edit().putString("pin", it).apply() },
                { pickMode = "wf"; pick = true },
                { prefs.edit().remove("pin").apply(); pin = loadPin(ctx, prefs) }, msg) { msg = it }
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
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    val fmt = remember { SimpleDateFormat("dd MMM HH:mm", Locale("id")) }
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
            if (Dl.state == "running" || Dl.state == "paused") {
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("⬇ Mengunduh ${Dl.name}", fontSize = 15.sp)
                        ProgressPanel(Prog(if (Dl.state == "paused") "Dijeda" else "Mengunduh", Dl.done, Dl.total, Dl.speed))
                        Row {
                            Button({
                                Dl.pause = !Dl.pause; Dl.state = if (Dl.pause) "paused" else "running"; Notif.show(ctx)
                            }) { Text(if (Dl.state == "paused") "Lanjut" else "Jeda") }
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton({ Dl.cancel = true; Dl.pause = false }) { Text("Batal") }
                        }
                    }
                }
            }
            if (apk != null) Button({
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fp", apk)
                ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }) { Text("Install ${apk.name}") }
            if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
        }
        items(runs) { x ->
            val running = x.status != "completed"
            val good = x.conclusion == "success"
            val col = when { running -> Color(0xFFBF8700); good -> Color(0xFF1A7F37); else -> Color(0xFFCF222E) }
            val label = when { x.status == "queued" -> "Antre"; running -> "Sedang build"; good -> "Berhasil"; else -> "Gagal build" }
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                        when {
                            running -> CircularProgressIndicator(Modifier.size(22.dp), color = Color(0xFFDBAB09), strokeWidth = 3.dp)
                            good -> Text("✔", color = col, fontSize = 22.sp)
                            else -> Text("✖", color = col, fontSize = 22.sp)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(x.title.ifEmpty { "Workflow run" }, fontSize = 16.sp, maxLines = 2)
                        Text("#${x.number} · ${x.branch} · mulai ${fmt.format(Date(x.start))}", fontSize = 12.sp)
                        if (running) Text("$label · ${dur((now - x.start) / 1000)}", color = col, fontSize = 14.sp)
                        else {
                            Text("$label · durasi ${dur((x.end - x.start) / 1000)}", color = col, fontSize = 14.sp)
                            Text("Selesai ${ago(now, x.end)}", fontSize = 12.sp)
                        }
                        if (!running && good) TextButton({ onDownload(x) }) { Text("Download APK") }
                    }
                }
            }
        }
    }
}

@Composable
fun WorkflowTab(api: Api, r: Repo, target: String, onTarget: (String) -> Unit, pin: String, setPin: (String) -> Unit,
                onPickFile: () -> Unit, onReset: () -> Unit, msg: String, setMsg: (String) -> Unit) {
    val ctx = LocalContext.current
    var wfs by remember { mutableStateOf(listOf<Item>()) }
    var tick by remember { mutableStateOf(0) }
    var edit by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val sc = rememberCoroutineScope()
    LaunchedEffect(tick) {
        try {
            wfs = withContext(Dispatchers.IO) { api.list(r, ".github/workflows") }.filter { !it.dir }
            if (wfs.isNotEmpty() && wfs.none { it.name == target }) onTarget(wfs.first().name)
        } catch (e: Exception) { }
    }
    val pinTitle = Regex("(?m)^name:\\s*(.+)$").find(pin)?.groupValues?.get(1) ?: "(tanpa nama)"
    val wfPath = ".github/workflows/$target"
    LazyColumn(Modifier.fillMaxSize().padding(12.dp)) {
        item { Text("Workflow di repo (ketuk untuk pilih target)", style = MaterialTheme.typography.titleMedium) }
        items(wfs) { w ->
            Text("📄 " + w.name + if (w.name == target) "   ← target" else "", fontSize = 18.sp,
                modifier = Modifier.fillMaxWidth().background(if (w.name == target) Green else Color.Transparent)
                    .clickable { onTarget(w.name) }.padding(16.dp))
        }
        if (wfs.isEmpty()) item { Text("Belum ada workflow. Akan dibuat: $wfPath") }
        item {
            Spacer(Modifier.height(16.dp))
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp)) {
                    Text("📌 Workflow pin (universal)", style = MaterialTheme.typography.titleMedium)
                    Text("Nama sekarang: $pinTitle (diganti jadi \"${r.name}\" saat diupload ke repo)", fontSize = 12.sp)
                    Text("Zip lengkap diekstrak dulu, lalu zip update menimpa, zip dihapus, build, APK masuk Releases.", fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Button({ confirm = true }, Modifier.fillMaxWidth()) { Text("Upload ke repository") }
                    Row(Modifier.fillMaxWidth()) {
                        OutlinedButton({ edit = true }, Modifier.weight(1f)) { Text("Edit / Tempel") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({
                            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("workflow", pin))
                            setMsg("Workflow pin disalin")
                        }, Modifier.weight(1f)) { Text("Salin") }
                    }
                    Row(Modifier.fillMaxWidth()) {
                        OutlinedButton(onPickFile, Modifier.weight(1f)) { Text("Pilih .yml dari HP") }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton({
                            sc.launch {
                                val g = withContext(Dispatchers.IO) { runCatching { api.getFile(r, wfPath) }.getOrNull() }
                                if (g == null) setMsg("File $target tidak ada di repo") else { setPin(g.first); setMsg("Pin diganti dari repo ($target)") }
                            }
                        }, Modifier.weight(1f)) { Text("Ambil dari repo") }
                    }
                    TextButton(onReset) { Text("Reset ke bawaan") }
                }
            }
        }
        item { if (msg.isNotEmpty()) Text(msg, fontSize = 12.sp) }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Upload workflow pin?") },
        text = {
            Text("Tujuan: $wfPath\nRepo: ${r.owner}/${r.name} (branch ${r.branch})\n\n" +
                "• Jika file sudah ada, isinya DITIMPA dengan workflow pin.\n" +
                "• Jika belum ada, dibuat baru.\n" +
                "• Nama workflow diubah menjadi \"${r.name}\".\n" +
                "• Workflow lain tidak disentuh.")
        },
        confirmButton = {
            TextButton({
                confirm = false
                sc.launch {
                    try {
                        setMsg("Mengupload workflow...")
                        withContext(Dispatchers.IO) { api.putFile(r, wfPath, withName(pin, r.name), "Ganti workflow") }
                        setMsg("Workflow $target diperbarui"); tick++
                    } catch (e: Exception) { setMsg(e.message ?: "Gagal") }
                }
            }) { Text("Timpa") }
        },
        dismissButton = { TextButton({ confirm = false }) { Text("Batal") } })
    if (edit) {
        var d by remember { mutableStateOf(pin) }
        AlertDialog(onDismissRequest = { edit = false }, title = { Text("Edit workflow pin") },
            text = { OutlinedTextField(d, { d = it }, Modifier.fillMaxWidth().height(320.dp)) },
            confirmButton = { TextButton({ setPin(d); edit = false }) { Text("Simpan") } },
            dismissButton = { TextButton({ edit = false }) { Text("Batal") } })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Picker(label: String, onCancel: () -> Unit, onDone: (List<Pair<String, File>>) -> Unit) {
    val ctx = LocalContext.current
    var ok by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    val root = remember { Environment.getExternalStorageDirectory() }
    val dl = remember { Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS) }
    var cur by remember { mutableStateOf(if (dl.exists()) dl else root) }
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
                }, enabled = sel.isNotEmpty()) { Text("$label (${sel.size})") }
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
