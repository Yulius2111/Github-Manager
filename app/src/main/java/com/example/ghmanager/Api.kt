package com.example.ghmanager

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class Repo(val owner: String, val name: String, val priv: Boolean, val branch: String)
data class Item(val name: String, val dir: Boolean, val path: String)
data class Run(val id: Long, val number: Int, val status: String, val conclusion: String, val title: String,
               val branch: String, val start: Long, val end: Long)
data class Prog(val name: String, val done: Long, val total: Long, val speed: Double)

fun loadPin(ctx: Context, prefs: SharedPreferences): String =
    prefs.getString("pin", null) ?: ctx.assets.open("universal.yml").bufferedReader().readText()

fun withName(yml: String, name: String): String {
    val line = "name: \"" + name + "\""
    val re = Regex("(?m)^name:.*$")
    return if (re.containsMatchIn(yml)) re.replaceFirst(yml, Regex.escapeReplacement(line)) else line + "\n" + yml
}

data class Rel(val id: Long, val tag: String, val name: String)

object RelUp { @Volatile var cancel = false }

class FileBody(private val f: File, private val onBytes: (Long) -> Unit) : RequestBody() {
    override fun contentType() = "application/octet-stream".toMediaType()
    override fun contentLength() = f.length()
    override fun writeTo(sink: BufferedSink) {
        f.inputStream().use { i ->
            val buf = ByteArray(65536)
            var total = 0L
            while (true) {
                if (RelUp.cancel) throw java.io.IOException("Dibatalkan")
                val n = i.read(buf)
                if (n < 0) break
                sink.write(buf, 0, n); sink.flush(); total += n; onBytes(total)
            }
        }
    }
}

class CountBody(private val bytes: ByteArray, private val onBytes: (Int) -> Unit) : RequestBody() {
    override fun contentType() = "application/json".toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun writeTo(sink: BufferedSink) {
        var off = 0
        while (off < bytes.size) {
            val n = minOf(65536, bytes.size - off)
            sink.write(bytes, off, n); sink.flush(); off += n; onBytes(off)
        }
    }
}

