package com.htmlvaultlite

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    private val pickFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Prefs.FLAGS)
            Prefs.setRoot(this, uri)
            Prefs.setLast(this, null)
            refresh()
        }
    }

    private val pickCard = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) askImport(uri)
    }

    private val dark get() =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val ink get() = if (dark) Color.parseColor("#E7E9EE") else Color.parseColor("#1E2433")
    private val muted get() = if (dark) Color.parseColor("#9AA1AD") else Color.parseColor("#6B7280")
    private val bg get() = if (dark) Color.parseColor("#14171D") else Color.parseColor("#F6F7F9")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        // Pick up where you left off: reopen the last app on a fresh start.
        val incoming = if (savedInstanceState == null) incomingZip(intent) else null
        if (incoming != null) {
            askImport(incoming)
        } else if (savedInstanceState == null) {
            val root = Prefs.root(this)
            val last = Prefs.last(this)
            if (root != null && last != null && Prefs.hasAccess(this, root)) openApp(last)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingZip(intent)?.let { askImport(it) }
    }

    /** The zip a VIEW (tap a file) or SEND (share to app) intent points at, if any. */
    private fun incomingZip(i: Intent?): Uri? = when (i?.action) {
        Intent.ACTION_VIEW -> i.data
        Intent.ACTION_SEND -> @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_STREAM)
        else -> null
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private fun askImport(uri: Uri) {
        val root = Prefs.root(this)
        if (root == null || !Prefs.hasAccess(this, root)) { toast("Choose your vault folder first, then open the card again."); return }
        val title = Cards.displayName(this, uri)
        AlertDialog.Builder(this)
            .setTitle("Add “$title” to your vault?")
            .setMessage("Cards are small web apps that run inside HTMLvaultlite. Only add cards from people you trust.")
            .setPositiveButton("Add and open") { _, _ ->
                toast("Adding…")
                io.execute {
                    val r = runCatching { Cards.import(this, Vault(this, root), uri, title) }
                    runOnUiThread {
                        r.onSuccess { refresh(); openApp(it) }
                        r.onFailure { toast(it.message ?: "Import failed.") }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun share(app: Vault.App) {
        val root = Prefs.root(this) ?: return
        toast("Packing “${app.title}”…")
        io.execute {
            val r = runCatching {
                val f = Cards.export(this, Vault(this, root), app)
                FileProvider.getUriForFile(this, "$packageName.share", f)
            }
            runOnUiThread {
                r.onFailure { toast("Can’t pack it: ${it.message}") }
                r.onSuccess { u ->
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, u)
                        putExtra(Intent.EXTRA_SUBJECT, app.title)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    startActivity(Intent.createChooser(send, "Send “${app.title}”").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun buildUi() {
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(20))
            setBackgroundColor(bg)
        }
        page.addView(TextView(this).apply {
            text = "HTMLvaultlite"
            setTextColor(ink); textSize = 26f; typeface = Typeface.DEFAULT_BOLD
        })
        status = TextView(this).apply {
            setTextColor(muted); textSize = 14f; setPadding(0, dp(4), 0, dp(16))
        }
        page.addView(status)
        page.addView(Button(this).apply {
            text = "Choose folder"
            isAllCaps = false
            setOnClickListener { pickFolder.launch(Prefs.root(this@MainActivity)) }
        })
        page.addView(Button(this).apply {
            text = "Add a card (.zip)"
            isAllCaps = false
            setOnClickListener { pickCard.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")) }
        })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(16), 0, 0) }
        page.addView(list)
        setContentView(ScrollView(this).apply { setBackgroundColor(bg); addView(page) })
    }

    private fun refresh() {
        val root = Prefs.root(this)
        if (root == null || !Prefs.hasAccess(this, root)) {
            status.text = "Choose a folder to use as your vault. Put your .html apps in it. " +
                "Their progress is saved in the same folder."
            list.removeAllViews()
            return
        }
        status.text = "Loading…"
        io.execute {
            val result = runCatching { Vault(this, root).let { it.root.name to it.apps() } }
            runOnUiThread {
                list.removeAllViews()
                result.onFailure { status.text = "Can’t open the folder. Choose it again." }
                result.onSuccess { (name, apps) ->
                    status.text = "Folder: ${name ?: "?"} · ${apps.size} app" + (if (apps.size == 1) "" else "s")
                    if (apps.isEmpty()) list.addView(note("No apps yet. Copy a .html file into this folder, " +
                        "or a folder with an index.html inside."))
                    apps.forEach { list.addView(row(it)) }
                    if (apps.isNotEmpty()) list.addView(note("Long-press an app to send it to someone or change what it is allowed to do.")
                        .apply { setPadding(dp(4), dp(20), dp(4), 0) })
                }
            }
        }
    }

    private fun note(s: String) = TextView(this).apply { text = s; setTextColor(muted); textSize = 15f }

    private fun row(app: Vault.App): View = TextView(this).apply {
        text = app.title
        setTextColor(ink); textSize = 18f
        setPadding(dp(4), dp(14), dp(4), dp(14))
        gravity = Gravity.CENTER_VERTICAL
        val out = TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
        setBackgroundResource(out.resourceId)
        setOnClickListener { openApp(app.path) }
        setOnLongClickListener { showMenu(app); true }
    }

    private fun showMenu(app: Vault.App) {
        AlertDialog.Builder(this)
            .setTitle(app.title)
            .setItems(arrayOf("Send as a card (.zip)", "Permissions")) { _, i -> if (i == 0) share(app) else showPermissions(app) }
            .show()
    }

    /** Per-app switches. Off unless turned on; the app asks again the next time it needs one. */
    private fun showPermissions(app: Vault.App) {
        val on = BooleanArray(Grants.ALL.size) { Grants.has(this, app.title, Grants.ALL[it].first) }
        AlertDialog.Builder(this)
            .setTitle("${app.title}: allowed")
            .setMultiChoiceItems(Grants.ALL.map { it.second }.toTypedArray(), on) { _, i, checked -> on[i] = checked }
            .setPositiveButton("Save") { _, _ -> Grants.ALL.forEachIndexed { i, p -> Grants.set(this, app.title, p.first, on[i]) } }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openApp(path: String) {
        Prefs.setLast(this, path)
        startActivity(Intent(this, AppActivity::class.java).putExtra(AppActivity.EXTRA_PATH, path))
    }
}
