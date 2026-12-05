package com.example.videostabilizer

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.view.View
import android.widget.MediaController
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.google.android.material.button.MaterialButton
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var tvFile: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnPick: MaterialButton
    private lateinit var btnStart: MaterialButton
    private lateinit var btnCancel: MaterialButton
    private lateinit var btnShare: MaterialButton
    private lateinit var seekStrength: SeekBar
    private lateinit var progress: ProgressBar
    private lateinit var videoView: VideoView

    private var inputFile: File? = null
    private var durationMs: Double = 0.0
    private var cancelled = false
    private var lastLog = ""
    private var savedUri: Uri? = null

    /** Urutan encoder: software x264 (kalau ada), hardware MediaCodec, terakhir mpeg4 bawaan. */
    private class Encoder(val name: String, val args: List<String>)

    private val encoders = listOf(
        Encoder("libx264", listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "20")),
        Encoder("h264_mediacodec", listOf("-c:v", "h264_mediacodec", "-b:v", "12M")),
        Encoder("mpeg4", listOf("-c:v", "mpeg4", "-q:v", "3"))
    )

    private val pickVideo =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) onVideoPicked(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvFile = findViewById(R.id.tvFile)
        tvStatus = findViewById(R.id.tvStatus)
        btnPick = findViewById(R.id.btnPick)
        btnStart = findViewById(R.id.btnStart)
        btnCancel = findViewById(R.id.btnCancel)
        btnShare = findViewById(R.id.btnShare)
        seekStrength = findViewById(R.id.seekStrength)
        progress = findViewById(R.id.progress)
        videoView = findViewById(R.id.videoView)

        btnPick.setOnClickListener { pickVideo.launch("video/*") }
        btnStart.setOnClickListener { startStabilize() }
        btnCancel.setOnClickListener {
            cancelled = true
            FFmpegKit.cancel()
            setStatus("Dibatalkan.")
        }
        btnShare.setOnClickListener {
            val uri = savedUri ?: return@setOnClickListener
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, getString(R.string.share)))
        }
    }

    // ---------------------------------------------------------------- pilih video

    private fun onVideoPicked(uri: Uri) {
        setStatus("Menyalin video…")
        btnStart.isEnabled = false
        thread {
            try {
                val name = queryName(uri) ?: "video"
                val dest = File(cacheDir, "input.mp4")
                contentResolver.openInputStream(uri)?.use { input ->
                    dest.outputStream().use { input.copyTo(it) }
                } ?: throw IllegalStateException("Tidak bisa membuka video")

                val info = FFprobeKit.getMediaInformation(dest.absolutePath)
                val dur = info.mediaInformation?.duration?.toDoubleOrNull() ?: 0.0

                runOnUiThread {
                    inputFile = dest
                    durationMs = dur * 1000.0
                    tvFile.text = name
                    btnStart.isEnabled = true
                    setStatus("Siap. Geser kekuatan lalu tekan Stabilkan.")
                }
            } catch (e: Exception) {
                runOnUiThread { setStatus("Gagal membaca video: ${e.message}") }
            }
        }
    }

    private fun queryName(uri: Uri): String? =
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (i >= 0 && c.moveToFirst()) c.getString(i) else null
        }

    // ---------------------------------------------------------------- proses

    private fun startStabilize() {
        val input = inputFile ?: return
        cancelled = false
        setBusy(true)
        videoView.visibility = View.GONE
        btnShare.visibility = View.GONE

        val strength = seekStrength.progress + 1 // 1..10
        val trf = File(cacheDir, "transforms.trf").also { it.delete() }
        val out = File(cacheDir, "stabilized.mp4").also { it.delete() }

        setStatus("Tahap 1: menganalisis getaran…")
        val detect = arrayOf(
            "-y", "-i", input.absolutePath,
            "-vf", "vidstabdetect=shakiness=$strength:accuracy=15:result=${trf.absolutePath}",
            "-f", "null", "-"
        )
        runFfmpeg(detect, 0.0, 0.5) { ok ->
            when {
                cancelled -> setBusy(false)
                ok && trf.exists() -> encode(0, input, out, trf, strength, true, 0.5, 0.5)
                else -> {
                    // vidstab tidak ada di build FFmpeg ini -> pakai deshake bawaan FFmpeg
                    setStatus("vidstab tidak tersedia, pakai mode deshake…")
                    encode(0, input, out, trf, strength, false, 0.0, 1.0)
                }
            }
        }
    }

    private fun encode(
        index: Int, input: File, out: File, trf: File, strength: Int,
        useVidstab: Boolean, progStart: Double, progSpan: Double
    ) {
        if (index >= encoders.size) {
            setBusy(false)
            setStatus("Gagal. Log terakhir:\n$lastLog")
            return
        }
        val enc = encoders[index]
        out.delete()
        setStatus(
            (if (useVidstab) "Tahap 2" else "Proses") + ": menstabilkan video (${enc.name})…"
        )

        val vf = if (useVidstab) {
            "vidstabtransform=input=${trf.absolutePath}:smoothing=${5 + strength * 4}:optzoom=1," +
                "unsharp=5:5:0.8:3:3:0.4"
        } else {
            val r = 14 + strength * 5 // maks 64
            "deshake=rx=$r:ry=$r:edge=mirror"
        }

        val args = mutableListOf(
            "-y", "-i", input.absolutePath,
            "-vf", vf,
            "-map", "0:v:0", "-map", "0:a?"
        )
        args += enc.args
        args += listOf(
            "-pix_fmt", "yuv420p",
            "-c:a", "aac", "-b:a", "128k",
            "-movflags", "+faststart",
            out.absolutePath
        )

        runFfmpeg(args.toTypedArray(), progStart, progSpan) { ok ->
            when {
                cancelled -> setBusy(false)
                ok && out.exists() && out.length() > 0 -> onDone(out)
                else -> encode(index + 1, input, out, trf, strength, useVidstab, progStart, progSpan)
            }
        }
    }

    private fun runFfmpeg(
        args: Array<String>, progStart: Double, progSpan: Double,
        onResult: (Boolean) -> Unit
    ) {
        FFmpegKit.executeWithArgumentsAsync(
            args,
            { session ->
                if (ReturnCode.isCancel(session.returnCode)) cancelled = true
                val ok = ReturnCode.isSuccess(session.returnCode)
                lastLog = (session.allLogsAsString ?: "").takeLast(700)
                runOnUiThread { onResult(ok) }
            },
            null,
            { stats ->
                if (durationMs > 0) {
                    val p = (progStart + progSpan * (stats.time / durationMs)).coerceIn(0.0, 1.0)
                    runOnUiThread { progress.progress = (p * 100).toInt() }
                }
            }
        )
    }

    // ---------------------------------------------------------------- hasil

    private fun onDone(out: File) {
        setStatus("Menyimpan ke galeri…")
        thread {
            val uri = saveToGallery(out)
            runOnUiThread {
                setBusy(false)
                savedUri = uri
                progress.progress = 100
                setStatus(
                    if (uri != null) "Selesai! Tersimpan di Movies/VideoStabilizer."
                    else "Selesai, tapi gagal menyimpan ke galeri."
                )
                videoView.visibility = View.VISIBLE
                videoView.setVideoURI(Uri.fromFile(out))
                videoView.setMediaController(MediaController(this))
                videoView.setOnPreparedListener { it.isLooping = true; videoView.start() }
                if (uri != null) btnShare.visibility = View.VISIBLE
            }
        }
    }

    private fun saveToGallery(file: File): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "stabil_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/VideoStabilizer")
        }
        return try {
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            contentResolver.openOutputStream(uri)?.use { o ->
                file.inputStream().use { it.copyTo(o) }
            }
            uri
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------- UI helper

    private fun setStatus(text: String) {
        runOnUiThread { tvStatus.text = text }
    }

    private fun setBusy(busy: Boolean) {
        runOnUiThread {
            btnPick.isEnabled = !busy
            btnStart.isEnabled = !busy && inputFile != null
            seekStrength.isEnabled = !busy
            btnCancel.visibility = if (busy) View.VISIBLE else View.GONE
            progress.visibility = if (busy) View.VISIBLE else View.GONE
            if (busy) progress.progress = 0
        }
    }
}
