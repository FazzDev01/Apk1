package com.example.nextgit

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.provider.OpenableColumns
import android.util.Base64
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var etRepo: EditText
    private lateinit var etBranch: EditText
    private lateinit var etToken: EditText
    private lateinit var etMessage: EditText
    private lateinit var cbStrip: CheckBox
    private lateinit var btnPick: View
    private lateinit var btnUpload: View
    private lateinit var btnOpen: View
    private lateinit var tvUploadLabel: TextView
    private lateinit var tvZip: TextView
    private lateinit var tvLog: TextView
    private lateinit var progress: ProgressBar

    private var zipUri: Uri? = null
    private var lastRepo: String = ""
    private val noteText = "Token disimpan di HP ini saja. Pakai token khusus dan hanya untuk repo milikmu."

    private val pickZip =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                zipUri = uri
                tvZip.text = queryName(uri) ?: uri.toString()
                btnUpload.isEnabled = true
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etRepo = findViewById(R.id.etRepo)
        etBranch = findViewById(R.id.etBranch)
        etToken = findViewById(R.id.etToken)
        etMessage = findViewById(R.id.etMessage)
        cbStrip = findViewById(R.id.cbStrip)
        btnPick = findViewById(R.id.btnPick)
        btnUpload = findViewById(R.id.btnUpload)
        btnOpen = findViewById(R.id.btnOpen)
        tvUploadLabel = findViewById(R.id.tvUploadLabel)
        tvZip = findViewById(R.id.tvZip)
        tvLog = findViewById(R.id.tvLog)
        progress = findViewById(R.id.progress)

        // Judul: "Next" hitam, "Git" ungu
        val title = SpannableString("NextGit")
        title.setSpan(ForegroundColorSpan(0xFF5B3CF5.toInt()), 4, 7, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        findViewById<TextView>(R.id.tvTitle).text = title

        btnUpload.isEnabled = false
        btnOpen.setOnClickListener {
            if (lastRepo.isNotEmpty()) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/$lastRepo")))
            }
        }

        val prefs = getSharedPreferences("p", MODE_PRIVATE)
        etRepo.setText(prefs.getString("repo", ""))
        etBranch.setText(prefs.getString("branch", "main"))
        etToken.setText(prefs.getString("token", ""))

        btnPick.setOnClickListener { pickZip.launch("*/*") }
        btnUpload.setOnClickListener {
            val uri = zipUri ?: return@setOnClickListener
            val repo = etRepo.text.toString().trim().removePrefix("https://github.com/").removeSuffix(".git").trim('/')
            val branch = etBranch.text.toString().trim().ifEmpty { "main" }
            val token = etToken.text.toString().trim()
            val msg = etMessage.text.toString().trim().ifEmpty { "Upload dari HP" }
            if (!repo.contains('/') || token.isEmpty()) {
                log("Isi repo (pemilik/nama) dan token dulu.")
                return@setOnClickListener
            }
            prefs.edit().putString("repo", repo).putString("branch", branch).putString("token", token).apply()
            tvLog.text = ""
            lastRepo = repo
            btnOpen.visibility = View.GONE
            setBusy(true)
            thread {
                try {
                    upload(token, repo, branch, msg, cbStrip.isChecked, uri)
                } catch (e: Exception) {
                    log("GAGAL: ${e.message}")
                } finally {
                    setBusy(false)
                }
            }
        }
    }

    // ------------------------------------------------------------ upload

    private fun upload(token: String, repo: String, branch: String, msg: String, strip: Boolean, uri: Uri) {
        val api = "https://api.github.com/repos/$repo"

        log("Membaca ZIP…")
        var files = readZip(uri)
        if (files.isEmpty()) throw Exception("ZIP kosong atau tidak ada file yang valid")
        if (strip) {
            val tops = files.keys.map { it.substringBefore('/') }.toSet()
            if (tops.size == 1 && files.keys.all { it.contains('/') }) {
                val prefix = tops.first() + "/"
                files = files.mapKeys { it.key.removePrefix(prefix) }
            }
        }
        log("${files.size} file ditemukan.")

        // 1. cari commit terakhir di branch
        var parentSha = getBranchSha(api, branch, token)
        if (parentSha == null) {
            val c = call("GET", "$api/commits?per_page=1", token, null)
            if (c.first == 409) {
                log("Repo masih kosong, membuat commit awal…")
                val init = JSONObject()
                    .put("message", "init")
                    .put("content", "Cg==")
                    .put("branch", branch)
                val r = call("PUT", "$api/contents/.gitkeep", token, init)
                if (r.first !in 200..201) throw Exception("Gagal init repo (${r.first}): ${short(r.second)}")
                parentSha = getBranchSha(api, branch, token)
            } else if (c.first == 200) {
                // repo ada isi, branch belum ada -> buat dari default branch
                val info = call("GET", api, token, null)
                val def = JSONObject(info.second).getString("default_branch")
                val defSha = getBranchSha(api, def, token) ?: throw Exception("Branch $def tidak ditemukan")
                val body = JSONObject().put("ref", "refs/heads/$branch").put("sha", defSha)
                val r = call("POST", "$api/git/refs", token, body)
                if (r.first != 201) throw Exception("Gagal membuat branch (${r.first}): ${short(r.second)}")
                parentSha = defSha
            } else {
                throw Exception("Repo tidak bisa diakses (${c.first}). Cek nama repo dan token (scope repo + workflow).")
            }
        }
        if (parentSha == null) throw Exception("Tidak bisa menentukan commit terakhir")

        val commit = call("GET", "$api/git/commits/$parentSha", token, null)
        val baseTree = JSONObject(commit.second).getJSONObject("tree").getString("sha")

        // 2. upload tiap file sebagai blob
        val tree = JSONArray()
        var n = 0
        for ((path, data) in files) {
            n++
            val body = JSONObject()
                .put("content", Base64.encodeToString(data, Base64.NO_WRAP))
                .put("encoding", "base64")
            val r = call("POST", "$api/git/blobs", token, body)
            if (r.first != 201) throw Exception("Gagal upload $path (${r.first}): ${short(r.second)}")
            tree.put(
                JSONObject().put("path", path).put("mode", "100644").put("type", "blob")
                    .put("sha", JSONObject(r.second).getString("sha"))
            )
            updateProgress(n * 90 / files.size)
        }
        log("Semua file terkirim, membuat commit…")

        // 3. tree -> commit -> update ref
        val t = call(
            "POST", "$api/git/trees", token,
            JSONObject().put("base_tree", baseTree).put("tree", tree)
        )
        if (t.first != 201) throw Exception("Gagal membuat tree (${t.first}): ${short(t.second)}")
        val treeSha = JSONObject(t.second).getString("sha")

        val c = call(
            "POST", "$api/git/commits", token,
            JSONObject().put("message", msg).put("tree", treeSha).put("parents", JSONArray().put(parentSha))
        )
        if (c.first != 201) throw Exception("Gagal membuat commit (${c.first}): ${short(c.second)}")
        val newSha = JSONObject(c.second).getString("sha")

        val u = call("PATCH", "$api/git/refs/heads/$branch", token, JSONObject().put("sha", newSha))
        if (u.first != 200) throw Exception("Gagal update branch (${u.first}): ${short(u.second)}")

        updateProgress(100)
        runOnUiThread { btnOpen.visibility = View.VISIBLE }
        log("SELESAI. ${files.size} file masuk ke https://github.com/$repo (branch $branch).\nCek tab Actions untuk build.")
    }

    private fun getBranchSha(api: String, branch: String, token: String): String? {
        val r = call("GET", "$api/git/ref/heads/$branch", token, null)
        if (r.first == 200) return JSONObject(r.second).getJSONObject("object").getString("sha")
        if (r.first == 401 || r.first == 403) throw Exception("Token ditolak (${r.first}). Cek token dan scope-nya.")
        return null
    }

    private fun readZip(uri: Uri): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val input = contentResolver.openInputStream(uri) ?: throw Exception("Tidak bisa membuka ZIP")
        ZipInputStream(input).use { zis ->
            var e = zis.nextEntry
            while (e != null) {
                val name = e.name.replace('\\', '/').trimStart('/')
                if (!e.isDirectory && isValid(name)) {
                    val bytes = zis.readBytes()
                    if (bytes.size <= 90 * 1024 * 1024) out[name] = bytes
                }
                zis.closeEntry()
                e = zis.nextEntry
            }
        }
        return out
    }

    private fun isValid(name: String): Boolean {
        if (name.isEmpty() || name.startsWith("__MACOSX/")) return false
        val parts = name.split('/')
        if (parts.any { it == ".." || it == ".git" || it.isEmpty() }) return false
        if (parts.last() == ".DS_Store") return false
        return true
    }

    // ------------------------------------------------------------ HTTP

    private fun call(method: String, url: String, token: String, body: JSONObject?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 30000
        c.readTimeout = 120000
        c.setRequestProperty("Authorization", "Bearer $token")
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toString().toByteArray()) }
        }
        val code = c.responseCode
        val stream = if (code >= 400) c.errorStream else c.inputStream
        val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        return code to text
    }

    private fun short(s: String) = s.take(300)

    // ------------------------------------------------------------ UI helper

    private fun queryName(uri: Uri): String? =
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        }

    private fun log(text: String) {
        runOnUiThread { tvLog.append(text + "\n") }
    }

    private fun updateProgress(p: Int) {
        runOnUiThread { progress.progress = p }
    }

    private fun setBusy(busy: Boolean) {
        runOnUiThread {
            btnUpload.isEnabled = !busy && zipUri != null
            btnPick.isEnabled = !busy
            tvUploadLabel.text = if (busy) "Mengupload…" else "Upload ke GitHub"
            if (busy) progress.progress = 0
        }
    }
}
