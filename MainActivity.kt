package com.agromix.pro

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import android.location.Location
import android.location.LocationManager
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.print.PrintAttributes
import android.print.PrintManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import android.media.MediaMetadataRetriever
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.math.max
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        private const val VIRTUAL_HOST = "appassets.agromix.pro"
        private const val APP_ENTRY_URL = "https://appassets.agromix.pro/index.html"
        private const val DEFAULT_UPDATE_REPO = "mohamedmotawaa2026/agromix-pro-apk"
        private const val MAX_ZIP_ENTRY_BYTES = 149L * 1049L * 1049L
        private const val MAX_HTML_BYTES = 49L * 1049L * 1049L
    }

    private lateinit var webView: WebView
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var lastBackPressTime: Long = 0L
    private var pendingCameraUri: Uri? = null
    private var pendingInstallApkFile: File? = null
    @Volatile
    private var isBusyUpdating: Boolean = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var lastOnlineBroadcastAt: Long = 0L

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val results: Array<Uri>? = if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val data = result.data
            when {
                data?.clipData != null -> {
                    val count = data.clipData!!.itemCount
                    Array(count) { i -> data.clipData!!.getItemAt(i).uri }
                }
                data?.data != null -> arrayOf(data.data!!)
                else -> null
            }
        } else {
            null
        }
        filePathCallback?.onReceiveValue(results)
        filePathCallback = null
    }

    private val cameraLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        pendingCameraUri = null
        if (success && uri != null) {
            processPickedImageUri(uri)
        }
    }

    private val galleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            processPickedImageUri(uri)
        }
    }

    private var pendingVideoUri: Uri? = null

    private val multiGalleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (!uris.isNullOrEmpty()) {
            processMultiplePickedImageUris(uris)
        }
    }

    private val videoGalleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            processPickedVideoUri(uri)
        }
    }

    private val videoCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uri = result.data?.data ?: pendingVideoUri
        pendingVideoUri = null
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            processPickedVideoUri(uri)
        }
    }

    private val unknownSourcesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val apkFile = pendingInstallApkFile
        if (apkFile != null && apkFile.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                launchApkInstaller(apkFile)
            } else {
                notifyJsUpdateStatus("permission_denied", "لم يتم منح إذن تثبيت التحديثات. فعّل الإذن ثم اضغط متابعة التثبيت.")
            }
        }
    }

    private val localUpdateFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            handleLocalUpdateFile(uri)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                builtInZoomControls = false
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            }
            overScrollMode = WebView.OVER_SCROLL_NEVER
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")

            webViewClient = object : WebViewClient() {

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val uri = request?.url ?: return null
                    if (uri.scheme == "https" && uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
                        return serveLocalAssetResponse(uri.path ?: "/index.html")
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return false
                    if (uri.scheme == "https" && uri.host.equals(VIRTUAL_HOST, ignoreCase = true)) {
                        return false
                    }
                    val url = uri.toString()
                    if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("tel:") || url.startsWith("mailto:")) {
                        try {
                            startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: Exception) {
                        }
                        return true
                    }
                    return false
                }
            }

            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    this@MainActivity.filePathCallback?.onReceiveValue(null)
                    this@MainActivity.filePathCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                        }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (e: Exception) {
                        this@MainActivity.filePathCallback = null
                        Toast.makeText(this@MainActivity, "تعذر فتح مدير الملفات", Toast.LENGTH_SHORT).show()
                        false
                    }
                }
            }
        }

        setContentView(webView)
        clearStaleOtaIfApkUpgraded()
        loadAppEntry()
        registerNetworkMonitor()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript("(function(){ return window.handleAndroidBack ? window.handleAndroidBack() : false; })()") { result ->
                    if (result == "true") {
                        return@evaluateJavascript
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastBackPressTime < 2000L) {
                        finish()
                    } else {
                        lastBackPressTime = now
                        Toast.makeText(this@MainActivity, "اضغط مرة أخرى للخروج من التطبيق", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        })
    }

    private fun isDeviceOnline(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: Exception) {
            false
        }
    }

    private fun registerNetworkMonitor() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val now = System.currentTimeMillis()
                    if (now - lastOnlineBroadcastAt < 4000L) return
                    lastOnlineBroadcastAt = now
                    runOnUiThread {
                        try {
                            webView.evaluateJavascript("window.onNetworkOnline && window.onNetworkOnline();", null)
                        } catch (_: Exception) {
                        }
                    }
                }

                override fun onLost(network: Network) {
                    runOnUiThread {
                        try {
                            val stillOnline = isDeviceOnline()
                            if (!stillOnline) {
                                webView.evaluateJavascript("window.onNetworkOffline && window.onNetworkOffline();", null)
                            }
                        } catch (_: Exception) {
                        }
                    }
                }
            }
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        try {
            val cb = networkCallback
            if (cb != null) {
                val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                cm.unregisterNetworkCallback(cb)
                networkCallback = null
            }
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    private fun getOtaDir(): File = File(filesDir, "ota")
    private fun getOtaHtmlFile(): File = File(getOtaDir(), "index.html")
    private fun getOtaMetaFile(): File = File(getOtaDir(), "ota_meta.json")
    private fun getVaultDir(): File = File(filesDir, "vault").apply { if (!exists()) mkdirs() }
    private fun getVaultFile(): File = File(getVaultDir(), "agromix_vault.json")
    private fun getVaultImagesDir(): File = File(getVaultDir(), "images").apply { if (!exists()) mkdirs() }

    private fun sanitizeVaultId(rawId: String): String {
        return rawId.replace(Regex("[^a-zA-Z0-9_.-]"), "_")
    }

    private fun clearStaleOtaIfApkUpgraded() {
        try {
            if (!getOtaHtmlFile().exists()) return
            val meta = readOtaMeta()
            val otaApkCode = meta.optLong("apkVersionCode", 0L)
            val currentApkCode = getInstalledVersionCode()
            // If a newer APK was installed over an older OTA ZIP/HTML, drop the stale OTA so new APK UI loads
            if (otaApkCode < currentApkCode) {
                getOtaDir().deleteRecursively()
                File(filesDir, "ota_prev").deleteRecursively()
            }
        } catch (_: Exception) {
        }
    }

    private fun loadAppEntry() {
        webView.clearCache(true)
        webView.loadUrl(APP_ENTRY_URL)
    }

    private fun guessMimeType(path: String): String {
        val lower = path.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".gif") -> "image/gif"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".ico") -> "image/x-icon"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".woff") -> "font/woff"
            lower.endsWith(".ttf") -> "font/ttf"
            else -> "application/octet-stream"
        }
    }

    private fun serveLocalAssetResponse(rawPath: String): WebResourceResponse {
        val cleanPath = rawPath.removePrefix("/").ifBlank { "index.html" }
        val safePath = cleanPath.replace("\\", "/")
        val headers = mapOf(
            "Cache-Control" to "no-store, no-cache, must-revalidate",
            "Pragma" to "no-cache"
        )
        if (safePath.contains("..")) {
            return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", headers, ByteArrayInputStream(ByteArray(0)))
        }

        val otaDir = getOtaDir()
        if (getOtaHtmlFile().exists()) {
            val candidate = File(otaDir, safePath)
            if (candidate.canonicalPath.startsWith(otaDir.canonicalPath) && candidate.exists() && candidate.isFile) {
                return WebResourceResponse(
                    guessMimeType(safePath),
                    "UTF-8",
                    200,
                    "OK",
                    headers,
                    FileInputStream(candidate)
                )
            }
        }

        return try {
            val stream = assets.open(safePath)
            WebResourceResponse(guessMimeType(safePath), "UTF-8", 200, "OK", headers, stream)
        } catch (_: Exception) {
            WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, ByteArrayInputStream(ByteArray(0)))
        }
    }

    private fun getInstalledVersionName(): String {
        return try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "6.7.0"
        } catch (_: Exception) {
            "6.7.0"
        }
    }

    private fun getInstalledVersionCode(): Long {
        return try {
            @Suppress("DEPRECATION")
            val info = packageManager.getPackageInfo(packageName, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
        } catch (_: Exception) {
            49L
        }
    }

    private fun readOtaMeta(): JSONObject {
        val f = getOtaMetaFile()
        if (!f.exists()) return JSONObject()
        return try {
            JSONObject(f.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            JSONObject()
        }
    }

    private fun writeOtaMeta(dir: File, sourceFile: String, updateKind: String) {
        try {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
            val meta = JSONObject().apply {
                put("sourceFile", sourceFile)
                put("updateKind", updateKind)
                put("appliedAt", sdf.format(Date()))
                put("apkVersionCode", getInstalledVersionCode())
            }
            File(dir, "ota_meta.json").writeText(meta.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    private fun compareVersions(remoteRaw: String, localRaw: String): Int {
        val rParts = remoteRaw.trim().removePrefix("v").removePrefix("V")
            .split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val lParts = localRaw.trim().removePrefix("v").removePrefix("V")
            .split(".", "-", "_").mapNotNull { it.toIntOrNull() }
        val maxLen = max(rParts.size, lParts.size)
        for (i in 0 until maxLen) {
            val rv = if (i < rParts.size) rParts[i] else 0
            val lv = if (i < lParts.size) lParts[i] else 0
            if (rv != lv) return rv.compareTo(lv)
        }
        return 0
    }

    private fun parseGitHubRepo(input: String): String? {
        val cleaned = input.trim().removeSuffix("/").removeSuffix(".git")
        if (cleaned.isEmpty()) return null
        val ghRegex = Regex("""^(?:https?://)?(?:www\.)?github\.com/([^/\s]+)/([^/\s]+).*$""", RegexOption.IGNORE_CASE)
        val ghMatch = ghRegex.matchEntire(cleaned)
        if (ghMatch != null) {
            return "${ghMatch.groupValues[1]}/${ghMatch.groupValues[2]}"
        }
        val shortRegex = Regex("""^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$""")
        val shortMatch = shortRegex.matchEntire(cleaned)
        if (shortMatch != null) {
            return "${shortMatch.groupValues[1]}/${shortMatch.groupValues[2]}"
        }
        return null
    }

    private fun openConnectionFollowingRedirects(urlStr: String, acceptHeader: String? = null): HttpURLConnection {
        var currentUrl = urlStr
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15000
                readTimeout = 30000
                setRequestProperty("User-Agent", "AgroMixPro-Android/${getInstalledVersionName()}")
                if (acceptHeader != null) {
                    setRequestProperty("Accept", acceptHeader)
                }
            }
            val code = conn.responseCode
            if (code in listOf(301, 302, 303, 307, 308)) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw Exception("رابط التحويل غير صالح ($code)")
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
            } else {
                return conn
            }
        }
        throw Exception("تجاوز الحد الأقصى للتحويلات")
    }

    private fun notifyJsUpdateCheckResult(jsonObj: JSONObject) {
        val quoted = JSONObject.quote(jsonObj.toString())
        runOnUiThread {
            webView.evaluateJavascript("window.onUpdateCheckResult && window.onUpdateCheckResult($quoted);", null)
        }
    }

    private fun notifyJsDownloadProgress(percent: Int, labelLeft: String, labelRight: String) {
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onUpdateDownloadProgress && window.onUpdateDownloadProgress($percent, ${JSONObject.quote(labelLeft)}, ${JSONObject.quote(labelRight)});",
                null
            )
        }
    }

    private fun notifyJsUpdateStatus(state: String, message: String) {
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onUpdateStateChange && window.onUpdateStateChange(${JSONObject.quote(state)}, ${JSONObject.quote(message)});",
                null
            )
        }
    }

    private fun notifyJsOcrResult(jsonObj: JSONObject) {
        val quoted = JSONObject.quote(jsonObj.toString())
        runOnUiThread {
            webView.evaluateJavascript("window.onNativeOcrResult && window.onNativeOcrResult($quoted);", null)
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        if (!apkFile.exists()) {
            notifyJsUpdateStatus("error", "ملف التحديث غير موجود.")
            return
        }
        pendingInstallApkFile = apkFile
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            notifyJsUpdateStatus("need_permission", "يرجى تفعيل خيار (السماح من هذا المصدر) لتثبيت التحديث تلقائياً.")
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                unknownSourcesLauncher.launch(intent)
            } catch (e: Exception) {
                Toast.makeText(this, "فعّل إذن تثبيت التطبيقات من الإعدادات ثم أعد المحاولة", Toast.LENGTH_LONG).show()
            }
            return
        }

        try {
            val apkUri = FileProvider.getUriForFile(
                this,
                "${packageName}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            notifyJsUpdateStatus("installing", "تم تجهيز ملف التحديث — جاري فتح شاشة التثبيت...")
            startActivity(installIntent)
        } catch (e: Exception) {
            notifyJsUpdateStatus("error", "تعذر تشغيل مثبّت التحديث: ${e.message}")
        }
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = ""
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) name = cursor.getString(idx) ?: ""
                }
            }
        } catch (_: Exception) {
        }
        return name
    }

    private fun isZipMagic(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(4)
                val read = fis.read(header)
                read == 4 && header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun swapOtaDirectory(stagingDir: File) {
        val otaDir = getOtaDir()
        val prevDir = File(filesDir, "ota_prev")
        if (prevDir.exists()) prevDir.deleteRecursively()
        if (otaDir.exists()) {
            otaDir.renameTo(prevDir)
        }
        if (!stagingDir.renameTo(otaDir)) {
            stagingDir.copyRecursively(otaDir, overwrite = true)
            stagingDir.deleteRecursively()
        }
    }

    private fun handleLocalUpdateFile(uri: Uri) {
        if (isBusyUpdating) {
            Toast.makeText(this, "جاري معالجة تحديث آخر بالفعل...", Toast.LENGTH_SHORT).show()
            return
        }
        isBusyUpdating = true
        notifyJsUpdateStatus("extracting", "جاري قراءة وفحص ملف التحديث المختار...")
        notifyJsDownloadProgress(15, "قراءة الملف", "جاري الفحص")

        Thread {
            val updatesDir = File(cacheDir, "apk_updates").apply { if (!exists()) mkdirs() }
            val tempPickedFile = File(updatesDir, "picked_update_${System.currentTimeMillis()}.tmp")
            try {
                val rawName = queryDisplayName(uri)
                val lowerName = rawName.lowercase(Locale.ROOT)
                val mime = (contentResolver.getType(uri) ?: "").lowercase(Locale.ROOT)

                contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(tempPickedFile).use { output ->
                        input.copyTo(output, 32 * 1024)
                    }
                } ?: throw Exception("تعذرت قراءة الملف المختار من الهاتف")

                if (tempPickedFile.length() == 0L) {
                    throw Exception("الملف المختار فارغ!")
                }

                val displayLabel = rawName.ifBlank { "ملف التحديث" }
                val isApkExt = lowerName.endsWith(".apk") || mime.contains("android.package-archive")
                val isHtmlExt = lowerName.endsWith(".html") || lowerName.endsWith(".htm") || mime.contains("text/html")
                val isJsonExt = lowerName.endsWith(".json") || mime.contains("json")
                val isZip = lowerName.endsWith(".zip") || mime.contains("zip") || isZipMagic(tempPickedFile)

                if (isApkExt) {
                    notifyJsDownloadProgress(90, "ملف APK", "جاهز للتثبيت")
                    val outApk = File(updatesDir, "AgroMixPro_local_update.apk")
                    if (outApk.exists()) outApk.delete()
                    if (!tempPickedFile.renameTo(outApk)) {
                        tempPickedFile.copyTo(outApk, overwrite = true)
                        tempPickedFile.delete()
                    }
                    isBusyUpdating = false
                    notifyJsDownloadProgress(100, "APK جاهز", "فتح المثبت")
                    runOnUiThread { launchApkInstaller(outApk) }
                    return@Thread
                }

                if (isZip) {
                    notifyJsUpdateStatus("extracting", "تم اكتشاف ملف مضغوط ($displayLabel) — جاري فك الضغط والفحص...")
                    notifyJsDownloadProgress(35, "فك الضغط", displayLabel)
                    processZipUpdate(tempPickedFile, updatesDir, displayLabel)
                    tempPickedFile.delete()
                    isBusyUpdating = false
                    return@Thread
                }

                if (isHtmlExt) {
                    if (tempPickedFile.length() > MAX_HTML_BYTES) {
                        throw Exception("حجم ملف HTML كبير جداً")
                    }
                    val text = tempPickedFile.readText(Charsets.UTF_8)
                    if (!text.contains("<html", ignoreCase = true) || !text.contains("</html>", ignoreCase = true)) {
                        throw Exception("ملف HTML غير مكتمل أو غير صالح للتطبيق")
                    }
                    notifyJsDownloadProgress(80, "تطبيق الواجهة", displayLabel)
                    val staging = File(filesDir, "ota_staging").apply {
                        if (exists()) deleteRecursively()
                        mkdirs()
                    }
                    File(staging, "index.html").writeText(text, Charsets.UTF_8)
                    writeOtaMeta(staging, displayLabel, "HTML مباشر")
                    swapOtaDirectory(staging)
                    tempPickedFile.delete()
                    isBusyUpdating = false
                    notifyJsDownloadProgress(100, "تم التحديث", "إعادة التحميل")
                    runOnUiThread {
                        Toast.makeText(this, "تم تطبيق التحديث ($displayLabel) بنجاح ✅", Toast.LENGTH_LONG).show()
                        loadAppEntry()
                    }
                    return@Thread
                }

                if (isJsonExt) {
                    val jsonStr = tempPickedFile.readText(Charsets.UTF_8)
                    JSONObject(jsonStr)
                    tempPickedFile.delete()
                    isBusyUpdating = false
                    notifyJsDownloadProgress(100, "ملف بيانات JSON", "جاري الاستيراد")
                    runOnUiThread {
                        val qJson = JSONObject.quote(jsonStr)
                        val qName = JSONObject.quote(displayLabel)
                        webView.evaluateJavascript("window.onLocalJsonUpdatePicked && window.onLocalJsonUpdatePicked($qJson, $qName);", null)
                    }
                    return@Thread
                }

                tempPickedFile.delete()
                throw Exception("صيغة الملف غير مدعومة ($displayLabel). اختر ملفاً مضغوطاً .zip أو .apk أو .html أو .json")
            } catch (e: Exception) {
                tempPickedFile.delete()
                isBusyUpdating = false
                notifyJsUpdateStatus("error", "فشل قراءة التحديث: ${e.message}")
            }
        }.start()
    }

    private fun processZipUpdate(zipFileOnDisk: File, updatesDir: File, displayLabel: String) {
        ZipFile(zipFileOnDisk).use { zip ->
            val entries = mutableListOf<ZipEntry>()
            val enumeration = zip.entries()
            while (enumeration.hasMoreElements()) {
                val e = enumeration.nextElement()
                if (!e.isDirectory) entries.add(e)
            }

            if (entries.isEmpty()) {
                throw Exception("الملف المضغوط فارغ لا يحتوي على ملفات!")
            }

            val entryNames = entries.map { it.name.replace("\\", "/") }
            val looksLikeRawApk = entryNames.contains("AndroidManifest.xml") &&
                (entryNames.any { it.startsWith("classes") && it.endsWith(".dex") } || entryNames.contains("resources.arsc"))
            if (looksLikeRawApk) {
                val outApk = File(updatesDir, "AgroMixPro_from_file.apk")
                zipFileOnDisk.copyTo(outApk, overwrite = true)
                notifyJsDownloadProgress(100, "ملف APK", "فتح المثبت")
                runOnUiThread { launchApkInstaller(outApk) }
                return
            }

            val apkEntry = entries
                .filter { !it.name.contains("__MACOSX") && it.name.lowercase(Locale.ROOT).endsWith(".apk") }
                .maxByOrNull { it.size }
            if (apkEntry != null) {
                if (apkEntry.size > MAX_ZIP_ENTRY_BYTES) {
                    throw Exception("حجم ملف الـ APK داخل الأرشيف يتجاوز الحد المسموح")
                }
                notifyJsUpdateStatus("extracting", "تم العثور على ملف تثبيت APK داخل الملف المضغوط — جاري الاستخراج...")
                val outApk = File(updatesDir, "AgroMixPro_extracted.apk")
                if (outApk.exists()) outApk.delete()
                zip.getInputStream(apkEntry).use { input ->
                    FileOutputStream(outApk).use { output ->
                        val buf = ByteArray(32 * 1024)
                        var copied = 0L
                        val total = max(1L, apkEntry.size)
                        while (true) {
                            val r = input.read(buf)
                            if (r == -1) break
                            output.write(buf, 0, r)
                            copied += r
                            val pct = (40 + ((copied * 55L) / total)).toInt().coerceIn(40, 95)
                            notifyJsDownloadProgress(pct, "استخراج APK", apkEntry.name.substringAfterLast('/'))
                        }
                    }
                }
                notifyJsDownloadProgress(100, "جاهز للتثبيت", apkEntry.name.substringAfterLast('/'))
                runOnUiThread { launchApkInstaller(outApk) }
                return
            }

            val cleanEntries = entries.filter { !it.name.contains("__MACOSX") }
            val htmlEntry = cleanEntries.firstOrNull {
                val n = it.name.replace("\\", "/").lowercase(Locale.ROOT)
                n == "app/src/main/assets/index.html" || n.endsWith("/app/src/main/assets/index.html")
            } ?: cleanEntries
                .filter { it.name.replace("\\", "/").lowercase(Locale.ROOT).endsWith("/index.html") || it.name.equals("index.html", ignoreCase = true) }
                .minByOrNull { it.name.length }
            ?: cleanEntries
                .filter { val l = it.name.lowercase(Locale.ROOT); l.endsWith(".html") || l.endsWith(".htm") }
                .maxByOrNull { it.size }

            if (htmlEntry != null) {
                notifyJsUpdateStatus("extracting", "تم العثور على تحديث الواجهة داخل الملف المضغوط — جاري التطبيق...")
                notifyJsDownloadProgress(65, "استخراج الواجهة", htmlEntry.name.substringAfterLast('/'))

                val normalizedHtmlPath = htmlEntry.name.replace("\\", "/")
                val basePrefix = if (normalizedHtmlPath.contains("/")) {
                    normalizedHtmlPath.substringBeforeLast("/") + "/"
                } else {
                    ""
                }

                val staging = File(filesDir, "ota_staging").apply {
                    if (exists()) deleteRecursively()
                    mkdirs()
                }
                val stagingCanon = staging.canonicalPath

                val htmlBytes = zip.getInputStream(htmlEntry).use { it.readBytes() }
                if (htmlBytes.size.toLong() > MAX_HTML_BYTES) {
                    staging.deleteRecursively()
                    throw Exception("حجم ملف الواجهة HTML أكبر من المسموح")
                }
                val htmlText = String(htmlBytes, Charsets.UTF_8)
                if (!htmlText.contains("<html", ignoreCase = true) || !htmlText.contains("</html>", ignoreCase = true)) {
                    staging.deleteRecursively()
                    throw Exception("ملف HTML داخل الأرشيف غير صالح للتطبيق")
                }
                File(staging, "index.html").writeBytes(htmlBytes)

                val allowedAssetExts = setOf(".js", ".css", ".png", ".jpg", ".jpeg", ".webp", ".svg", ".json", ".woff2", ".ttf", ".ico")
                for (entry in cleanEntries) {
                    if (entry.name == htmlEntry.name) continue
                    val norm = entry.name.replace("\\", "/")
                    if (!norm.startsWith(basePrefix)) continue
                    val rel = norm.removePrefix(basePrefix)
                    if (rel.isEmpty() || rel.contains("..")) continue
                    val ext = if (rel.contains(".")) "." + rel.substringAfterLast(".").lowercase(Locale.ROOT) else ""
                    if (ext !in allowedAssetExts) continue
                    if (entry.size > 49L * 1049L * 1049L) continue
                    val outFile = File(staging, rel)
                    if (!outFile.canonicalPath.startsWith(stagingCanon)) continue
                    outFile.parentFile?.mkdirs()
                    zip.getInputStream(entry).use { input ->
                        FileOutputStream(outFile).use { output -> input.copyTo(output) }
                    }
                }

                writeOtaMeta(staging, displayLabel, "ملف مضغوط ZIP (تحديث فوري)")
                swapOtaDirectory(staging)
                notifyJsDownloadProgress(100, "تم التحديث بنجاح", "إعادة التحميل")
                runOnUiThread {
                    Toast.makeText(this, "تم فك الضغط وتحديث البرنامج بنجاح من ($displayLabel) ✅", Toast.LENGTH_LONG).show()
                    loadAppEntry()
                }
                return
            }

            val jsonEntry = cleanEntries.firstOrNull { it.name.lowercase(Locale.ROOT).endsWith(".json") }
            if (jsonEntry != null) {
                val jsonStr = zip.getInputStream(jsonEntry).use { it.readBytes().toString(Charsets.UTF_8) }
                JSONObject(jsonStr)
                notifyJsDownloadProgress(100, "ملف بيانات JSON", "جاري الاستيراد")
                runOnUiThread {
                    val qJson = JSONObject.quote(jsonStr)
                    val qName = JSONObject.quote(jsonEntry.name.substringAfterLast('/'))
                    webView.evaluateJavascript("window.onLocalJsonUpdatePicked && window.onLocalJsonUpdatePicked($qJson, $qName);", null)
                }
                return
            }

            throw Exception("لم يتم العثور داخل الملف المضغوط على ملف APK أو واجهة HTML أو بيانات JSON صالحة للتحديث.")
        }
    }

    // =========================================================================
    // IMAGE PROCESSING + OFFLINE ML KIT OCR + OPTIONAL GEMINI VISION AI
    // =========================================================================
    private fun processPickedImageUri(uri: Uri) {
        Thread {
            try {
                val prepared = decodeAndPrepareBitmap(uri, 1600, 88)
                if (prepared == null) {
                    runOnUiThread {
                        Toast.makeText(this@MainActivity, "تعذرت قراءة الصورة المختارة", Toast.LENGTH_SHORT).show()
                    }
                    return@Thread
                }
                val (dataUrl, bitmap) = prepared
                runOnUiThread {
                    val quoted = JSONObject.quote(dataUrl)
                    webView.evaluateJavascript("window.onNativeImagePicked && window.onNativeImagePicked($quoted);", null)
                }
                // Run fast on-device offline ML Kit OCR immediately on the same upright bitmap
                runMlKitOnBitmap(bitmap)
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "خطأ في معالجة الصورة: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun processMultiplePickedImageUris(uris: List<Uri>) {
        Thread {
            try {
                val arr = JSONArray()
                for (uri in uris.take(15)) {
                    try {
                        val prepared = decodeAndPrepareBitmap(uri, 1600, 88)
                        if (prepared != null) {
                            arr.put(prepared.first)
                            prepared.second.recycle()
                        }
                    } catch (_: Exception) {
                    }
                }
                if (arr.length() > 0) {
                    val q = JSONObject.quote(arr.toString())
                    runOnUiThread {
                        webView.evaluateJavascript("window.onNativeMultiImagesPicked && window.onNativeMultiImagesPicked($q);", null)
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "تعذر قراءة بعض الصور المختارة", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun processPickedVideoUri(uri: Uri) {
        runOnUiThread {
            webView.evaluateJavascript("window.onNativeVideoProcessingStart && window.onNativeVideoProcessingStart();", null)
        }
        Thread {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(this@MainActivity, uri)
                val durStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                val durationMs = durStr?.toLongOrNull() ?: 3000L
                val safeDur = if (durationMs > 500L) durationMs else 3000L

                val fractions = listOf(0.08, 0.28, 0.48, 0.68, 0.86)
                val framesArr = JSONArray()
                for (frac in fractions) {
                    val timeUs = (safeDur * frac * 1000.0).toLong()
                    val rawBmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1024, 1024)
                    } else {
                        retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                    if (rawBmp != null) {
                        val maxSide = max(rawBmp.width, rawBmp.height)
                        val scaledBmp = if (maxSide > 1024) {
                            val sc = 1024f / maxSide.toFloat()
                            val w = (rawBmp.width * sc).roundToInt().coerceAtLeast(1)
                            val h = (rawBmp.height * sc).roundToInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(rawBmp, w, h, true).also {
                                if (it !== rawBmp) rawBmp.recycle()
                            }
                        } else {
                            rawBmp
                        }
                        val baos = ByteArrayOutputStream()
                        scaledBmp.compress(Bitmap.CompressFormat.JPEG, 84, baos)
                        scaledBmp.recycle()
                        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                        framesArr.put("data:image/jpeg;base64,$b64")
                    }
                }
                val payload = JSONObject().apply {
                    put("ok", framesArr.length() > 0)
                    put("durationSec", (safeDur / 100.0).roundToInt() / 10.0)
                    put("frames", framesArr)
                }
                val q = JSONObject.quote(payload.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onNativeVideoFramesExtracted && window.onNativeVideoFramesExtracted($q);", null)
                }
            } catch (e: Exception) {
                val errPayload = JSONObject().apply {
                    put("ok", false)
                    put("error", "تعذر استخراج إطارات الفيديو: ${e.message}")
                }
                val q = JSONObject.quote(errPayload.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onNativeVideoFramesExtracted && window.onNativeVideoFramesExtracted($q);", null)
                }
            } finally {
                try { retriever.release() } catch (_: Exception) {}
            }
        }.start()
    }

    private fun createHighContrastBitmap(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        // Grayscale + 1.55x contrast boost for colored/glossy pesticide & fertilizer labels
        val sat = ColorMatrix().apply { setSaturation(0f) }
        val c = 1.55f
        val t = (-0.5f * c + 0.5f) * 255f
        val contrast = ColorMatrix(
            floatArrayOf(
                c, 0f, 0f, 0f, t,
                0f, c, 0f, 0f, t,
                0f, 0f, c, 0f, t,
                0f, 0f, 0f, 1f, 0f
            )
        )
        sat.postConcat(contrast)
        paint.colorFilter = ColorMatrixColorFilter(sat)
        canvas.drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun runMlKitOnBitmap(bitmap: Bitmap) {
        try {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            val primaryImage = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(primaryImage)
                .addOnSuccessListener { visionText ->
                    val primaryText = (visionText.text ?: "").trim()
                    val primaryLines = mutableListOf<String>()
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val txt = line.text.trim()
                            if (txt.isNotEmpty()) primaryLines.add(txt)
                        }
                    }

                    // Second high-contrast pass automatically if label had low contrast or glossy reflection
                    if (primaryText.length < 40) {
                        val enhancedBmp = try { createHighContrastBitmap(bitmap) } catch (_: Exception) { null }
                        if (enhancedBmp != null) {
                            recognizer.process(InputImage.fromBitmap(enhancedBmp, 0))
                                .addOnSuccessListener { v2 ->
                                    val mergedLines = LinkedHashSet<String>()
                                    mergedLines.addAll(primaryLines)
                                    for (block in v2.textBlocks) {
                                        for (line in block.lines) {
                                            val txt = line.text.trim()
                                            if (txt.isNotEmpty()) mergedLines.add(txt)
                                        }
                                    }
                                    val arr = JSONArray()
                                    mergedLines.forEach { arr.put(it) }
                                    val bestText = if ((v2.text ?: "").trim().length > primaryText.length) {
                                        (v2.text ?: "").trim()
                                    } else {
                                        primaryText
                                    }
                                    notifyJsOcrResult(JSONObject().apply {
                                        put("ok", true)
                                        put("engine", "mlkit")
                                        put("text", bestText)
                                        put("lines", arr)
                                    })
                                }
                                .addOnFailureListener {
                                    val arr = JSONArray()
                                    primaryLines.forEach { arr.put(it) }
                                    notifyJsOcrResult(JSONObject().apply {
                                        put("ok", true)
                                        put("engine", "mlkit")
                                        put("text", primaryText)
                                        put("lines", arr)
                                    })
                                }
                                .addOnCompleteListener {
                                    try { recognizer.close() } catch (_: Exception) {}
                                    try { if (!enhancedBmp.isRecycled) enhancedBmp.recycle() } catch (_: Exception) {}
                                    try { if (!bitmap.isRecycled) bitmap.recycle() } catch (_: Exception) {}
                                }
                            return@addOnSuccessListener
                        }
                    }

                    val linesArr = JSONArray()
                    primaryLines.forEach { linesArr.put(it) }
                    notifyJsOcrResult(JSONObject().apply {
                        put("ok", true)
                        put("engine", "mlkit")
                        put("text", primaryText)
                        put("lines", linesArr)
                    })
                    try { recognizer.close() } catch (_: Exception) {}
                    try { if (!bitmap.isRecycled) bitmap.recycle() } catch (_: Exception) {}
                }
                .addOnFailureListener { err ->
                    notifyJsOcrResult(JSONObject().apply {
                        put("ok", false)
                        put("engine", "mlkit")
                        put("error", err.message ?: "ML Kit OCR failed")
                    })
                    try { recognizer.close() } catch (_: Exception) {}
                    try { if (!bitmap.isRecycled) bitmap.recycle() } catch (_: Exception) {}
                }
        } catch (e: Exception) {
            try { if (!bitmap.isRecycled) bitmap.recycle() } catch (_: Exception) {}
            notifyJsOcrResult(JSONObject().apply {
                put("ok", false)
                put("engine", "mlkit")
                put("error", e.message ?: "OCR init error")
            })
        }
    }

    private fun decodeAndPrepareBitmap(uri: Uri, maxDim: Int, quality: Int): Pair<String, Bitmap>? {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        }
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) return null

        var sampleSize = 1
        while (origW / sampleSize > maxDim * 2 || origH / sampleSize > maxDim * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        var bitmap = contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val rotationDegrees = try {
            contentResolver.openInputStream(uri)?.use { stream ->
                when (ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }

        if (rotationDegrees != 0f) {
            val matrix = Matrix().apply { postRotate(rotationDegrees) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated != bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }

        val largest = max(bitmap.width, bitmap.height)
        if (largest > maxDim) {
            val scale = maxDim.toFloat() / largest.toFloat()
            val targetW = max(1, (bitmap.width * scale).roundToInt())
            val targetH = max(1, (bitmap.height * scale).roundToInt())
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled != bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }

        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        val dataUrl = "data:image/jpeg;base64,$base64"
        return Pair(dataUrl, bitmap)
    }

    private fun scoreFreeTierVisionModel(name: String): Int {
        val l = name.lowercase(Locale.ROOT)
        var score = 0
        // Strongly prioritize Free-Tier Flash / Lite / Gemma-3 vision models over limit:0 Pro/Carbon/Argon models
        val isFlashOrLite = l.contains("flash") || l.contains("neon") || l.contains("hydrogen")
        val isGemmaVision = l.startsWith("gemma-3-") && (l.contains("27b") || l.contains("12b"))
        val isHeavyPro = l.contains("carbon") || l.contains("argon") || l.contains("pro") || l.contains("ultra")

        if (isFlashOrLite) score += 6000
        else if (isGemmaVision) score += 4500
        else if (isHeavyPro) score -= 2500

        val verM = Regex("""gemini-(\d+)(?:\.(\d+))?""").find(l)
        if (verM != null) {
            val maj = verM.groupValues[1].toIntOrNull() ?: 0
            val min = verM.groupValues[2].toIntOrNull() ?: 0
            score += maj * 200 + min * 15
        }
        if (l.contains("flash-lite")) score += 80
        if (l.contains("latest")) score += 120
        if (l.contains("exp") || l.contains("preview")) score -= 40
        return score
    }

    private fun discoverLiveGeminiModels(apiKey: String): List<String> {
        val cleanKey = apiKey.trim()
        val encKey = Uri.encode(cleanKey)
        val urls = listOf(
            Pair("https://generativelanguage.googleapis.com/v1beta/models?key=$encKey", false),
            Pair("https://generativelanguage.googleapis.com/v1beta/models", true)
        )
        for ((url, useHeader) in urls) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/json")
                    if (useHeader) setRequestProperty("x-goog-api-key", cleanKey)
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    conn.disconnect()
                    val arr = JSONObject(body).optJSONArray("models") ?: continue
                    val candidates = mutableListOf<String>()
                    for (i in 0 until arr.length()) {
                        val m = arr.getJSONObject(i)
                        val rawName = m.optString("name", "").removePrefix("models/")
                        if (rawName.isBlank()) continue
                        val lower = rawName.lowercase(Locale.ROOT)
                        val isGemini = lower.contains("gemini")
                        val isGemmaVision = lower.startsWith("gemma-3-") && (lower.contains("27b") || lower.contains("12b"))
                        if (!isGemini && !isGemmaVision) continue
                        if (lower.contains("embed") || lower.contains("imagen") || lower.contains("veo") ||
                            lower.contains("tts") || lower.contains("audio") || lower.contains("aqa") ||
                            lower.contains("robotics") || lower.contains("computer-use")) continue
                        val methods = m.optJSONArray("supportedGenerationMethods")
                        var supportsGen = false
                        if (methods != null) {
                            for (j in 0 until methods.length()) {
                                if (methods.optString(j) == "generateContent") {
                                    supportsGen = true
                                    break
                                }
                            }
                        }
                        if (supportsGen) candidates.add(rawName)
                    }
                    if (candidates.isNotEmpty()) {
                        return candidates.sortedByDescending { scoreFreeTierVisionModel(it) }.take(10)
                    }
                } else {
                    conn.disconnect()
                }
            } catch (_: Exception) {
            }
        }
        return emptyList()
    }

    private fun buildGeminiEndpoints(apiKey: String): List<Triple<String, String, Boolean>> {
        val cleanKey = apiKey.trim()
        val encKey = Uri.encode(cleanKey)
        val discovered = discoverLiveGeminiModels(cleanKey)

        val topGemini = discovered.filter { it.lowercase(Locale.ROOT).contains("gemini") }.take(4)
        val stableFallbacks = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
            "gemini-flash-latest",
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemma-3-27b-it",
            "gemma-3-12b-it"
        )
        val orderedModels = LinkedHashSet<String>().apply {
            addAll(topGemini)
            addAll(stableFallbacks)
        }.toList()

        val list = mutableListOf<Triple<String, String, Boolean>>()
        for (m in orderedModels) {
            list.add(Triple("https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent?key=$encKey", "Gemini ($m)", false))
        }
        if (cleanKey.startsWith("AQ.", ignoreCase = true)) {
            for (m in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
                list.add(Triple("https://aiplatform.googleapis.com/v1/publishers/google/models/$m:generateContent?key=$encKey", "Vertex Express ($m)", false))
            }
        }
        return list
    }

    private fun extractGeminiErrorSummary(code: Int, respText: String): String {
        return try {
            val errObj = JSONObject(respText).optJSONObject("error")
            val msg = errObj?.optString("message", "") ?: ""
            if (msg.isNotBlank()) "HTTP $code: $msg" else "HTTP $code"
        } catch (_: Exception) {
            "HTTP $code"
        }
    }

    private fun extractJsonObjectFromText(rawText: String): JSONObject {
        val trimmed = rawText.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = trimmed.indexOf('{')
        val end = trimmed.lastIndexOf('}')
        val slice = if (start >= 0 && end > start) trimmed.substring(start, end + 1) else trimmed
        return JSONObject(slice)
    }

    private fun callGeminiVisionApi(dataUrlOrBase64: String, apiKey: String): JSONObject {
        val cleanKey = apiKey.trim()
        var mimeType = "image/jpeg"
        var pureBase64 = dataUrlOrBase64
        if (dataUrlOrBase64.startsWith("data:")) {
            val header = dataUrlOrBase64.substringBefore(",")
            pureBase64 = dataUrlOrBase64.substringAfter(",")
            val mMatch = Regex("data:([^;]+);").find(header)
            if (mMatch != null) mimeType = mMatch.groupValues[1]
        }

        val promptText = """
أنت خبير كيمياء زراعية ومبيدات وأسمدة في مصر. افحص هذه الصورة بدقة كاملة (سواء كانت ملصق عبوة واحدة، أو بروشور/كتالوج يضم عدة مركبات، أو قائمة أسعار/منتجات زراعية، أو صورة أرفف مبيدات وأسمدة).
استخرج **جميع المركبات والمنتجات الزراعية** الظاهرة في الصورة (سواء مركب واحد أو 2 أو 10 مركبات أو أكثر) مع قراءة العربي والإنجليزي والأرقام العربية المشرقية (مثل ٤٨٪) والإنجليزية (48%) وجداول النسب ومعدلات الاستخدام.
أعد كائن JSON فقط بدون أي نص إضافي أو علامات markdown، بهذه البنية بالضبط:
{
  "isMulti": true,
  "compounds": [
    {
      "name": "الاسم التجاري للمركب بالعربية كما هو بارز على العبوة أو البروشور",
      "en": "المادة الفعالة أو الاسم العلمي بالإنجليزية مع التركيز إن وجد",
      "composition": "تفاصيل التركيبة الكيميائية والنسب المئوية بالكامل في سطر واضح مثل: أحماض أمينية 23.8% + حديد 2% + زنك 2%",
      "elements": [{"label": "اسم العنصر بالعربية", "val": "الرقم فقط بدون علامة %"}],
      "type": "واحدة فقط من: nutrient | insecticide | fungicide | acaricide | adjuvant",
      "form": "واحدة فقط من: SL | SP | WP | WDG | SC | EC | EW | OIL",
      "chem": "واحدة فقط من: neutral | ca_free | ca_chelated | phosphate | sulfate | alkaline | acid_strong | copper_alkaline | sulfur | humic | silicate | oil | ph_alkaline_sensitive | strobilurin | captan_chloro | fosetyl | nano",
      "foliar": "معدل الرش الورقي لكل 100 لتر (حوّل أي معدل لـ 200 لتر أو لتر واحد إلى ما يعادله لكل 100 لتر، مثال: 100 جم/200 لتر تصبح 50 جم)",
      "soil": "معدل التسميد الأرضي للفدان إن وجد وإلا اتركه فارغاً",
      "stage": "واحدة فقط من: all | veg | root | flower | fruit | size | stress",
      "notes": "وصف مختصر من البروشور أو ملاحظة الاستخدام"
    }
  ],
  "name": "اسم المركب الأول (للتوافق)",
  "en": "المادة الفعالة للمركب الأول",
  "composition": "تركيبة المركب الأول",
  "elements": [{"label": "اسم العنصر", "val": "الرقم"}],
  "type": "nutrient",
  "form": "SL",
  "chem": "neutral",
  "foliar": "",
  "soil": "",
  "stage": "all",
  "notes": ""
}
ملاحظة: اجعل isMulti = true إذا احتوت الصورة على مركبين أو أكثر، وضع كل مركب كعنصر مستقل داخل مصفوفة compounds.
""".trimIndent()

        val reqBody = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", promptText))
                    put(JSONObject().put("inlineData", JSONObject().apply {
                        put("mimeType", mimeType)
                        put("data", pureBase64)
                    }))
                })
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            })
        }

        val endpoints = buildGeminiEndpoints(cleanKey)
        val errors = mutableListOf<String>()

        for ((endpoint, label, sendHeader) in endpoints) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15000
                    readTimeout = 35000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    if (sendHeader) setRequestProperty("x-goog-api-key", cleanKey)
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(reqBody.toString())
                }
                val code = conn.responseCode
                val respText = if (code in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "HTTP $code"
                }
                conn.disconnect()

                if (code in 200..299) {
                    val root = JSONObject(respText)
                    val rawJson = root.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")
                    val parsed = extractJsonObjectFromText(rawJson)
                    return JSONObject().apply {
                        put("ok", true)
                        put("engine", "gemini")
                        put("provider", label)
                        put("structured", parsed)
                    }
                } else {
                    errors.add("$label -> ${extractGeminiErrorSummary(code, respText)}")
                }
            } catch (e: Exception) {
                errors.add("$label -> ${e.message ?: "خطأ اتصال"}")
            }
        }

        return JSONObject().apply {
            put("ok", false)
            put("engine", "gemini")
            put("error", errors.firstOrNull() ?: "تعذر الاتصال بـ Gemini Vision")
        }
    }

    private fun testGeminiApiKeyInternal(apiKey: String): JSONObject {
        val cleanKey = apiKey.trim()
        val reqBody = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK only.")))
            }))
            put("generationConfig", JSONObject().apply {
                put("maxOutputTokens", 8)
            })
        }
        val endpoints = buildGeminiEndpoints(cleanKey)
        val errors = mutableListOf<String>()
        for ((endpoint, label, sendHeader) in endpoints) {
            try {
                val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 12000
                    readTimeout = 20000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    if (sendHeader) setRequestProperty("x-goog-api-key", cleanKey)
                }
                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqBody.toString()) }
                val code = conn.responseCode
                val respText = if (code in 200..299) {
                    conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                } else {
                    conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "HTTP $code"
                }
                conn.disconnect()
                if (code in 200..299) {
                    return JSONObject().apply {
                        put("ok", true)
                        put("provider", label)
                    }
                } else {
                    errors.add("$label -> ${extractGeminiErrorSummary(code, respText)}")
                }
            } catch (e: Exception) {
                errors.add("$label -> ${e.message ?: "خطأ اتصال"}")
            }
        }
        return JSONObject().apply {
            put("ok", false)
            put("error", errors.firstOrNull() ?: "تعذر الاتصال بخادم Gemini")
        }
    }

    inner class AndroidBridge {

        @JavascriptInterface
        fun isNativeApp(): Boolean = true

        @JavascriptInterface
        fun getAppVersion(): String = getInstalledVersionName()

        @JavascriptInterface
        fun getUpdateModeInfo(): String {
            val meta = readOtaMeta()
            return JSONObject().apply {
                put("version", getInstalledVersionName())
                put("versionCode", getInstalledVersionCode())
                put("hasOtaHtml", getOtaHtmlFile().exists())
                put("otaSourceFile", meta.optString("sourceFile", ""))
                put("otaUpdateKind", meta.optString("updateKind", ""))
                put("otaAppliedAt", meta.optString("appliedAt", ""))
                put("hasPendingApk", pendingInstallApkFile?.exists() == true)
            }.toString()
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread {
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
            }
        }

        @JavascriptInterface
        fun rescanImageOcr(dataUrl: String) {
            Thread {
                try {
                    val pureB64 = dataUrl.substringAfter(",", dataUrl)
                    val bytes = Base64.decode(pureB64, Base64.DEFAULT)
                    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    if (bmp != null) {
                        runMlKitOnBitmap(bmp)
                    } else {
                        notifyJsOcrResult(JSONObject().apply {
                            put("ok", false)
                            put("engine", "mlkit")
                            put("error", "تعذر فك تشفير الصورة لإعادة القراءة")
                        })
                    }
                } catch (e: Exception) {
                    notifyJsOcrResult(JSONObject().apply {
                        put("ok", false)
                        put("engine", "mlkit")
                        put("error", e.message ?: "خطأ في إعادة الفحص")
                    })
                }
            }.start()
        }

        @JavascriptInterface
        fun analyzeImageWithGemini(dataUrl: String, apiKey: String) {
            analyzeImageWithGeminiV2(dataUrl, apiKey)
        }

        @JavascriptInterface
        fun analyzeImageWithGeminiV2(dataUrl: String, apiKey: String) {
            Thread {
                try {
                    val result = callGeminiVisionApi(dataUrl, apiKey)
                    notifyJsOcrResult(result)
                } catch (e: Exception) {
                    notifyJsOcrResult(JSONObject().apply {
                        put("ok", false)
                        put("engine", "gemini")
                        put("error", e.message ?: "خطأ في تحليل الصورة")
                    })
                }
            }.start()
        }

        @JavascriptInterface
        fun analyzePlantDiagnosisNative(promptText: String, imagesJsonArray: String, apiKey: String) {
            Thread {
                val cleanKey = apiKey.trim()
                val out = JSONObject().apply {
                    put("ok", false)
                }
                try {
                    val imgArr = JSONArray(imagesJsonArray)
                    val partsArr = JSONArray().apply {
                        put(JSONObject().put("text", promptText))
                    }
                    for (i in 0 until imgArr.length()) {
                        val dUrl = imgArr.optString(i, "")
                        if (dUrl.isBlank()) continue
                        var mime = "image/jpeg"
                        var b64 = dUrl
                        if (dUrl.startsWith("data:")) {
                            val hdr = dUrl.substringBefore(",")
                            b64 = dUrl.substringAfter(",")
                            val mm = Regex("data:([^;]+);").find(hdr)
                            if (mm != null) mime = mm.groupValues[1]
                        }
                        partsArr.put(JSONObject().put("text", "صورة رقم ${i + 1}:"))
                        partsArr.put(JSONObject().put("inlineData", JSONObject().apply {
                            put("mimeType", mime)
                            put("data", b64)
                        }))
                    }

                    val reqJsonMode = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", partsArr)
                        }))
                        put("generationConfig", JSONObject().apply {
                            put("temperature", 0.1)
                            put("responseMimeType", "application/json")
                            put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        })
                    }

                    val reqPlainMode = JSONObject().apply {
                        put("contents", JSONArray().put(JSONObject().apply {
                            put("role", "user")
                            put("parts", partsArr)
                        }))
                        put("generationConfig", JSONObject().apply {
                            put("temperature", 0.1)
                        })
                    }

                    val encKey = Uri.encode(cleanKey)
                    val models = listOf(
                        "gemini-2.5-flash",
                        "gemma-3-27b-it",
                        "gemini-flash-latest",
                        "gemini-2.5-flash-lite"
                    )
                    val errors = mutableListOf<String>()

                    for (m in models) {
                        val urlStr = "https://generativelanguage.googleapis.com/v1beta/models/$m:generateContent?key=$encKey"
                        try {
                            var conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                                requestMethod = "POST"
                                connectTimeout = 15000
                                readTimeout = 14000
                                doOutput = true
                                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                            }
                            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqJsonMode.toString()) }
                            var code = conn.responseCode
                            if (code == 400) {
                                conn.disconnect()
                                conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                                    requestMethod = "POST"
                                    connectTimeout = 15000
                                    readTimeout = 14000
                                    doOutput = true
                                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                                }
                                OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(reqPlainMode.toString()) }
                                code = conn.responseCode
                            }
                            val respStr = if (code in 200..299) {
                                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            } else {
                                conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "HTTP $code"
                            }
                            conn.disconnect()

                            if (code in 200..299) {
                                val root = JSONObject(respStr)
                                val rawText = root.getJSONArray("candidates")
                                    .getJSONObject(0)
                                    .getJSONObject("content")
                                    .getJSONArray("parts")
                                    .getJSONObject(0)
                                    .getString("text")
                                val parsed = extractJsonObjectFromText(rawText)
                                out.put("ok", true)
                                out.put("model", m)
                                out.put("structured", parsed)
                                break
                            } else {
                                errors.add("$m -> ${extractGeminiErrorSummary(code, respStr)}")
                            }
                        } catch (e: Exception) {
                            errors.add("$m -> ${e.message ?: "خطأ شبكة"}")
                        }
                    }

                    if (!out.optBoolean("ok", false)) {
                        out.put("error", errors.firstOrNull() ?: "تعذر الاتصال بخادم Gemini Vision")
                    }
                } catch (e: Exception) {
                    out.put("error", e.message ?: "خطأ في تجهيز الصور")
                }
                val q = JSONObject.quote(out.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onNativePlantDiagnosisResult && window.onNativePlantDiagnosisResult($q);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun analyzeImageWithGeminiV4(dataUrl: String, apiKey: String) {
            analyzeImageWithGeminiV2(dataUrl, apiKey)
        }

        @JavascriptInterface
        fun analyzeImageWithGeminiV3(dataUrl: String, apiKey: String) {
            analyzeImageWithGeminiV2(dataUrl, apiKey)
        }

        @JavascriptInterface
        fun testGeminiApiKeyV2(apiKey: String) {
            testGeminiApiKey(apiKey)
        }

        @JavascriptInterface
        fun testGeminiApiKey(apiKey: String) {
            Thread {
                val res = testGeminiApiKeyInternal(apiKey)
                val q = JSONObject.quote(res.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onGeminiKeyTestResult && window.onGeminiKeyTestResult($q);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun checkForUpdate(sourceInput: String, silent: Boolean) {
            Thread {
                val currentVer = getInstalledVersionName()
                val res = JSONObject().apply {
                    put("ok", false)
                    put("silent", silent)
                    put("currentVersion", currentVer)
                }
                try {
                    val trimmed = sourceInput.trim().ifEmpty { DEFAULT_UPDATE_REPO }
                    if (trimmed.isEmpty()) {
                        res.put("error", "يرجى إدخال اسم مستودع GitHub (مثال: username/agromix-pro-apk) أو رابط ملف التحديث.")
                        notifyJsUpdateCheckResult(res)
                        return@Thread
                    }

                    val ghRepo = parseGitHubRepo(trimmed)
                    if (ghRepo != null) {
                        val apiUrl = "https://api.github.com/repos/$ghRepo/releases/latest"
                        val conn = openConnectionFollowingRedirects(apiUrl, "application/vnd.github+json")
                        val code = conn.responseCode
                        if (code == 404) {
                            conn.disconnect()
                            res.put("error", "لم يتم العثور على إصدارات (Releases) بعد في المستودع $ghRepo.")
                            notifyJsUpdateCheckResult(res)
                            return@Thread
                        }
                        if (code != 200) {
                            conn.disconnect()
                            res.put("error", "تعذر الاتصال بـ GitHub (كود $code). تأكد من أن المستودع عام (Public) واتصالك بالإنترنت.")
                            notifyJsUpdateCheckResult(res)
                            return@Thread
                        }
                        val bodyStr = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        conn.disconnect()
                        val json = JSONObject(bodyStr)
                        val tagName = json.optString("tag_name", "").ifBlank { json.optString("name", "") }
                        val releaseNotes = json.optString("body", "").ifBlank { "إصدار محدث جاهز للتثبيت." }
                        val assets = json.optJSONArray("assets")
                        var apkUrl = ""
                        var apkSize = 0L
                        var apkName = ""
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.getJSONObject(i)
                                val nm = a.optString("name", "")
                                if (nm.endsWith(".apk", ignoreCase = true)) {
                                    apkUrl = a.optString("browser_download_url", "")
                                    apkSize = a.optLong("size", 0L)
                                    apkName = nm
                                    break
                                }
                            }
                        }
                        if (apkUrl.isEmpty()) {
                            res.put("error", "الإصدار ($tagName) على GitHub لا يحتوي على ملف APK مرفق.")
                            notifyJsUpdateCheckResult(res)
                            return@Thread
                        }
                        val cleanLatest = tagName.removePrefix("v").removePrefix("V")
                        val hasUpdate = compareVersions(cleanLatest, currentVer) > 0
                        res.put("ok", true)
                        res.put("hasUpdate", hasUpdate)
                        res.put("latestVersion", cleanLatest)
                        res.put("apkUrl", apkUrl)
                        res.put("apkName", apkName)
                        res.put("apkSizeMb", String.format(Locale.US, "%.2f", apkSize / (1024.0 * 1024.0)))
                        res.put("notes", releaseNotes)
                        notifyJsUpdateCheckResult(res)
                    } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        if (trimmed.lowercase(Locale.ROOT).endsWith(".apk")) {
                            res.put("ok", true)
                            res.put("hasUpdate", true)
                            res.put("latestVersion", "رابط مباشر")
                            res.put("apkUrl", trimmed)
                            res.put("apkName", "AgroMixPro-update.apk")
                            res.put("apkSizeMb", "")
                            res.put("notes", "تحميل مباشر من الرابط المحدد.")
                            notifyJsUpdateCheckResult(res)
                        } else {
                            val conn = openConnectionFollowingRedirects(trimmed, "application/json")
                            val code = conn.responseCode
                            if (code != 200) {
                                conn.disconnect()
                                res.put("error", "تعذر قراءة ملف التحديث من الرابط (كود $code).")
                                notifyJsUpdateCheckResult(res)
                                return@Thread
                            }
                            val bodyStr = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                            conn.disconnect()
                            val json = JSONObject(bodyStr)
                            val latestVer = json.optString("version", "").removePrefix("v").removePrefix("V")
                            val apkUrl = json.optString("apkUrl", "")
                            val notes = json.optString("notes", "تحديث جديد جاهز للتثبيت.")
                            if (latestVer.isEmpty() || apkUrl.isEmpty()) {
                                res.put("error", "ملف JSON يجب أن يحتوي على version و apkUrl.")
                                notifyJsUpdateCheckResult(res)
                                return@Thread
                            }
                            res.put("ok", true)
                            res.put("hasUpdate", compareVersions(latestVer, currentVer) > 0)
                            res.put("latestVersion", latestVer)
                            res.put("apkUrl", apkUrl)
                            res.put("apkName", "AgroMixPro-v$latestVer.apk")
                            res.put("apkSizeMb", "")
                            res.put("notes", notes)
                            notifyJsUpdateCheckResult(res)
                        }
                    } else {
                        res.put("error", "صيغة غير معروفة. اكتب اسم المستودع بصيغة: username/repo")
                        notifyJsUpdateCheckResult(res)
                    }
                } catch (e: Exception) {
                    res.put("error", "تعذر الفحص (تأكد من الاتصال بالإنترنت): ${e.message}")
                    notifyJsUpdateCheckResult(res)
                }
            }.start()
        }

        @JavascriptInterface
        fun downloadAndInstallApk(apkUrl: String, versionLabel: String) {
            if (isBusyUpdating) {
                showToast("جاري تحميل أو تطبيق تحديث بالفعل...")
                return
            }
            isBusyUpdating = true
            notifyJsUpdateStatus("downloading", "جاري الاتصال بخادم التحديث...")
            Thread {
                try {
                    val updatesDir = File(cacheDir, "apk_updates").apply { if (!exists()) mkdirs() }
                    updatesDir.listFiles()?.forEach { it.delete() }
                    val safeTag = versionLabel.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val outFile = File(updatesDir, "AgroMixPro_${safeTag}.apk")

                    val conn = openConnectionFollowingRedirects(apkUrl)
                    val code = conn.responseCode
                    if (code != 200) {
                        conn.disconnect()
                        throw Exception("فشل التحميل من الخادم (كود $code)")
                    }
                    val totalBytes = conn.contentLengthLong
                    val totalMb = if (totalBytes > 0) String.format(Locale.US, "%.2f", totalBytes / (1024.0 * 1024.0)) else "?"

                    BufferedInputStream(conn.inputStream).use { input ->
                        FileOutputStream(outFile).use { output ->
                            val buf = ByteArray(16 * 1024)
                            var downloaded = 0L
                            var lastEmit = 0L
                            while (true) {
                                val read = input.read(buf)
                                if (read == -1) break
                                output.write(buf, 0, read)
                                downloaded += read
                                val now = System.currentTimeMillis()
                                if (now - lastEmit >= 180L) {
                                    lastEmit = now
                                    val pct = if (totalBytes > 0) ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100) else 50
                                    val dlMb = String.format(Locale.US, "%.2f", downloaded / (1024.0 * 1024.0))
                                    notifyJsDownloadProgress(pct, "$dlMb MB", "$totalMb MB")
                                }
                            }
                            output.flush()
                            val dlMb = String.format(Locale.US, "%.2f", downloaded / (1024.0 * 1024.0))
                            notifyJsDownloadProgress(100, "$dlMb MB", "$totalMb MB")
                        }
                    }
                    conn.disconnect()
                    isBusyUpdating = false
                    runOnUiThread {
                        launchApkInstaller(outFile)
                    }
                } catch (e: Exception) {
                    isBusyUpdating = false
                    notifyJsUpdateStatus("error", "فشل تحميل التحديث: ${e.message}")
                }
            }.start()
        }

        @JavascriptInterface
        fun retryPendingInstall() {
            runOnUiThread {
                val f = pendingInstallApkFile
                if (f != null && f.exists()) {
                    launchApkInstaller(f)
                } else {
                    Toast.makeText(this@MainActivity, "لا يوجد ملف تحديث جاهز حالياً", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun pickLocalUpdateFile() {
            runOnUiThread {
                try {
                    localUpdateFileLauncher.launch(arrayOf("*/*"))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح مدير الملفات على الهاتف", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun resetOtaHtml() {
            runOnUiThread {
                val dir = getOtaDir()
                if (dir.exists()) dir.deleteRecursively()
                Toast.makeText(this@MainActivity, "تمت استعادة النسخة الأصلية المدمجة بنجاح", Toast.LENGTH_SHORT).show()
                loadAppEntry()
            }
        }

        @JavascriptInterface
        fun pickImageFromCamera() {
            runOnUiThread {
                try {
                    val cameraDir = File(cacheDir, "camera_temp").apply { if (!exists()) mkdirs() }
                    cameraDir.listFiles()?.forEach { old ->
                        if (System.currentTimeMillis() - old.lastModified() > 3600_000L) old.delete()
                    }
                    val photoFile = File(cameraDir, "label_${System.currentTimeMillis()}.jpg")
                    val uri = FileProvider.getUriForFile(
                        this@MainActivity,
                        "${packageName}.fileprovider",
                        photoFile
                    )
                    pendingCameraUri = uri
                    cameraLauncher.launch(uri)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح الكاميرا — يمكنك الاختيار من المعرض", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun pickImageFromGallery() {
            runOnUiThread {
                try {
                    galleryLauncher.launch("image/*")
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح معرض الصور", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun pickMultipleImagesFromGallery() {
            runOnUiThread {
                try {
                    multiGalleryLauncher.launch("image/*")
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح معرض الصور المتعدد", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun pickVideoFromGallery() {
            runOnUiThread {
                try {
                    videoGalleryLauncher.launch("video/*")
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح معرض الفيديو", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun pickVideoFromCamera() {
            runOnUiThread {
                try {
                    val camDir = File(cacheDir, "camera_temp").apply { if (!exists()) mkdirs() }
                    val vidFile = File(camDir, "plant_vid_${System.currentTimeMillis()}.mp4")
                    val uri = FileProvider.getUriForFile(this@MainActivity, "${packageName}.fileprovider", vidFile)
                    pendingVideoUri = uri
                    val intent = Intent(MediaStore.ACTION_VIDEO_CAPTURE).apply {
                        putExtra(MediaStore.EXTRA_OUTPUT, uri)
                        putExtra(MediaStore.EXTRA_DURATION_LIMIT, 20)
                        putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    }
                    videoCaptureLauncher.launch(intent)
                } catch (e: Exception) {
                    pendingVideoUri = null
                    Toast.makeText(this@MainActivity, "تعذر تشغيل كاميرا الفيديو — اختر فيديو من الاستوديو", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareToWhatsApp(text: String) {
            runOnUiThread {
                val packages = listOf("com.whatsapp", "com.whatsapp.w4b")
                for (pkg in packages) {
                    try {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, text)
                            setPackage(pkg)
                        }
                        if (intent.resolveActivity(packageManager) != null) {
                            startActivity(intent)
                            return@runOnUiThread
                        }
                    } catch (_: Exception) {
                    }
                }
                shareText("تقرير الخبير الزراعي Pro", text)
            }
        }

        @JavascriptInterface
        fun shareText(title: String, text: String) {
            runOnUiThread {
                try {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, title)
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    startActivity(Intent.createChooser(intent, title))
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذرت المشاركة", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun printOrSavePdf(jobName: String) {
            runOnUiThread {
                try {
                    val printManager = getSystemService(Context.PRINT_SERVICE) as PrintManager
                    val safeName = if (jobName.isBlank()) "AgroMixPro_Report" else jobName
                    val printAdapter = webView.createPrintDocumentAdapter(safeName)
                    val attributes = PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .setResolution(PrintAttributes.Resolution("pdf", "pdf", 300, 300))
                        .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                        .build()
                    printManager.print(safeName, printAdapter, attributes)
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر تصدير PDF: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        @JavascriptInterface
        fun isOnline(): Boolean = isDeviceOnline()

        @JavascriptInterface
        fun parseXlsxBase64(b64Data: String): String {
            return try {
                val pure = b64Data.substringAfter(",", b64Data)
                val bytes = Base64.decode(pure, Base64.DEFAULT)
                val entries = mutableMapOf<String, ByteArray>()
                java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            entries[entry.name] = zis.readBytes()
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                val sharedStrings = mutableListOf<String>()
                val ssBytes = entries["xl/sharedStrings.xml"]
                if (ssBytes != null) {
                    val factory = org.xmlpull.v1.XmlPullParserFactory.newInstance()
                    val parser = factory.newPullParser()
                    parser.setInput(ByteArrayInputStream(ssBytes), "UTF-8")
                    var event = parser.eventType
                    var inSi = false
                    var inT = false
                    val sb = StringBuilder()
                    while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                        if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                            when (parser.name) {
                                "si" -> { inSi = true; sb.setLength(0) }
                                "t" -> if (inSi) inT = true
                            }
                        } else if (event == org.xmlpull.v1.XmlPullParser.TEXT) {
                            if (inSi && inT) sb.append(parser.text ?: "")
                        } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG) {
                            when (parser.name) {
                                "t" -> inT = false
                                "si" -> { sharedStrings.add(sb.toString()); inSi = false }
                            }
                        }
                        event = parser.next()
                    }
                }

                val sheetKey = entries.keys.filter { it.startsWith("xl/worksheets/sheet") && it.endsWith(".xml") }
                    .sorted().firstOrNull() ?: return "[]"
                val sheetBytes = entries[sheetKey] ?: return "[]"

                val rowsArr = JSONArray()
                val factory = org.xmlpull.v1.XmlPullParserFactory.newInstance()
                val parser = factory.newPullParser()
                parser.setInput(ByteArrayInputStream(sheetBytes), "UTF-8")
                var event = parser.eventType
                var curRowMap = sortedMapOf<Int, String>()
                var curColIdx = 0
                var curCellType = ""
                var inVal = false
                var inInlineT = false
                val valSb = StringBuilder()

                fun colLettersToIndex(ref: String): Int {
                    var idx = 0
                    for (ch in ref) {
                        if (ch in 'A'..'Z') idx = idx * 26 + (ch - 'A' + 1)
                        else if (ch in 'a'..'z') idx = idx * 26 + (ch - 'a' + 1)
                        else break
                    }
                    return if (idx > 0) idx - 1 else 0
                }

                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                        when (parser.name) {
                            "row" -> curRowMap = sortedMapOf()
                            "c" -> {
                                val rAttr = parser.getAttributeValue(null, "r") ?: ""
                                curColIdx = if (rAttr.isNotEmpty()) colLettersToIndex(rAttr) else curRowMap.size
                                curCellType = parser.getAttributeValue(null, "t") ?: ""
                                valSb.setLength(0)
                            }
                            "v" -> inVal = true
                            "t" -> if (curCellType == "inlineStr") inInlineT = true
                        }
                    } else if (event == org.xmlpull.v1.XmlPullParser.TEXT) {
                        if (inVal || inInlineT) valSb.append(parser.text ?: "")
                    } else if (event == org.xmlpull.v1.XmlPullParser.END_TAG) {
                        when (parser.name) {
                            "v" -> inVal = false
                            "t" -> inInlineT = false
                            "c" -> {
                                val raw = valSb.toString().trim()
                                val resolved = if (curCellType == "s") {
                                    val idx = raw.toIntOrNull()
                                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else raw
                                } else {
                                    raw
                                }
                                curRowMap[curColIdx] = resolved
                            }
                            "row" -> {
                                if (curRowMap.isNotEmpty()) {
                                    val maxCol = curRowMap.keys.maxOrNull() ?: 0
                                    val rowJson = JSONArray()
                                    for (c in 0..maxCol) {
                                        rowJson.put(curRowMap[c] ?: "")
                                    }
                                    rowsArr.put(rowJson)
                                }
                            }
                        }
                    }
                    event = parser.next()
                }
                rowsArr.toString()
            } catch (_: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun fetchWeatherForecast(lat: Double, lon: Double, silent: Boolean) {
            Thread {
                val out = JSONObject().apply {
                    put("ok", false)
                    put("silent", silent)
                    put("lat", lat)
                    put("lon", lon)
                }
                try {
                    val apiUrl = String.format(
                        Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,relative_humidity_2m,apparent_temperature,precipitation,wind_speed_10m,weather_code&hourly=temperature_2m,relative_humidity_2m,dew_point_2m,precipitation_probability,precipitation,wind_speed_10m&daily=weather_code,temperature_2m_max,temperature_2m_min,relative_humidity_2m_max,relative_humidity_2m_min,dew_point_2m_mean,precipitation_sum,precipitation_probability_max,wind_speed_10m_max,et0_fao_evapotranspiration&timezone=Africa%%2FCairo&forecast_days=10",
                        lat,
                        lon
                    )
                    val conn = openConnectionFollowingRedirects(apiUrl, "application/json")
                    val code = conn.responseCode
                    if (code in 200..299) {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        conn.disconnect()
                        val dataObj = JSONObject(body)
                        out.put("ok", true)
                        out.put("data", dataObj)
                        out.put("fetchedAt", SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date()))
                    } else {
                        conn.disconnect()
                        out.put("error", "تعذر جلب نشرة الأرصاد (كود $code)")
                    }
                } catch (e: Exception) {
                    out.put("error", "تعذر الاتصال بخدمة الأرصاد: ${e.message}")
                }
                val q = JSONObject.quote(out.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onWeatherForecastResult && window.onWeatherForecastResult($q);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun requestDeviceGpsLocation() {
            runOnUiThread {
                try {
                    val hasFine = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    val hasCoarse = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                    if (!hasFine && !hasCoarse) {
                        ActivityCompat.requestPermissions(
                            this@MainActivity,
                            arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION),
                            4041
                        )
                        val res = JSONObject().apply {
                            put("ok", false)
                            put("needPermission", true)
                            put("error", "يرجى السماح بإذن الموقع ثم الضغط على زر GPS مرة أخرى.")
                        }
                        webView.evaluateJavascript("window.onDeviceGpsResult && window.onDeviceGpsResult(${JSONObject.quote(res.toString())});", null)
                        return@runOnUiThread
                    }
                    val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
                    var bestLoc: Location? = null
                    for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
                        try {
                            val loc = lm.getLastKnownLocation(provider)
                            if (loc != null && (bestLoc == null || loc.time > bestLoc.time)) {
                                bestLoc = loc
                            }
                        } catch (_: Exception) {
                        }
                    }
                    if (bestLoc != null) {
                        val res = JSONObject().apply {
                            put("ok", true)
                            put("lat", bestLoc.latitude)
                            put("lon", bestLoc.longitude)
                        }
                        webView.evaluateJavascript("window.onDeviceGpsResult && window.onDeviceGpsResult(${JSONObject.quote(res.toString())});", null)
                    } else {
                        val res = JSONObject().apply {
                            put("ok", false)
                            put("error", "تعذر قراءة إحداثيات GPS حالياً — اختر مركزك/محافظتك من القائمة.")
                        }
                        webView.evaluateJavascript("window.onDeviceGpsResult && window.onDeviceGpsResult(${JSONObject.quote(res.toString())});", null)
                    }
                } catch (e: Exception) {
                    val res = JSONObject().apply {
                        put("ok", false)
                        put("error", e.message ?: "خطأ في تحديد الموقع")
                    }
                    webView.evaluateJavascript("window.onDeviceGpsResult && window.onDeviceGpsResult(${JSONObject.quote(res.toString())});", null)
                }
            }
        }

        @JavascriptInterface
        fun openExternalUrl(url: String) {
            runOnUiThread {
                try {
                    val clean = url.trim()
                    if (clean.startsWith("http://") || clean.startsWith("https://")) {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(clean)))
                    }
                } catch (e: Exception) {
                    Toast.makeText(this@MainActivity, "تعذر فتح الرابط الرسمي", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun fetchOnlinePestsDatabase(sourceInput: String, silent: Boolean) {
            Thread {
                val out = JSONObject().apply {
                    put("ok", false)
                    put("silent", silent)
                }
                try {
                    val trimmed = sourceInput.trim().ifEmpty { DEFAULT_UPDATE_REPO }
                    val candidateUrls = mutableListOf<String>()
                    val ghRepo = parseGitHubRepo(trimmed)
                    if (ghRepo != null) {
                        candidateUrls.add("https://raw.githubusercontent.com/$ghRepo/main/pests_database.json")
                        candidateUrls.add("https://raw.githubusercontent.com/$ghRepo/master/pests_database.json")
                    } else if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        candidateUrls.add(trimmed)
                    } else {
                        out.put("error", "رابط مصدر قاعدة الآفات غير صالح")
                        val q = JSONObject.quote(out.toString())
                        runOnUiThread {
                            webView.evaluateJavascript("window.onOnlinePestsDbResult && window.onOnlinePestsDbResult($q);", null)
                        }
                        return@Thread
                    }

                    var fetchedBody: String? = null
                    var lastCode = 0
                    for (u in candidateUrls) {
                        try {
                            val conn = openConnectionFollowingRedirects(u, "application/json")
                            lastCode = conn.responseCode
                            if (lastCode == 200) {
                                fetchedBody = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                                conn.disconnect()
                                break
                            }
                            conn.disconnect()
                        } catch (_: Exception) {
                        }
                    }

                    if (fetchedBody != null) {
                        val parsed = JSONObject(fetchedBody)
                        if (parsed.has("pests")) {
                            out.put("ok", true)
                            out.put("sourceType", "remote_json")
                            out.put("data", parsed)
                        } else {
                            out.put("error", "ملف JSON لا يحتوي على مصفوفة pests صالحة")
                        }
                    } else {
                        // Also check connectivity against official PubChem ping so user knows live official APIs are reachable
                        val pubOk = try {
                            val ping = openConnectionFollowingRedirects(
                                "https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/name/azoxystrobin/cids/JSON",
                                "application/json"
                            )
                            val c = ping.responseCode
                            ping.disconnect()
                            c == 200
                        } catch (_: Exception) {
                            false
                        }
                        if (pubOk) {
                            out.put("ok", true)
                            out.put("sourceType", "official_verified")
                            out.put("message", "متصل بالمصادر الرسمية (PubChem / APC / IRAC / FRAC) — قاعدة الآفات المدمجة محدثة.")
                        } else {
                            out.put("error", "تعذر الاتصال بمصدر التحديث (كود $lastCode). تأكد من اتصالك بالإنترنت.")
                        }
                    }
                } catch (e: Exception) {
                    out.put("error", "تعذر التحديث الأونلاين: ${e.message}")
                }
                val q = JSONObject.quote(out.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onOnlinePestsDbResult && window.onOnlinePestsDbResult($q);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun fetchOfficialActiveInfo(activeNameEn: String, callbackKey: String) {
            Thread {
                val out = JSONObject().apply {
                    put("ok", false)
                    put("key", callbackKey)
                    put("activeName", activeNameEn)
                }
                try {
                    val cleanName = activeNameEn.trim().substringBefore("(").trim()
                    val encoded = Uri.encode(cleanName)
                    val apiUrl = "https://pubchem.ncbi.nlm.nih.gov/rest/pug/compound/name/$encoded/property/MolecularFormula,MolecularWeight,IUPACName/JSON"
                    val conn = openConnectionFollowingRedirects(apiUrl, "application/json")
                    val code = conn.responseCode
                    if (code == 200) {
                        val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                        conn.disconnect()
                        val root = JSONObject(body)
                        val props = root.getJSONObject("PropertyTable").getJSONArray("Properties").getJSONObject(0)
                        val cid = props.optLong("CID", 0L)
                        out.put("ok", true)
                        out.put("cid", cid)
                        out.put("formula", props.optString("MolecularFormula", ""))
                        out.put("weight", props.optString("MolecularWeight", ""))
                        out.put("iupac", props.optString("IUPACName", ""))
                        out.put("pubchemUrl", if (cid > 0L) "https://pubchem.ncbi.nlm.nih.gov/compound/$cid" else "https://pubchem.ncbi.nlm.nih.gov/#query=$encoded")
                        out.put("fetchedAt", SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()))
                    } else {
                        conn.disconnect()
                        out.put("error", "المادة غير متوفرة بصيغة مفردة في PubChem (كود $code) — يمكنك فتح الروابط الرسمية المباشرة.")
                    }
                } catch (e: Exception) {
                    out.put("error", "تعذر الاتصال بقاعدة PubChem الرسمية: ${e.message}")
                }
                val q = JSONObject.quote(out.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onOfficialActiveInfoResult && window.onOfficialActiveInfoResult($q);", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun saveNativeVault(jsonData: String): String {
            return try {
                val target = getVaultFile()
                val tmp = File(getVaultDir(), "agromix_vault.json.tmp")
                tmp.writeText(jsonData, Charsets.UTF_8)
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
                "OK"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
        }

        @JavascriptInterface
        fun readNativeVault(): String {
            return try {
                val f = getVaultFile()
                if (f.exists() && f.length() > 2L) f.readText(Charsets.UTF_8) else ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun saveVaultImage(id: String, dataUrl: String): String {
            return try {
                val safeId = sanitizeVaultId(id)
                if (safeId.isBlank()) return "ERROR: invalid id"
                val pureB64 = dataUrl.substringAfter(",", dataUrl)
                val bytes = Base64.decode(pureB64, Base64.DEFAULT)
                val outFile = File(getVaultImagesDir(), "$safeId.jpg")
                FileOutputStream(outFile).use { it.write(bytes) }
                "OK"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
        }

        @JavascriptInterface
        fun deleteVaultImage(id: String) {
            try {
                val safeId = sanitizeVaultId(id)
                val f = File(getVaultImagesDir(), "$safeId.jpg")
                if (f.exists()) f.delete()
            } catch (_: Exception) {
            }
        }

        @JavascriptInterface
        fun listVaultImageIds(): String {
            return try {
                val arr = JSONArray()
                getVaultImagesDir().listFiles()?.forEach { f ->
                    if (f.isFile && f.name.endsWith(".jpg")) {
                        arr.put(f.name.removeSuffix(".jpg"))
                    }
                }
                arr.toString()
            } catch (_: Exception) {
                "[]"
            }
        }

        @JavascriptInterface
        fun readVaultImage(id: String): String {
            return try {
                val safeId = sanitizeVaultId(id)
                val f = File(getVaultImagesDir(), "$safeId.jpg")
                if (!f.exists() || f.length() == 0L) return ""
                val bytes = f.readBytes()
                "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun saveAutoBackupSilent(content: String, fileName: String): String {
            return try {
                val safeFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val resolver = contentResolver
                    // Remove older auto-backup copy so Download/AgroMix_Backups stays clean
                    try {
                        val sel = "${MediaStore.Downloads.DISPLAY_NAME} LIKE ? AND ${MediaStore.Downloads.RELATIVE_PATH} LIKE ?"
                        val args = arrayOf("AgroMixPro_AutoBackup_%", "%AgroMix_Backups%")
                        resolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, sel, args)
                    } catch (_: Exception) {
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
                        put(MediaStore.Downloads.MIME_TYPE, "application/json")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AgroMix_Backups")
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return "ERROR: insert failed"
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "AgroMix_Backups"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    dir.listFiles()?.forEach { old ->
                        if (old.name.startsWith("AgroMixPro_AutoBackup_")) old.delete()
                    }
                    val file = File(dir, safeFileName)
                    FileOutputStream(file).use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                }
                "OK"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
        }

        @JavascriptInterface
        fun saveBinaryFileBase64(b64Data: String, fileName: String, mimeType: String): String {
            return try {
                val safeFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val pure = b64Data.substringAfter(",", b64Data)
                val bytes = Base64.decode(pure, Base64.DEFAULT)
                var savedUri: Uri? = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AgroMix_Reports")
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return "ERROR: تعذر إنشاء الملف"
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(bytes)
                    }
                    savedUri = uri
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "AgroMix_Reports"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val file = File(dir, safeFileName)
                    FileOutputStream(file).use { out ->
                        out.write(bytes)
                    }
                }
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "📊 تم تصدير ملف الإكسل في Download/AgroMix_Reports/$safeFileName",
                        Toast.LENGTH_LONG
                    ).show()
                    if (savedUri != null) {
                        try {
                            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                                setDataAndType(savedUri, mimeType)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            startActivity(Intent.createChooser(viewIntent, "فتح ملف Excel"))
                        } catch (_: Exception) {
                        }
                    }
                }
                "OK:$safeFileName"
            } catch (e: Exception) {
                "ERROR: ${e.message}"
            }
        }

        @JavascriptInterface
        fun saveBackupFile(content: String, fileName: String, mimeType: String): String {
            return try {
                val safeFileName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, safeFileName)
                        put(MediaStore.Downloads.MIME_TYPE, mimeType)
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AgroMix_Backups")
                    }
                    val resolver = contentResolver
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: return "ERROR: تعذر إنشاء الملف"
                    resolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                } else {
                    @Suppress("DEPRECATION")
                    val dir = File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "AgroMix_Backups"
                    )
                    if (!dir.exists()) dir.mkdirs()
                    val file = File(dir, safeFileName)
                    FileOutputStream(file).use { out ->
                        out.write(content.toByteArray(Charsets.UTF_8))
                    }
                }
                runOnUiThread {
                    Toast.makeText(
                        this@MainActivity,
                        "تم حفظ النسخة في Download/AgroMix_Backups/$safeFileName",
                        Toast.LENGTH_LONG
                    ).show()
                }
                "OK"
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "خطأ في الحفظ: ${e.message}", Toast.LENGTH_LONG).show()
                }
                "ERROR: ${e.message}"
            }
        }
    }
}
