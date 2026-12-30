package com.fnos.iptv.tv.crypto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Base64

/**
 * Kotlin port of the CKeyManager used by the original ysp.php.
 * Pure JVM code on purpose, so it can be parity-tested without Android.
 */
class CKeyManager(private val random: SecureRandom = SecureRandom()) {
    data class Result(val cKey: String, val guid: String, val timestamp: Long)

    private val xorKey = intArrayOf(0x84,0x2E,0xED,0x08,0xF0,0x66,0xE6,0xEA,0x48,0xB4,0xCA,0xA9,0x91,0xED,0x6F,0xF3)
    private val guardXorKey = intArrayOf(0xB3,0xC9,0x53,0xA0,0x69,0x13,0xAD,0x4D)
    private val teaCKey = hexToBytes("59b2f7cf725ef43c34fdd7c123411ed3")
    private val guardTeaKey = hexToBytes("110DBEC10C23E7D2E56A1CAD6914EF1B")

    fun generate(cnlid: String, timestampSeconds: Long = System.currentTimeMillis() / 1000L, guidOverride: String? = null): Result {
        val guid = guidOverride ?: randomHex(32).lowercase()
        val guard = generateCkGuardTime(timestampSeconds, guid)
        val params = PacketParams(
            platform = 4330403,
            timestamp = timestampSeconds,
            sdtfrom = "dcgh",
            vid = cnlid,
            guid = guid,
            appVer = "V8.22.1035.3031",
            randFlag = "_zj1A5Gh6QYcxWjIUGos2w==",
            uuid4 = "57eab0c4-2c58-44c6-8ae9-dd2757525dc5",
            ckGuardTime = guard
        )
        return Result(encryptDataToCKey(buildPacket(params)), guid, timestampSeconds)
    }

    private data class PacketParams(
        val platform: Int,
        val timestamp: Long,
        val sdtfrom: String,
        val vid: String,
        val guid: String,
        val appVer: String,
        val randFlag: String,
        val uuid4: String,
        val ckGuardTime: String
    )

    private fun generateCkGuardTime(timestamp: Long, guid: String): String {
        val body = ByteArrayOutputStream().apply {
            writeU32(timestamp)
            listOf(lastFive(guid), lastFive("null"), lastFive("null"), "-1").forEach { writeSizedString(it) }
        }.toByteArray()
        val plain = ByteArrayOutputStream().apply {
            writeU16(body.size)
            write(body)
        }.toByteArray()
        val checksum = calcSignature(plain)
        val encrypted = oiSymmetryEncrypt2(plain, guardTeaKey)
        val withChecksum = ByteArrayOutputStream().apply {
            write(encrypted)
            writeU32(checksum.toLong())
        }.toByteArray()
        for (i in withChecksum.indices) withChecksum[i] = (withChecksum[i].toInt() xor guardXorKey[i and 7]).toByte()
        return withChecksum.joinToString("") { "%02X".format(it.toInt() and 0xff) }
    }

    private fun lastFive(value: String): String = if (value.length >= 5) value.takeLast(5) else ""

    private fun buildPacket(p: PacketParams): ByteArray {
        val data = ByteArrayOutputStream().apply {
            write(hexToBytes("0000004200000004000004d2"))
            writeU32(p.platform.toLong())
            writeU32(0)
            writeU32(p.timestamp)
            writeSizedString(p.sdtfrom)
            writeSizedString(p.randFlag)
            writeSizedString(p.appVer)
            writeSizedString(p.vid)
            writeSizedString(p.guid)
            writeU32(1)
            writeU32(1)
            writeSizedString("2622783A")
            writeSizedString("nil")
            writeSizedString(p.uuid4)
            writeSizedString("nil")
            writeSizedString("v0.1.000")
            writeSizedString("com.cctv.yangshipin.app.iphone")
            writeSizedString("4330403")
            writeSizedString("ex_json_bus")
            writeSizedString("ex_json_vs")
            writeSizedString(p.ckGuardTime)
        }.toByteArray()

        val buffer = ByteArrayOutputStream().apply {
            writeU16(data.size)
            write(data)
        }.toByteArray()
        val signature = calcSignature(buffer)
        val sig = u32Bytes(signature.toLong())
        System.arraycopy(sig, 0, buffer, 18, 4)
        return buffer
    }

