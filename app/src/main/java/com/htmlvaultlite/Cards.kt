package com.htmlvaultlite

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Cards = apps packed as one .zip so they can be sent to someone else.
 * A card zip has index.html at its top (or inside one single top-level folder).
 */
object Cards {
    const val MAX_BYTES = 1L shl 30      // 1 GB unpacked: stops zip bombs
    const val MAX_FILES = 5000

    class BadCard(msg: String) : Exception(msg)

    /** Splits a zip entry name into safe path parts. null = unsafe (reject the zip); empty = skip the entry. */
    fun parts(name: String): List<String>? {
        if (name.contains('\\') || name.startsWith("/") || name.any { it < ' ' }) return null
        val p = name.split('/').filter { it.isNotEmpty() }
        if (p.any { it == ".." || it == "." }) return null
        if (p.any { it.startsWith(".") } || p.firstOrNull() == "__MACOSX") return emptyList()
        return p
    }

    /** How many leading folders to strip so index.html ends up at the top: 0 or 1. Throws BadCard if none. */
    fun stripFor(files: List<List<String>>): Int {
        if (files.any { it == listOf("index.html") }) return 0
        val top = files.mapNotNull { it.firstOrNull() }.toSet()
        if (top.size == 1 && files.any { it.size == 2 && it[0] == top.first() && it[1] == "index.html" }) return 1
        throw BadCard("This zip has no index.html, so it isn't a card.")
    }

    fun displayName(c: Context, uri: Uri): String {
        val n = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment ?: "card"
        return n.substringAfterLast('/').removeSuffix(".zip").removeSuffix(".ZIP").ifBlank { "card" }
    }

    /** Unpacks a card into a new folder in the vault. Returns the app path to open (folder/index.html). */
    fun import(c: Context, vault: Vault, zip: Uri, title: String): String {
        fun open(): InputStream = c.contentResolver.openInputStream(zip) ?: throw BadCard("Can't read that file.")

        // Pass 1: check every entry and decide the folder layout, without writing anything.
        val files = mutableListOf<List<String>>()
        open().use { raw ->
            ZipInputStream(raw).use { z ->
                var e = z.nextEntry
                while (e != null) {
                    val p = parts(e.name) ?: throw BadCard("This zip has unsafe file names.")
                    if (!e.isDirectory && p.isNotEmpty()) files += p
                    if (files.size > MAX_FILES) throw BadCard("Too many files in this zip.")
                    e = z.nextEntry
                }
            }
        }
        if (files.isEmpty()) throw BadCard("This zip is empty.")
        val strip = stripFor(files)

        // Pick a folder name that isn't taken, so an import never overwrites an existing app.
        val base = Vault.safeName(title).trim('.', '_').ifBlank { "card" }
        var name = base
        var n = 2
        while (vault.root.findFile(name) != null || vault.root.findFile("$name.html") != null) name = "$base-${n++}"
        val top = vault.root.createDirectory(name) ?: throw BadCard("Can't create a folder in the vault.")

        // Pass 2: write the files. Folders are cached because looking them up is slow on phones.
        val dirs = hashMapOf("" to top)
        var total = 0L
        try {
            open().use { raw ->
                ZipInputStream(raw).use { z ->
                    val seen = HashSet<String>()
                    var e = z.nextEntry
                    while (e != null) {
                        val p = parts(e.name)!!.drop(strip)
                        if (!e.isDirectory && p.isNotEmpty() && seen.add(p.joinToString("/"))) {
                            var dir = top
                            var key = ""
                            for (seg in p.dropLast(1)) {
                                key = if (key.isEmpty()) seg else "$key/$seg"
                                dir = dirs.getOrPut(key) { dir.createDirectory(seg) ?: throw BadCard("Can't create $seg.") }
                            }
                            val fname = p.last()
                            val out = c.contentResolver.openOutputStream(
                                (dir.createFile(Vault.mimeOf(fname), fname) ?: throw BadCard("Can't create $fname.")).uri, "wt"
                            ) ?: throw BadCard("Can't write $fname.")
                            out.use { o ->
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val r = z.read(buf)
                                    if (r < 0) break
                                    total += r
                                    if (total > MAX_BYTES) throw BadCard("This card is too big when unpacked.")
                                    o.write(buf, 0, r)
                                }
                            }
                        }
                        e = z.nextEntry
                    }
                }
            }
        } catch (t: Throwable) {
            top.delete()  // don't leave half a card behind
            throw if (t is BadCard) t else BadCard("Import failed: ${t.message ?: t.javaClass.simpleName}")
        }
        return "$name/index.html"
    }

    /** Packs an app (single file or folder) into a zip in the cache folder, ready to share. */
    fun export(c: Context, vault: Vault, app: Vault.App): File {
        val dir = File(c.cacheDir, "share").apply { deleteRecursively(); mkdirs() }
        val out = File(dir, Vault.safeName(app.title).ifBlank { "card" } + ".zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            fun put(path: String, f: DocumentFile) {
                z.putNextEntry(ZipEntry(path))
                c.contentResolver.openInputStream(f.uri)?.use { it.copyTo(z) }
                z.closeEntry()
            }
            fun walk(d: DocumentFile, prefix: String) {
                for (f in d.listFiles()) {
                    val n = f.name ?: continue
                    if (n.startsWith(".")) continue
                    if (f.isDirectory) walk(f, "$prefix$n/") else put("$prefix$n", f)
                }
            }
            if (app.path.endsWith("/index.html")) {
                walk(vault.root.findFile(app.path.substringBefore('/'))!!, "")
            } else {
                put("index.html", vault.root.findFile(app.path)!!)  // single file becomes index.html
            }
        }
        return out
    }
}
