# HTML Vault

A lightweight Android container for self-contained HTML apps.

Put HTML apps in one folder on your phone (the *vault*), open them full-screen, and let
them save their data back into that same folder. Nothing is stored inside the Android
app itself, so the folder is the whole state: back it up, sync it, or move it to another
phone and continue where you left off.

The container stays small on purpose. Apps are plain HTML, CSS and JavaScript that also
work in a normal browser; HTML Vault only adds a folder to live in, file storage, and a
few bridges to the phone.


## How it works

1. On first start, tap **Choose folder** and pick (or create) a folder.
2. Put apps in it:
   - a single file, e.g. `Vault/notes.html`, or
   - a folder with an `index.html`, e.g. `Vault/flashcards/index.html`, which can have
     its own images, scripts, styles, audio and data files next to it.
3. Tap an app to open it. **Back** goes back inside the app first, then to the list.
4. The last app you had open reopens automatically on the next start.

```
Vault/
  notes.html
  flashcards/
    index.html
    img/cat.png
  .htmlvault/                 ← created by HTML Vault
    notes/                    ← one folder per app (hidden from pages; reached through AppHost)
      settings.json
      backups/notes-2026-11-24.json
    flashcards/
      progress.json
```

To update an app, replace its file and keep the same name: its saved data in
`.htmlvault/<app>/` is untouched.


## Sharing cards

A *card* is an app packed as one `.zip` with `index.html` at its top (or inside one
folder), plus its images, video and audio.

- **Send:** long-press an app → *Send as a card (.zip)* → pick WhatsApp, mail, etc.
  Saved data in `.htmlvault/` is never included.
- **Receive:** tap the zip in Files/WhatsApp/mail and choose HTML Vault, or use *Add a
  card (.zip)* on the home screen. After confirming, it is unpacked into its own vault
  folder (never overwriting an existing app) and opens.
- Zips with `..` or absolute paths are rejected; hidden files are skipped; unpacked
  size is capped at 1 GB / 5000 files. Cards still run with internet access: only add
  ones from people you trust.


## Building the APK

**On GitHub (nothing to install)**
1. Upload this project to a GitHub repository.
2. The **Build APK** workflow in the **Actions** tab runs on every push (or use
   *Run workflow*).
3. Open the finished run, scroll to **Artifacts**, download `html-vault-apk`, unzip it
   and install `app-debug.apk` on the phone.

**With Android Studio**
Open the folder, wait for Gradle sync, then *Build → Build APK(s)*. The APK is in
`app/build/outputs/apk/debug/`.

Android asks to allow "Install unknown apps" the first time.


## Writing an app for HTML Vault

Any HTML page works as is. To save data into the vault, use `window.AppHost`, which
exists only inside HTML Vault. Fall back to `localStorage` so the same file still works
in a browser:

```js
const HOST = window.AppHost || null;

function load(key) {
  const text = HOST ? HOST.loadState(key) : localStorage.getItem(key);
  return text ? JSON.parse(text) : null;
}
function save(key, data) {
  const text = JSON.stringify(data);
  if (HOST) HOST.saveState(key, text); else localStorage.setItem(key, text);
}
// Optional: write pending changes when the app goes to the background
window.appHostFlush = () => { /* save anything not written yet */ };
```

### AppHost API

| Method | Description |
|---|---|
| `loadState(key)` | Returns the text saved under `key`, or `null`. File: `.htmlvault/<app>/<key>.json`. Synchronous. |
| `saveState(key, text)` | Saves text under `key`. Runs in the background; writes happen in order. |
| `saveFile(name, text)` | Saves a file the user keeps: `.htmlvault/<app>/backups/<name>`. Use instead of download links, which don't work in a WebView. |
| `shareFile(name)` | Opens Android's share sheet for a file this app saved with `saveFile` / `saveFileStart…End` (`.htmlvault/<app>/backups/<name>`). Can follow a save at once. Since v2.4. |
| `openUrl(url)` | Opens an `http`/`https` page in a browser tab over the app (Back returns to the app), or a `mailto:` link in the mail app. Other schemes are ignored. |
| `nowPlaying(text, playing)` | Shows `text` (one line, e.g. the current lyric) in a media notification with previous / play-pause / next, and keeps the app playing with the screen off. Call again whenever the text or play state changes. Asks the user once per app (Permissions → *Playback notification*). Since v2.3. |
| `stopPlaying()` | Removes that notification. Also happens when the app closes. |
| `readClipboard()` | Returns the clipboard's text, or `""` if it's empty or not text. Asks the user once per app (Permissions → *Read the clipboard*); until allowed it returns `""`, so call it again from the next tap. Android 10+ only allows reading while the app is focused, and Android 12+ shows a short "pasted from your clipboard" notice. |
| `copyText(text)` | Puts `text` on the clipboard. |
| `info()` | JSON string: `{"host":"HTML Vault","version":4,"app":"<app id>","folder":"<vault name>"}` |

| Hook (defined by the page) | Description |
|---|---|
| `window.appHostFlush()` | Called when the app goes to the background. |
| `window.appHostMedia(cmd)` | A media notification button was pressed: `"prev"`, `"play"`, `"pause"` or `"next"`. |

