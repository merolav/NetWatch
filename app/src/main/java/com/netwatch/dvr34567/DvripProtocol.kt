package com.netwatch.dvr34567

import android.view.Surface
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

object DvripCmd {
    const val LOGIN_REQ = 1000
    const val LOGIN_RSP = 1001
    const val LOGOUT_REQ = 1002
    const val KEEPALIVE_REQ = 1006
    const val SYSINFO_REQ = 1020
    const val SYSINFO_RSP = 1021
    const val CONFIG_GET_REQ = 1042
    const val CONFIG_GET_RSP = 1043
    const val MONITOR_REQ = 1410
    const val MONITOR_RSP = 1411
    const val MONITOR_DATA = 1412
    const val MONITOR_CLAIM = 1413
    const val MONITOR_CLAIM_RSP = 1414
}

data class DvripPacket(
    val direction: Int,
    val codecFlag: Int,
    val audioFlag: Int,
    val sessionId: Int,
    val seq: Int,
    val totalPkt: Int,
    val curPkt: Int,
    val msgId: Int,
    val payload: ByteArray,
)

data class DvrProbeResult(
    val ok: Boolean,
    val deviceType: String = "DVR Generico",
    val softwareVersion: String = "n/d",
    val channelCount: Int = 16,
    val channelTitles: List<String> = emptyList(),
    val errorMessage: String? = null,
)

private const val SOFIA_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"

