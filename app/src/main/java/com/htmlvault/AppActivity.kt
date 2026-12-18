package com.htmlvault

import android.annotation.SuppressLint
import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import android.provider.OpenableColumns
import android.util.Base64
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.OutputStream
import java.math.BigInteger
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Shows one HTML app from the vault.
 *
 * Every file in the vault is served from https://vault.local/<path>, so apps can link to
 * each other and load their own images, scripts and styles with normal relative paths.
 *
 * The page gets a JavaScript object `window.AppHost` (see README.md) to save its data
 * into the vault instead of the browser's storage.
 */
class AppActivity : ComponentActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val HOST = "vault.local"
    }

    private lateinit var web: WebView
    private lateinit var vault: Vault
    private val io = Executors.newSingleThreadExecutor()   // all file writes, in order

    @Volatile private var appId = "app"                    // which app is showing right now
    private var appPath = ""                               // its path in the vault, for reopening from the notification

    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileCallback?.onReceiveValue(uri?.let { arrayOf(it) })
        fileCallback = null
    }

    // --- File API (AppHost.pickFile & co). The registry lives in app-private storage, NOT in the
    // vault: a page can write vault files through saveState, and must never be able to forge a record.
    private val files by lazy { getSharedPreferences("vaultfiles", MODE_PRIVATE) }   // "<app>/<id>" → record JSON
    private var pendingReq: String? = null
    private var pendingApp = ""
    private val openOne = registerForActivityResult(ActivityResultContracts.OpenDocument()) { picked(listOfNotNull(it)) }
    private val openMany = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { picked(it) }

    // --- Camera for web pages (getUserMedia). Each app must be allowed once by the user; see askCamera.
    private var pendingCam: PermissionRequest? = null
    private val camPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { finishCam(it) }
    private fun finishCam(ok: Boolean) {
        pendingCam?.let { if (ok) it.grant(arrayOf(PermissionRequest.RESOURCE_VIDEO_CAPTURE)) else it.deny() }
        pendingCam = null
    }

    // --- Media notification (AppHost.nowPlaying). Asked once per app like the camera; see nowPlaying.
    private var mediaAsked = false                         // asked this session already (don't nag after "Not now")
    private var notifAsked = false
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val mediaCommand: (String) -> Unit = { cmd ->
        if (::web.isInitialized) web.evaluateJavascript("window.appHostMedia&&window.appHostMedia(${JSONObject.quote(cmd)})", null)
    }

    private class Out(val s: OutputStream, val app: String, val name: String) { @Volatile var failed = false }
    private val outs = ConcurrentHashMap<String, Out>()                                // open saveFileStart handles

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = Prefs.root(this)
        val path = intent.getStringExtra(EXTRA_PATH)
        if (root == null || path == null || !Prefs.hasAccess(this, root)) { finish(); return }
        vault = Vault(this, root)
        appId = appIdOf(path)
        appPath = path
        PlaybackService.onCommand = mediaCommand

        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true            // apps may still use localStorage for small things
            setSupportMultipleWindows(false)    // window.open(...) → handled below (opens the browser)
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
        }
        web.addJavascriptInterface(Bridge(), "AppHost")
        web.webViewClient = Client()
        web.webChromeClient = Chrome()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) web.goBack()
                else { Prefs.setLast(this@AppActivity, null); finish() }   // back to the app list
            }
        })

        if (savedInstanceState == null || web.restoreState(savedInstanceState) == null) web.loadUrl(urlOf(path))
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    override fun onPause() {
        // Let the page save anything it hasn't written yet.
        web.evaluateJavascript("window.appHostFlush && window.appHostFlush()", null)
        super.onPause()
    }

    override fun onDestroy() {
        if (PlaybackService.onCommand === mediaCommand) { PlaybackService.onCommand = null; PlaybackService.stop() }
        if (!::web.isInitialized) { super.onDestroy(); return }   // finished early in onCreate
        web.destroy()
        io.shutdown()
        outs.values.forEach { runCatching { it.s.close() } }
        super.onDestroy()
    }

    private fun err(msg: String) = JSONObject().put("ok", false).put("error", msg).toString()

    /** Answers a pending async call. Both values go through JSONObject.quote: file names are attacker-chosen. */
    private fun reply(req: String, json: String) = runOnUiThread {
        web.evaluateJavascript("window.appHostResult&&window.appHostResult(${JSONObject.quote(req)},${JSONObject.quote(json)})", null)
    }

    private fun picked(uris: List<Uri>) {
        val req = pendingReq ?: return
        val app = pendingApp
        pendingReq = null
        if (uris.isEmpty()) return reply(req, err("cancelled"))
        io.execute {
            reply(req, runCatching { JSONArray().also { a -> uris.forEach { a.put(register(app, it)) } } }
                .fold({ JSONObject().put("ok", true).put("files", it).toString() }, { err(it.message ?: "failed") }))
        }
    }

    /** Keeps access to a picked file across restarts and records it for this app. Same file again → same id. */
    private fun register(app: String, uri: Uri): JSONObject {
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        var name = uri.lastPathSegment ?: "file"
        var size = -1L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) {
                it.getString(0)?.let { n -> name = n }
                if (!it.isNull(1)) size = it.getLong(1)
            }
        }
        val mime = contentResolver.getType(uri)?.takeIf { it != "application/octet-stream" } ?: Vault.mimeOf(name)
        val u = uri.toString()
        val old = files.all.entries.firstOrNull { it.key.startsWith("$app/") && JSONObject(it.value as String).optString("uri") == u }
        val id = old?.key?.substringAfter('/') ?: "f_" + BigInteger(60, SecureRandom()).toString(36)
        if (mime.startsWith("audio/") || mime.startsWith("video/")) cacheCopy(app, id, uri, size)
        val info = JSONObject().put("name", name).put("mime", mime).put("size", size)
        files.edit().putString("$app/$id", JSONObject(info.toString()).put("uri", u).toString()).apply()
        return info.put("id", id)
    }

    private fun record(id: String) = files.getString("$appId/$id", null)?.let(::JSONObject)

    private val pickedDir by lazy { File(filesDir, "picked") }
    private fun localCopy(app: String, id: String) = File(pickedDir, "${Vault.safeName(app)}/$id")

    /**
     * Picked audio/video is copied into app-private storage and played from there. Playing straight from the
     * document provider can fail part-way (cloud or slow providers, permission hiccups, files that move), which
     * made songs cut out and jump back. Too big (> 300 MB) or no space → fall back to the original file.
     */
    private fun cacheCopy(app: String, id: String, uri: Uri, size: Long) {
        val dest = localCopy(app, id)
        if (size > 300L shl 20) { dest.delete(); return }
        val tmp = File(dest.parentFile!!.apply { mkdirs() }, "$id.tmp")
        try {
            (contentResolver.openInputStream(uri) ?: return).use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (size >= 0 && tmp.length() != size) { tmp.delete(); return }   // partial read: don't trust it
            dest.delete(); tmp.renameTo(dest)
        } catch (e: Exception) { tmp.delete() }
    }

    private fun open(id: String, r: JSONObject): android.content.res.AssetFileDescriptor? {
        val local = localCopy(appId, id)
        if (local.isFile) runCatching {
            return android.content.res.AssetFileDescriptor(
                android.os.ParcelFileDescriptor.open(local, android.os.ParcelFileDescriptor.MODE_READ_ONLY), 0, local.length())
        }
        return runCatching { contentResolver.openAssetFileDescriptor(Uri.parse(r.getString("uri")), "r") }.getOrNull()
    }

    /** https://vault.local/.vaultfile/<id>: Range-aware, only for ids of the app that's open. */
    private fun serveFile(id: String, rangeHeader: String?): WebResourceResponse {
        fun fail(code: Int, msg: String, h: Map<String, String> = emptyMap()) =
            WebResourceResponse("text/plain", "utf-8", code, msg, h, ByteArrayInputStream(msg.toByteArray()))
        val r = record(id) ?: return fail(404, "Not found")
        val afd = open(id, r) ?: return fail(404, "Not found")
        return serveRanged(r.getString("mime"), afd, rangeHeader, r.optLong("size", -1))
    }

    /** 200 or 206 for an open file; shared by picked files and audio/video inside the vault. */
    private fun serveRanged(mime: String, afd: android.content.res.AssetFileDescriptor, rangeHeader: String?, knownSize: Long): WebResourceResponse {
        fun fail(code: Int, msg: String, h: Map<String, String> = emptyMap()) =
            WebResourceResponse("text/plain", "utf-8", code, msg, h, ByteArrayInputStream(msg.toByteArray()))
        // Document providers usually open files with UNKNOWN_LENGTH (-1). Without a size every answer was a plain 200
        // from byte 0, even for "Range: bytes=N-": the player then got the wrong bytes mid-song and failed or jumped.
        val size = if (afd.length >= 0) afd.length else knownSize.takeIf { it > 0 } ?: -1L
        val h = mutableMapOf("Accept-Ranges" to "bytes", "Access-Control-Allow-Origin" to "*", "X-Content-Type-Options" to "nosniff")
        val range = if (size < 0) null else parseRange(rangeHeader, size)
        if (range == null) {
            if (size >= 0) h["Content-Length"] = size.toString()
            return WebResourceResponse(mime, null, 200, "OK", h, afd.createInputStream())
        }
        if (range.isEmpty()) { afd.close(); return fail(416, "Range not satisfiable", h + ("Content-Range" to "bytes */$size")) }
        // shortcut: createInputStream counts bytes as an Int, so files over 2 GiB may misbehave; use a FileChannel if that ever matters.
        val s = afd.createInputStream()
        var left = range.first
        while (left > 0) { val n = s.skip(left); if (n <= 0) break; left -= n }
        if (left > 0) { s.close(); return fail(416, "Range not satisfiable", h + ("Content-Range" to "bytes */$size")) }
        h["Content-Range"] = "bytes ${range.first}-${range.last}/$size"
        h["Content-Length"] = (range.last - range.first + 1).toString()
        return WebResourceResponse(mime, null, 206, "Partial Content", h, LimitedStream(s, range.last - range.first + 1))
    }

    private fun urlOf(path: String) =
        "https://$HOST/" + path.split('/').joinToString("/") { Uri.encode(it) }

    /** "langbook-kr.html" → "langbook-kr", "flashcards/index.html" → "flashcards" */
    private fun appIdOf(path: String): String {
        val parts = path.trim('/').split('/')
        val file = parts.last()
        return if (file.equals("index.html", true) && parts.size > 1) parts[parts.size - 2]
               else file.substringBeforeLast('.')
    }

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
            if (req.url.host != HOST) return null
            val path = (req.url.path ?: "").trimStart('/').ifEmpty { "index.html" }
            if (path.startsWith(".vaultfile/"))   // dot-prefixed paths are never vault files, so no clash
                return serveFile(path.removePrefix(".vaultfile/"),
                    req.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value)
            val file = runCatching { vault.resolve(path) }.getOrNull()
                ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found",
                    emptyMap(), ByteArrayInputStream("Not found: $path".toByteArray()))
            val mime = Vault.mimeOf(path)
            // Audio/video in the vault (e.g. langbook-kr-audio/*.mp3) must answer Range requests or seeking fails.
            if (mime.startsWith("audio/") || mime.startsWith("video/")) {
                val afd = runCatching { contentResolver.openAssetFileDescriptor(file.uri, "r") }.getOrNull()
                if (afd != null) return serveRanged(mime, afd,
                    req.requestHeaders.entries.firstOrNull { it.key.equals("Range", true) }?.value, file.length())
            }
            // The file can vanish or the folder permission can be revoked mid-load: answer 404, don't crash.
            val stream = runCatching { contentResolver.openInputStream(file.uri) }.getOrNull()
                ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not found",
                    emptyMap(), ByteArrayInputStream("Not found: $path".toByteArray()))
            return WebResourceResponse(mime, if (mime.startsWith("text/") || mime.endsWith("json")) "utf-8" else null,
                200, "OK", mapOf("Cache-Control" to "no-cache"), stream)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
            val u = Uri.parse(url)
            if (u.host == HOST) {
                appId = appIdOf(u.path ?: "")
                Prefs.setLast(this@AppActivity, (u.path ?: "").trimStart('/'))
            }
        }

        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
            if (req.url.host == HOST) return false              // another file in the vault: open here
            openExternal(req.url)                               // web links: in-app browser tab
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onPermissionRequest(request: PermissionRequest) {
            // Only the camera, only for the app's own address, one request at a time. Everything else stays denied.
            if (request.origin.host != HOST || PermissionRequest.RESOURCE_VIDEO_CAPTURE !in request.resources || pendingCam != null) {
                toast("Page request refused: ${request.origin} ${request.resources.joinToString { it.substringAfterLast('.') }}")
                return request.deny()
            }
            pendingCam = request
            runOnUiThread { askCamera() }
        }

        override fun onPermissionRequestCanceled(request: PermissionRequest) {
            if (pendingCam === request) pendingCam = null
        }

        override fun onShowFileChooser(view: WebView, cb: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            fileCallback?.onReceiveValue(null)
            fileCallback = cb
            pickFile.launch("*/*")
            return true
        }
    }

    /**
     * Web pages open in a browser tab on top of the app; Back returns to the app.
     * Only http, https and mailto links leave the app. Other schemes (tel:, sms:, intent:,
     * file:, content:, other apps' deep links) are ignored, so a page can't launch them.
     */
    private fun openExternal(u: Uri) {
        val scheme = u.scheme?.lowercase()
        if (scheme !in setOf("http", "https", "mailto")) {
            if (scheme !in setOf("about", "blob", "data", "javascript")) toast("This link type isn’t supported")
            return
        }
        runOnUiThread {
            try {
                if (scheme == "mailto") startActivity(Intent(Intent.ACTION_SENDTO, u))
                else CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, u)
            } catch (e: Exception) {
                // No Custom Tabs browser: fall back to any app that views the link.
                try { startActivity(Intent(Intent.ACTION_VIEW, u)) }
                catch (e2: Exception) { toast("No app can open this link") }
            }
        }
    }

    /** Asks the user once per app ("Allow" is remembered), then asks Android for the CAMERA permission. */
    private fun askCamera() {
        val app = appId
        fun androidPermission() {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) finishCam(true)
            else camPermission.launch(Manifest.permission.CAMERA)
        }
        if (Grants.has(this, app, "camera")) return androidPermission()
        AlertDialog.Builder(this)
            .setTitle("Use the camera?")
            .setMessage("“$app” wants to use your camera. Only allow apps you trust. You can change this later: long-press the app in the list.")
            .setPositiveButton("Allow") { _, _ -> Grants.set(this, app, "camera", true); androidPermission() }
            .setNegativeButton("Not now") { _, _ -> finishCam(false) }
            .setOnCancelListener { finishCam(false) }
            .show()
    }

    private var clipAsked = false                             // asked this session already (don't nag after "Not now")

    /** Asks the user once per app ("Allow" is remembered) before a page may read the clipboard. */
    private fun askClipboard(app: String) {
        runOnUiThread {
            if (isFinishing || isDestroyed || clipAsked) return@runOnUiThread
            clipAsked = true
            AlertDialog.Builder(this)
                .setTitle("Read the clipboard?")
                .setMessage("“$app” wants to read the text you copied. The clipboard can hold passwords or private links, so only allow apps you trust. You can change this later: long-press the app in the list.")
                .setPositiveButton("Allow") { _, _ -> Grants.set(this, app, "clipboard", true) }
                .setNegativeButton("Not now", null)
                .show()
        }
    }

    /** Starts or updates the media notification. The first time on Android 13+, asks to allow notifications. */
    private fun mediaShow(app: String, text: String, playing: Boolean) {
        if (Build.VERSION.SDK_INT >= 33 && !notifAsked &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notifAsked = true; notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        // Android refuses to start a foreground service from the background: then there's simply no notification.
        runCatching { PlaybackService.update(this, app, appPath, text, playing) }
    }

    private fun toast(s: String) = runOnUiThread { Toast.makeText(this, s, Toast.LENGTH_SHORT).show() }

    /** window.AppHost — see README.md for the full description. */
    private inner class Bridge {
        @JavascriptInterface
        fun info(): String = JSONObject(mapOf(
            "host" to "HTML Vault", "version" to 4, "app" to appId,
            "folder" to (vault.root.name ?: "")
        )).toString()

        /**
         * Shows [text] (e.g. the current lyric line) in a media notification with previous / play-pause / next,
         * and keeps the app playing with the screen off. Buttons call window.appHostMedia("prev"|"play"|"pause"|"next").
         * Asks the user once per app ("media" grant); call it again on every change of text or play state.
         */
        @JavascriptInterface
        fun nowPlaying(text: String, playing: Boolean) {
            val app = appId
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (Grants.has(this@AppActivity, app, "media")) return@runOnUiThread mediaShow(app, text, playing)
                if (mediaAsked || !playing) return@runOnUiThread
                mediaAsked = true
                AlertDialog.Builder(this@AppActivity)
                    .setTitle("Show what's playing?")
                    .setMessage("“$app” wants to show its current line in a notification, with play and pause, and keep playing when the screen is off. You can change this later: long-press the app in the list.")
                    .setPositiveButton("Allow") { _, _ -> Grants.set(this@AppActivity, app, "media", true); mediaShow(app, text, playing) }
                    .setNegativeButton("Not now", null)
                    .show()
            }
        }

        /** Removes the media notification (the page stopped playing or closed its player). */
        @JavascriptInterface
        fun stopPlaying() { runOnUiThread { PlaybackService.stop() } }

        /** Returns the saved text for this key, or null if nothing was saved yet. */
        @JavascriptInterface
        fun loadState(key: String): String? {
            val id = appId
            // run on the same queue as writes, so a load never sees a half-finished save
            return runCatching { io.submit<String?> { vault.readText(vault.dataDir(id), "$key.json") }.get() }.getOrNull()
        }

        @JavascriptInterface
        fun saveState(key: String, json: String) {
            val id = appId
            io.execute {
                runCatching { vault.writeText(vault.dataDir(id), "$key.json", json) }
                    .onFailure { toast("Couldn’t save: ${it.message}") }
            }
        }

        /** The clipboard's text, or "" if it's empty or not text. Runs on the main thread (the bridge thread has no Looper). */
        @JavascriptInterface
        fun readClipboard(): String {
            val app = appId
            // Not allowed yet: ask once per session and answer "" now. After "Allow" the next tap pastes.
            if (!Grants.has(this@AppActivity, app, "clipboard")) { askClipboard(app); return "" }
            var text = ""
            val done = CountDownLatch(1)
            runOnUiThread {
                try {
                    val clip = getSystemService(ClipboardManager::class.java).primaryClip
                    if (clip != null && clip.itemCount > 0) text = clip.getItemAt(0).coerceToText(this@AppActivity)?.toString() ?: ""
                } catch (e: Exception) { /* no access (e.g. not focused): answer "" */ }
                done.countDown()
            }
            done.await(2, TimeUnit.SECONDS)   // shortcut: a stuck main thread gives "" after 2 s instead of hanging the page
            return text
        }

        /** Puts [text] on the clipboard. */
        @JavascriptInterface
        fun copyText(text: String) {
            runOnUiThread {
                runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("text", text)) }
            }
        }

        /** Opens a web page (http/https) in a browser tab over the app. */
        @JavascriptInterface
        fun openUrl(url: String) { openExternal(Uri.parse(url)) }

        /** Opens the Android file picker. The answer arrives via window.appHostResult(requestId, json). */
        @JavascriptInterface
        fun pickFile(requestId: String, accept: String, multiple: Boolean) {
            // "audio/*,video/mp4,.pdf" → mime types; extensions are converted, anything else dropped
            val types = accept.split(',').map { it.trim().lowercase() }.mapNotNull {
                if ('/' in it) it else MimeTypeMap.getSingleton().getMimeTypeFromExtension(it.removePrefix("."))
            }.ifEmpty { listOf("*/*") }.toTypedArray()
            runOnUiThread {
                if (pendingReq != null) return@runOnUiThread reply(requestId, err("busy"))
                pendingReq = requestId; pendingApp = appId
                runCatching { if (multiple) openMany.launch(types) else openOne.launch(types) }
                    .onFailure { pendingReq = null; reply(requestId, err(it.message ?: "failed")) }
            }
        }

        /** A URL the WebView can load (audio, video, img, fetch), or "" if the file is gone. */
        @JavascriptInterface
        fun fileUrl(id: String): String =
            if (record(id)?.let { open(id, it)?.also { f -> f.close() } } != null) "https://$HOST/.vaultfile/$id" else ""

        @JavascriptInterface
        fun fileInfo(id: String): String {
            val r = record(id)
            val ok = r?.let { open(id, it)?.also { f -> f.close() } } != null
            return JSONObject().put("exists", ok).apply {
                if (ok) put("name", r!!.getString("name")).put("mime", r.getString("mime")).put("size", r.getLong("size"))
            }.toString()
        }

        /** Drops the record and the permission (Android allows a limited number of persisted ones). */
        @JavascriptInterface
        fun releaseFile(id: String) {
            val r = record(id) ?: return
            files.edit().remove("$appId/$id").apply()
            localCopy(appId, id).delete()
            val u = r.getString("uri")
            // another record (this or another app) may use the same file: keep the permission then
            if (files.all.values.none { JSONObject(it as String).optString("uri") == u })
                runCatching { contentResolver.releasePersistableUriPermission(Uri.parse(u), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }

        /** Binary save, step 1: returns a handle. The file goes where saveFile puts files. */
        @JavascriptInterface
        fun saveFileStart(name: String, mime: String): String {
            if (outs.size >= 4) return ""
            val app = appId
            val h = "s_" + BigInteger(60, SecureRandom()).toString(36)
            io.execute {
                runCatching { outs[h] = Out(vault.openOut(vault.subDir(vault.dataDir(app), "backups"), name, mime), app, name) }
                    .onFailure { toast("Couldn’t save: ${it.message}") }
            }
            return h
        }

        /** Step 2: one piece of plain base64 (each piece decoded on its own). */
        @JavascriptInterface
        fun saveFileChunk(handle: String, base64: String) {
            io.execute {
                val o = outs[handle] ?: return@execute
                runCatching { o.s.write(Base64.decode(base64, Base64.DEFAULT)) }.onFailure { o.failed = true }
            }
        }

        /** Step 3: closes the file. Returns where it was saved, or "" if anything failed. */
        @JavascriptInterface
        fun saveFileEnd(handle: String): String = runCatching {
            io.submit<String> {
                val o = outs.remove(handle) ?: return@submit ""
                val closed = runCatching { o.s.close() }.isSuccess
                if (o.failed || !closed) { toast("Couldn’t save ${o.name}"); "" }
                else { toast("Saved ${o.name}"); "${Vault.DATA_DIR}/${Vault.safeName(o.app)}/backups/${Vault.safeName(o.name)}" }
            }.get()
        }.getOrDefault("")

        /** Opens Android's share sheet for a file this app saved in its own backups folder
         *  (.htmlvault/<app>/backups/<name>). Runs after pending saves, so it can follow saveFile at once.
         *  Only the app's own backups can be shared, and the user still picks where it goes. */
        @JavascriptInterface
        fun shareFile(name: String) {
            val id = appId
            io.execute {
                val r = runCatching {
                    val src = vault.subDir(vault.dataDir(id), "backups").findFile(Vault.safeName(name))
                        ?: throw IllegalStateException("not found")
                    val dir = File(cacheDir, "share").apply { mkdirs() }
                    val out = File(dir, Vault.safeName(name))
                    (contentResolver.openInputStream(src.uri) ?: throw IllegalStateException("can't read"))
                        .use { i -> out.outputStream().use { o -> i.copyTo(o) } }
                    androidx.core.content.FileProvider.getUriForFile(this@AppActivity, "$packageName.share", out)
                }
                runOnUiThread {
                    r.onFailure { toast("Can’t share: ${it.message}") }
                    r.onSuccess { u ->
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = Vault.mimeOf(name).let { if (it == "application/octet-stream") "*/*" else it }
                            putExtra(Intent.EXTRA_STREAM, u)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        runCatching { startActivity(Intent.createChooser(send, name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
                    }
                }
            }
        }

        /** Saves a file the user can keep, into .htmlvault/<app>/backups/ */
        @JavascriptInterface
        fun saveFile(name: String, text: String) {
            val id = appId
            io.execute {
                runCatching { vault.writeText(vault.subDir(vault.dataDir(id), "backups"), name, text) }
                    .onSuccess { toast("Saved $name") }
                    .onFailure { toast("Couldn’t save: ${it.message}") }
            }
        }
    }
}
