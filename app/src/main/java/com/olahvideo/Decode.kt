package com.olahvideo

import android.content.Context
import android.media.*
import android.net.Uri

class Info(val w: Int, val h: Int, val rotation: Int, val fps: Float)

/** Membaca bidang terang (luma) tiap frame memakai decoder hardware. */
object Decode {
    private fun open(ctx: Context, uri: Uri): Pair<MediaExtractor, MediaFormat> {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)!!.startsWith("video/")) { ex.selectTrack(i); return ex to f }
        }
        ex.release()
        error("Tidak ada trek video")
    }

    fun info(ctx: Context, uri: Uri): Info {
        val (ex, f) = open(ctx, uri)
        ex.release()
        val m = MediaMetadataRetriever()
        m.setDataSource(ctx, uri)
        val rot = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toInt() ?: 0
        val count = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toFloat() ?: 0f
        val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toFloat() ?: 0f
        m.release()
        val w = f.getInteger(MediaFormat.KEY_WIDTH)
        val h = f.getInteger(MediaFormat.KEY_HEIGHT)
        val fps = if (count > 0 && dur > 0) count * 1000f / dur else 30f
        return if (rot % 180 == 0) Info(w, h, rot, fps) else Info(h, w, rot, fps)
    }

    /** frame(gray outW x outH tegak, waktu us); kembalikan false untuk berhenti */
    fun frames(ctx: Context, uri: Uri, rotation: Int, outW: Int, outH: Int, frame: (ByteArray, Long) -> Boolean) {
        val (ex, format) = open(ctx, uri)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        format.setInteger(MediaFormat.KEY_ROTATION, 0)
        val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val n = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5000)
                if (o < 0) continue
                var go = true
                if (info.size > 0) {
                    val img = codec.getOutputImage(o) ?: error("Format frame decoder tidak didukung")
                    val gray = shrink(img, rotation, outW, outH)
                    img.close()
                    go = frame(gray, info.presentationTimeUs)
                }
                codec.releaseOutputBuffer(o, false)
                if (!go || info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec.release()
            ex.release()
        }
    }

    private fun shrink(img: android.media.Image, rot: Int, outW: Int, outH: Int): ByteArray {
        val p = img.planes[0]
        val crop = img.cropRect
        val buf = p.buffer
        val data = ByteArray(buf.remaining()).also { buf.get(it) }
        val rs = p.rowStride
        val ps = p.pixelStride
        val hi = if (ps == 2) 1 else 0 // video 10-bit: ambil byte atas
        val w = crop.width()
        val h = crop.height()
        val uw = if (rot % 180 == 0) w else h
        val uh = if (rot % 180 == 0) h else w
        val out = ByteArray(outW * outH)
        for (y in 0 until outH) for (x in 0 until outW) {
            var sum = 0
            for (j in 0..1) for (i in 0..1) {
                val u = ((x * 2 + i) * 2 + 1) * uw / (outW * 4)
                val v = ((y * 2 + j) * 2 + 1) * uh / (outH * 4)
                val sx: Int
                val sy: Int
                when (rot) {
                    90 -> { sx = v; sy = h - 1 - u }
                    180 -> { sx = w - 1 - u; sy = h - 1 - v }
                    270 -> { sx = w - 1 - v; sy = u }
                    else -> { sx = u; sy = v }
                }
                sum += data[(crop.top + sy) * rs + (crop.left + sx) * ps + hi].toInt() and 255
            }
            out[y * outW + x] = (sum / 4).toByte()
        }
        return out
    }
}
