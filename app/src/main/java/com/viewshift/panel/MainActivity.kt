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
    private var pageReady = false

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        pushLog("Binder alındı (onBinderReceived).")
        refreshShizukuState(logDetails = true)
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        pushStatus(false, "Shizuku servisi kapalı")
        pushLog("Binder koptu (onBinderDead).")
    }

    private val permissionResultListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == shizukuRequestCode) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            val msg = if (granted) "Shizuku izni verildi" else "Shizuku izni reddedildi ($grantResult)"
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
                    pageReady = true
                    refreshShizukuState(logDetails = true)
                }
            }
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    override fun onResume() {
        super.onResume()
        if (pageReady) {
            refreshShizukuState(logDetails = false)
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun refreshShizukuState(logDetails: Boolean = false) {
        val alive = try {
            Shizuku.pingBinder()
        } catch (t: Throwable) {
            if (logDetails) pushLog("pingBinder hata: ${t.message}")
            false
        }

        if (!alive) {
            pushStatus(false, "Shizuku bağlı değil")
            if (logDetails) {
                pushLog("Binder false: Shizuku servisi Running mi ve paket görünürlüğü açık mı kontrol et.")
            }
            return
        }

        val version = try {
            Shizuku.getVersion()
        } catch (_: Throwable) {
            -1
        }

        val uid = try {
            Shizuku.getUid()
        } catch (_: Throwable) {
            -1
        }

        val granted = try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            if (logDetails) pushLog("checkSelfPermission hata: ${t.message}")
            false
        }

        if (granted) {
            pushStatus(true, "Shizuku aktif (uid=$uid, v=$version)")
            if (logDetails) pushLog("İzin OK (uid=$uid, api=$version).")
        } else {
            pushStatus(false, "Shizuku izni bekleniyor (v=$version)")
            if (logDetails) pushLog("Binder aktif (v=$version), izin bekleniyor.")
        }
    }

    private fun escapeJs(text: String): String =
        text.replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", " | ")
            .replace("\r", "")

    private fun pushStatus(ok: Boolean, msg: String) {
        runOnUiThread {
            if (::webView.isInitialized && pageReady) {
                webView.evaluateJavascript("window.onShizukuStatus($ok, '${escapeJs(msg)}');", null)
            }
        }
    }

    private fun pushLog(msg: String) {
        runOnUiThread {
            if (::webView.isInitialized && pageReady) {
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
                } catch (t: Throwable) {
                    pushLog("pingBinder hata: ${t.message}")
                    false
                }

                if (!alive) {
                    pushLog("Binder false: Shizuku uygulamasını açıp servisin Running olduğunu doğrula.")
                    pushStatus(false, "Shizuku bağlı değil")
                    return@runOnUiThread
                }

                val granted = try {
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                } catch (t: Throwable) {
                    pushLog("checkSelfPermission hata: ${t.message}")
                    false
                }

                if (granted) {
                    refreshShizukuState(logDetails = true)
                    pushLog("Shizuku izni zaten verilmiş.")
                } else {
                    try {
                        val rationale = Shizuku.shouldShowRequestPermissionRationale()
                        Shizuku.requestPermission(shizukuRequestCode)
                        pushLog("İzin penceresi istendi (rationale=$rationale). Gelmezse Shizuku > İzin verilen uygulamalar'a bak.")
                    } catch (t: Throwable) {
                        pushLog("requestPermission hata: ${t.message}")
                    }
                }
            }
        }

        @JavascriptInterface
        fun checkShizukuStatus() {
            refreshShizukuState(logDetails = true)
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
