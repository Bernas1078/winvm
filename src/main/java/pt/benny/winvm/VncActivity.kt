package pt.benny.winvm

import android.app.Activity
import android.content.Context
import android.graphics.*
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import java.io.*
import java.net.*
import java.util.concurrent.Executors

/** Cliente RFB mínimo: sem palavra-passe, Raw, CopyRect e mudança de resolução. */
class VncActivity : Activity() {
    private lateinit var screen: Screen
    private lateinit var status: TextView
    private val sender = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null
    @Volatile private var out: DataOutputStream? = null

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        screen = Screen(this)
        status = TextView(this)
        val keys = LinearLayout(this)
        fun key(label: String, action: () -> Unit) = keys.addView(Button(this).apply { text = label; setOnClickListener { action() } })
        key("Teclado") {
            screen.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(screen, 0)
        }
        key("Ajustar") { screen.fit() }
        key("Ligar") { connect() }
        key("Desligar") { socket?.close() }
        key("Esc") { combo(0xff1b) }
        key("Tab") { combo(0xff09) }
        key("Win") { combo(0xffeb) }
        key("Ctrl+Alt+Del") { combo(0xffe3, 0xffe9, 0xffff) }
        key("Shift+F10") { combo(0xffe1, 0xffc7) }
        key("Saltar OOBE") {
            android.app.AlertDialog.Builder(this)
                .setMessage("Abre primeiro o Shift+F10 e espera pela janela preta. Escrever os comandos agora?")
                .setPositiveButton("Escrever") { _, _ -> skipOobe() }.setNegativeButton("Cancelar", null).show()
        }
        key("Alt+Tab") { combo(0xffe9, 0xff09) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; fitsSystemWindows = true; setBackgroundColor(Color.BLACK)
            addView(status)
            addView(screen, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(HorizontalScrollView(context).apply { addView(keys) })
        })
        connect()
    }

    @Suppress("DEPRECATION")
    private fun fullscreen() {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.let {
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            it.hide(WindowInsets.Type.systemBars())
        }
        else window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }

    private fun send(block: DataOutputStream.() -> Unit) {
        sender.execute { try { out?.let { it.block(); it.flush() } } catch (e: IOException) { } }
    }
    private fun keyEvent(sym: Int, down: Boolean) = send { writeByte(4); writeByte(if (down) 1 else 0); writeShort(0); writeInt(sym) }
    fun combo(vararg syms: Int) {
        syms.forEach { keyEvent(it, true) }
        syms.reversed().forEach { keyEvent(it, false) }
    }
    // CORRIGIDO: faltava o "else combo(sym)" (estava dentro de um comentário), por isso nenhuma
    // tecla normal (minúsculas, números, a maior parte da pontuação) era enviada à VM.
    fun type(c: Char) {
        val sym = if (c == '\n') 0xff0d else if (c.code < 256) c.code else 0x01000000 + c.code
        if (c.isUpperCase() || c in "/&") combo(0xffe1, sym) else combo(sym) // no teclado PT pedem Shift
    }
    // devagar, porque a VM perde teclas se forem todas seguidas
    private fun skipOobe() = Thread {
        val lines = listOf("net user Benny /add", "net localgroup Administradores Benny /add",
            "cd oobe", "msoobe && shutdown -r -t 0")
        for (line in lines) {
            for (c in "$line\n") { type(c); Thread.sleep(120) }
            Thread.sleep(8000)
        }
    }.start()

    fun pointer(x: Int, y: Int, mask: Int) = send { writeByte(5); writeByte(mask); writeShort(x); writeShort(y) }

    // Teclado físico (OTG/Bluetooth): envia premir e largar em separado, para os atalhos funcionarem
    private val held = mutableMapOf<Int, Int>()
    private val special = mapOf(
        KeyEvent.KEYCODE_ENTER to 0xff0d, KeyEvent.KEYCODE_NUMPAD_ENTER to 0xff0d, KeyEvent.KEYCODE_DEL to 0xff08,
        KeyEvent.KEYCODE_FORWARD_DEL to 0xffff, KeyEvent.KEYCODE_TAB to 0xff09, KeyEvent.KEYCODE_ESCAPE to 0xff1b,
        KeyEvent.KEYCODE_DPAD_LEFT to 0xff51, KeyEvent.KEYCODE_DPAD_UP to 0xff52, KeyEvent.KEYCODE_DPAD_RIGHT to 0xff53,
        KeyEvent.KEYCODE_DPAD_DOWN to 0xff54, KeyEvent.KEYCODE_MOVE_HOME to 0xff50, KeyEvent.KEYCODE_MOVE_END to 0xff57,
        KeyEvent.KEYCODE_PAGE_UP to 0xff55, KeyEvent.KEYCODE_PAGE_DOWN to 0xff56, KeyEvent.KEYCODE_INSERT to 0xff63,
        KeyEvent.KEYCODE_SHIFT_LEFT to 0xffe1, KeyEvent.KEYCODE_SHIFT_RIGHT to 0xffe2, KeyEvent.KEYCODE_CTRL_LEFT to 0xffe3,
        KeyEvent.KEYCODE_CTRL_RIGHT to 0xffe4, KeyEvent.KEYCODE_ALT_LEFT to 0xffe9, KeyEvent.KEYCODE_ALT_RIGHT to 0xfe03,
        KeyEvent.KEYCODE_META_LEFT to 0xffeb, KeyEvent.KEYCODE_META_RIGHT to 0xffec, KeyEvent.KEYCODE_CAPS_LOCK to 0xffe5)

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // em alguns telemóveis o botão direito do rato chega como "Voltar"
        if (e.keyCode == KeyEvent.KEYCODE_BACK && e.isFromSource(InputDevice.SOURCE_MOUSE)) return true
        if (e.device?.isVirtual != false) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP) {
            val sym = held.remove(e.keyCode) ?: return super.dispatchKeyEvent(e)
            keyEvent(sym, false)
            return true
        }
        var sym = special[e.keyCode]
        if (sym == null && e.keyCode in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12) sym = 0xffbe + e.keyCode - KeyEvent.KEYCODE_F1
        if (sym == null) {
            val ignore = KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_META_MASK
            val u = e.getUnicodeChar(e.metaState and ignore.inv()) and KeyCharacterMap.COMBINING_ACCENT_MASK
            if (u == 0) return super.dispatchKeyEvent(e)
            sym = if (u < 256) u else 0x01000000 + u
        }
        held[e.keyCode] = sym
        keyEvent(sym, true)
        return true
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) fullscreen() // sempre, também depois do teclado ou de mudar de app
        if (!focus) { held.values.forEach { keyEvent(it, false) }; held.clear() }
    }

    private fun say(s: String) = runOnUiThread { status.text = s; status.visibility = if (s == "Ligado") View.GONE else View.VISIBLE }

    private fun connect() {
        socket?.close()
        val s = Socket()
        socket = s
        say("A ligar…")
        Thread {
            try {
                s.connect(InetSocketAddress("127.0.0.1", intent.getIntExtra("port", 5900)), 3000)
                read(s)
            } catch (e: Exception) {
                if (socket === s) { out = null; say("Desligado: ${e.message}") }
            }
        }.start()
    }

    private fun read(s: Socket) {
        val i = DataInputStream(BufferedInputStream(s.getInputStream(), 65536))
        val o = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
        fun skip(n: Int) = i.readFully(ByteArray(n))
        skip(12); o.writeBytes("RFB 003.008\n"); o.flush()
        val types = ByteArray(i.readUnsignedByte()); i.readFully(types)
        if (1.toByte() !in types) throw IOException("o servidor pede autenticação")
        o.writeByte(1); o.flush()
        if (i.readInt() != 0) throw IOException("ligação recusada")
        o.writeByte(1); o.flush()
        var w = i.readUnsignedShort(); var h = i.readUnsignedShort()
        skip(16); skip(i.readInt())
        // pixel de 32 bits, little-endian, RGB
        o.write(byteArrayOf(0, 0, 0, 0, 32, 24, 0, 1, 0, -1, 0, -1, 0, -1, 16, 8, 0, 0, 0, 0))
        o.writeByte(2); o.writeByte(0); o.writeShort(3); o.writeInt(0); o.writeInt(1); o.writeInt(-223)
        var bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        screen.show(bmp)
        fun request(incremental: Int) {
            o.writeByte(3); o.writeByte(incremental); o.writeShort(0); o.writeShort(0); o.writeShort(w); o.writeShort(h); o.flush()
        }
        request(0)
        out = o
        say("Ligado")
        while (true) {
            when (i.readUnsignedByte()) {
                0 -> {
                    skip(1)
                    var resized = false
                    repeat(i.readUnsignedShort()) {
                        val x = i.readUnsignedShort(); val y = i.readUnsignedShort()
                        val rw = i.readUnsignedShort(); val rh = i.readUnsignedShort()
                        when (i.readInt()) {
                            0 -> if (rw > 0 && rh > 0) {
                                val raw = ByteArray(rw * rh * 4); i.readFully(raw)
                                val px = IntArray(rw * rh) { p ->
                                    val b = p * 4
                                    -0x1000000 or (raw[b].toInt() and 255) or ((raw[b + 1].toInt() and 255) shl 8) or ((raw[b + 2].toInt() and 255) shl 16)
                                }
                                bmp.setPixels(px, 0, rw, x, y, rw, rh)
                            }
                            1 -> {
                                val sx = i.readUnsignedShort(); val sy = i.readUnsignedShort()
                                val px = IntArray(rw * rh)
                                bmp.getPixels(px, 0, rw, sx, sy, rw, rh); bmp.setPixels(px, 0, rw, x, y, rw, rh)
                            }
                            -223 -> {
                                w = rw; h = rh; resized = true
                                bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); screen.show(bmp)
                            }
                            else -> throw IOException("codificação desconhecida")
                        }
                    }
                    screen.postInvalidate()
                    // o pedido vai pela mesma fila do teclado, para não misturar bytes
                    val full = if (resized) 0 else 1
                    // no máximo ~15 imagens por segundo, para deixar CPU ao QEMU
                    screen.postDelayed({
                        if (!sender.isShutdown) sender.execute { try { request(full) } catch (e: IOException) { } }
                    }, 66)
                }
                2 -> {}
                3 -> { skip(3); skip(i.readInt()) }
                else -> throw IOException("mensagem desconhecida")
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        socket?.close()
        sender.shutdown()
    }

    /** Toque = clique; toque longo = botão direito; arrastar = arrastar; dois dedos = zoom e mover. */
    inner class Screen(c: Context) : View(c) {
        @Volatile private var bmp: Bitmap? = null
        private val m = Matrix()
        private var two = false
        private var right = false
        private var down = false
        private var sx = 0f
        private var sy = 0f
        private var fx = 0f
        private var fy = 0f
        private val longPress = Runnable { right = true; at(sx, sy, 4); at(sx, sy, 0) }
        private val zoom = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(d: ScaleGestureDetector): Boolean {
                m.postScale(d.scaleFactor, d.scaleFactor, d.focusX, d.focusY); invalidate(); return true
            }
        })

        init { isFocusable = true; isFocusableInTouchMode = true }

        fun show(b: Bitmap) { bmp = b; post { fit() } }
        fun fit() {
            val b = bmp ?: return
            m.setRectToRect(RectF(0f, 0f, b.width.toFloat(), b.height.toFloat()), RectF(0f, 0f, width.toFloat(), height.toFloat()), Matrix.ScaleToFit.CENTER)
            invalidate()
        }
        // o teclado só muda a altura: mantém o zoom
        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (w != ow) fit() }
        override fun onDraw(c: Canvas) { bmp?.let { c.drawBitmap(it, m, null) } }

        private fun at(x: Float, y: Float, mask: Int) {
            val b = bmp ?: return
            val inv = Matrix()
            m.invert(inv)
            val p = floatArrayOf(x, y)
            inv.mapPoints(p)
            pointer(p[0].toInt().coerceIn(0, b.width - 1), p[1].toInt().coerceIn(0, b.height - 1), mask)
        }

        // Rato físico: posição, três botões e roda
        private fun mouse(e: MotionEvent): Boolean {
            var mask = 0
            if (e.buttonState and MotionEvent.BUTTON_PRIMARY != 0) mask = mask or 1
            if (e.buttonState and MotionEvent.BUTTON_TERTIARY != 0) mask = mask or 2
            if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) mask = mask or 4
            if (mask == 0 && (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_MOVE)) mask = 1
            if (e.actionMasked == MotionEvent.ACTION_SCROLL) {
                val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (v != 0f) { at(e.x, e.y, if (v > 0) 8 else 16); at(e.x, e.y, 0) }
            } else at(e.x, e.y, mask)
            return true
        }

        override fun onGenericMotionEvent(e: MotionEvent) =
            if (e.isFromSource(InputDevice.SOURCE_MOUSE)) mouse(e) else super.onGenericMotionEvent(e)

        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.isFromSource(InputDevice.SOURCE_MOUSE)) { requestFocus(); return mouse(e) }
            zoom.onTouchEvent(e)
            if (e.pointerCount > 1) {
                removeCallbacks(longPress)
                if (down) { down = false; at(sx, sy, 0) }
                val x = (e.getX(0) + e.getX(1)) / 2
                val y = (e.getY(0) + e.getY(1)) / 2
                if (two && e.actionMasked == MotionEvent.ACTION_MOVE) { m.postTranslate(x - fx, y - fy); invalidate() }
                two = e.actionMasked != MotionEvent.ACTION_POINTER_UP
                fx = x; fy = y
                right = true // ignora o dedo que sobrar
                return true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.x; sy = e.y; two = false; right = false; down = false; postDelayed(longPress, 500) }
                MotionEvent.ACTION_MOVE -> if (!right) {
                    if (!down && Math.hypot((e.x - sx).toDouble(), (e.y - sy).toDouble()) > 24) { removeCallbacks(longPress); down = true; at(sx, sy, 1) }
                    if (down) at(e.x, e.y, 1)
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPress)
                    if (!right) { if (!down) at(sx, sy, 1); at(e.x, e.y, 0) }
                    down = false
                }
                MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
            }
            return true
        }

        override fun onCheckIsTextEditor() = true
        override fun onCreateInputConnection(info: EditorInfo): InputConnection {
            info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            info.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            return object : BaseInputConnection(this, false) {
                override fun commitText(text: CharSequence, position: Int): Boolean { text.forEach { type(it) }; return true }
                override fun deleteSurroundingText(before: Int, after: Int): Boolean { repeat(before) { combo(0xff08) }; return true }
            }
        }
        override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
            val sym = when (code) {
                KeyEvent.KEYCODE_DEL -> 0xff08
                KeyEvent.KEYCODE_ENTER -> 0xff0d
                KeyEvent.KEYCODE_BACK -> return false
                else -> { val u = e.unicodeChar; if (u == 0) return false; type(u.toChar()); return true }
            }
            combo(sym)
            return true
        }
    }
}
