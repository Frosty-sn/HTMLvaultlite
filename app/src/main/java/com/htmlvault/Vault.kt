package com.htmlvault

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.OutputStream

/**
 * The vault is one folder the user picks once (like an Obsidian vault).
 *
 *   MyVault/
 *     langbook-kr.html            ← an app (single file)
 *     another-app/index.html      ← an app in its own folder (can load its own images, scripts…)
 *     .htmlvault/
 *       langbook-kr/              ← everything an app saves lives in its own folder
 *         studybook_sejong4a_v1.json
 *         backups/langbook-kr-progress-2026-11-24.json
 */
class Vault(private val context: Context, rootUri: Uri) {
    val root: DocumentFile = DocumentFile.fromTreeUri(context, rootUri)
        ?: throw IllegalStateException("Folder not available")

    data class App(val title: String, val path: String)

    /** Single-file apps in the vault root, plus folders that contain an index.html. */
    fun apps(): List<App> {
        val out = mutableListOf<App>()
        for (f in root.listFiles()) {
            val name = f.name ?: continue
            if (name.startsWith(".")) continue
            if (f.isFile && name.endsWith(".html", ignoreCase = true)) {
                out += App(name.substringBeforeLast('.'), name)
            } else if (f.isDirectory && f.findFile("index.html") != null) {
                out += App(name, "$name/index.html")
            }
        }
        return out.sortedBy { it.title.lowercase() }
    }

    /**
     * Find a file by its path inside the vault, e.g. "another-app/img/cat.png".
     * Hidden files and folders (name starts with ".") are never served: that keeps
     * `.htmlvault/` (every app's saved data) out of reach of fetch() and links.
     * Apps get their own data only through AppHost.
     */
    fun resolve(path: String): DocumentFile? {
        var cur: DocumentFile = root
        for (part in path.split('/').filter { it.isNotEmpty() }) {
            if (part.startsWith(".")) return null  // "..", ".htmlvault", other hidden files
            cur = cur.findFile(part) ?: return null
        }
        return if (cur.isFile) cur else null
    }

    private fun dir(parent: DocumentFile, name: String): DocumentFile =
        parent.findFile(name)?.takeIf { it.isDirectory }
            ?: parent.createDirectory(name)
            ?: throw IllegalStateException("Can't create folder $name")

    /** The folder where one app keeps its saved data. */
    fun dataDir(appId: String): DocumentFile = dir(dir(root, DATA_DIR), safeName(appId))
    fun subDir(parent: DocumentFile, name: String): DocumentFile = dir(parent, safeName(name))

    fun readText(parent: DocumentFile, name: String): String? = try {
        parent.findFile(safeName(name))?.let { f ->
            context.contentResolver.openInputStream(f.uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        }
    } catch (e: Exception) { null }

    fun writeText(parent: DocumentFile, name: String, text: String) {
        openOut(parent, name).use { it.write(text.toByteArray(Charsets.UTF_8)) }
    }

    /** Creates (or overwrites) a file and opens it for writing. The caller closes it. */
    fun openOut(parent: DocumentFile, name: String, mime: String = mimeOf(name)): OutputStream {
        val clean = safeName(name)
        val file = parent.findFile(clean) ?: parent.createFile(mime, clean)
            ?: throw IllegalStateException("Can't create $clean")
        // "wt" truncates the old content; a few storage providers only accept "w"
        val out = try { context.contentResolver.openOutputStream(file.uri, "wt") }
                  catch (e: Exception) { context.contentResolver.openOutputStream(file.uri, "w") }
        return out ?: throw IllegalStateException("Can't write $clean")
    }

    companion object {
        const val DATA_DIR = ".htmlvault"

        fun safeName(s: String) = s.replace(Regex("[^A-Za-z0-9._-]"), "_").take(120)

        fun mimeOf(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
            "html", "htm" -> "text/html"
            "js", "mjs" -> "text/javascript"
            "css" -> "text/css"
            "json" -> "application/json"
            "txt", "md" -> "text/plain"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "mp3" -> "audio/mpeg"
            "wav" -> "audio/wav"
            "ogg" -> "audio/ogg"
            "mp4" -> "video/mp4"
            "woff2" -> "font/woff2"
            "woff" -> "font/woff"
            "ttf" -> "font/ttf"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}

/**
 * What the user allowed each app to do. Kept in app-private storage, never in the vault, so a shared
 * app can't ship with its own approval. Default is off. (The list is what the wrapper enforces today.)
 */
object Grants {
    /** key, label shown in the Permissions screen */
    val ALL = listOf(
        "camera" to "Camera (use the phone's camera)",
        "media" to "Playback notification (shows the current line, keeps playing with the screen off)",
        "clipboard" to "Read the clipboard (paste copied text into the app)")

    private fun p(c: Context) = c.getSharedPreferences("grants", Context.MODE_PRIVATE)
    fun has(c: Context, app: String, perm: String) = p(c).getBoolean("$perm/$app", false)
    fun set(c: Context, app: String, perm: String, on: Boolean) = p(c).edit().putBoolean("$perm/$app", on).apply()
}

/** Remembers the chosen folder and the last opened app. */
object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("vault", Context.MODE_PRIVATE)

    fun root(c: Context): Uri? = p(c).getString("root", null)?.let(Uri::parse)
    fun setRoot(c: Context, uri: Uri) = p(c).edit().putString("root", uri.toString()).apply()

    fun last(c: Context): String? = p(c).getString("last", null)
    fun setLast(c: Context, path: String?) = p(c).edit().putString("last", path).apply()

    /** True if we still have read/write access to the folder (lost if the user revoked it). */
    fun hasAccess(c: Context, uri: Uri) = c.contentResolver.persistedUriPermissions
        .any { it.uri == uri && it.isReadPermission && it.isWritePermission }

    const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
}
