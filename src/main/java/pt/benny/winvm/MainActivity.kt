package pt.benny.winvm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.widget.*

class MainActivity : Activity() {
    private val perm = "com.termux.permission.RUN_COMMAND"
    private val prefs by lazy { getSharedPreferences("vm", MODE_PRIVATE) }
    private lateinit var box: LinearLayout
    private lateinit var otg: CheckBox

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 32)
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(box) })

        otg = check("otg", "A unidade externa é OTG (usar /mnt/media_rw)")
        val disk = field("disk", "Disco da VM (.qcow2)", "/storage/emulated/0/VM/win10.qcow2")
        picker("Escolher disco existente", disk, 10, Intent.ACTION_OPEN_DOCUMENT)
        picker("Criar disco novo", disk, 11, Intent.ACTION_CREATE_DOCUMENT)
        val iso = field("iso", "ISO de instalação (vazio se já instalado)", "")
        picker("Escolher ISO", iso, 12, Intent.ACTION_OPEN_DOCUMENT)
        button("Limpar ISO") { iso.setText("") }
        val size = field("size", "Tamanho do disco novo (GB)", "40", true)
        val ram = field("ram", "RAM da VM (MB)", "2048", true)
        val cpu = field("cpu", "CPUs (sem limite)", "4", true)
        val virt = check("virt", "RAM virtual (ficheiro)")
        val ramFile = field("ramfile", "Ficheiro da RAM", "/data/data/com.termux/files/home/ram.bin")
        val multi = check("multi", "TCG multi-thread (mais rápido, pode crashar)")

        val skip = check("skip", "Saltar configuração inicial do Windows (cria a conta Benny)", true)

        button("Instalar QEMU no Termux") {
            run("pkg update -y && pkg install -y qemu-system-x86-64-headless qemu-utils")
        }
        button("Arrancar VM") {
            val mb = ram.text.toString().toIntOrNull()
            val n = cpu.text.toString().toIntOrNull()
            val gb = size.text.toString().toIntOrNull()
            val d = disk.text.toString().trim()
            if (mb == null || n == null || n < 1 || gb == null || d.isEmpty()) {
                toast("Verifica os campos")
                return@button
            }
            val args = mutableListOf("qemu-system-x86_64")
            fun add(vararg a: String) { args.addAll(a) }
            if (virt.isChecked) {
                add("-M", "q35,memory-backend=ram0", "-object",
                    "memory-backend-file,id=ram0,size=${mb}M,share=on,mem-path=" + opt(ramFile.text.toString().trim()))
            } else add("-M", "q35")
            add("-m", "${mb}M", "-cpu", "max", "-smp", if (multi.isChecked) "$n" else "1")
            add("-accel", "tcg,tb-size=512,thread=" + if (multi.isChecked) "multi" else "single")
            add("-drive", "format=qcow2,file=" + opt(d))
            val i = iso.text.toString().trim()
            if (i.isNotEmpty()) add("-cdrom", i, "-boot", "order=cd,once=d")
            add("-nic", "user,model=e1000")
            add("-device", "qemu-xhci", "-device", "usb-tablet")
            add("-k", "pt")
            if (skip.isChecked) {
                add("-drive", "if=none,id=ua,format=raw,readonly=on,file=fat:/data/data/com.termux/files/home/unattend")
                add("-device", "usb-storage,drive=ua,removable=on")
            }
            add("-rtc", "base=localtime", "-vnc", "127.0.0.1:0", "-monitor", "stdio")

            val dir = sh(d.substringBeforeLast('/', "."))
            val prep = if (skip.isChecked)
                "mkdir -p ~/unattend && cat > ~/unattend/autounattend.xml <<'FIM'\n$unattend\nFIM\n" else ""
            run(prep + "mkdir -p $dir && { [ -s ${sh(d)} ] || qemu-img create -f qcow2 ${sh(d)} ${gb}G; } && " +
                "termux-wake-lock && " + args.joinToString(" ") { sh(it) })
        }
        button("Abrir ecrã (VNC)") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("vnc://127.0.0.1:5900")))
            } catch (e: Exception) {
                toast("Instala um visualizador VNC (ex.: AVNC)")
            }
        }
        button("Forçar paragem") { run("pkill -f qemu-system-x86_64; termux-wake-unlock") }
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
      </UserAccounts>
    </component>
  </settings>
</unattend>"""

    private val targets = mutableMapOf<Int, EditText>()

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
        val root = if (volume == "primary") "/storage/emulated/0" else if (otg.isChecked) "/mnt/media_rw/$volume" else "/storage/$volume"
        return root + "/" + id.substringAfter(':')
    }

    private fun sh(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun opt(s: String) = s.replace(",", ",,")
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun field(key: String, label: String, def: String, number: Boolean = false): EditText {
        box.addView(TextView(this).apply { text = label })
        val e = EditText(this).apply {
            setText(prefs.getString(key, def))
            inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            tag = key
        }
        box.addView(e)
        return e
    }

    private fun check(key: String, label: String, def: Boolean = false): CheckBox {
        val c = CheckBox(this).apply { text = label; tag = key; isChecked = prefs.getBoolean(key, def) }
        box.addView(c)
        return c
    }

    private fun button(label: String, action: () -> Unit) {
        box.addView(Button(this).apply { text = label; setOnClickListener { action() } })
    }

    override fun onPause() {
        super.onPause()
        val ed = prefs.edit()
        for (i in 0 until box.childCount) {
            val v = box.getChildAt(i)
            val k = v.tag as? String ?: continue
            if (v is CheckBox) ed.putBoolean(k, v.isChecked)
            else if (v is EditText) ed.putString(k, v.text.toString())
        }
        ed.apply()
    }

    private fun run(cmd: String) {
        if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(perm), 1)
            toast("Dá a permissão e carrega outra vez")
            return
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
        } catch (e: Exception) {
            toast("Erro ao chamar o Termux: ${e.message}")
        }
    }
}
