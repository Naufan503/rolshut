package com.olahvideo

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect

/** Koreksi satu klip. data = [zoom, 20 angka per frame] dari Rust. */
class ClipPlan(val start: Int, val end: Int, val data: FloatArray)

class Frame(val plan: ClipPlan, val index: Int, val skewX: Float, val skewY: Float,
    val bendX: Float, val bendY: Float, val crop: Float, val mirror: Boolean, val srcW: Int)

/** pick dibuat ulang untuk tiap shader, supaya waktu frame pertama tidak terbawa antar klip */
@UnstableApi
class WarpEffect(private val pick: () -> (Long) -> Frame?) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean) = WarpProgram(useHdr, pick())
}

@UnstableApi
class WarpProgram(useHdr: Boolean, private val pick: (Long) -> Frame?) : BaseGlShaderProgram(useHdr, 1) {
    private val program = GlProgram(VERTEX, FRAGMENT).apply {
        setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }
    private var w = 1
    private var h = 1

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        w = inputWidth
        h = inputHeight
        return Size(w, h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            val f = pick(presentationTimeUs)
            val c = FloatArray(20).also { it[3] = 1f }
            var zoom = 1f
            var k = 1f
            var rx = 0f
            var ry = 0f
            var bx = 0f
            var by = 0f
            if (f != null) {
                val i = (f.index - f.plan.start).coerceIn(0, f.plan.end - f.plan.start - 1)
                f.plan.data.copyInto(c, 0, 1 + i * 20, 21 + i * 20)
                zoom = f.plan.data[0]
                k = w.toFloat() / f.srcW
                rx = f.skewX * k
                ry = f.skewY * k
                bx = f.bendX * k
                by = f.bendY * k
                zoom *= f.crop
            }
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setFloatsUniform("uSize", floatArrayOf(w.toFloat(), h.toFloat()))
            program.setFloatsUniform("uMove", floatArrayOf(c[0] * k, c[1] * k))
            program.setFloatUniform("uAngle", c[2])
            program.setFloatUniform("uScale", c[3])
            program.setFloatUniform("uZoom", zoom)
            program.setFloatsUniform("uRoll", floatArrayOf(rx, ry))
            program.setFloatsUniform("uBend", floatArrayOf(bx, by))
            program.setFloatUniform("uMirror", if (f?.mirror == true) 1f else 0f)
            for (b in 0 until 8) program.setFloatsUniform("uB$b", floatArrayOf(c[4 + b * 2] * k, c[5 + b * 2] * k))
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try { program.delete() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    }

    companion object {
        const val VERTEX = """#version 100
attribute vec4 aPos;
varying vec2 vUv;
void main() { gl_Position = aPos; vUv = aPos.xy * 0.5 + 0.5; }
"""
        // sama dengan warp() versi desktop; koordinat piksel dihitung dari atas
        const val FRAGMENT = """#version 100
precision highp float;
uniform sampler2D uTex;
uniform vec2 uSize, uMove, uRoll, uBend, uB0, uB1, uB2, uB3, uB4, uB5, uB6, uB7;
uniform float uAngle, uScale, uZoom, uMirror;
varying vec2 vUv;
vec2 band(float p) {
  if (p < 1.0) return mix(uB0, uB1, p);
  if (p < 2.0) return mix(uB1, uB2, p - 1.0);
  if (p < 3.0) return mix(uB2, uB3, p - 2.0);
  if (p < 4.0) return mix(uB3, uB4, p - 3.0);
  if (p < 5.0) return mix(uB4, uB5, p - 4.0);
  if (p < 6.0) return mix(uB5, uB6, p - 5.0);
  return mix(uB6, uB7, p - 6.0);
}
void main() {
  vec2 half_ = uSize * 0.5;
  vec2 o = vec2(vUv.x, 1.0 - vUv.y) * uSize;
  float p = clamp((o.y - 0.5) / uSize.y * 9.0 - 1.0, 0.0, 7.0);
  vec2 q = (o - half_) / uZoom - uMove - band(p);
  float s = sin(uAngle), c = cos(uAngle);
  vec2 src = vec2(c * q.x + s * q.y, -s * q.x + c * q.y) / uScale + half_;
  float dy = (src.y - half_.y) / (1.0 - uRoll.y / uSize.y);
  float t = dy / uSize.y;
  dy = (src.y - half_.y + 0.5 * uBend.y * t * t) / (1.0 - uRoll.y / uSize.y);
  t = dy / uSize.y;
  src = vec2(src.x + uRoll.x * t + 0.5 * uBend.x * t * t, dy + half_.y);
  if (uMirror > 0.5) src = uSize - abs(uSize - abs(src));
  if (src.x < 0.0 || src.y < 0.0 || src.x > uSize.x || src.y > uSize.y) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }
  gl_FragColor = texture2D(uTex, vec2(src.x / uSize.x, 1.0 - src.y / uSize.y));
}
"""
    }
}
