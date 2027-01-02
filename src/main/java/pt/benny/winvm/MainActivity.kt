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
            add("-drive", "if=none,id=ua,format=raw,readonly=on,file=fat:/data/data/com.termux/files/home/unattend")
            add("-device", "usb-storage,drive=ua,removable=on")
            prep = "mkdir -p ~/unattend && cat > ~/unattend/autounattend.xml <<'FIM'\n" + (if (auto) fullUnattend(v.optString("key")) else unattend) + "\nFIM\n" +
                (if (auto) postInstall() else "rm -f ~/unattend/winvm.cmd\n") + prep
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

    private val winPe = """<settings pass="windowsPE">
    <component name="Microsoft-Windows-International-Core-WinPE" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <SetupUILanguage><UILanguage>pt-BR</UILanguage></SetupUILanguage>
      <InputLocale>0816:00000816</InputLocale><SystemLocale>pt-PT</SystemLocale>
      <UILanguage>pt-BR</UILanguage><UserLocale>pt-PT</UserLocale>
    </component>
    <component name="Microsoft-Windows-PnpCustomizationsWinPE" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <DriverPaths><PathAndCredentials wcm:action="add" wcm:keyValue="Dviostor"><Path>D:\viostor\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="DNetKVM"><Path>D:\NetKVM\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="Eviostor"><Path>E:\viostor\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="ENetKVM"><Path>E:\NetKVM\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="Fviostor"><Path>F:\viostor\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="FNetKVM"><Path>F:\NetKVM\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="Gviostor"><Path>G:\viostor\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="GNetKVM"><Path>G:\NetKVM\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="Hviostor"><Path>H:\viostor\w10\amd64</Path></PathAndCredentials><PathAndCredentials wcm:action="add" wcm:keyValue="HNetKVM"><Path>H:\NetKVM\w10\amd64</Path></PathAndCredentials></DriverPaths>
    </component>
    <component name="Microsoft-Windows-Setup" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <DiskConfiguration><Disk wcm:action="add"><DiskID>0</DiskID><WillWipeDisk>true</WillWipeDisk>
        <CreatePartitions><CreatePartition wcm:action="add"><Order>1</Order><Type>Primary</Type><Extend>true</Extend></CreatePartition></CreatePartitions>
        <ModifyPartitions><ModifyPartition wcm:action="add"><Order>1</Order><PartitionID>1</PartitionID><Format>NTFS</Format><Active>true</Active><Letter>C</Letter></ModifyPartition></ModifyPartitions>
      </Disk></DiskConfiguration>
      <ImageInstall><OSImage>
        <InstallFrom><MetaData wcm:action="add"><Key>/IMAGE/INDEX</Key><Value>1</Value></MetaData></InstallFrom>
        <InstallTo><DiskID>0</DiskID><PartitionID>1</PartitionID></InstallTo>
      </OSImage></ImageInstall>
      <UserData><AcceptEula>true</AcceptEula><ProductKey><Key>CHAVE</Key><WillShowUI>OnError</WillShowUI></ProductKey></UserData>
    </component>
  </settings>
  """

    private val firstLogon = """</UserAccounts>
      <AutoLogon><Enabled>true</Enabled><LogonCount>1</LogonCount><Username>Benny</Username><Password><Value></Value><PlainText>true</PlainText></Password></AutoLogon>
      <FirstLogonCommands><SynchronousCommand wcm:action="add"><Order>1</Order>
        <CommandLine>cmd /c for %d in (D E F G H I) do if exist %d:\winvm.cmd call %d:\winvm.cmd</CommandLine>
      </SynchronousCommand></FirstLogonCommands>"""

    private val script = """@echo off
echo A otimizar o Windows, nao feches esta janela...
powercfg /h off
powercfg /setactive 8c5e7fda-e8bf-4a96-9a85-a6e23a8c635c
powercfg /change monitor-timeout-ac 0
for %%s in (WSearch SysMain DiagTrack) do (sc stop %%s & sc config %%s start= disabled)
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Explorer\VisualEffects" /v VisualFXSetting /t REG_DWORD /d 2 /f
reg add "HKCU\Software\Microsoft\Windows\CurrentVersion\Themes\Personalize" /v EnableTransparency /t REG_DWORD /d 0 /f
reg add "HKCU\System\GameConfigStore" /v GameDVR_Enabled /t REG_DWORD /d 0 /f
reg add "HKLM\SOFTWARE\Policies\Microsoft\Windows\DataCollection" /v AllowTelemetry /t REG_DWORD /d 0 /f
if exist "%~dp0store\Add-Store.cmd" call "%~dp0store\Add-Store.cmd" <nul"""

    private fun fullUnattend(key: String) = unattend
        .replace("<settings pass=\"oobeSystem\">", winPe.replace("CHAVE", key.filter { it.isLetterOrDigit() || it == '-' }) + "<settings pass=\"oobeSystem\">")
        .replace("<SkipMachineOOBE>true</SkipMachineOOBE>", "").replace("<SkipUserOOBE>true</SkipUserOOBE>", "")
        .replace("</UserAccounts>", firstLogon)

    // escreve o script de otimização e descarrega a Store (versão fixa) para a pen virtual
    private fun postInstall() = "cat > ~/unattend/winvm.cmd <<'FIM'\n$script\nFIM\n" +
        "[ -f ~/unattend/store/Add-Store.cmd ] || { mkdir -p ~/unattend/store && curl -fL https://github.com/kkkgo/ltsc-add-microsoftstore/archive/71c27702f55b7d5623b420f04be5b8d8b2617905.tar.gz | tar xz -C ~/unattend/store --strip-components=1; } || echo 'Sem Store: falhou a descarga'\n"

    private val unattend = """<?xml version="1.0" encoding="utf-8"?>
<unattend xmlns="urn:schemas-microsoft-com:unattend" xmlns:wcm="http://schemas.microsoft.com/WMIConfig/2002/State">
  <settings pass="oobeSystem">
    <component name="Microsoft-Windows-International-Core" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <InputLocale>0816:00000816</InputLocale>
      <SystemLocale>pt-PT</SystemLocale>
      <UILanguage>pt-BR</UILanguage>
      <UserLocale>pt-PT</UserLocale>
    </component>
    <component name="Microsoft-Windows-Shell-Setup" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <OOBE>
        <HideEULAPage>true</HideEULAPage>
        <HideOnlineAccountScreens>true</HideOnlineAccountScreens>
        <HideWirelessSetupInOOBE>true</HideWirelessSetupInOOBE>
        <ProtectYourPC>3</ProtectYourPC>
        <SkipMachineOOBE>true</SkipMachineOOBE>
        <SkipUserOOBE>true</SkipUserOOBE>
      </OOBE>
      <UserAccounts>
        <LocalAccounts>
          <LocalAccount wcm:action="add">
            <Name>Benny</Name>
            <Group>Administrators</Group>
            <Password><Value></Value><PlainText>true</PlainText></Password>
          </LocalAccount>
        </LocalAccounts>
      </UserAccounts>
    </component>
  </settings>
</unattend>"""

    private fun picker(label: String, target: EditText, code: Int, action: String) {
        targets[code] = target
        button(label) {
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
        val id = try { android.provider.DocumentsContract.getDocumentId(uri) } catch (e: Exception) { return null }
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