class Api(private val token: String) {
    private val c = OkHttpClient.Builder().readTimeout(300, TimeUnit.SECONDS).writeTimeout(300, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    private fun call(method: String, path: String, body: JSONObject? = null, raw: RequestBody? = null): Pair<Int, String> {
        val rb = raw ?: when {
            body != null -> body.toString().toRequestBody(json)
            method == "GET" || method == "DELETE" -> null
            else -> "".toRequestBody(json)
        }
        val req = Request.Builder().url("https://api.github.com$path")
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/vnd.github+json")
            .method(method, rb).build()
        c.newCall(req).execute().use { return it.code to (it.body?.string() ?: "") }
    }

    private fun ok(method: String, path: String, body: JSONObject? = null, raw: RequestBody? = null): String {
        val (code, s) = call(method, path, body, raw)
        if (code !in 200..299) {
            val m = runCatching { JSONObject(s).optString("message") }.getOrDefault("")
            throw Exception("HTTP $code $m")
        }
        return s
    }

    private fun rp(r: Repo) = "/repos/${r.owner}/${r.name}"

    fun login(): String = JSONObject(ok("GET", "/user")).getString("login")

    fun repos(): List<Repo> {
        val out = mutableListOf<Repo>()
        var page = 1
        while (true) {
            val a = JSONArray(ok("GET", "/user/repos?per_page=100&sort=updated&page=$page"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out += Repo(o.getJSONObject("owner").getString("login"), o.getString("name"),
                    o.getBoolean("private"), o.optString("default_branch", "main"))
            }
            if (a.length() < 100) break
            page++
        }
        return out
    }

    fun createRepo(name: String, priv: Boolean, wf: String) {
        val o = JSONObject(ok("POST", "/user/repos", JSONObject().put("name", name).put("private", priv).put("auto_init", true)))
        val repo = Repo(o.getJSONObject("owner").getString("login"), o.getString("name"),
            o.getBoolean("private"), o.optString("default_branch", "main"))
        for (i in 0 until 4) {
            try {
                putFile(repo, ".github/workflows/${repo.name}.yml", withName(wf, repo.name), "Tambah workflow")
                return
            } catch (e: Exception) {
                if (i == 3) throw Exception("Repo dibuat, tapi workflow gagal: ${e.message}")
                Thread.sleep(1500)
            }
        }
    }

    fun rename(r: Repo, newName: String) { ok("PATCH", rp(r), JSONObject().put("name", newName)) }
    fun delete(r: Repo) { ok("DELETE", rp(r)) }

    fun list(r: Repo, path: String): List<Item> {
        val (code, s) = call("GET", "${rp(r)}/contents/$path?ref=${r.branch}")
        if (code !in 200..299) return emptyList()
        val a = JSONArray(s)
        val l = (0 until a.length()).map { a.getJSONObject(it) }
            .map { Item(it.getString("name"), it.getString("type") == "dir", it.getString("path")) }
        return l.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() }))
    }

    fun getFile(r: Repo, path: String): Pair<String, String>? {
        val (code, s) = call("GET", "${rp(r)}/contents/$path?ref=${r.branch}")
        if (code !in 200..299) return null
        val o = JSONObject(s)
        return String(Base64.decode(o.getString("content"), Base64.DEFAULT)) to o.getString("sha")
    }

    fun putFile(r: Repo, path: String, text: String, msg: String) {
        val old = getFile(r, path)
        val b = JSONObject().put("message", msg).put("branch", r.branch)
            .put("content", Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP))
        if (old != null) b.put("sha", old.second)
        ok("PUT", "${rp(r)}/contents/$path", b)
    }

    private fun b64(f: File) = Base64.encodeToString(f.readBytes(), Base64.NO_WRAP)
    private fun join(d: String, p: String) = if (d.isEmpty()) p else "$d/$p"

    private fun commitTree(r: Repo, head: String, tree: String, msg: String) {
        val commit = JSONObject(ok("POST", "${rp(r)}/git/commits",
            JSONObject().put("message", msg).put("tree", tree).put("parents", JSONArray().put(head)))).getString("sha")
        ok("PATCH", "${rp(r)}/git/refs/heads/${r.branch}", JSONObject().put("sha", commit))
    }

    /** Hapus (renameTo == null) atau pindah/rename file & folder lewat satu commit. */
    fun modify(r: Repo, paths: List<String>, renameTo: String?, msg: String) {
        val base = rp(r)
        val head = JSONObject(ok("GET", "$base/git/ref/heads/${r.branch}")).getJSONObject("object").getString("sha")
        val tree = JSONObject(ok("GET", "$base/git/commits/$head")).getJSONObject("tree").getString("sha")
        val all = JSONObject(ok("GET", "$base/git/trees/$tree?recursive=1")).getJSONArray("tree")
        val arr = JSONArray()
        for (i in 0 until all.length()) {
            val e = all.getJSONObject(i)
            if (e.getString("type") != "blob") continue
            val p = e.getString("path")
            for (src in paths) {
                if (p == src || p.startsWith("$src/")) {
                    arr.put(JSONObject().put("path", p).put("mode", e.getString("mode")).put("type", "blob").put("sha", JSONObject.NULL))
                    if (renameTo != null) arr.put(JSONObject().put("path", renameTo + p.removePrefix(src))
                        .put("mode", e.getString("mode")).put("type", "blob").put("sha", e.getString("sha")))
                }
            }
        }
        if (arr.length() == 0) throw Exception("Tidak ada file yang cocok")
        val nt = JSONObject(ok("POST", "$base/git/trees", JSONObject().put("base_tree", tree).put("tree", arr))).getString("sha")
        commitTree(r, head, nt, msg)
    }

    fun upload(r: Repo, dir: String, files: List<Pair<String, File>>, msg: String, prog: (Prog) -> Unit) {
        if (files.isEmpty()) return
        val base = rp(r)
        val total = files.sumOf { it.second.length() }
        val t0 = System.nanoTime()
        var done = 0L
        fun rep(name: String, extra: Long) {
            val s = (System.nanoTime() - t0) / 1e9
            prog(Prog(name, done + extra, total, if (s > 0) (done + extra) / s else 0.0))
        }
        val refPath = "$base/git/ref/heads/${r.branch}"
        var rest = files
        if (call("GET", refPath).first !in 200..299) { // repo kosong
            val (p, f) = files[0]
            rep(p, 0)
            ok("PUT", "$base/contents/${join(dir, p)}",
                JSONObject().put("message", msg).put("content", b64(f)).put("branch", r.branch))
            done += f.length(); rep(p, 0)
            rest = files.drop(1)
            if (rest.isEmpty()) return
        }
        val head = JSONObject(ok("GET", refPath)).getJSONObject("object").getString("sha")
        var tree = JSONObject(ok("GET", "$base/git/commits/$head")).getJSONObject("tree").getString("sha")
        for (chunk in rest.chunked(200)) {
            val arr = JSONArray()
            for ((p, f) in chunk) {
                val bytes = ("{\"encoding\":\"base64\",\"content\":\"" + b64(f) + "\"}").toByteArray()
                val len = f.length()
                rep(p, 0)
                val body = CountBody(bytes) { w -> rep(p, len * w / bytes.size) }
                val sha = JSONObject(ok("POST", "$base/git/blobs", raw = body)).getString("sha")
                done += len; rep(p, 0)
                arr.put(JSONObject().put("path", join(dir, p)).put("mode", "100644").put("type", "blob").put("sha", sha))
            }
            tree = JSONObject(ok("POST", "$base/git/trees", JSONObject().put("base_tree", tree).put("tree", arr))).getString("sha")
        }
        commitTree(r, head, tree, msg)
    }

    private fun ms(o: JSONObject, k: String): Long =
        if (o.isNull(k)) 0L else java.time.Instant.parse(o.getString(k)).toEpochMilli()

    fun runs(r: Repo): List<Run> {
        val a = JSONObject(ok("GET", "${rp(r)}/actions/runs?per_page=15")).getJSONArray("workflow_runs")
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            val st = ms(o, "run_started_at").let { t -> if (t == 0L) ms(o, "created_at") else t }
            Run(o.getLong("id"), o.getInt("run_number"), o.getString("status"),
                if (o.isNull("conclusion")) "" else o.getString("conclusion"),
                if (o.isNull("display_title")) "" else o.getString("display_title"),
                if (o.isNull("head_branch")) "" else o.getString("head_branch"), st, ms(o, "updated_at"))
        }
    }

    fun workflows(r: Repo): List<Pair<Long, String>> {
        val a = JSONObject(ok("GET", "${rp(r)}/actions/workflows")).getJSONArray("workflows")
        return (0 until a.length()).map { a.getJSONObject(it).let { o -> o.getLong("id") to o.getString("path") } }
    }

    fun dispatch(r: Repo, wfId: Long) {
        ok("POST", "${rp(r)}/actions/workflows/$wfId/dispatches", JSONObject().put("ref", r.branch))
    }

    fun releases(r: Repo): List<Rel> {
        val a = JSONArray(ok("GET", "${rp(r)}/releases?per_page=30"))
        return (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Rel(o.getLong("id"), o.getString("tag_name"), if (o.isNull("name")) "" else o.getString("name"))
        }
    }

    private fun ensureRelease(r: Repo, tag: String): Long {
        releases(r).firstOrNull { it.tag == tag }?.let { return it.id }
        val o = JSONObject(ok("POST", "${rp(r)}/releases", JSONObject().put("tag_name", tag).put("name", tag)
            .put("target_commitish", r.branch).put("draft", false).put("prerelease", false)))
        return o.getLong("id")
    }

    private fun uniqueName(ex: Set<String>, raw: String): String {
        val name = raw.replace(' ', '.')
        if (name !in ex) return name
        val dot = name.lastIndexOf('.')
        val b = if (dot > 0) name.substring(0, dot) else name
        val e = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while ("$b-$i$e" in ex) i++
        return "$b-$i$e"
    }

    fun uploadToRelease(r: Repo, tag: String, files: List<File>, prog: (Prog) -> Unit) {
        val id = ensureRelease(r, tag)
        val a = JSONArray(ok("GET", "${rp(r)}/releases/$id/assets?per_page=100"))
        val existing = (0 until a.length()).map { a.getJSONObject(it).getString("name") }.toMutableSet()
        val total = files.sumOf { it.length() }
        val t0 = System.nanoTime()
        var done = 0L
        files.forEachIndexed { i, f ->
            val name = uniqueName(existing, f.name); existing += name
            fun rep(extra: Long) {
                val s = (System.nanoTime() - t0) / 1e9
                prog(Prog("${i + 1}/${files.size}  $name", done + extra, total, if (s > 0) (done + extra) / s else 0.0))
            }
            rep(0)
            val enc = java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")
            val req = Request.Builder()
                .url("https://uploads.github.com/repos/${r.owner}/${r.name}/releases/$id/assets?name=$enc")
                .header("Authorization", "Bearer $token").header("Accept", "application/vnd.github+json")
                .post(FileBody(f) { rep(it) }).build()
            try {
                c.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        val m = runCatching { JSONObject(resp.body?.string() ?: "").optString("message") }.getOrDefault("")
                        throw Exception("HTTP ${resp.code} $m")
                    }
                }
            } catch (e: java.io.IOException) {
                if (RelUp.cancel) throw DlCancelled()
                throw e
            }
            done += f.length(); rep(0)
        }
    }

    fun uniqueFile(dir: File, base: String, ext: String): File {
        dir.mkdirs()
        var f = File(dir, "$base.$ext"); var i = 1
        while (f.exists()) { f = File(dir, "$base ($i).$ext"); i++ }
        return f
    }

    fun downloadApk(r: Repo, runId: Long, tmp: File, outDir: File, base: String, onProg: (Long, Long) -> Unit): File? {
        val arts = JSONObject(ok("GET", "${rp(r)}/actions/runs/$runId/artifacts")).getJSONArray("artifacts")
        if (arts.length() == 0) return null
        val art = arts.getJSONObject(0)
        val total = art.optLong("size_in_bytes", 0L)
        val url = "https://api.github.com${rp(r)}/actions/artifacts/${art.getLong("id")}/zip"
        tmp.delete()
        var have = 0L
        var finished = false
        while (!finished) {
            if (Dl.cancel) throw DlCancelled()
            if (Dl.pause) { Thread.sleep(200); continue }
            val rb = Request.Builder().url(url).header("Authorization", "Bearer $token")
            if (have > 0) rb.header("Range", "bytes=$have-")
            c.newCall(rb.build()).execute().use { resp ->
                if (resp.code == 416) { finished = true; return@use }
                if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                val append = resp.code == 206 && have > 0
                if (!append) have = 0
                java.io.FileOutputStream(tmp, append).use { out ->
                    val inp = resp.body!!.byteStream()
                    val buf = ByteArray(65536)
                    while (true) {
                        if (Dl.cancel) throw DlCancelled()
                        if (Dl.pause) break
                        val n = inp.read(buf)
                        if (n < 0) { finished = true; break }
                        out.write(buf, 0, n); have += n; onProg(have, total)
                    }
                }
            }
        }
        var result: File? = null
        java.util.zip.ZipFile(tmp).use { z ->
            val e = z.entries().asSequence().firstOrNull { it.name.endsWith(".apk") }
            if (e != null) {
                val dest = uniqueFile(outDir, base, "apk")
                z.getInputStream(e).use { i -> dest.outputStream().use { o -> i.copyTo(o) } }
                result = dest
            }
        }
        tmp.delete()
        return result
    }
}
