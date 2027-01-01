package pt.benny.winvm

import android.hardware.usb.*
import java.io.*
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.*

/** Lado "host" do protocolo usbredir: um dispositivo Android ligado a uma porta usb-redir do QEMU. */
class UsbRedir(private val dev: UsbDevice, private val conn: UsbDeviceConnection, val port: Int,
               private val closed: (String) -> Unit) {
    @Volatile private var alive = true
    private val socket = Socket()
    private lateinit var out: OutputStream
    private val queues = ConcurrentHashMap<Int, ExecutorService>()
    private val cancelled = ConcurrentHashMap.newKeySet<Long>()
    private val receiving = ConcurrentHashMap.newKeySet<Int>()
    private val alts = HashMap<Int, Int>()
    private var config = dev.getConfiguration(0)

    fun start() = Thread {
        var reason = "Desligado"
        try {
            socket.connect(InetSocketAddress("127.0.0.1", port), 2000)
            out = socket.getOutputStream()
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            // capacidades exigidas pelo xHCI: pacote máximo, ids de 64 bits, bulk de 32 bits
            val hello = le(68).put("WinVM 1".toByteArray()); hello.position(64); hello.putInt(0x70)
            synchronized(this) { out.write(le(12).putInt(0).putInt(68).putInt(0).array()); out.write(hello.array()) }
            var wide = false
            while (alive) {
                val h = read(input, if (wide) 16 else 12)
                val type = h.int
                val len = h.int
                val id = if (wide) h.long else h.int.toLong()
                if (len < 0 || len > 1 shl 22) throw IOException("mensagem inválida")
                val body = read(input, len)
                if (type == 0) { wide = true; announce() } else handle(type, id, body)
            }
        } catch (e: Exception) {
            reason = e.message ?: "erro"
        }
        if (alive) { close(); closed(reason) }
    }.start()

    fun close() {
        alive = false
        receiving.clear()
        queues.values.forEach { it.shutdownNow() }
        try { socket.close() } catch (e: IOException) { }
        conn.close()
    }

    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    private fun read(i: DataInputStream, n: Int) = le(n).also { i.readFully(it.array()) }

    @Synchronized
    private fun send(type: Int, id: Long, head: ByteBuffer, data: ByteArray = ByteArray(0), n: Int = data.size) {
        if (!alive) return
        try {
            out.write(le(16).putInt(type).putInt(head.capacity() + n).putLong(id).array())
            out.write(head.array())
            out.write(data, 0, n)
        } catch (e: IOException) { }
    }

    private fun interfaces() = (0 until config.interfaceCount).map { config.getInterface(it) }
        .filter { it.alternateSetting == (alts[it.id] ?: 0) }

    private fun announce() {
        interfaces().forEach { conn.claimInterface(it, true) }
        sendEndpoints()
        val max = interfaces().flatMap { f -> (0 until f.endpointCount).map { f.getEndpoint(it).maxPacketSize } }.maxOrNull() ?: 64
        val speed = if (max >= 1024) 3 else if (max >= 512) 2 else 1
        send(1, 0, le(8).put(speed.toByte()).put(dev.deviceClass.toByte()).put(dev.deviceSubclass.toByte())
            .put(dev.deviceProtocol.toByte()).putShort(dev.vendorId.toShort()).putShort(dev.productId.toShort()))
    }

    private fun sendEndpoints() {
        val ep = le(160)
        for (i in 0 until 32) ep.put(i, if (i == 0 || i == 16) 0 else -1)
        ep.putShort(96, 64); ep.putShort(96 + 32, 64)
        val info = le(132)
        interfaces().forEachIndexed { n, f ->
            info.put(4 + n, f.id.toByte()).put(36 + n, f.interfaceClass.toByte())
                .put(68 + n, f.interfaceSubclass.toByte()).put(100 + n, f.interfaceProtocol.toByte())
            for (k in 0 until f.endpointCount) {
                val e = f.getEndpoint(k)
                val i = ((e.address and 0x80) shr 3) or (e.address and 15)
                ep.put(i, e.type.toByte()).put(32 + i, e.interval.toByte()).put(64 + i, f.id.toByte())
                ep.putShort(96 + i * 2, e.maxPacketSize.toShort())
            }
        }
        info.putInt(0, interfaces().size)
        send(5, 0, ep)
        send(4, 0, info)
    }

    private fun endpoint(address: Int) = interfaces().flatMap { f -> (0 until f.endpointCount).map { f.getEndpoint(it) } }
        .firstOrNull { it.address == address }

    private fun queue(address: Int) = queues.getOrPut(address) { Executors.newSingleThreadExecutor() }

    private fun halted(address: Int): Boolean {
        val s = ByteArray(2)
        return conn.controlTransfer(0x82, 0, 0, address, s, 2, 200) == 2 && s[0].toInt() and 1 == 1
    }

    private fun handle(type: Int, id: Long, b: ByteBuffer) {
        fun u8(i: Int) = b.get(i).toInt() and 255
        fun u16(i: Int) = b.getShort(i).toInt() and 65535
        fun pair(a: Int, c: Int) = le(2).put(a.toByte()).put(c.toByte())
        when (type) {
            3 -> {} // reset: o Android não o expõe
            6 -> {
                val c = (0 until dev.configurationCount).map { dev.getConfiguration(it) }.firstOrNull { it.id == u8(0) }
                val ok = c != null && conn.setConfiguration(c)
                if (ok) { config = c!!; alts.clear(); interfaces().forEach { conn.claimInterface(it, true) }; sendEndpoints() }
                send(8, id, pair(if (ok) 0 else 3, config.id))
            }
            7 -> send(8, id, pair(0, config.id))
            9 -> {
                val f = (0 until config.interfaceCount).map { config.getInterface(it) }
                    .firstOrNull { it.id == u8(0) && it.alternateSetting == u8(1) }
                val ok = f != null && conn.claimInterface(f, true) && conn.setInterface(f)
                if (ok) { alts[u8(0)] = u8(1); sendEndpoints() }
                send(11, id, le(3).put(if (ok) 0 else 3).put(b.get(0)).put(b.get(1)))
            }
            10 -> send(11, id, le(3).put(0).put(b.get(0)).put((alts[u8(0)] ?: 0).toByte()))
            12, 13 -> send(14, id, pair(2, u8(0))) // isócronas: não suportadas pela API Java
            15 -> {
                val a = u8(0)
                val e = endpoint(a)
                send(17, id, pair(if (e == null) 2 else 0, a))
                if (e != null && receiving.add(a)) queue(a).execute {
                    val buf = ByteArray(e.maxPacketSize)
                    var seq = 0L
                    while (alive && a in receiving) {
                        val n = conn.bulkTransfer(e, buf, buf.size, 100)
                        if (n >= 0) send(103, seq++, le(4).put(a.toByte()).put(0).putShort(n.toShort()), buf, n)
                    }
                }
            }
            16 -> { receiving.remove(u8(0)); send(17, id, pair(0, u8(0))) }
            21 -> cancelled.add(id)
            100 -> {
                val len = u16(8)
                val input = u8(2) and 0x80 != 0
                val data = if (input) ByteArray(len) else b.array().copyOfRange(10, b.capacity())
                queue(0).execute {
                    val n = conn.controlTransfer(u8(2), u8(1), u16(4), u16(6), data, data.size, 3000)
                    val head = le(10).put(b.array(), 0, 10)
                    head.put(3, if (n < 0) 4 else 0).putShort(8, maxOf(n, 0).toShort())
                    send(100, id, head, data, if (input) maxOf(n, 0) else 0)
                }
            }
            101 -> bulk(id, u8(0), u16(2) or (u16(8) shl 16), b)
            103 -> {
                val a = u8(0)
                val data = b.array().copyOfRange(4, b.capacity())
                queue(a).execute {
                    val n = endpoint(a)?.let { conn.bulkTransfer(it, data, data.size, 1000) } ?: -1
                    send(103, id, le(4).put(a.toByte()).put(if (n < 0) 3 else 0).putShort(maxOf(n, 0).toShort()))
                }
            }
        }
    }

    private fun bulk(id: Long, a: Int, len: Int, b: ByteBuffer) {
        val input = a and 0x80 != 0
        val data = if (input) ByteArray(len) else b.array().copyOfRange(10, b.capacity())
        queue(a).execute {
            val e = endpoint(a)
            var done = 0
            var status = if (e == null) 2 else 0
            var waits = 0
            while (e != null && alive && status == 0) {
                if (cancelled.remove(id)) { status = 1; break }
                val chunk = minOf(data.size - done, 16384)
                val n = conn.bulkTransfer(e, data, done, chunk, if (input) 250 else 5000)
                if (n >= 0) {
                    done += n
                    if (done >= data.size || (input && n < chunk)) break
                } else if (!input) status = 3
                else if (done > 0) break
                else if (++waits % 4 == 0 && halted(a)) status = 4
            }
            val head = le(10).put(a.toByte()).put(status.toByte()).putShort(done.toShort()).putInt(b.getInt(4)).putShort((done shr 16).toShort())
            send(101, id, head, data, if (input) done else 0)
        }
    }
}
