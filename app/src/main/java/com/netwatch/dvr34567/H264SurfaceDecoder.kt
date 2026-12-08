package com.netwatch.dvr34567

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean

class H264SurfaceDecoder(private val surface: Surface) {
    private var codec: MediaCodec? = null
    private var configured = false
    private var currentMime = MediaFormat.MIMETYPE_VIDEO_AVC
    private val released = AtomicBoolean(false)
    private var ptsUs = 0L

    @Synchronized
    fun feedFrame(frameBytes: ByteArray, isKeyFrame: Boolean, isH265: Boolean) {
        if (released.get() || frameBytes.isEmpty()) return

        if (!configured) {
            if (!isKeyFrame && !containsSpsNal(frameBytes, isH265)) {
                return
            }
            val mime = if (isH265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            try {
                val mc = MediaCodec.createDecoderByType(mime)
                val format = MediaFormat.createVideoFormat(mime, 1280, 720)
                mc.configure(format, surface, null, 0)
                mc.start()
                codec = mc
                currentMime = mime
                configured = true
            } catch (_: Exception) {
                return
            }
        }

        val mc = codec ?: return
        try {
            val inIdx = mc.dequeueInputBuffer(10_000)
            if (inIdx >= 0) {
                val inputBuf = mc.getInputBuffer(inIdx)
                if (inputBuf != null) {
                    inputBuf.clear()
                    if (frameBytes.size <= inputBuf.capacity()) {
                        inputBuf.put(frameBytes)
                        val flags = if (isKeyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        mc.queueInputBuffer(inIdx, 0, frameBytes.size, ptsUs, flags)
                        ptsUs += 40_000L
                    } else {
                        mc.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                    }
                }
            }

            val info = MediaCodec.BufferInfo()
            var outIdx = mc.dequeueOutputBuffer(info, 0)
            while (outIdx >= 0) {
                mc.releaseOutputBuffer(outIdx, true)
                outIdx = mc.dequeueOutputBuffer(info, 0)
            }
        } catch (_: Exception) {
            // Reset decoder on codec error so next keyframe recovers cleanly
            resetInternal()
        }
    }

    private fun containsSpsNal(data: ByteArray, isH265: Boolean): Boolean {
        for (i in 0 until data.size - 4) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() && data[i + 2] == 1.toByte()) {
                val nalHeader = data[i + 3].toInt() and 0xFF
                if (isH265) {
                    val nalType = (nalHeader shr 1) and 0x3F
                    if (nalType == 33) return true
                } else {
                    val nalType = nalHeader and 0x1F
                    if (nalType == 7) return true
                }
            }
        }
        return false
    }

    private fun resetInternal() {
        configured = false
        try {
            codec?.stop()
        } catch (_: Exception) {
        }
        try {
            codec?.release()
        } catch (_: Exception) {
        }
        codec = null
    }

    @Synchronized
    fun release() {
        if (released.getAndSet(true)) return
        resetInternal()
    }
}
