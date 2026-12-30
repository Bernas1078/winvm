package pt.benny.winvm

import android.app.Activity
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Procura a última release do GitHub e instala o APK. */
object Updater {
    private const val LATEST = "https://api.github.com/repos/Bernas1078/winvm/releases/latest"

    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 30000
        if (responseCode != 200) throw java.io.IOException("HTTP $responseCode")
    }

    @Suppress("DEPRECATION")
    fun check(a: Activity, silent: Boolean) {
        fun toast(s: String) = a.runOnUiThread { Toast.makeText(a, s, Toast.LENGTH_LONG).show() }
        Thread {
            try {
                val release = JSONObject(open(LATEST).inputStream.bufferedReader().use { it.readText() })
                val code = release.getString("tag_name").removePrefix("v").toInt()
                if (code <= a.packageManager.getPackageInfo(a.packageName, 0).versionCode) {
                    if (!silent) toast("Já tens a versão mais recente")
                    return@Thread
                }
                val url = release.getJSONArray("assets").getJSONObject(0).getString("browser_download_url")
                a.runOnUiThread {
                    if (!a.isFinishing) AlertDialog.Builder(a).setMessage("Há uma versão nova (v$code). Atualizar?")
                        .setPositiveButton("Sim") { _, _ ->
                            toast("A descarregar…")
                            Thread { try { install(a.applicationContext, url) } catch (e: Exception) { toast("Falhou: ${e.message}") } }.start()
                        }.setNegativeButton("Depois", null).show()
                }
            } catch (e: Exception) {
                if (!silent) toast("Não foi possível verificar: ${e.message}")
            }
        }.start()
    }

    private fun install(c: Context, url: String) {
        val installer = c.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
        installer.openSession(id).use { session ->
            session.openWrite("apk", 0, -1).use { out ->
                open(url).inputStream.use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(c, id, Intent(c, InstallReceiver::class.java), flags).intentSender)
        }
    }
}

class InstallReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(c: Context, i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)?.let { c.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> Toast.makeText(c, "Instalação falhou: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show()
        }
    }
}