    private fun encryptDataToCKey(data: ByteArray): String {
        val checksum = calcSignature(data)
        val encrypted = oiSymmetryEncrypt2(data, teaCKey)
        val all = ByteArrayOutputStream().apply {
            write(encrypted)
            writeU32(checksum.toLong())
        }.toByteArray()
        for (i in all.indices) all[i] = (all[i].toInt() xor xorKey[i and 0xF]).toByte()
        val standard = Base64.getEncoder().encodeToString(all)
        val custom = standard.replace('+', '_').replace('/', '-').trimEnd('=')
        return "--01$custom"
    }

    private fun calcSignature(buffer: ByteArray): Int {
        var signature = 0L
        for (b in buffer) signature = (0x83L * signature + (b.toInt() and 0xff)) and 0x7fffffffL
        return signature.toInt()
    }

    private fun oiSymmetryEncrypt2(input: ByteArray, key: ByteArray): ByteArray {
        var padLen = (input.size + 1 + 2 + 7) % 8
        if (padLen != 0) padLen = 8 - padLen

        val out = ByteArrayOutputStream()
        val src = IntArray(8)
        src[0] = (random.nextInt(256) and 0xF8) or padLen
        var srcI = 1
        repeat(padLen) { src[srcI++] = random.nextInt(256) }

        var ivPlain = IntArray(8)
        var ivCrypt = IntArray(8)

        fun flush() {
            for (j in 0..7) src[j] = src[j] xor ivCrypt[j]
            val encrypted = teaEncryptECB(ByteArray(8) { src[it].toByte() }, key)
            val temp = IntArray(8) { encrypted[it].toInt() and 0xff }
            for (j in 0..7) temp[j] = temp[j] xor ivPlain[j]
            ivPlain = src.copyOf()
            ivCrypt = temp.copyOf()
            out.write(ByteArray(8) { temp[it].toByte() })
            srcI = 0
        }

        var salt = 0
        while (salt < 2) {
            if (srcI < 8) { src[srcI++] = random.nextInt(256); salt++ }
            if (srcI == 8) flush()
        }

        var index = 0
        while (index < input.size) {
            if (srcI < 8) src[srcI++] = input[index++].toInt() and 0xff
            if (srcI == 8) flush()
        }

        var zeros = 0
        while (zeros < 7) {
            if (srcI < 8) { src[srcI++] = 0; zeros++ }
            if (srcI == 8) flush()
        }

        if (srcI > 0) {
            for (j in srcI..7) src[j] = 0
            flush()
        }
        return out.toByteArray()
    }

    private fun teaEncryptECB(input: ByteArray, key: ByteArray): ByteArray {
        var y = readU32(input, 0)
        var z = readU32(input, 4)
        val k0 = readU32(key, 0); val k1 = readU32(key, 4); val k2 = readU32(key, 8); val k3 = readU32(key, 12)
        var sum = 0L
        val delta = 0x9e3779b9L
        val mask = 0xffffffffL
        repeat(16) {
            sum = (sum + delta) and mask
            val yMix = (((z shl 4) + k0) xor (z + sum) xor ((z ushr 5) + k1))
            y = (y + yMix) and mask
            val zMix = (((y shl 4) + k2) xor (y + sum) xor ((y ushr 5) + k3))
            z = (z + zMix) and mask
        }
        return ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putInt(y.toInt()).putInt(z.toInt()).array()
    }

    private fun readU32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
        ((bytes[offset+1].toLong() and 0xff) shl 16) or
        ((bytes[offset+2].toLong() and 0xff) shl 8) or
        (bytes[offset+3].toLong() and 0xff)

    private fun randomHex(length: Int): String {
        val hex = "0123456789abcdef"
        return buildString(length) { repeat(length) { append(hex[random.nextInt(16)]) } }
    }

    private fun hexToBytes(hex: String): ByteArray = ByteArray(hex.length / 2) { i -> hex.substring(i*2, i*2+2).toInt(16).toByte() }

    private fun u32Bytes(v: Long): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((v and 0xffffffffL).toInt()).array()

    private fun ByteArrayOutputStream.writeU16(v: Int) { write((v ushr 8) and 0xff); write(v and 0xff) }
    private fun ByteArrayOutputStream.writeU32(v: Long) { write(u32Bytes(v)) }
    private fun ByteArrayOutputStream.writeSizedString(v: String) {
        val b = v.toByteArray(Charsets.UTF_8); writeU16(b.size); write(b)
    }
}
