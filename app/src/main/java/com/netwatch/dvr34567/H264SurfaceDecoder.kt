package com.netwatch.dvr34567

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class H264SurfaceDecoder(
    private val surface: Surface,
    private val onLog: ((String) -> Unit)? = null,
) {
    private var codec: MediaCodec? = null
    private var configured = false
    private val released = AtomicBoolean(false)
    private var ptsUs = 0L
    private var cachedSps: ByteArray? = null
    private var cachedPps: ByteArray? = null
    private var cachedVps: ByteArray? = null
    private var decodedFrames = 0

    @Synchronized
    fun feedFrame(frameBytes: ByteArray, isKeyFrame: Boolean, isH265: Boolean) {
        if (released.get() || frameBytes.isEmpty()) return

        val nals = splitAnnexBNals(frameBytes)
        for (nal in nals) {
            val type = getNalType(nal, isH265)
            if (isH265) {
                when (type) {
                    32 -> cachedVps = nal
                    33 -> cachedSps = nal
                    34 -> cachedPps = nal
                }
            } else {
                when (type) {
                    7 -> cachedSps = nal
                    8 -> cachedPps = nal
                }
            }
        }

        if (!configured) {
            val sps = cachedSps
            val pps = cachedPps
            if (!isKeyFrame && (sps == null || pps == null)) {
                return
            }

            val mime = if (isH265) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC
            try {
                val mc = MediaCodec.createDecoderByType(mime)
                val format = MediaFormat.createVideoFormat(mime, 1280, 720)
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1024 * 1024)

                if (isH265 && sps != null && pps != null) {
                    val vps = cachedVps ?: ByteArray(0)
                    val csd0 = ByteArray(vps.size + sps.size + pps.size)
                    System.arraycopy(vps, 0, csd0, 0, vps.size)
                    System.arraycopy(sps, 0, csd0, vps.size, sps.size)
                    System.arraycopy(pps, 0, csd0, vps.size + sps.size, pps.size)
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(csd0))
                } else if (!isH265 && sps != null && pps != null) {
                    format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
                    format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
                }

                mc.configure(format, surface, null, 0)
                mc.start()
                codec = mc
                configured = true
                onLog?.invoke("MediaCodec avviato ($mime, csd=${sps != null && pps != null})")
            } catch (e: Exception) {
                onLog?.invoke("Errore avvio MediaCodec: ${e.message ?: e.javaClass.simpleName}")
                return
            }
        }

        val mc = codec ?: return
        try {
            val inIdx = mc.dequeueInputBuffer(15_000)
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
                        onLog?.invoke("Frame troppo grande (${frameBytes.size} > ${inputBuf.capacity()})")
                        mc.queueInputBuffer(inIdx, 0, 0, ptsUs, 0)
                    }
                }
            }

            val info = MediaCodec.BufferInfo()
            var outIdx = mc.dequeueOutputBuffer(info, 5_000)
            while (outIdx >= 0 || outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFmt = mc.outputFormat
                    val w = outFmt.getInteger(MediaFormat.KEY_WIDTH)
                    val h = outFmt.getInteger(MediaFormat.KEY_HEIGHT)
                    onLog?.invoke("Risoluzione video: ${w}x${h}")
                } else if (outIdx >= 0) {
                    mc.releaseOutputBuffer(outIdx, true)
                    decodedFrames++
                    if (decodedFrames == 1) {
                        onLog?.invoke("Primo fotogramma renderizzato")
                    }
                }
                outIdx = mc.dequeueOutputBuffer(info, 0)
            }
        } catch (e: Exception) {
            onLog?.invoke("Reset MediaCodec: ${e.message ?: e.javaClass.simpleName}")
            resetInternal()
        }
    }

    private fun getNalType(nalWithStartCode: ByteArray, isH265: Boolean): Int {
        val headerOffset = if (
            nalWithStartCode.size >= 4 &&
            nalWithStartCode[0] == 0.toByte() &&
            nalWithStartCode[1] == 0.toByte() &&
            nalWithStartCode[2] == 0.toByte() &&
            nalWithStartCode[3] == 1.toByte()
        ) 4 else 3
        if (headerOffset >= nalWithStartCode.size) return -1
        val b = nalWithStartCode[headerOffset].toInt() and 0xFF
        return if (isH265) (b shr 1) and 0x3F else b and 0x1F
    }

    private fun splitAnnexBNals(data: ByteArray): List<ByteArray> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i <= data.size - 4) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte()) {
                if (data[i + 2] == 0.toByte() && data[i + 3] == 1.toByte()) {
                    starts.add(i)
                    i += 4
                    continue
                } else if (data[i + 2] == 1.toByte()) {
                    starts.add(i)
                    i += 3
                    continue
                }
            }
            i++
        }
        if (starts.isEmpty()) return listOf(data)
        val out = ArrayList<ByteArray>(starts.size)
        for (idx in starts.indices) {
            val s = starts[idx]
            val e = if (idx + 1 < starts.size) starts[idx + 1] else data.size
            if (e > s) {
                out.add(data.copyOfRange(s, e))
            }
        }
        return out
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
