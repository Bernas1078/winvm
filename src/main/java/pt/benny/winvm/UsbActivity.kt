package pt.benny.winvm

import android.app.*
import android.content.*
import android.graphics.Color
import android.hardware.usb.*
import android.os.*
import android.widget.*

/** Ligações ativas: sobrevivem ao fecho do ecrã enquanto a app estiver viva. */
object UsbLinks {
    val active = java.util.concurrent.ConcurrentHashMap<String, UsbRedir>()
    val auto = java.util.concurrent.ConcurrentHashMap<String, Int>() // VID:PID -> VM
    val messages = java.util.concurrent.ConcurrentHashMap<String, String>()
}

class UsbActivity : Activity() {
    private val permission = "pt.benny.winvm.USB"
    private val usb by lazy { getSystemService(USB_SERVICE) as UsbManager }
    private lateinit var box: LinearLayout
    private var vm = 0

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            if (d != null && i.action == UsbManager.ACTION_USB_DEVICE_DETACHED) UsbLinks.active.remove(d.deviceName)?.close()
            if (d != null && i.action != UsbManager.ACTION_USB_DEVICE_DETACHED && usb.hasPermission(d)) UsbLinks.auto[key(d)]?.let { connect(d, it) }
            else if (d != null && i.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && UsbLinks.auto.containsKey(key(d))) ask(d)
            render()
        }
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        vm = intent.getIntExtra("vm", 0)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(Color.rgb(20, 18, 24)); addView(box) })
        val f = IntentFilter(permission).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, RECEIVER_NOT_EXPORTED) else registerReceiver(receiver, f)
        render()
    }

    override fun onDestroy() { super.onDestroy(); unregisterReceiver(receiver) }

    private fun key(d: UsbDevice) = "%04x:%04x".format(d.vendorId, d.productId)

    private fun ask(d: UsbDevice) {
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        usb.requestPermission(d, PendingIntent.getBroadcast(this, d.deviceId, Intent(permission).setPackage(packageName), flags))
    }

    private fun connect(d: UsbDevice, target: Int) {
        if (UsbLinks.active.containsKey(d.deviceName)) return
        // 3 portas USB por máquina
        val used = UsbLinks.active.values.map { it.port }
        val port = (0..2).map { 4540 + target * 4 + it }.firstOrNull { it !in used }
        val c = if (port == null) null else usb.openDevice(d)
        if (port == null || c == null) { UsbLinks.messages[d.deviceName] = "Sem porta livre ou não foi possível abrir"; return }
        val link = UsbRedir(d, c, port) { why ->
            UsbLinks.active.remove(d.deviceName)
            UsbLinks.messages[d.deviceName] = "$why (a máquina está ligada com USB OTG ativo?)"
            runOnUiThread { render() }
        }
        UsbLinks.active[d.deviceName] = link
        UsbLinks.messages.remove(d.deviceName)
        link.start()
    }

    private fun render() {
        box.removeAllViews()
        fun text(s: String) = box.addView(TextView(this).apply { text = s; setTextColor(Color.WHITE); setPadding(0, 24, 0, 0) })
        fun button(s: String, action: () -> Unit) = box.addView(Button(this).apply { text = s; setOnClickListener { action(); render() } })
        text("USB OTG Manager · máquina ${vm + 1}\nNão ligues à VM a pen ou o SD que tem o disco dela!")
        button("Atualizar lista") {}
        if (usb.deviceList.isEmpty()) text("Nenhum dispositivo USB ligado")
        for (d in usb.deviceList.values) {
            val link = UsbLinks.active[d.deviceName]
            val video = (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass in listOf(1, 14) }
            text("${d.manufacturerName ?: "?"} ${d.productName ?: "Dispositivo"}  [${key(d)}]\n" +
                (if (usb.hasPermission(d)) "Autorizado" else "Sem autorização") + " · " +
                (if (link != null) "Ligado à VM" else "Desligado") +
                (if (video) "\nÁudio/vídeo: usa transferências isócronas, ainda não suportadas" else "") +
                (UsbLinks.messages[d.deviceName]?.let { "\n$it" } ?: ""))
            if (link != null) button("Desligar") {
                UsbLinks.auto.remove(key(d)); UsbLinks.active.remove(d.deviceName)?.close()
            } else button("Ligar à VM") {
                UsbLinks.auto[key(d)] = vm
                if (usb.hasPermission(d)) connect(d, vm) else ask(d)
            }
        }
    }
}
