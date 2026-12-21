package com.viewshift.panel

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import rikka.shizuku.Shizuku
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val shizukuRequestCode = 1001

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizukuState()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        pushStatus(false, "Shizuku servisi kapalı")
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == shizukuRequestCode) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            val msg = if (granted) "Shizuku izni verildi" else "Shizuku izni reddedildi"
            pushStatus(granted, msg)
            pushLog(msg)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    refreshShizukuState()
                }
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshShizukuState() {
        val alive = try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }
        if (!alive) {
            pushStatus(false, "Shizuku bağlı değil")
            return
        }

        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

        val uid = try {
            Shizuku.getUid()
        } catch (_: Throwable) {
            -1
        }

        if (granted) {
            pushStatus(true, "Shizuku aktif (uid=$uid)")
        } else {
            pushStatus(false, "Shizuku izni bekleniyor")
        }
    }

    private fun escapeJs(text: String): String =
        text.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " | ")
            .replace("\r", "")

    private fun pushStatus(ok: Boolean, msg: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onShizukuStatus($ok, '${escapeJs(msg)}');", null)
            }
        }
    }

    private fun pushLog(msg: String) {
        runOnUiThread {
            if (::webView.isInitialized) {
                webView.evaluateJavascript("window.onCommandLog('${escapeJs(msg)}');", null)
            }
        }
    }

    private fun runRootCommand(command: String) {
        ioExecutor.execute {
            try {
                val suPath = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su")
                    .firstOrNull { File(it).exists() }
                if (suPath == null) {
                    pushLog("su bulunamadı.")
                    return@execute
                }
                val proc = ProcessBuilder(suPath, "-c", command)
                    .redirectErrorStream(true)
                    .start()
                val out = BufferedReader(InputStreamReader(proc.inputStream)).readText().trim()
                val code = proc.waitFor()
                pushLog(if (code == 0) "OK: ${out.ifEmpty { "tamamlandı" }}" else "Hata ($code): $out")
            } catch (t: Throwable) {
                pushLog("Komut hatası: ${t.message}")
            }
        }
    }

    inner class AndroidBridge {
        @JavascriptInterface
        fun openShizukuApp() {
            runOnUiThread {
                val intent = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
                if (intent != null) {
                    startActivity(intent)
                    pushLog("Shizuku açıldı.")
                } else {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    pushLog("Shizuku kurulu değil; Geliştirici Seçenekleri açıldı.")
                }
            }
        }

        @JavascriptInterface
        fun requestShizuku() {
            runOnUiThread {
                val alive = try {
                    Shizuku.pingBinder()
                } catch (_: Throwable) {
                    false
                }
                if (!alive) {
                    pushLog("Önce Shizuku servisini başlat.")
                    pushStatus(false, "Shizuku bağlı değil")
                    return@runOnUiThread
                }
                val granted = try {
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                } catch (_: Throwable) {
                    false
                }
                if (granted) {
                    refreshShizukuState()
                    pushLog("Shizuku izni zaten verilmiş.")
                } else {
                    Shizuku.requestPermission(shizukuRequestCode)
                    pushLog("Shizuku izin penceresi istendi.")
                }
            }
        }

        @JavascriptInterface
        fun checkShizukuStatus() {
            refreshShizukuState()
        }

        @JavascriptInterface
        fun launchWithAspectSplit(packageName: String, ratio: Double) {
            val intent = packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                pushLog("Paket bulunamadı: $packageName")
                return
            }
            runOnUiThread {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
                startActivity(intent)
            }
            if (ratio > 0.0) {
                runRootCommand("cmd activity start-activity --windowingMode 3 $packageName")
            }
            pushLog("Başlatıldı: $packageName (oran: $ratio)")
        }

        @JavascriptInterface
        fun resetWindowOverride() {
            runRootCommand("wm size reset; wm density reset")
        }

        @JavascriptInterface
        fun runCommand(cmd: String) {
            val trimmed = cmd.trim()
            if (trimmed.isNotEmpty()) {
                runRootCommand(trimmed)
            }
        }
    }
}
