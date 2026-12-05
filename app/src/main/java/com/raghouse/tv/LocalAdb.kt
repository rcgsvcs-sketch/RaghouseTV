package com.raghouse.tv

import android.content.Context
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher

/**
 * A tiny ADB client that talks to the TV's own debugging port (USB debugging must be on).
 * It lets Rag House run a few one-time commands, like turning off Google TV's home screen,
 * without a computer. The TV asks "Allow USB debugging?" the first time.
 */
class LocalAdb(private val ctx: Context) {
    class Problem(msg: String) : Exception(msg)

    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    private var maxData = 4096
    private var nextId = 1

    /** Connects, runs each command in order and returns their combined output. */
    fun run(commands: List<String>, onWaitingForApproval: () -> Unit): String {
        connect(onWaitingForApproval)
        try {
            val out = StringBuilder()
            for (c in commands) out.append(shell(c)).append('\n')
            return out.toString()
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    // ---------------- connection and sign-in ----------------

    private fun connect(onWaitingForApproval: () -> Unit) {
        val hosts = listOfNotNull("127.0.0.1", Prefs.localIp())
        var last: Exception? = null
        for (h in hosts.distinct()) {
            try {
                socket = Socket().apply { connect(InetSocketAddress(h, 5555), 3000) }
                break
            } catch (e: Exception) {
                last = e
            }
        }
        if (!::socket.isInitialized || !socket.isConnected) {
            throw Problem("Couldn't reach the TV's debugging port. Make sure USB debugging is on in Developer options. (${last?.javaClass?.simpleName ?: "no answer"})")
        }
        socket.soTimeout = 10_000
        input = DataInputStream(socket.getInputStream())
        output = socket.getOutputStream()

        send(CNXN, VERSION, MAX_PAYLOAD, "host::raghouse\u0000".toByteArray())
        val keys = keyPair()
        var sentSignature = false
        while (true) {
            val m = read()
            when (m.cmd) {
                CNXN -> {
                    maxData = minOf(m.arg1, MAX_PAYLOAD).coerceAtLeast(1024)
                    return
                }
                AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw Problem("The TV answered in a way Rag House doesn't understand.")
                    if (!sentSignature) {
                        send(AUTH, AUTH_SIGNATURE, 0, sign(keys, m.data))
                        sentSignature = true
                    } else {
                        // This key isn't trusted yet: send it, and the TV shows "Allow USB debugging?"
                        send(AUTH, AUTH_RSAPUBLICKEY, 0, adbPublicKey(keys.public as RSAPublicKey))
                        onWaitingForApproval()
                        socket.soTimeout = 90_000
                        val ok = try { read() } catch (_: Exception) {
                            throw Problem("The TV didn't allow it. Press OK on \"Allow USB debugging?\" when it appears, then try again.")
                        }
                        socket.soTimeout = 10_000
                        if (ok.cmd == CNXN) {
                            maxData = minOf(ok.arg1, MAX_PAYLOAD).coerceAtLeast(1024)
                            return
                        }
                        throw Problem("The TV didn't allow it. Press OK on \"Allow USB debugging?\" when it appears, then try again.")
                    }
                }
                else -> {}
            }
        }
    }

    private fun shell(command: String): String {
        val localId = nextId++
        send(OPEN, localId, 0, "shell:$command\u0000".toByteArray())
        val out = ByteArrayOutputStream()
        socket.soTimeout = 30_000
        while (true) {
            val m = read()
            when (m.cmd) {
                OKAY -> {}
                WRTE -> {
                    out.write(m.data)
                    send(OKAY, localId, m.arg0, ByteArray(0))
                }
                CLSE -> {
                    send(CLSE, localId, m.arg0, ByteArray(0))
                    return out.toString("UTF-8").trim()
                }
                else -> {}
            }
        }
    }

    // ---------------- messages ----------------

    private class Msg(val cmd: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(cmd: Int, arg0: Int, arg1: Int, data: ByteArray) {
        val b = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
        var sum = 0
        for (x in data) sum += (x.toInt() and 0xff)
        b.putInt(cmd).putInt(arg0).putInt(arg1).putInt(data.size).putInt(sum).putInt(cmd xor -1)
        b.put(data)
        output.write(b.array())
        output.flush()
    }

    private fun read(): Msg {
        val h = ByteArray(24)
        input.readFully(h)
        val b = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = b.int
        val a0 = b.int
        val a1 = b.int
        val len = b.int
        b.int // checksum
        val magic = b.int
        if (magic != (cmd xor -1) || len < 0 || len > 1024 * 1024) throw Problem("The TV sent something unexpected.")
        val data = ByteArray(len)
        input.readFully(data)
        return Msg(cmd, a0, a1, data)
    }

    // ---------------- keys ----------------

    private fun keyPair(): KeyPair {
        val dir = File(ctx.filesDir, "adb").apply { mkdirs() }
        val pub = File(dir, "key.pub")
        val priv = File(dir, "key")
        val kf = KeyFactory.getInstance("RSA")
        if (pub.exists() && priv.exists()) {
            try {
                return KeyPair(
                    kf.generatePublic(X509EncodedKeySpec(pub.readBytes())),
                    kf.generatePrivate(PKCS8EncodedKeySpec(priv.readBytes()))
                )
            } catch (_: Exception) {}
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        pub.writeBytes(kp.public.encoded)
        priv.writeBytes(kp.private.encoded)
        return kp
    }

    /** PKCS#1 v1.5 signature of the TV's 20-byte token, the way adbd checks it. */
    private fun sign(kp: KeyPair, token: ByteArray): ByteArray {
        val c = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        c.init(Cipher.ENCRYPT_MODE, kp.private)
        return c.doFinal(SHA1_PREFIX + token)
    }

    /** The public key in Android's own format, base64 encoded, the way adbd stores it. */
    private fun adbPublicKey(k: RSAPublicKey): ByteArray {
        val words = 64 // 2048 bits
        val n = k.modulus
        val r32 = BigInteger.ONE.shiftLeft(32)
        val n0inv = r32.subtract(n.mod(r32).modInverse(r32)).toLong().toInt()
        val rr = BigInteger.ONE.shiftLeft(words * 32 * 2).mod(n)
        val b = ByteBuffer.allocate(4 + 4 + words * 4 + words * 4 + 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(words)
        b.putInt(n0inv)
        b.put(littleEndian(n, words * 4))
        b.put(littleEndian(rr, words * 4))
        b.putInt(k.publicExponent.toInt())
        val text = Base64.encodeToString(b.array(), Base64.NO_WRAP) + " raghouse@tv\u0000"
        return text.toByteArray()
    }

    private fun littleEndian(v: BigInteger, size: Int): ByteArray {
        val big = v.toByteArray() // big-endian, maybe with a leading 0
        val out = ByteArray(size)
        for (i in 0 until minOf(size, big.size)) out[i] = big[big.size - 1 - i]
        return out
    }

    companion object {
        private const val CNXN = 0x4e584e43
        private const val AUTH = 0x48545541
        private const val OPEN = 0x4e45504f
        private const val OKAY = 0x59414b4f
        private const val CLSE = 0x45534c43
        private const val WRTE = 0x45545257
        private const val VERSION = 0x01000000
        private const val MAX_PAYLOAD = 4096
        private const val AUTH_TOKEN = 1
        private const val AUTH_SIGNATURE = 2
        private const val AUTH_RSAPUBLICKEY = 3
        private val SHA1_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )
    }
}
