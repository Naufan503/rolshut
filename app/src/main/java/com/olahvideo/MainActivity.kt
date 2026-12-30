package com.olahvideo

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.graphics.*
import android.net.Uri
import android.os.*
import android.provider.MediaStore
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView

@UnstableApi
class MainActivity : Activity() {
    private val p = Project()
    private lateinit var player: ExoPlayer
    private lateinit var status: TextView
    private lateinit var timeline: Timeline
    private lateinit var panel: LinearLayout
    private lateinit var controls: LinearLayout
    private val handler = Handler(Looper.getMainLooper())
    private var busy = false
    private var shownClip = -1
    private var mark: Int? = null
    @Volatile private var original = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        p.rs = getPreferences(MODE_PRIVATE).getFloat("rs", 0f)
        p.autoCrop = getPreferences(MODE_PRIVATE).getBoolean("autoCrop", true)
        p.mirror = getPreferences(MODE_PRIVATE).getBoolean("mirror", false)
        player = ExoPlayer.Builder(this).build()
        player.setSeekParameters(SeekParameters.EXACT)
        // preview: efek yang sama dengan ekspor, membaca rencana terbaru
        player.setVideoEffects(listOf(WarpEffect {
            { t: Long ->
                val media = if (t >= OFFSET) t - OFFSET else t
                val plans = p.plans
                if (original || plans.isEmpty()) null else {
                    val i = p.nearest(media)
                    plans.firstOrNull { i >= it.start && i < it.end }?.let { p.frame(i, it) }
                }
            }
        }))
        player.addListener(object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) { status.text = "Preview gagal: ${e.errorCodeName}" }
        })
        buildUi()
        handler.post(ticker)
    }

    override fun onPause() { super.onPause(); player.pause() }
    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        player.release()
        super.onDestroy()
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (p.frameCount > 0 && player.isPlaying) {
                val f = p.nearest(player.currentPosition * 1000)
                val i = p.indexAt(f)
                val g = p.segs[i]
                if (g.cut) {
                    // lompati klip yang dibuang
                    val next = p.segs.drop(i + 1).firstOrNull { !it.cut }
                    if (next != null) seek(next.start) else player.pause()
                } else {
                    if (player.playbackParameters.speed != g.speed) player.setPlaybackSpeed(g.speed)
                    timeline.pos = f
                    timeline.invalidate()
                    if (i != shownClip) buildPanel()
                }
            }
            handler.postDelayed(this, 30)
        }
    }

    private fun seek(f: Int) = player.seekTo((p.pts[f] + 999) / 1000)

    private fun refresh() {
        p.replan()
        if (p.frameCount > 0) seek(timeline.pos) // gambar ulang frame saat pause
        timeline.invalidate()
    }

    private fun button(parent: ViewGroup, text: String, click: (Button) -> Unit) =
        Button(this).also { b -> b.text = text; b.isAllCaps = false; b.setOnClickListener { if (!busy) click(b) }; parent.addView(b) }

    private fun row(parent: LinearLayout): LinearLayout {
        val r = LinearLayout(this)
        parent.addView(HorizontalScrollView(this).apply { addView(r) })
        return r
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val files = row(root)
        button(files, "Buka video") { pick(OPEN) }
        button(files, "Ekspor") { export() }
        button(files, "Pola kalibrasi") { savePattern() }
        button(files, "Kalibrasi RS") { pick(CALIBRATE) }
        status = TextView(this).apply { text = "Buka video untuk mulai"; setPadding(24, 4, 24, 4) }
        root.addView(status)
        val view = PlayerView(this).apply { this.player = this@MainActivity.player; useController = false }
        root.addView(view, LinearLayout.LayoutParams(-1, 0, 1f))
        timeline = Timeline(this, p) { f ->
            player.pause(); seek(f)
            if (p.indexAt(f) != shownClip) buildPanel()
        }
        root.addView(timeline, LinearLayout.LayoutParams(-1, 140))
        controls = row(root)
        button(controls, "Play / Pause") {
            if (p.frameCount == 0) return@button
            if (player.isPlaying) player.pause() else player.play()
        }
        button(controls, "Potong") {
            val at = timeline.pos
            val i = p.segs.indexOfFirst { at > it.start && at < it.end }
            if (i < 0) return@button
            val right = p.segs[i].copy(start = at)
            p.segs[i].end = at
            p.segs.add(i + 1, right)
            refresh(); buildPanel()
        }
        button(controls, "Buang / Pakai klip") {
            if (p.frameCount == 0) return@button
            val g = p.segs[p.indexAt(timeline.pos)]
            g.cut = !g.cut
            timeline.invalidate(); buildPanel()
        }
        button(controls, "Zoom mulai") { b ->
            if (p.frameCount == 0) return@button
            val at = timeline.pos
            val m = mark
            if (m == null) { mark = at; b.text = "Zoom selesai" }
            else { p.zooms.add(minOf(m, at) to maxOf(m, at) + 1); mark = null; b.text = "Zoom mulai"; refresh() }
        }
        button(controls, "Hapus zoom di sini") { val at = timeline.pos; p.zooms.removeAll { at >= it.first && at < it.second }; refresh() }
        button(controls, "Hapus semua zoom") { p.zooms.clear(); refresh() }
        button(controls, "Lihat asli") { b -> original = !original; b.text = if (original) "Lihat hasil" else "Lihat asli"; refresh() }
        panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 0, 24, 24) }
        root.addView(ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(-1, 0, 0.8f))
        setContentView(root)
    }

    private fun slider(name: String, min: Float, max: Float, step: Float, value: Float, set: (Float) -> Unit) {
        val label = TextView(this)
        fun show(v: Float) { label.text = "$name: ${"%.2f".format(v)}" }
        show(value)
        panel.addView(label)
        panel.addView(SeekBar(this).apply {
            this.max = Math.round((max - min) / step)
            progress = Math.round((value - min) / step)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) { if (user) show(min + v * step) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) { if (!busy) set(min + s.progress * step) }
            })
        })
    }

    private fun check(name: String, value: Boolean, set: (Boolean) -> Unit) =
        panel.addView(CheckBox(this).apply { text = name; isChecked = value; setOnCheckedChangeListener { _, v -> set(v) } })

    /** panel selalu mengikuti klip pada posisi timeline */
    private fun buildPanel() {
        panel.removeAllViews()
        if (p.frameCount == 0) return
        val i = p.indexAt(timeline.pos)
        shownClip = i
        val g = p.segs[i]
        fun change(s: Settings) { g.s = s; refresh() }
        panel.addView(TextView(this).apply { text = "Klip ${i + 1}" + if (g.cut) " (dibuang)" else ""; textSize = 20f })
        listOf("X", "Y", "Rotasi", "Scale").forEachIndexed { k, name ->
            check(name, g.s.on and (1 shl k) != 0) { change(g.s.copy(on = if (it) g.s.on or (1 shl k) else g.s.on and (1 shl k).inv())) }
            slider("halus $name", 1f, 120f, 1f, g.s.smooth[k].toFloat()) { v ->
                change(g.s.copy(smooth = g.s.smooth.toMutableList().also { it[k] = v.toInt() }))
            }
        }
        check("Biarkan zoom asli", g.s.keepZoom) { change(g.s.copy(keepZoom = it)) }
        val modes = RadioGroup(this)
        listOf("Crop", "Tanpa crop", "Utuh (mengecil)").forEachIndexed { m, name ->
            modes.addView(RadioButton(this).apply {
                text = name; id = View.generateViewId(); isChecked = g.s.mode == m
                setOnClickListener { change(g.s.copy(mode = m)) }
            })
        }
        panel.addView(modes)
        slider("maks crop", 1f, 1.5f, 0.01f, g.s.maxCrop) { change(g.s.copy(maxCrop = it)) }
        slider("anti-wobble (eksperimen)", 0f, 1.5f, 0.05f, g.s.jelly) { change(g.s.copy(jelly = it)) }
        slider("rolling shutter", -1f, 1f, 0.01f, p.rs) { setRs(it) }
        button(panel, "Ukur RS dari video ini") {
            val v = Core.autoRs(p.core)
            if (v.isNaN()) status.text = "Guncangan kurang untuk diukur, pakai kalibrasi pola"
            else { setRs(v); status.text = "RS dari video: %.2f".format(v); buildPanel() }
        }
        button(panel, "Mode RS saja (semua klip)") {
            p.segs.forEach { it.s = it.s.copy(on = 0, jelly = 0f, mode = 0) }; refresh(); buildPanel()
        }
        check("Auto crop pinggiran", p.autoCrop) {
            p.autoCrop = it; getPreferences(MODE_PRIVATE).edit().putBoolean("autoCrop", it).apply(); refresh()
        }
        check("Isi bagian kosong (cermin)", p.mirror) {
            p.mirror = it; getPreferences(MODE_PRIVATE).edit().putBoolean("mirror", it).apply(); refresh()
        }
        slider("speed", 0.5f, 4f, 0.1f, g.speed) { g.speed = it }
        button(panel, "Salin setelan ke semua klip") { p.segs.forEach { it.s = g.s }; refresh() }
    }

    private fun setRs(v: Float) {
        p.rs = v
        getPreferences(MODE_PRIVATE).edit().putFloat("rs", v).apply()
        refresh()
    }

    private fun setBusy(on: Boolean) {
        busy = on
        timeline.isEnabled = !on
        panel.alpha = if (on) 0.4f else 1f
        for (i in 0 until panel.childCount) panel.getChildAt(i).isEnabled = !on
        if (on) { player.pause(); window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun export() {
        if (p.frameCount == 0) return
        setBusy(true)
        player.stop() // bebaskan codec untuk ekspor
        val finish = { msg: String ->
            status.text = msg
            setBusy(false)
            player.prepare(); seek(timeline.pos)
        }
        try { Export.start(this, p, finish) { status.text = it } }
        catch (e: Exception) { finish("Ekspor gagal: ${e.message}") }
    }

    private fun pick(code: Int) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("video/*")
        @Suppress("DEPRECATION") startActivityForResult(i, code)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        if (code == OPEN) open(uri) else calibrate(uri)
    }

    private fun open(uri: Uri) {
        setBusy(true)
        player.stop(); player.clearMediaItems()
        p.plans = emptyList(); p.pts = LongArray(0); p.segs.clear(); p.zooms.clear(); mark = null
        panel.removeAllViews(); timeline.pos = 0; timeline.invalidate()
        if (p.core != 0L) { Core.destroy(p.core); p.core = 0 }
        Thread {
            var core = 0L
            try {
                val info = Decode.info(this, uri)
                core = Core.create(info.w, info.h, info.fps)
                val times = ArrayList<Long>()
                Decode.frames(this, uri, info.rotation, 480, (480 * info.h / info.w) and 1.inv()) { gray, t ->
                    Core.push(core, gray)
                    times.add(t)
                    if (times.size % 10 == 0) handler.post { status.text = "Analisis: ${times.size} frame" }
                    !isDestroyed
                }
                check(times.isNotEmpty()) { "Tidak ada frame" }
                handler.post {
                    p.uri = uri; p.info = info; p.core = core
                    p.pts = times.toLongArray()
                    p.segs.add(Seg(0, times.size))
                    val z = Core.detectZoom(core)
                    for (k in z.indices step 2) p.zooms.add(z[k] to z[k + 1])
                    p.replan()
                    setBusy(false)
                    player.setMediaItem(MediaItem.fromUri(uri))
                    player.prepare()
                    status.text = "Siap"
                    buildPanel(); timeline.invalidate()
                }
            } catch (e: Exception) {
                if (core != 0L) Core.destroy(core)
                handler.post { status.text = "Gagal membuka: ${e.message}"; setBusy(false) }
            }
        }.start()
    }

    private fun calibrate(uri: Uri) {
        setBusy(true)
        status.text = "Mengukur rolling shutter..."
        Thread {
            val result = try {
                val info = Decode.info(this, uri)
                val c = Core.calCreate()
                var first = -1L
                try {
                    Decode.frames(this, uri, info.rotation, 480, 180) { gray, t ->
                        if (first < 0) first = t
                        Core.calPush(c, gray)
                        t - first < 10_000_000
                    }
                } catch (e: Exception) { Core.calFinish(c); throw e }
                Core.calFinish(c)
            } catch (e: Exception) { Float.NaN }
            handler.post {
                setBusy(false)
                if (result.isNaN()) status.text = "Gerakan kurang terbaca, gerakkan kanan DAN kiri lalu rekam ulang"
                else { setRs(result); status.text = "Kalibrasi tersimpan: %.2f".format(result); buildPanel() }
            }
        }.start()
    }

    private fun savePattern() {
        val bmp = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK }
        val widths = intArrayOf(60, 110, 40, 150, 80, 45, 130, 70, 95, 55)
        var x = 30
        var i = 0
        while (x < 1920) {
            val b = widths[i % 10]
            c.drawRect(x.toFloat(), 0f, (x + b).toFloat(), 1080f, paint)
            x += b + widths[(i * 3 + 4) % 10]
            i++
        }
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "pola.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
        contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        status.text = "Pola tersimpan di galeri (tampilkan di layar komputer)"
    }

    companion object {
        const val OPEN = 1
        const val CALIBRATE = 2
        const val OFFSET = 1_000_000_000_000L // geser waktu renderer ExoPlayer
    }
}
