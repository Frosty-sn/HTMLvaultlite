# HTMLvaultlite

A tiny Android app for running your own HTML apps.

Everyone wants their own apps now, and an AI can write one as a single HTML file in a
minute. HTMLvaultlite is the missing place to keep them: pick one folder on your phone, drop
your `.html` files in it, and open them full-screen. Each app saves its data back into
that same folder.

- **A mini vault of your apps.** No installing anything per app, no store, no account.
- **Your data is just files.** Back up, sync or move the folder to a new phone and carry on.
- **Plain web tech.** Every app is HTML, CSS and JavaScript, and also works in a browser.
- **Share an app** as one `.zip` ("card") over WhatsApp, mail and so on.


## Get started

1. **Install the APK.** Download `app-debug.apk` from the Releases page (or build it
   yourself, see [Build the APK](#build-the-apk)). Android asks once to allow
   "Install unknown apps".
2. Open HTMLvaultlite and tap **Choose folder**: pick or create a folder, e.g. `Vault`.
3. Put apps in it:
   ```
   Vault/
     notes.html              a single file, or
     flashcards/index.html   a folder with an index.html (plus its images, audio, data)
   ```
4. Tap an app to open it. **Back** goes back inside the app first, then to the list.
   The last app you used reopens on the next start.

Long-press an app to send it as a card or to change what it may do.
To receive a card, tap the `.zip` in WhatsApp, mail or Files and choose HTMLvaultlite.

## Example App
1. [MiniNotes](https://github.com/Frosty-sn/MiniNotes)
so instead of having to save everytime it saves automatically here
2. (to be updated)


## Make your own app

**Easiest: ask an AI.** Paste this, then describe the app you want:

> Write one self-contained HTML file (HTML, CSS and JavaScript in the file, no external
> libraries, fonts or network calls) that works offline on a phone, with large touch
> targets and dark-mode support (`prefers-color-scheme`). Save its data like this: use
> `window.AppHost` when it exists, else `localStorage`:
> `const text = AppHost ? AppHost.loadState(key) : localStorage.getItem(key);` and
> `AppHost ? AppHost.saveState(key, text) : localStorage.setItem(key, text);` (values are
> JSON strings). Also define `window.appHostFlush = () => {...}` that saves anything not
> written yet. To let the user keep a file, use `AppHost.saveFile(name, text)` and
> `AppHost.shareFile(name)` (downloads don't work). Links to web pages are turned off, so don't add any.
> Check that a method exists before calling it.

Save the result as `something.html` in your vault. Done.

**Or do it yourself.** What is what:

| Thing | What it does |
|---|---|
| `AppHost.loadState(key)` / `saveState(key, text)` | Read and save your data: `.htmlvaultlite/<app>/<key>.json` in the vault. `loadState` returns `null` if nothing is saved. |
| `AppHost.saveFile(name, text)` | Saves a file you keep: `.htmlvaultlite/<app>/backups/<name>`. Use it for exports and backups. |
| `AppHost.shareFile(name)` | Opens Android's share sheet for a file saved with `saveFile`. |
| `AppHost.saveSelf(html)` | For a page that keeps all its data inside its own `.html` (a portable notebook): overwrites the file the page was opened from with `html`. Returns `true` once the write finished, `false` if it failed. Only that one file can be written. Not in older versions, so check it exists first. |
| `AppHost.nowPlaying(text, playing)` | Shows a media notification (current line, previous / play / next) and keeps audio playing with the screen off. Asks once. Buttons call `window.appHostMedia("prev"\|"play"\|"pause"\|"next")`. |
| `window.appHostFlush()` | You define it. Called when the app goes to the background: save pending changes. |

- **Check before using:** `if (window.AppHost?.saveState) ...`, so the same file also runs in a browser.
- **One file per notebook:** browser storage belongs to the origin, not the file, so copies
  of one page under different names share it. A page that should be a separate notebook
  per file keeps its data inside its own HTML and saves with `saveSelf`.
- **App id** is the file name without `.html`, or the folder name. Its data lives in
  `.htmlvaultlite/<id>/`. Renaming an app starts it with empty data (the old folder stays).
- **No internet:** put everything the app needs in the vault. Online libraries, CDN
  scripts, web fonts and API calls won't load.
- **Relative paths work:** `<img src="img/cat.png">`, `fetch("data/words.json")`. Hidden
  files and folders (names starting with `.`) are never served to apps.
- `<input type="file">` opens Android's file picker. Keep saved values to a few MB.
- To update an app, replace the file and keep the same name. Its data is untouched.


## Safety

Apps run fully offline: HTMLvaultlite has no internet permission and turns web links off,
so an app can't load or send anything online. It has no camera or clipboard access
either. Apps can only show a media notification, which asks once and can be
changed by long-pressing the app. All apps share one address, so they can see each
other's `localStorage` and non-hidden files: **only add apps and cards from people you
trust**, and use a dedicated folder as the vault (not Documents or Download). Zip cards
with unsafe paths are rejected.
Details: [documentation/SECURITY.md](documentation/SECURITY.md).


## Build the APK

**On GitHub (nothing to install):** open the **Actions** tab, run **Build APK**, then
download `htmlvaultlite-apk` from the finished run, unzip it and install `app-debug.apk`.

**With Android Studio:** open the folder, wait for Gradle sync, then *Build → Build APK(s)*.
The APK is in `app/build/outputs/apk/debug/`.

```
app/src/main/java/com/htmlvaultlite/
  MainActivity.kt     home screen: folder, app list, cards
  AppActivity.kt      runs one app: WebView, file serving, the AppHost bridge
  Vault.kt            folder access, permissions, settings
  Cards.kt            pack and unpack .zip cards
  PlaybackService.kt  the media notification
```

Your saved data lives in a `.htmlvaultlite/` folder inside the vault, and pages talk to the app through the `AppHost` object.


## Licence

MIT. See [LICENSE](LICENSE).


## Disclaimer

This repo is mostly generated by claude code so no guarantee on anything. It's just something I use for making and maintaining several light web apps that doesnt need much functionality. You can see example html apps in my repo (todo).
Will probably revisit this build when have free time.. but for now it serves its purpose. Collabs are welcome.