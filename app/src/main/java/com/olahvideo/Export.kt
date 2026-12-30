package com.olahvideo

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.*
import java.io.File

/** Transformer: decode, shader, dan encode semuanya di hardware. Panggil dari thread utama. */
@UnstableApi
object Export {
    fun start(ctx: Context, p: Project, done: (String) -> Unit, progress: (String) -> Unit) {
        p.replan()
        val items = p.segs.filter { !it.cut }.map { g ->
            val plan = p.plan(g)
            val clip = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.pts[g.start] / 1000)
            if (g.end < p.frameCount) clip.setEndPositionMs(p.pts[g.end] / 1000)
            val video = mutableListOf<Effect>(WarpEffect {
                var first = -1L;
                { t: Long ->
                    if (first < 0) first = t
                    p.frame(p.nearest(p.pts[g.start] + t - first).coerceIn(g.start, g.end - 1), plan)
                }
            })
            val audio = mutableListOf<AudioProcessor>()
            if (g.speed != 1f) {
                video.add(SpeedChangeEffect(g.speed))
                audio.add(SonicAudioProcessor().apply { setSpeed(g.speed) })
            }
            EditedMediaItem.Builder(MediaItem.Builder().setUri(p.uri).setClippingConfiguration(clip.build()).build())
                .setEffects(Effects(audio, video)).build()
        }
        if (items.isEmpty()) return done("Semua klip dibuang")

        val temp = File(ctx.cacheDir, "hasil.mp4").apply { delete() }
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        val transformer = Transformer.Builder(ctx)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(DefaultEncoderFactory.Builder(ctx)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(25_000_000).build()).build())
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, result: ExportResult) {
                    finished = true
                    Thread {
                        val msg = try { save(ctx, temp) } catch (e: Exception) { "Gagal menyimpan: ${e.message}" }
                        handler.post { done(msg) }
                    }.start()
                }
                override fun onError(composition: Composition, result: ExportResult, e: ExportException) {
                    finished = true
                    done("Ekspor gagal: ${e.errorCodeName}")
                }
            }).build()
        val composition = Composition.Builder(EditedMediaItemSequence(items))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()
        transformer.start(composition, temp.absolutePath)
        val holder = ProgressHolder()
        handler.post(object : Runnable {
            override fun run() {
                if (finished) return
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress("Ekspor ${holder.progress}%")
                handler.postDelayed(this, 300)
            }
        })
    }

    private fun save(ctx: Context, file: File): String {
        val name = "olah_${System.currentTimeMillis()}.mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/OlahVideo")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        ctx.contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        file.delete()
        return "Tersimpan di Movies/OlahVideo/$name"
    }
}
