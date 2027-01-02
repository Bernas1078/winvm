package pt.benny.winvm

import android.app.*
import android.content.*
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.*
import android.text.InputType
import android.widget.*
import org.json.*
import java.net.*

class MainActivity : Activity() {
    private val perm = "com.termux.permission.RUN_COMMAND"
    private val prefs by lazy { getSharedPreferences("vm", MODE_PRIVATE) }
    private lateinit var box: LinearLayout
    private var vms = JSONArray()
    private var tab = 0
    private var editing: JSONObject? = null
    private val state = mutableMapOf<Int, String>()
    private val since = mutableMapOf<Int, Long>()
    private val launched = mutableMapOf<Int, Long>()
    private val labels = mutableMapOf<Int, TextView>()
    private val targets = mutableMapOf<Int, EditText>()
    @Volatile private var polling = false
    @Volatile private var pollRound = 0

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; setBackgroundColor(Color.rgb(20, 18, 24)); addView(box) })
        vms = JSONArray(prefs.getString("vms", "[]"))
        if (vms.length() == 0) {
            val v = newVm(0)
            // migra a configuração da v0.1
            for (k in listOf("disk", "iso", "size", "ram", "cpu", "ramfile")) prefs.getString(k, null)?.let { v.put(k, it) }
            for (k in listOf("virt", "multi", "skip")) if (prefs.contains(k)) v.put(k, prefs.getBoolean(k, false))
            vms.put(v)
            save()
        }
        render()
        if (saved == null) Updater.check(this, true)
    }

    private fun newVm(id: Int) = JSONObject().put("id", id).put("name", "Windows ${id + 1}")
        .put("disk", "/storage/emulated/0/VM/win$id.qcow2").put("size", "40").put("ram", "2048")
        .put("cpu", "4").put("skip", true).put("ramfile", "/data/data/com.termux/files/home/ram$id.bin")

    private fun all() = (0 until vms.length()).map { vms.getJSONObject(it) }
    private fun nextId() = (0..99).first { n -> all().none { it.getInt("id") == n } }
    private fun save() = prefs.edit().putString("vms", vms.toString()).apply()

    private fun render() {
        box.removeAllViews(); labels.clear(); targets.clear()
        val vm = editing
        if (vm != null) return editor(vm)
        val tabs = row(box)
        button(if (tab == 0) "● Máquinas" else "Máquinas", tabs) { tab = 0; render() }
        button(if (tab == 1) "● Sistema" else "Sistema", tabs) { tab = 1; render() }
        if (tab == 1) return system()
        for (v in all()) {
            val id = v.getInt("id")
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 24, 24, 24)
                background = GradientDrawable().apply { setColor(Color.rgb(43, 41, 48)); cornerRadius = 40f }
            }
            box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 24 })
            text(v.getString("name") + "  ·  " + v.optString("ram") + " MB", card).textSize = 18f
            labels[id] = text("", card)
            val a = row(card)
            button("Iniciar", a) { start(v) }
            button("Ecrã", a) { startActivity(Intent(this, VncActivity::class.java).putExtra("port", 5900 + id)) }
            button("Editar", a) { editing = v; render() }
            if (v.optBoolean("usb")) button("USB OTG Manager", card) { startActivity(Intent(this, UsbActivity::class.java).putExtra("vm", id)) }
            val b = row(card)
            button("Desligar", b) { qmp(id, "system_powerdown") }
            button("Reiniciar", b) { confirm("Reiniciar à força?") { qmp(id, "system_reset") } }
            button("Forçar", b) { confirm("Parar já? Podes perder dados.") { qmp(id, "quit") } }
        }
        button("+ Nova máquina") { vms.put(newVm(nextId())); save(); render() }
        show()
    }

    private fun editor(v: JSONObject) {
        val edits = mutableMapOf<String, EditText>()
        val checks = mutableMapOf<String, CheckBox>()
        fun field(k: String, label: String, number: Boolean = false): EditText {
            text(label, box)
            val e = EditText(this).apply {
                setTextColor(Color.WHITE); setText(v.optString(k))
                inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            }
            box.addView(e); edits[k] = e
            return e
        }
        fun check(k: String, label: String) = CheckBox(this).apply {
            text = label; setTextColor(Color.WHITE); isChecked = v.optBoolean(k); box.addView(this); checks[k] = this
        }
        fun store() {
            if (edits["disk"]?.text.toString().trim() != v.optString("disk")) v.remove("src")
            edits.forEach { (k, e) -> v.put(k, e.text.toString().trim()) }
            checks.forEach { (k, c) -> v.put(k, c.isChecked) }
            save()
        }
        field("name", "Nome")
        val disk = field("disk", "Disco principal (.qcow2, .raw ou .img)")
        picker("Escolher disco", disk, 10, Intent.ACTION_OPEN_DOCUMENT)
        picker("Criar disco novo", disk, 11, Intent.ACTION_CREATE_DOCUMENT)
        field("size", "Tamanho de um disco novo (GB)", true)
        val disk2 = field("disk2", "Segundo disco (vazio = nenhum; criado se não existir)")
        picker("Escolher 2.º disco", disk2, 13, Intent.ACTION_OPEN_DOCUMENT)
        val iso = field("iso", "ISO (vazio se já instalado)")
        picker("Escolher ISO", iso, 12, Intent.ACTION_OPEN_DOCUMENT)
        check("vdisk", "Disco VirtIO (instala primeiro o driver!)")
        check("vnet", "Rede VirtIO (precisa do driver NetKVM)")
        check("fast", "Cache de disco agressiva (rápida; risco de corromper se o QEMU fechar)")
        val drivers = field("drivers", "ISO dos drivers virtio-win (vazio = nenhum)")
        picker("Escolher ISO de drivers", drivers, 14, Intent.ACTION_OPEN_DOCUMENT)
        button("Usar drivers incluídos na app") { bundledDrivers()?.let { drivers.setText(it) } }
        field("ram", "RAM (MB)", true)
        field("cpu", "CPUs (só com multi-thread)", true)
        check("multi", "TCG multi-thread (pode crashar)")
        check("virt", "RAM virtual (ficheiro)")
        field("ramfile", "Ficheiro da RAM")
        check("usb", "USB OTG (precisa do QEMU com USB, ver Sistema)")
        check("auto", "Instalação 100% automática (APAGA o disco principal; só disco novo)")
        field("key", "A tua chave de produto (opcional)")
        val xml = field("xml", "autounattend.xml próprio (vazio = o da app)")
        picker("Escolher autounattend.xml", xml, 15, Intent.ACTION_OPEN_DOCUMENT)
        button("Usar o predefinido") { xml.setText("") }
        val cmd = field("cmd", "winvm.cmd próprio (vazio = o da app)")
        picker("Escolher winvm.cmd", cmd, 16, Intent.ACTION_OPEN_DOCUMENT)
        val extras = field("extras", "Pasta com ficheiros extra, ou um .iso já pronto")
        picker("Escolher pasta", extras, 17, Intent.ACTION_OPEN_DOCUMENT_TREE)
        picker("Escolher ISO pronto", extras, 18, Intent.ACTION_OPEN_DOCUMENT)
        button("Sem extras") { extras.setText(""); cmd.setText("") }
        check("skip", "Saltar configuração inicial do Windows")
        field("extra", "Argumentos QEMU extra (avançado, separados por espaços)")
        button("Guardar") { store(); editing = null; render() }
        button("Duplicar") {
            if (state[v.getInt("id")] == "Ligada") return@button toast("Desliga a máquina antes de duplicar")
            store()
            val id = nextId()
            val c = JSONObject(v.toString()).put("id", id).put("name", v.getString("name") + " (cópia)")
                .put("src", v.getString("disk")).put("disk", v.getString("disk").substringBeforeLast('.') + "-$id.qcow2")
                .put("disk2", "").put("ramfile", "/data/data/com.termux/files/home/ram$id.bin")
            if (v.getString("disk").substringAfterLast('.') != "qcow2") c.put("disk", v.getString("disk") + "-$id.raw")
            vms.put(c); save(); editing = null; render()
        }
        button("Eliminar máquina") {
            if (state[v.getInt("id")] == "Ligada") toast("Desliga a máquina primeiro")
            else confirm("Eliminar esta máquina? Os discos ficam guardados.") {
                vms.remove(all().indexOf(v)); save(); editing = null; render()
            }
        }
    }

    // copia assets/virtio.iso para Transferências, onde o Termux o consegue ler
    private fun bundledDrivers(): String? {
        if (Build.VERSION.SDK_INT < 29) { toast("Precisa de Android 10 ou superior"); return null }
        val dir = "/storage/emulated/0/Download/WinVM"
        if (java.io.File("$dir/virtio.iso").exists()) return "$dir/virtio.iso"
        return try {
            assets.open("virtio.iso").use { input ->
                val values = ContentValues().apply {
                    put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "virtio.iso")
                    put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
                    put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, "Download/WinVM")
                }
                val uri = contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                contentResolver.openOutputStream(uri)!!.use { input.copyTo(it) }
                val name = contentResolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!
                    .use { it.moveToFirst(); it.getString(0) }
                "$dir/$name"
            }
        } catch (e: Exception) {
            toast("Sem drivers nesta compilação: ${e.message}")
            null
        }
    }

    private fun system() {
        val m = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(m)
        val fs = StatFs(Environment.getExternalStorageDirectory().path)
        text("RAM livre: ${m.availMem shr 20} de ${m.totalMem shr 20} MB\nEspaço livre interno: ${fs.availableBytes shr 30} GB\nNúcleos: ${Runtime.getRuntime().availableProcessors()}", box)
        button("Instalar QEMU no Termux") { run("pkg update -y && pkg install -y qemu-system-x86-64-headless qemu-utils") }
        button("Instalar QEMU com USB") { run("pkg install -y x11-repo && pkg update -y && pkg install -y qemu-system-x86-64 qemu-utils && qemu-system-x86_64 -device help | grep usb-redir") }
        button("Atualizar valores") { render() }
        button("Procurar versão nova") { Updater.check(this, false) }
    }

    private fun start(v: JSONObject) {
        val id = v.getInt("id")
        val mb = v.optString("ram").toIntOrNull()
        val n = v.optString("cpu").toIntOrNull()
        val gb = v.optString("size").toIntOrNull()
        val d = v.optString("disk")
        if (mb == null || mb < 512 || n == null || n !in 1..16 || gb == null || gb < 1 || d.isEmpty()) return toast("Verifica RAM, CPUs, tamanho e disco")
        if (state[id] == "Ligada" || state[id] == "A iniciar") return toast("Já está a correr")
        val m = ActivityManager.MemoryInfo()
        (getSystemService(ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(m)
        if (mb > (m.totalMem shr 20) * 6 / 10) confirm("$mb MB é muito para este telemóvel. O Android pode fechar o Termux. Continuar?") { launch(v, mb, n, gb, d) }
        else launch(v, mb, n, gb, d)
    }

    private fun format(path: String) = if (path.endsWith(".raw") || path.endsWith(".img")) "raw" else "qcow2"

    private fun launch(v: JSONObject, mb: Int, n: Int, gb: Int, d: String) {
        val id = v.getInt("id")
        val auto = v.optBoolean("auto")
        if (auto) {
            if (v.optString("iso").isEmpty()) return toast("A instalação automática precisa do ISO do Windows")
            val drivers = bundledDrivers() ?: return
            v.put("drivers", drivers).put("vdisk", true).put("vnet", true)
        }
        val args = mutableListOf("qemu-system-x86_64")
        fun add(vararg a: String) { args.addAll(a) }
        if (v.optBoolean("virt")) add("-M", "q35,memory-backend=ram0", "-object",
            "memory-backend-file,id=ram0,size=${mb}M,share=on,mem-path=" + opt(v.optString("ramfile")))
        else add("-M", "q35")
        val multi = v.optBoolean("multi")
        add("-m", "${mb}M", "-cpu", "max", "-smp", if (multi) "$n" else "1")
        add("-accel", "tcg,tb-size=512,thread=" + if (multi) "multi" else "single")
        var prep = ""
        for (p in listOf(d, if (auto) "" else v.optString("disk2")).filter { it.isNotEmpty() }) {
            val cache = if (v.optBoolean("fast")) ",cache=unsafe" else ""
            if (p == d && v.optBoolean("vdisk")) {
                add("-object", "iothread,id=io1", "-drive", "if=none,id=d0,format=${format(p)}$cache,file=" + opt(p))
                add("-device", "virtio-blk-pci,drive=d0,iothread=io1" + if (v.optString("iso").isEmpty()) ",bootindex=0" else "")
            } else add("-drive", "format=${format(p)}$cache,file=" + opt(p))
            val src = if (p == d) v.optString("src") else ""
            val make = if (src.isEmpty()) "qemu-img create -f ${format(p)} ${sh(p)} ${gb}G" else "cp ${sh(src)} ${sh(p)}"
            prep += "mkdir -p ${sh(p.substringBeforeLast('/', "."))} && { [ -s ${sh(p)} ] || $make; } && "
        }
        val iso = v.optString("iso")
        if (iso.isNotEmpty()) add("-cdrom", iso, "-boot", "order=cd,once=d")
        val drivers = v.optString("drivers")
        if (drivers.isNotEmpty()) {
            add("-drive", "media=cdrom,index=3,readonly=on,file=" + opt(drivers))
            if (!v.optBoolean("vdisk")) {
                // disco vazio só para o Windows reconhecer o controlador e instalar o driver
                val dummy = "/data/data/com.termux/files/home/virtio-dummy$id.qcow2"
                prep += "{ [ -s $dummy ] || qemu-img create -f qcow2 $dummy 1G; } && "
                add("-drive", "if=none,id=dummy,format=qcow2,file=$dummy", "-device", "virtio-blk-pci,drive=dummy")
            }
        }
        add("-nic", "user,model=" + if (v.optBoolean("vnet")) "virtio-net-pci" else "e1000", "-device", "qemu-xhci", "-device", "usb-tablet", "-k", "pt")
        if (v.optBoolean("skip") || auto) {
            val (commands, setup) = setupIso(v, auto)
            prep = commands + prep
            add("-drive", "media=cdrom,index=4,readonly=on,file=" + opt(setup))
        }
        if (v.optBoolean("usb")) for (k in 0..2) add("-chardev", "socket,id=usbr$k,host=127.0.0.1,port=${4540 + id * 4 + k},server=on,wait=off", "-device", "usb-redir,chardev=usbr$k")
        add("-rtc", "base=localtime", "-vnc", "127.0.0.1:$id", "-qmp", "tcp:127.0.0.1:${4440 + id},server=on,wait=off")
        args.addAll(v.optString("extra").split(" ").filter { it.isNotEmpty() })
        if (run(prep + "termux-wake-lock && " + args.joinToString(" ") { sh(it) } + "; echo \"QEMU terminou: $?\"; pgrep -f '^qemu-system' >/dev/null || termux-wake-unlock")) {
            v.put("auto", false); save() // só uma vez, para nunca apagar o disco por engano
            launched[id] = SystemClock.elapsedRealtime(); state[id] = "A iniciar"; show()
        }
    }

    // QMP: controla a VM sem criar processos no Termux
    private fun talk(id: Int, command: String): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", 4440 + id), 700); s.soTimeout = 1500
            val input = s.getInputStream().bufferedReader()
            input.readLine()
            for (c in listOf("qmp_capabilities", command)) {
                s.getOutputStream().write("{\"execute\":\"$c\"}\n".toByteArray())
                input.readLine()
            }
            true
        }
    } catch (e: Exception) { false }

    private fun qmp(id: Int, command: String) {
        Thread { if (!talk(id, command)) runOnUiThread { toast("A máquina não responde") } }.start()
    }

    override fun onResume() {
        super.onResume()
        polling = true
        val round = ++pollRound
        Thread {
            while (polling && round == pollRound) {
                for (id in 0..99) {
                    if (labels[id] == null) continue
                    val on = talk(id, "query-status")
                    runOnUiThread {
                        val now = SystemClock.elapsedRealtime()
                        val t = launched[id]
                        if (on) { since.getOrPut(id) { now }; launched.remove(id) } else since.remove(id)
                        state[id] = if (on) "Ligada" else if (t == null) "Desligada" else if (now - t < 90000) "A iniciar" else "Erro (vê o Termux)"
                        show()
                    }
                }
                Thread.sleep(3000)
            }
        }.start()
    }

    override fun onPause() { super.onPause(); polling = false }

    private fun show() {
        for ((id, l) in labels) {
            val s = state[id] ?: "Desligada"
            val up = since[id]?.let { "  " + (SystemClock.elapsedRealtime() - it) / 60000 + " min" } ?: ""
            l.text = "● $s$up"
            l.setTextColor(if (s == "Ligada") Color.GREEN else if (s == "A iniciar") Color.YELLOW else if (s == "Desligada") Color.GRAY else Color.RED)
        }
    }

    // assets/autounattend.xml é o predefinido (instalação completa)
    private fun defaultUnattend(auto: Boolean, key: String): String {
        val full = assets.open("autounattend.xml").bufferedReader().use { it.readText() }
        if (auto) return full.replace("CHAVE", key.filter { it.isLetterOrDigit() || it == '-' })
        // só a configuração inicial: sem partes que instalam ou apagam o disco
        fun String.without(tag: String) = replace(Regex("<$tag[ >].*?</$tag>", RegexOption.DOT_MATCHES_ALL), "")
        return full.replace(Regex("<settings pass=\"windowsPE\">.*?</settings>", RegexOption.DOT_MATCHES_ALL), "")
            .without("AutoLogon").without("FirstLogonCommands")
            .replace("</OOBE>", "<SkipMachineOOBE>true</SkipMachineOOBE><SkipUserOOBE>true</SkipUserOOBE></OOBE>")
    }

    // junta XML, winvm.cmd, Store e ficheiros extra num ISO; devolve os comandos e o caminho
    private fun setupIso(v: JSONObject, auto: Boolean): Pair<String, String> {
        val home = "/data/data/com.termux/files/home"
        val dir = "$home/setup${v.getInt("id")}"
        val extras = v.optString("extras")
        if (extras.endsWith(".iso", true)) return "" to extras // ISO já pronto, usado tal como está
        fun put(name: String, own: String, default: () -> String) =
            if (own.isNotEmpty()) "cp ${sh(own)} $dir/$name || exit 1\n"
            else "cat > $dir/$name <<'FIM'\n" + default().trimEnd() + "\nFIM\n"
        var c = "command -v xorriso >/dev/null || pkg install -y xorriso || exit 1\nrm -rf $dir && mkdir -p $dir\n"
        if (extras.isNotEmpty()) c += "cp -r ${sh(extras)}/. $dir/ || exit 1\n"
        // pasta extras/ do repositório no GitHub (se não existir ou não houver internet, segue sem ela)
        c += "curl -fsL https://github.com/Bernas1078/winvm/archive/refs/heads/main.tar.gz | tar xz -C $dir --strip-components=2 --wildcards '*/extras/*' 2>/dev/null || echo 'Sem extras do GitHub'\n"
        c += put("autounattend.xml", v.optString("xml")) { defaultUnattend(auto, v.optString("key")) }
        if (auto) {
            c += put("winvm.cmd", v.optString("cmd")) { assets.open("winvm.cmd").bufferedReader().use { it.readText() } }
            c += "sed -i 's/\\r*$/\\r/' $dir/winvm.cmd\n" +
                "[ -f $home/store/Add-Store.cmd ] || { mkdir -p $home/store && curl -fL https://github.com/kkkgo/ltsc-add-microsoftstore/archive/71c27702f55b7d5623b420f04be5b8d8b2617905.tar.gz | tar xz -C $home/store --strip-components=1; } || echo 'Sem Store: falhou a descarga'\n" +
                "cp -r $home/store $dir/ 2>/dev/null\n"
        }
        return c + "xorriso -as mkisofs -J -r -V WINVM -o $dir.iso $dir || exit 1\n" to "$dir.iso"
    }

    private fun picker(label: String, target: EditText, code: Int, action: String) {
        targets[code] = target
        button(label) {
            if (action == Intent.ACTION_OPEN_DOCUMENT_TREE) {
                startActivityForResult(Intent(action), code)
                return@button
            }
            val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
            if (action == Intent.ACTION_OPEN_DOCUMENT) i.type = "*/*"
            else i.putExtra(Intent.EXTRA_TITLE, "win10.qcow2")
            startActivityForResult(i, code)
        }
    }

    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        val uri = data?.data ?: return
        if (result != RESULT_OK) return
        val path = realPath(uri)
        if (path == null) toast("Escolhe pela memória do telemóvel ou SD, não por Recentes/Transferências")
        else targets[code]?.setText(path)
    }

    // O Termux precisa de um caminho real, não de um URI content://
    private fun realPath(uri: Uri): String? {
        val id = try { if (uri.pathSegments.firstOrNull() == "tree") android.provider.DocumentsContract.getTreeDocumentId(uri) else android.provider.DocumentsContract.getDocumentId(uri) } catch (e: Exception) { return null }
        if (id.startsWith("raw:")) return id.removePrefix("raw:")
        if (uri.authority != "com.android.externalstorage.documents") return null
        val volume = id.substringBefore(':')
        val root = if (volume == "primary") "/storage/emulated/0" else if (isUsb(volume)) "/mnt/media_rw/$volume" else "/storage/$volume"
        return root + "/" + id.substringAfter(':')
    }

    // o Android descreve cada volume ("Unidade USB", "Cartão SD", ...)
    private fun isUsb(uuid: String) = (getSystemService(STORAGE_SERVICE) as android.os.storage.StorageManager)
        .storageVolumes.firstOrNull { it.uuid == uuid }?.getDescription(this)?.contains("usb", true) == true

    private fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun opt(s: String) = s.replace(",", ",,")
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun row(parent: LinearLayout) = LinearLayout(this).also { parent.addView(it) }
    private fun text(s: String, parent: LinearLayout) = TextView(this).apply { text = s; setTextColor(Color.WHITE); parent.addView(this) }
    private fun confirm(msg: String, ok: () -> Unit) {
        AlertDialog.Builder(this).setMessage(msg).setPositiveButton("Sim") { _, _ -> ok() }.setNegativeButton("Não", null).show()
    }
    private fun button(label: String, parent: LinearLayout = box, action: () -> Unit) {
        val b = Button(this).apply { text = label; setOnClickListener { action() } }
        if (parent.orientation == LinearLayout.HORIZONTAL) parent.addView(b, LinearLayout.LayoutParams(0, -2, 1f))
        else parent.addView(b)
    }

    private fun run(cmd: String): Boolean {
        if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), 1)
            toast("Dá a permissão e carrega outra vez")
            return false
        }
        val it = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-c", "$cmd; echo; read -p 'Enter para fechar'"))
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        }
        try {
            startForegroundService(it)
            toast("Enviado. Abre o Termux para ver.")
            return true
        } catch (e: Exception) {
            toast("Erro ao chamar o Termux: ${e.message}")
            return false
        }
    }
}