**App id**: the file name without `.html` (`notes`), or the folder name for an
`index.html` app (`flashcards`). `AppHost` reads and writes only the current app's data
folder. Keep app file names stable: renaming an app changes its id, and it starts with
an empty data folder (the old one stays on disk).

### What else works

- **Relative paths.** Every vault file is served from `https://vault.local/<path>`, so
  `<img src="img/cat.png">`, `fetch("data/words.json")` and links between apps
  (`<a href="../notes.html">`) work normally. Paths can't leave the vault, and hidden
  files and folders (names starting with `.`, including `.htmlvault/`) are never served.
- **File pickers.** `<input type="file">` opens Android's file chooser.
- **Internet.** Pages can load online resources and call web APIs (subject to the
  usual CORS rules). Links to other sites open in a browser tab; `mailto:` opens the
  mail app; other link types (`tel:`, `intent:`, app deep links…) are ignored.
- **Dark mode.** `prefers-color-scheme` follows the phone's setting.
- **localStorage** also works (shared by all apps, since they share one origin), but
  `AppHost` is the reliable place for anything you want to keep.


## Project structure

```
app/src/main/
  AndroidManifest.xml            permissions, the two screens
  java/com/htmlvault/
    MainActivity.kt              home screen: choose folder, list apps, reopen last app
    AppActivity.kt               runs one app: WebView, file serving, links, AppHost bridge
    Vault.kt                     folder access: list apps, resolve paths, read/write files
                                 + Prefs: remembers the folder and the last app
  res/values(-night)/themes.xml  light/dark theme
app/build.gradle.kts             Android settings and libraries
.github/workflows/build.yml      GitHub build
```

### Components and where to extend them

**`Vault`** (`Vault.kt`) — everything about the folder, using Android's Storage Access
Framework (`DocumentFile`).
- `apps()` decides what counts as an app. Change it to show more files (e.g. `.htm`),
  read titles or icons from a manifest file, or group apps into folders.
- `resolve(path)` maps a URL path to a file.
- `dataDir(appId)`, `readText`, `writeText` are the storage layer used by `AppHost`.
  Add binary read/write here if apps need to store images or audio.
- `mimeOf()` lists file types served to the WebView. Add types here if an app uses
  files that don't load.

**`AppActivity`** (`AppActivity.kt`) — the app screen.
- `Client.shouldInterceptRequest` serves vault files. This is the place for routing
  rules (e.g. a shared `lib/` folder for all apps, or caching).
- `Client.shouldOverrideUrlLoading` decides which links stay in the app and which open
  outside.
- `Chrome` (`WebChromeClient`) handles file pickers. Camera, microphone or location
  permissions for web APIs would be added here (`onPermissionRequest`,
  `onGeolocationPermissionsShowPrompt`).
- `Bridge` is `window.AppHost`. **Every new phone feature for apps is one method
  here**, marked `@JavascriptInterface`. Bump `version` in `info()` so apps can check
  for it. Ideas:
  - `listState()` / `deleteState(key)` to manage saved keys
  - `readFile(path)` to read any vault file (e.g. import from another app)
  - `share(text)` → Android share sheet (`Intent.ACTION_SEND`)
  - `notify(title, text)` or scheduled reminders (`WorkManager`)
  - `vibrate(ms)`, `keepScreenOn(bool)`, text-to-speech (`TextToSpeech`)
  - `pickFolder()` for apps that work with their own files

**`MainActivity`** (`MainActivity.kt`) — the home screen, built in code without
layouts. Change it for search, sorting, recently used apps, or pinning apps to the
launcher (`ShortcutManager`).

**`Prefs`** (`Vault.kt`) — small settings kept by the Android app itself (which
folder, last app). Container-wide options like a default zoom level or "always open
the list" belong here.

**`AndroidManifest.xml`** — add permissions when you add bridge features that need them
(e.g. `VIBRATE`, `POST_NOTIFICATIONS`).

### Design rules worth keeping

- **The folder is the source of truth.** Anything an app needs to remember goes into
  the vault, so moving the folder moves everything.
- **Apps stay browser-compatible.** Every bridge feature is optional; apps check for
  `window.AppHost` and its methods before using them.
- **Apps are isolated** (goal, partly done). `AppHost` only reads and writes the
  current app's `.htmlvault/<app>/` folder, and pages can't fetch `.htmlvault/`. Not yet
  isolated: all apps share one origin (`vault.local`), so they share `localStorage` and
  can read each other's (non-hidden) files; see Limitations.
- **Bridge calls are simple.** Strings in, strings out; anything slow runs on the
  background queue.


## Limitations

- Downloads (`<a download>`, blob links) don't work in a WebView; use `saveFile`.
- `loadState` blocks while it reads, so keep saved values reasonably small (a few MB).
- Some cloud folders (e.g. certain Google Drive providers) are slow or don't allow
  overwriting; a local folder synced by a sync app works best.
- `window.open` doesn't create new windows: vault pages open in the same view, other
  sites open in a browser tab.
- **Only put apps you trust in the vault.** Apps run with internet access and share one
  origin: any app can read the vault's visible files and every app's `localStorage`,
  and `window.AppHost` is also visible to third-party iframes a page embeds. Use a
  dedicated folder as the vault, not Documents or Download.
- `localStorage` lives inside the Android app and is erased on uninstall; anything
  saved through `AppHost` is in the vault folder and survives.
