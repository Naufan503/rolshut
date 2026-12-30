package com.olahvideo

object Core {
    init { System.loadLibrary("olahcore") }
    external fun create(w: Int, h: Int, fps: Float): Long
    external fun destroy(h: Long)
    external fun push(h: Long, gray: ByteArray)
    external fun detectZoom(h: Long): IntArray
    external fun plan(h: Long, start: Int, end: Int, on: Int, smooth: IntArray, mode: Int, maxCrop: Float, jelly: Float, keepZoom: Boolean, zooms: IntArray): FloatArray
    external fun skew(h: Long, rs: Float): FloatArray
    external fun autoRs(h: Long): Float
    external fun calCreate(): Long
    external fun calPush(c: Long, gray: ByteArray)
    external fun calFinish(c: Long): Float
}
