package pt.benny.winvm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * WinVM - QEMU/Termux manager.
 *
 * Requires:
 * - Termux installed and configured to allow RUN_COMMAND.
 * - Termux:API is not required.
 * - AndroidManifest permission:
 *   <uses-permission android:name="com.termux.permission.RUN_COMMAND" />
 * - Termux app must have allow-external-apps=true in ~/.termux/termux.properties.
 *
 * VNC is opened with a compatible installed VNC viewer (e.g. AVNC).
 * Android does not provide a built-in VNC client, so embedding a VNC canvas
 * requires adding a third-party VNC library/dependency to the Android project.
 */
class MainActivity : Activity() {

    private val termuxPermission = "com.termux.permission.RUN_COMMAND"
    private val prefs by lazy { getSharedPreferences("winvm_manager", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var vmSpinner: Spinner

    private val vms = mutableListOf<VmConfig>()
    private var selectedVmIndex = 0
    private val pickerTargets = mutableMapOf<Int, (String) -> Unit>()
    private var nextPickerCode = 100
    private var monitorRunnable: Runnable? = null

    private data class VmConfig(
        var name: String = "Windows 10",
        var disk: String = "/storage/emulated/0/VM/win10.qcow2",
        var iso: String = "",
        var diskSizeGb: Int = 40,
        var ramMb: Int = 2048,
        var cpuCount: Int = 4,
        var multiThread: Boolean = true,
        var virtualRam: Boolean = false,
        var ramFile: String = "/data/data/com.termux/files/home/ram.bin",
        var skipOobe: Boolean = true,
        var gpu: String = "std",
        var audio: String = "none",
        var network: String = "user",
        var sharedFolder: String = "",
        var sharedFolderTag: String = "shared",
        var vncPort: Int = 5900,
        var otg: Boolean = false
    )

    private lateinit var nameField: EditText
    private lateinit var diskField: EditText
    private lateinit var isoField: EditText
    private lateinit var sizeField: EditText
    private lateinit var ramField: EditText
    private lateinit var cpuField: EditText
    private lateinit var ramFileField: EditText
    private lateinit var sharedFolderField: EditText
    private lateinit var sharedTagField: EditText
    private lateinit var vncPortField: EditText
    private lateinit var otgCheck: CheckBox
    private lateinit var virtualRamCheck: CheckBox
    private lateinit var multiCheck: CheckBox
    private lateinit var skipCheck: CheckBox
    private lateinit var gpuSpinner: Spinner
    private lateinit var audioSpinner: Spinner
    private lateinit var networkSpinner: Spinner

    private val darkBg = 0xFF101318.toInt()
    private val panelBg = 0xFF1B222C.toInt()
    private val accent = 0xFF70A7FF.toInt()
    private val mainText = 0xFFF1F4F8.toInt()
    private val secondaryText = 0xFFADB8C6.toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadVms()
        buildShell()
        showManager()
        startMonitor()
    }

    private fun buildShell() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(16))
            setBackgroundColor(darkBg)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(12))
        }
        header.addView(TextView(this).apply {
            text = "WinVM"
            textSize = 26f
            setTextColor(mainText)
            setTypeface(null, android.graphics.Typeface.BOLD)
        })
        statusText = TextView(this).apply {
            text = "A verificar QEMU…"
            textSize = 13f
            setTextColor(secondaryText)
            setPadding(0, dp(4), 0, 0)
        }
        header.addView(statusText)
        root.addView(header)

        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nav.addView(navButton("Máquina", 0) { showManager() }, weightParams())
        nav.addView(navButton("Discos/ISOs", 1) { showStorage() }, weightParams())
        nav.addView(navButton("Monitor", 2) { showMonitor() }, weightParams())
        root.addView(nav)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(20))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
    }

    private fun navButton(label: String, ignored: Int, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(mainText)
            setOnClickListener { action() }
        }

    private fun showManager() {
        content.removeAllViews()
        sectionTitle("Máquinas virtuais")
        val names = vms.map { it.name.ifBlank { "VM sem nome" } }
        vmSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names)
            if (vms.isNotEmpty()) setSelection(selectedVmIndex.coerceIn(0, vms.lastIndex))
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position != selectedVmIndex) {
                        saveCurrentFields()
                        selectedVmIndex = position
                        showManager()
                    }
                }
            }
        }
        content.addView(vmSpinner, matchParams())
        // Os botões são adicionados diretamente ao content por actionButton().
        // Não os anexar novamente a outro layout: isso provocava o crash.
        actionButton("Nova VM") {
            saveCurrentFields()
            vms.add(VmConfig(name = "Windows ${vms.size + 10}"))
            selectedVmIndex = vms.lastIndex
            saveVms()
            showManager()
        }
        actionButton("Duplicar VM") {
            saveCurrentFields()
            val copy = currentVm().copy(name = currentVm().name + " (cópia)")
            vms.add(copy)
            selectedVmIndex = vms.lastIndex
            saveVms()
            showManager()
        }
        actionButton("Eliminar VM") {
            if (vms.size <= 1) toast("Tem de existir pelo menos uma VM")
            else {
                vms.removeAt(selectedVmIndex)
                selectedVmIndex = 0
                saveVms()
                showManager()
            }
        }

        val vm = currentVm()
        nameField = field("Nome da VM", vm.name)
        diskField = field("Disco QCOW2", vm.disk)
        pickerButton("Escolher disco", diskField, "application/octet-stream")
        isoField = field("ISO (vazio se já instalado)", vm.iso)
        pickerButton("Escolher ISO", isoField, "application/octet-stream")
        actionButton("Limpar ISO") { isoField.setText("") }

        sectionTitle("Desempenho")
        sizeField = numberField("Tamanho do disco novo (GB)", vm.diskSizeGb)
        ramField = numberField("RAM (MB)", vm.ramMb)
        cpuField = numberField("Número de CPUs", vm.cpuCount)
        multiCheck = checkField("TCG multi-thread (pode causar instabilidade)", vm.multiThread)
        virtualRamCheck = checkField("RAM através de ficheiro", vm.virtualRam)
        ramFileField = field("Ficheiro da RAM", vm.ramFile)

        sectionTitle("Dispositivos")
        gpuSpinner = choiceField("Placa gráfica", listOf("std", "virtio", "vmware", "qxl", "cirrus"), vm.gpu)
        audioSpinner = choiceField("Áudio", listOf("none", "intel-hda", "AC97"), vm.audio)
        networkSpinner = choiceField("Rede", listOf("user", "none"), vm.network)
        skipCheck = checkField("Saltar configuração inicial (conta Benny)", vm.skipOobe)

        sectionTitle("Pastas partilhadas")
        sharedFolderField = field("Pasta Android a partilhar (caminho acessível ao Termux)", vm.sharedFolder)
        pickerButton("Escolher pasta", sharedFolderField, "vnd.android.document/directory")
        sharedTagField = field("Nome da pasta no Windows", vm.sharedFolderTag)

        sectionTitle("Ecrã remoto")
        vncPortField = numberField("Porta VNC (5900 = display :0)", vm.vncPort)
        otgCheck = checkField("Disco externo é OTG (/mnt/media_rw)", vm.otg)

        sectionTitle("Controlos")
        actionButton("Guardar configuração") { saveCurrentFields(); saveVms(); toast("Configuração guardada") }
        actionButton("Instalar / atualizar QEMU no Termux") {
            runTermux("pkg update -y && pkg install -y qemu-system-x86-64-headless qemu-utils")
        }
        actionButton("Arrancar VM") { startVm() }
        actionButton("Abrir ecrã VNC") { openVnc() }
        actionButton("Parar VM normalmente (SIGINT)") {
            runTermux("pkill -INT -f 'qemu-system-x86_64.*${safeRegex(currentVm().disk)}' || true")
        }
        actionButton("Forçar paragem da VM") { forceStopVm() }
        actionButton("Abrir pasta de configuração no Termux") {
            runTermux("termux-open ${'$'}HOME")
        }
    }

    private fun showStorage() {
        content.removeAllViews()
        sectionTitle("Gestor de discos e ISOs")
        val vm = currentVm()
        val disk = field("Caminho do disco QCOW2", vm.disk)
        pickerButton("Selecionar disco", disk, "application/octet-stream")
        val size = numberField("Tamanho para novo disco (GB)", vm.diskSizeGb)
        actionButton("Criar disco QCOW2") {
            val path = disk.text.toString().trim()
            val gb = size.text.toString().toIntOrNull()
            if (path.isBlank() || gb == null || gb < 1) {
                toast("Indica um caminho e um tamanho válido")
            } else {
                runTermux("mkdir -p ${sh(path.substringBeforeLast('/', "."))} && " +
                    "if [ -e ${sh(path)} ]; then echo 'O ficheiro já existe; não foi alterado.'; " +
                    "else qemu-img create -f qcow2 ${sh(path)} ${gb}G; fi")
                vm.disk = path
                vm.diskSizeGb = gb
                saveVms()
            }
        }
        actionButton("Ver informação do disco") {
            val path = disk.text.toString().trim()
            if (path.isNotBlank()) runTermux("qemu-img info ${sh(path)}")
        }
        actionButton("Verificar disco") {
            val path = disk.text.toString().trim()
            if (path.isNotBlank()) runTermux("qemu-img check ${sh(path)}")
        }
        sectionTitle("ISO de instalação")
        val iso = field("Caminho da ISO", vm.iso)
        pickerButton("Selecionar ISO", iso, "application/octet-stream")
        actionButton("Verificar ISO") {
            val path = iso.text.toString().trim()
            if (path.isNotBlank()) runTermux("[ -r ${sh(path)} ] && ls -lh ${sh(path)} || echo 'ISO não acessível'")
        }
        actionButton("Usar este disco e ISO na VM") {
            vm.disk = disk.text.toString().trim()
            vm.diskSizeGb = size.text.toString().toIntOrNull() ?: vm.diskSizeGb
            vm.iso = iso.text.toString().trim()
            saveVms()
            toast("Configuração da VM atualizada")
        }
    }

    private fun showMonitor() {
        content.removeAllViews()
        sectionTitle("Monitorização")
        content.addView(TextView(this).apply {
            text = "O estado é atualizado automaticamente. Os dados são recolhidos pelo Termux."
            setTextColor(secondaryText)
            textSize = 13f
        })
        actionButton("Atualizar agora") { refreshMonitor() }
        actionButton("Ver processos QEMU no Termux") {
            runTermux("pgrep -a qemu-system-x86_64 || echo 'Nenhuma VM em execução'")
        }
        actionButton("Ver espaço disponível") { runTermux("df -h ${'$'}HOME /storage/emulated/0 2>/dev/null") }
        actionButton("Ver memória do Android/Termux") { runTermux("free -h 2>/dev/null || cat /proc/meminfo | head -8") }
        refreshMonitor()
    }

    private fun refreshMonitor() {
        val script = "p=\$(pgrep -f 'qemu-system-x86_64' | head -1); " +
            "if [ -n \"\$p\" ]; then echo \"QEMU: em execução (PID \$p)\"; " +
            "ps -p \$p -o %cpu=,%mem=,etime=,args=; else echo 'QEMU: parado'; fi; " +
            "echo '--- MEMÓRIA ---'; grep -E 'MemTotal|MemAvailable' /proc/meminfo; " +
            "echo '--- DISCO ---'; df -h \"\$HOME\" | tail -1"
        statusText.text = "A monitorizar QEMU…"
        runTermux(script)
    }

    private fun startVm() {
        saveCurrentFields()
        val vm = currentVm()
        val ram = vm.ramMb
        val cpus = vm.cpuCount
        val disk = vm.disk.trim()
        if (ram < 256 || ram > 131072 || cpus !in 1..64 || disk.isBlank() ||
            vm.diskSizeGb < 1 || vm.vncPort !in 5900..5999) {
            toast("Verifica RAM, CPUs, disco, tamanho e porta VNC")
            return
        }
        if (vm.virtualRam && vm.ramFile.isBlank()) {
            toast("Indica o caminho do ficheiro de RAM")
            return
        }

        val args = mutableListOf<String>()
        fun add(vararg values: String) { args.addAll(values) }
        add("qemu-system-x86_64", "-name", vm.name)
        if (vm.virtualRam) {
            add("-object", "memory-backend-file,id=ram0,size=${ram}M,share=on,mem-path=${vm.ramFile}",
                "-machine", "q35,memory-backend=ram0")
        } else {
            add("-machine", "q35", "-m", ram.toString())
        }
        add("-smp", cpus.toString(), "-cpu", "max", "-accel",
            "tcg,tb-size=512,thread=" + if (vm.multiThread) "multi" else "single")

        add("-drive", "file=${disk},format=qcow2,if=ide")
        if (vm.iso.isNotBlank()) add("-cdrom", vm.iso, "-boot", "order=cd,once=d")
        else add("-boot", "order=c")

        add("-nic", if (vm.network == "none") "none" else "user,model=e1000")
        add("-device", "qemu-xhci", "-device", "usb-tablet", "-k", "pt")
        when (vm.gpu) {
            "virtio" -> add("-vga", "virtio")
            "vmware" -> add("-vga", "vmware")
            "qxl" -> add("-vga", "qxl")
            "cirrus" -> add("-vga", "cirrus")
            else -> add("-vga", "std")
        }
        when (vm.audio) {
            "intel-hda" -> add("-device", "ich9-intel-hda", "-device", "hda-duplex")
            "AC97" -> add("-device", "AC97")
        }
        if (vm.sharedFolder.isNotBlank()) {
            add("-virtfs", "local,path=${vm.sharedFolder},mount_tag=${vm.sharedFolderTag},security_model=none,id=share0")
        }
        if (vm.skipOobe) {
            add("-drive", "if=none,id=ua,format=raw,readonly=on,file=fat:/data/data/com.termux/files/home/unattend",
                "-device", "usb-storage,drive=ua,removable=on")
        }
        add("-rtc", "base=localtime", "-vnc", "127.0.0.1:${vm.vncPort - 5900}", "-monitor", "none",
            "-daemonize", "-pidfile", "/data/data/com.termux/files/home/.winvm-${selectedVmIndex}.pid")

        val command = buildString {
            append("mkdir -p ${sh(disk.substringBeforeLast('/', "."))}; ")
            append("if [ ! -s ${sh(disk)} ]; then qemu-img create -f qcow2 ${sh(disk)} ${vm.diskSizeGb}G || exit 1; fi; ")
            append("if pgrep -f ${sh("qemu-system-x86_64.*$disk")} >/dev/null; then echo 'Esta VM parece já estar em execução'; exit 1; fi; ")
            if (vm.skipOobe) append("mkdir -p ${'$'}HOME/unattend && cat > ${'$'}HOME/unattend/autounattend.xml <<'WINVM_EOF'\\n$unattend\\nWINVM_EOF\\n")
            append(args.joinToString(" ") { sh(it) })
            append(" && echo 'QEMU iniciado'")
        }
        runTermux(command)
        statusText.text = "Comando de arranque enviado"
    }

    private fun openVnc() {
        saveCurrentFields()
        val port = currentVm().vncPort
        val uri = Uri.parse("vnc://127.0.0.1:$port")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            toast("Instala um visualizador VNC, por exemplo AVNC, e tenta novamente")
        }
    }

    private fun forceStopVm() {
        val index = selectedVmIndex
        val pidFile = "/data/data/com.termux/files/home/.winvm-$index.pid"
        runTermux("if [ -s $pidFile ]; then p=\$(cat $pidFile); kill -TERM \"\$p\" 2>/dev/null || true; sleep 2; kill -KILL \"\$p\" 2>/dev/null || true; rm -f $pidFile; else echo 'PID da VM não encontrado'; fi; termux-wake-unlock")
    }

    private fun saveCurrentFields() {
        if (!::nameField.isInitialized) return
        val vm = currentVm()
        vm.name = nameField.text.toString().trim().ifBlank { "Windows" }
        vm.disk = diskField.text.toString().trim()
        vm.iso = isoField.text.toString().trim()
        vm.diskSizeGb = sizeField.text.toString().toIntOrNull() ?: vm.diskSizeGb
        vm.ramMb = ramField.text.toString().toIntOrNull() ?: vm.ramMb
        vm.cpuCount = cpuField.text.toString().toIntOrNull() ?: vm.cpuCount
        vm.multiThread = multiCheck.isChecked
        vm.virtualRam = virtualRamCheck.isChecked
        vm.ramFile = ramFileField.text.toString().trim()
        vm.skipOobe = skipCheck.isChecked
        vm.gpu = gpuSpinner.selectedItem?.toString() ?: "std"
        vm.audio = audioSpinner.selectedItem?.toString() ?: "none"
        vm.network = networkSpinner.selectedItem?.toString() ?: "user"
        vm.sharedFolder = sharedFolderField.text.toString().trim()
        vm.sharedFolderTag = sharedTagField.text.toString().trim().ifBlank { "shared" }
        vm.vncPort = vncPortField.text.toString().toIntOrNull() ?: 5900
        vm.otg = otgCheck.isChecked
    }

    private fun loadVms() {
        vms.clear()
        val raw = prefs.getString("vm_list", null)
        if (raw != null) {
            try {
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    vms.add(VmConfig(
                        name = o.optString("name", "Windows"),
                        disk = o.optString("disk", "/storage/emulated/0/VM/win10.qcow2"),
                        iso = o.optString("iso", ""),
                        diskSizeGb = o.optInt("diskSizeGb", 40),
                        ramMb = o.optInt("ramMb", 2048),
                        cpuCount = o.optInt("cpuCount", 4),
                        multiThread = o.optBoolean("multiThread", true),
                        virtualRam = o.optBoolean("virtualRam", false),
                        ramFile = o.optString("ramFile", "/data/data/com.termux/files/home/ram.bin"),
                        skipOobe = o.optBoolean("skipOobe", true),
                        gpu = o.optString("gpu", "std"),
                        audio = o.optString("audio", "none"),
                        network = o.optString("network", "user"),
                        sharedFolder = o.optString("sharedFolder", ""),
                        sharedFolderTag = o.optString("sharedFolderTag", "shared"),
                        vncPort = o.optInt("vncPort", 5900),
                        otg = o.optBoolean("otg", false)
                    ))
                }
            } catch (_: Exception) { vms.clear() }
        }
        if (vms.isEmpty()) vms.add(VmConfig())
        selectedVmIndex = prefs.getInt("selected_vm", 0).coerceIn(0, vms.lastIndex)
    }

    private fun saveVms() {
        val arr = JSONArray()
        vms.forEach { vm ->
            arr.put(JSONObject().apply {
                put("name", vm.name); put("disk", vm.disk); put("iso", vm.iso)
                put("diskSizeGb", vm.diskSizeGb); put("ramMb", vm.ramMb); put("cpuCount", vm.cpuCount)
                put("multiThread", vm.multiThread); put("virtualRam", vm.virtualRam)
                put("ramFile", vm.ramFile); put("skipOobe", vm.skipOobe)
                put("gpu", vm.gpu); put("audio", vm.audio); put("network", vm.network)
                put("sharedFolder", vm.sharedFolder); put("sharedFolderTag", vm.sharedFolderTag)
                put("vncPort", vm.vncPort); put("otg", vm.otg)
            })
        }
        prefs.edit().putString("vm_list", arr.toString()).putInt("selected_vm", selectedVmIndex).apply()
    }

    private fun currentVm(): VmConfig = vms[selectedVmIndex.coerceIn(0, vms.lastIndex)]

    private fun pickerButton(label: String, target: EditText, mime: String) {
        actionButton(label) {
            val code = nextPickerCode++
            pickerTargets[code] = { path -> target.setText(path) }
            val intent = if (mime == "vnd.android.document/directory") {
                Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            } else {
                Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
            }
            try { startActivityForResult(intent, code) }
            catch (_: Exception) { toast("Não foi possível abrir o seletor") }
        }
    }

    @Deprecated("Legacy picker retained for compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        val callback = pickerTargets.remove(requestCode) ?: return
        val path = if (uri.toString().startsWith("content://com.android.externalstorage.documents/tree/")) {
            treeUriToPath(uri)
        } else {
            documentUriToPath(uri)
        }
        if (path == null) toast("Não consegui obter um caminho utilizável pelo Termux. Copia o ficheiro para uma pasta acessível ao Termux.")
        else callback(path)
    }

    private fun documentUriToPath(uri: Uri): String? {
        return try {
            val id = android.provider.DocumentsContract.getDocumentId(uri)
            if (id.startsWith("raw:")) return id.removePrefix("raw:")
            if (uri.authority != "com.android.externalstorage.documents") return null
            val volume = id.substringBefore(':')
            val relative = id.substringAfter(':', "")
            val rootPath = when {
                volume.equals("primary", true) -> "/storage/emulated/0"
                currentVm().otg -> "/mnt/media_rw/$volume"
                else -> "/storage/$volume"
            }
            "$rootPath/$relative"
        } catch (_: Exception) { null }
    }

    private fun treeUriToPath(uri: Uri): String? {
        return try {
            val id = android.provider.DocumentsContract.getTreeDocumentId(uri)
            if (id.startsWith("raw:")) id.removePrefix("raw:")
            else if (uri.authority == "com.android.externalstorage.documents") {
                val volume = id.substringBefore(':')
                val relative = id.substringAfter(':', "")
                val base = if (volume == "primary") "/storage/emulated/0"
                else if (currentVm().otg) "/mnt/media_rw/$volume" else "/storage/$volume"
                "$base/$relative"
            } else null
        } catch (_: Exception) { null }
    }

    private fun runTermux(command: String) {
        if (checkSelfPermission(termuxPermission) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(termuxPermission), 1)
            toast("Concede a permissão e carrega novamente no botão")
            return
        }
        val intent = Intent("com.termux.RUN_COMMAND").apply {
            setClassName("com.termux", "com.termux.app.RunCommandService")
            putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", command))
            putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
        }
        try {
            startForegroundService(intent)
            toast("Comando enviado ao Termux; consulta a sessão para ver o resultado")
        } catch (e: Exception) {
            toast("Erro ao chamar Termux: ${e.message}")
        }
    }

    private fun startMonitor() {
        monitorRunnable = object : Runnable {
            override fun run() {
                runTermux("pgrep -x qemu-system-x86_64 >/dev/null && echo 'QEMU em execução' || echo 'QEMU parado'")
                handler.postDelayed(this, 30_000)
            }
        }
        handler.postDelayed(monitorRunnable!!, 30_000)
    }

    private val unattend = """<?xml version="1.0" encoding="utf-8"?>
<unattend xmlns="urn:schemas-microsoft-com:unattend" xmlns:wcm="http://schemas.microsoft.com/WMIConfig/2002/State">
  <settings pass="oobeSystem">
    <component name="Microsoft-Windows-International-Core" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <InputLocale>0816:00000816</InputLocale>
      <SystemLocale>pt-PT</SystemLocale>
      <UserLocale>pt-PT</UserLocale>
    </component>
    <component name="Microsoft-Windows-Shell-Setup" processorArchitecture="amd64" publicKeyToken="31bf3856ad364e35" language="neutral" versionScope="nonSxS">
      <OOBE>
        <HideEULAPage>true</HideEULAPage>
        <HideOnlineAccountScreens>true</HideOnlineAccountScreens>
        <HideWirelessSetupInOOBE>true</HideWirelessSetupInOOBE>
        <ProtectYourPC>3</ProtectYourPC>
      </OOBE>
      <UserAccounts>
        <LocalAccounts>
          <LocalAccount wcm:action="add">
            <Name>Benny</Name>
            <Group>Administrators</Group>
            <Password><Value></Value><PlainText>true</PlainText></Password>
          </LocalAccount>
        </LocalAccounts>
      </component>
    </settings>
</unattend>"""

    private fun sectionTitle(title: String) {
        content.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTextColor(accent)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, dp(18), 0, dp(8))
        })
    }

    private fun field(label: String, value: String): EditText {
        content.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(secondaryText)
            setPadding(dp(2), dp(8), 0, dp(3))
        })
        return EditText(this).apply {
            setText(value)
            textSize = 14f
            setTextColor(mainText)
            setHintTextColor(secondaryText)
            setSingleLine(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(panelBg)
            content.addView(this, matchParams().apply { bottomMargin = dp(4) })
        }
    }

    private fun numberField(label: String, value: Int): EditText =
        field(label, value.toString()).apply { inputType = InputType.TYPE_CLASS_NUMBER }

    private fun checkField(label: String, checked: Boolean): CheckBox =
        CheckBox(this).apply {
            text = label
            isChecked = checked
            textSize = 14f
            setTextColor(mainText)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            content.addView(this)
        }

    private fun choiceField(label: String, options: List<String>, selected: String): Spinner {
        content.addView(TextView(this).apply {
            text = label
            textSize = 13f
            setTextColor(secondaryText)
            setPadding(dp(2), dp(8), 0, dp(3))
        })
        return Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(options.indexOf(selected).coerceAtLeast(0))
            content.addView(this, matchParams())
        }
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 13f
            setTextColor(mainText)
            setOnClickListener { action() }
            content.addView(this, matchParams().apply { topMargin = dp(5); bottomMargin = dp(3) })
        }

    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun weightParams() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun matchParams() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun sh(value: String) = "'" + value.replace("'", "'\\''") + "'"
    private fun safeRegex(value: String) = value.replace(Regex("[^A-Za-z0-9_./-]"), "")
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    override fun onPause() {
        super.onPause()
        if (::nameField.isInitialized) {
            saveCurrentFields()
            saveVms()
        }
    }

    override fun onDestroy() {
        monitorRunnable?.let { handler.removeCallbacks(it) }
        super.onDestroy()
    }
}