fun sofiaHash(password: String): String {
    val md5 = MessageDigest.getInstance("MD5").digest(password.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(8)
    for (i in 0 until 8) {
        val sum = (md5[2 * i].toInt() and 0xFF) + (md5[2 * i + 1].toInt() and 0xFF)
        sb.append(SOFIA_CHARS[sum % 62])
    }
    return sb.toString()
}

fun formatSessionHex(sessionId: Int): String {
    val unsigned = sessionId.toLong() and 0xFFFFFFFFL
    return "0x" + unsigned.toString(16).padStart(8, '0')
}

fun buildDvripPacket(sessionId: Int, seq: Int, msgId: Int, payload: JSONObject): ByteArray {
    val jsonBytes = (payload.toString() + "\n\u0000").toByteArray(Charsets.UTF_8)
    val bb = ByteBuffer.allocate(20 + jsonBytes.size).order(ByteOrder.LITTLE_ENDIAN)
    bb.put(0xFF.toByte())
    bb.put(0x00.toByte())
    bb.put(0x00.toByte())
    bb.put(0x00.toByte())
    bb.putInt(sessionId)
    bb.putInt(seq)
    bb.put(0x00.toByte())
    bb.put(0x00.toByte())
    bb.putShort(msgId.toShort())
    bb.putInt(jsonBytes.size)
    bb.put(jsonBytes)
    return bb.array()
}

fun parseDvripJson(payload: ByteArray): JSONObject? {
    var end = payload.size
    while (end > 0) {
        val b = payload[end - 1].toInt()
        if (b == 0 || b == 10 || b == 13 || b == 32) {
            end--
        } else {
            break
        }
    }
    if (end <= 0) return null
    val text = String(payload, 0, end, Charsets.UTF_8).trim()
    if (text.isEmpty()) return null
    return try {
        JSONObject(text)
    } catch (_: Exception) {
        null
    }
}

private fun readExact(input: InputStream, size: Int): ByteArray {
    val buf = ByteArray(size)
    var offset = 0
    while (offset < size) {
        val n = input.read(buf, offset, size - offset)
        if (n == -1) throw EOFException("Stream chiuso")
        offset += n
    }
    return buf
}

class DvripPacketReader(private val input: InputStream) {
    private val fragments = HashMap<String, Array<ByteArray?>>()

    fun nextPacket(): DvripPacket {
        while (true) {
            var b = input.read()
            if (b == -1) throw EOFException("Connessione chiusa")
            while (b != 0xFF) {
                b = input.read()
                if (b == -1) throw EOFException("Connessione chiusa")
            }

            val restHdr = readExact(input, 19)
            val fullHdr = ByteArray(20)
            fullHdr[0] = 0xFF.toByte()
            System.arraycopy(restHdr, 0, fullHdr, 1, 19)

            val bb = ByteBuffer.wrap(fullHdr).order(ByteOrder.LITTLE_ENDIAN)
            val direction = bb.get(1).toInt() and 0xFF
            val codecFlag = bb.get(2).toInt() and 0xFF
            val audioFlag = bb.get(3).toInt() and 0xFF
            val sessionId = bb.getInt(4)
            val seq = bb.getInt(8)
            val totalPkt = bb.get(12).toInt() and 0xFF
            val curPkt = bb.get(13).toInt() and 0xFF
            val msgId = bb.getShort(14).toInt() and 0xFFFF
            val dataLen = bb.getInt(16)

            if (dataLen < 0 || dataLen > 4 * 1024 * 1024) {
                continue
            }

            val payload = if (dataLen > 0) readExact(input, dataLen) else ByteArray(0)

            if (msgId != DvripCmd.MONITOR_DATA && totalPkt > 1 && curPkt < totalPkt) {
                val key = "$msgId:$seq"
                val list = fragments.getOrPut(key) { arrayOfNulls(totalPkt) }
                list[curPkt] = payload
                if (list.all { it != null }) {
                    fragments.remove(key)
                    val out = ByteArrayOutputStream()
                    for (part in list) {
                        if (part != null) out.write(part)
                    }
                    return DvripPacket(direction, codecFlag, audioFlag, sessionId, seq, totalPkt, curPkt, msgId, out.toByteArray())
                }
            } else {
                return DvripPacket(direction, codecFlag, audioFlag, sessionId, seq, totalPkt, curPkt, msgId, payload)
            }
        }
    }
}

data class ExtractedFrame(
    val data: ByteArray,
    val isKeyFrame: Boolean,
    val isH265: Boolean,
)

class SofiaMediaExtractor {
    private var buf = ByteArray(0)
    private var h265Detected = false

    private fun readUInt32LE(arr: ByteArray, offset: Int): Int {
        return (arr[offset].toInt() and 0xFF) or
            ((arr[offset + 1].toInt() and 0xFF) shl 8) or
            ((arr[offset + 2].toInt() and 0xFF) shl 16) or
            ((arr[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun readUInt16LE(arr: ByteArray, offset: Int): Int {
        return (arr[offset].toInt() and 0xFF) or ((arr[offset + 1].toInt() and 0xFF) shl 8)
    }

    fun push(chunk: ByteArray, codecFlag: Int): List<ExtractedFrame> {
        if (codecFlag == 1) h265Detected = true
        val combined = ByteArray(buf.size + chunk.size)
        System.arraycopy(buf, 0, combined, 0, buf.size)
        System.arraycopy(chunk, 0, combined, buf.size, chunk.size)
        buf = combined

        val out = ArrayList<ExtractedFrame>()
        var pos = 0

        while (buf.size - pos >= 4) {
            val b0 = buf[pos].toInt() and 0xFF
            val b1 = buf[pos + 1].toInt() and 0xFF
            val b2 = buf[pos + 2].toInt() and 0xFF
            val b3 = buf[pos + 3].toInt() and 0xFF

            if (b0 == 0x00 && b1 == 0x00 && b2 == 0x01) {
                when (b3) {
                    0xFC -> { // I-frame (16-byte header)
                        if (buf.size - pos < 16) break
                        val len = readUInt32LE(buf, pos + 12)
                        if (len <= 0 || len > 2 * 1024 * 1024) {
                            pos += 4
                            continue
                        }
                        if (buf.size - pos < 16 + len) break
                        val frame = buf.copyOfRange(pos + 16, pos + 16 + len)
                        out.add(ExtractedFrame(frame, isKeyFrame = true, isH265 = h265Detected))
                        pos += 16 + len
                        continue
                    }
                    0xFD -> { // P-frame (8-byte header)
                        if (buf.size - pos < 8) break
                        val len = readUInt32LE(buf, pos + 4)
                        if (len <= 0 || len > 2 * 1024 * 1024) {
                            pos += 4
                            continue
                        }
                        if (buf.size - pos < 8 + len) break
                        val frame = buf.copyOfRange(pos + 8, pos + 8 + len)
                        out.add(ExtractedFrame(frame, isKeyFrame = false, isH265 = h265Detected))
                        pos += 8 + len
                        continue
                    }
                    0xFA -> { // Audio (8-byte header)
                        if (buf.size - pos < 8) break
                        val len = readUInt16LE(buf, pos + 6)
                        if (buf.size - pos < 8 + len) break
                        pos += 8 + len
                        continue
                    }
                    0xF9, 0xFE, 0xFB -> { // Info/metadata (8-byte header)
                        if (buf.size - pos < 8) break
                        val len = readUInt32LE(buf, pos + 4)
                        if (len < 0 || len > 512 * 1024) {
                            pos += 4
                            continue
                        }
                        if (buf.size - pos < 8 + len) break
                        pos += 8 + len
                        continue
                    }
                }
            }

            // Resync to next 00 00 01
            var nextSync = -1
            for (i in (pos + 1) until (buf.size - 2)) {
                if (buf[i] == 0.toByte() && buf[i + 1] == 0.toByte() && buf[i + 2] == 1.toByte()) {
                    nextSync = i
                    break
                }
            }
            if (nextSync == -1) {
                pos = buf.size
                break
            }
            pos = nextSync
        }

        buf = if (pos >= buf.size) ByteArray(0) else buf.copyOfRange(pos, buf.size)
        return out
    }
}

fun probeDvrDevice(host: String, port: Int, username: String, password: String): DvrProbeResult {
    val socket = Socket()
    return try {
        socket.connect(InetSocketAddress(host, port), 5000)
        socket.soTimeout = 5000
        val out = socket.getOutputStream()
        val reader = DvripPacketReader(socket.getInputStream())
        var seq = 0

        val loginJson = JSONObject().apply {
            put("EncryptType", "MD5")
            put("LoginType", "DVRIP-Web")
            put("PassWord", sofiaHash(password))
            put("UserName", username.ifBlank { "admin" })
        }
        out.write(buildDvripPacket(0, seq++, DvripCmd.LOGIN_REQ, loginJson))
        out.flush()

        val loginRsp = reader.nextPacket()
        val lJson = parseDvripJson(loginRsp.payload)
        val ret = lJson?.optInt("Ret", -1) ?: -1
        if (loginRsp.msgId != DvripCmd.LOGIN_RSP || ret != 100) {
            return DvrProbeResult(ok = false, errorMessage = "Login rifiutato dal DVR (Ret $ret).")
        }

        val rawSess = lJson?.optString("SessionID", "") ?: ""
        val sessionId = if (rawSess.startsWith("0x", true)) {
            rawSess.substring(2).toLong(16).toInt()
        } else {
            loginRsp.sessionId
        }
        val sessionHex = formatSessionHex(sessionId)
        var channelCount = lJson?.optInt("ChannelNum", 0) ?: 0
        if (channelCount <= 0) channelCount = lJson?.optInt("ExtraChannel", 4) ?: 4
        val deviceType = lJson?.optString("DeviceType", "DVR Generico") ?: "DVR Generico"

        out.write(buildDvripPacket(sessionId, seq++, DvripCmd.SYSINFO_REQ, JSONObject().apply {
            put("Name", "SystemInfo")
            put("SessionID", sessionHex)
        }))
        out.write(buildDvripPacket(sessionId, seq++, DvripCmd.CONFIG_GET_REQ, JSONObject().apply {
            put("Name", "ChannelTitle")
            put("SessionID", sessionHex)
        }))
        out.flush()

        var swVer = "n/d"
        val titles = ArrayList<String>()
        var gotSys = false
        var gotTitles = false
        val deadline = System.currentTimeMillis() + 3000

        while (System.currentTimeMillis() < deadline && (!gotSys || !gotTitles)) {
            val pkt = reader.nextPacket()
            val json = parseDvripJson(pkt.payload) ?: continue
            if (pkt.msgId == DvripCmd.SYSINFO_RSP) {
                gotSys = true
                val sys = json.optJSONObject("SystemInfo")
                if (sys != null) {
                    swVer = sys.optString("SoftWareVersion", "n/d")
                    val vidCh = sys.optInt("VideoInChannel", 0)
                    if (vidCh > 0) channelCount = vidCh
                }
            } else if (pkt.msgId == DvripCmd.CONFIG_GET_RSP) {
                gotTitles = true
                val arr = json.optJSONArray("ChannelTitle")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val t = arr.optString(i, "").trim()
                        titles.add(t.ifEmpty { "Canale ${i + 1}" })
                    }
                }
            }
        }

        try {
            out.write(buildDvripPacket(sessionId, seq, DvripCmd.LOGOUT_REQ, JSONObject().apply {
                put("Name", "")
                put("SessionID", sessionHex)
            }))
            out.flush()
        } catch (_: Exception) {
        }

        DvrProbeResult(
            ok = true,
            deviceType = deviceType,
            softwareVersion = swVer,
            channelCount = channelCount,
            channelTitles = titles,
        )
    } catch (e: Exception) {
        DvrProbeResult(ok = false, errorMessage = "Errore di connessione: ${e.message ?: e.javaClass.simpleName}")
    } finally {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}

class DvripMultiStreamSession(
    private val host: String,
    private val port: Int,
    private val username: String,
    private val password: String,
    private val channels: List<Int>,
    private val streamType: String,
    private val surfaces: Map<Int, Surface>,
    private val onChannelStatus: (channel: Int, status: String, isLive: Boolean) -> Unit,
    private val onSessionError: (message: String) -> Unit,
) {
    private val running = AtomicBoolean(true)
    private val seq = AtomicInteger(0)
    private val decoders = ConcurrentHashMap<Int, H264SurfaceDecoder>()
    private val mediaSockets = ConcurrentHashMap<Int, Socket>()
    private var controlSocket: Socket? = null
    private val ctrlLock = Any()

    fun start() {
        thread(name = "dvrip-ctrl") {
            try {
                val ctrl = Socket()
                ctrl.connect(InetSocketAddress(host, port), 6000)
                ctrl.soTimeout = 10000
                controlSocket = ctrl

                val out = ctrl.getOutputStream()
                val reader = DvripPacketReader(ctrl.getInputStream())

                synchronized(ctrlLock) {
                    out.write(buildDvripPacket(0, seq.getAndIncrement(), DvripCmd.LOGIN_REQ, JSONObject().apply {
                        put("EncryptType", "MD5")
                        put("LoginType", "DVRIP-Web")
                        put("PassWord", sofiaHash(password))
                        put("UserName", username.ifBlank { "admin" })
                    }))
                    out.flush()
                }

                val loginRsp = reader.nextPacket()
                val lJson = parseDvripJson(loginRsp.payload)
                val ret = lJson?.optInt("Ret", -1) ?: -1
                if (loginRsp.msgId != DvripCmd.LOGIN_RSP || ret != 100) {
                    onSessionError("Login rifiutato dal DVR (Ret $ret)")
                    stop()
                    return@thread
                }

                val rawSess = lJson?.optString("SessionID", "") ?: ""
                val sessionId = if (rawSess.startsWith("0x", true)) {
                    rawSess.substring(2).toLong(16).toInt()
                } else {
                    loginRsp.sessionId
                }
                val sessionHex = formatSessionHex(sessionId)

                // Launch media stream threads for each channel
                for (ch in channels) {
                    if (!running.get()) break
                    startChannelStream(ch, sessionId, sessionHex)
                }

                // KeepAlive loop on control socket
                var lastKeepAlive = System.currentTimeMillis()
                ctrl.soTimeout = 1500
                while (running.get() && !ctrl.isClosed) {
                    val now = System.currentTimeMillis()
                    if (now - lastKeepAlive >= 15000) {
                        synchronized(ctrlLock) {
                            out.write(buildDvripPacket(sessionId, seq.getAndIncrement(), DvripCmd.KEEPALIVE_REQ, JSONObject().apply {
                                put("Name", "KeepAlive")
                                put("SessionID", sessionHex)
                            }))
                            out.flush()
                        }
                        lastKeepAlive = now
                    }
                    try {
                        reader.nextPacket()
                    } catch (_: java.net.SocketTimeoutException) {
                        // Normal idle read timeout
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onSessionError("Errore connessione DVR: ${e.message ?: e.javaClass.simpleName}")
                    stop()
                }
            }
        }
    }

    private fun startChannelStream(channel: Int, sessionId: Int, sessionHex: String) {
        val surface = surfaces[channel] ?: return
        onChannelStatus(channel, "CONN...", false)

        thread(name = "dvrip-ch-$channel") {
            val media = Socket()
            mediaSockets[channel] = media
            val decoder = H264SurfaceDecoder(surface)
            decoders[channel] = decoder

            try {
                media.connect(InetSocketAddress(host, port), 5000)
                media.soTimeout = 10000
                val mOut = media.getOutputStream()
                val mReader = DvripPacketReader(media.getInputStream())
                val extractor = SofiaMediaExtractor()

                mOut.write(buildDvripPacket(sessionId, 0, DvripCmd.MONITOR_CLAIM, JSONObject().apply {
                    put("Name", "OPMonitor")
                    put("OPMonitor", JSONObject().apply {
                        put("Action", "Claim")
                        put("Parameter", JSONObject().apply {
                            put("Channel", channel)
                            put("CombinMode", "NONE")
                            put("StreamType", streamType)
                            put("TransMode", "TCP")
                        })
                    })
                    put("SessionID", sessionHex)
                }))
                mOut.flush()

                var started = false
                while (running.get() && !media.isClosed) {
                    val pkt = try {
                        mReader.nextPacket()
                    } catch (_: java.net.SocketTimeoutException) {
                        continue
                    }

                    if (pkt.msgId == DvripCmd.MONITOR_CLAIM_RSP && !started) {
                        val json = parseDvripJson(pkt.payload)
                        val ret = json?.optInt("Ret", 100) ?: 100
                        if (ret != 100) {
                            onChannelStatus(channel, "NO CH ($ret)", false)
                            break
                        }
                        started = true
                        val ctrl = controlSocket
                        if (ctrl != null && !ctrl.isClosed) {
                            synchronized(ctrlLock) {
                                ctrl.getOutputStream().write(
                                    buildDvripPacket(sessionId, seq.getAndIncrement(), DvripCmd.MONITOR_REQ, JSONObject().apply {
                                        put("Name", "OPMonitor")
                                        put("OPMonitor", JSONObject().apply {
                                            put("Action", "Start")
                                            put("Parameter", JSONObject().apply {
                                                put("Channel", channel)
                                                put("CombinMode", "NONE")
                                                put("StreamType", streamType)
                                                put("TransMode", "TCP")
                                            })
                                        })
                                        put("SessionID", sessionHex)
                                    }),
                                )
                                ctrl.getOutputStream().flush()
                            }
                            onChannelStatus(channel, "LIVE", true)
                        }
                    } else if (pkt.msgId == DvripCmd.MONITOR_DATA) {
                        val frames = extractor.push(pkt.payload, pkt.codecFlag)
                        for (frame in frames) {
                            if (!running.get()) break
                            decoder.feedFrame(frame.data, frame.isKeyFrame, frame.isH265)
                        }
                    }
                }
            } catch (_: Exception) {
                if (running.get()) {
                    onChannelStatus(channel, "OFFLINE", false)
                }
            } finally {
                decoder.release()
                decoders.remove(channel)
                try {
                    media.close()
                } catch (_: Exception) {
                }
                mediaSockets.remove(channel)
            }
        }
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        for (sock in mediaSockets.values) {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
        mediaSockets.clear()

        for (dec in decoders.values) {
            dec.release()
        }
        decoders.clear()

        val ctrl = controlSocket
        controlSocket = null
        if (ctrl != null) {
            try {
                ctrl.close()
            } catch (_: Exception) {
            }
        }
    }
}
