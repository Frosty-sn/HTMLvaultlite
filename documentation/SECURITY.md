# HTMLvaultlite: how it works and what it allows

HTMLvaultlite runs web pages (your own, or cards other people send you) inside an Android WebView.
This file describes the app as it is in this repo. If you change a bridge method or a permission, change this file too.

## 1. Pages and files

- The vault is one folder you pick. Its files are served to the WebView at `https://vault.local/<path>`. The app answers every request itself.
- Names starting with `.` (including `.htmlvaultlite/`) and `..` paths are never served.
- The WebView has JavaScript and `localStorage` on. File and content access are off.
- All apps use the same address, so they share `localStorage` and can read each other's files. Add only apps and cards from people you trust, and use a folder that holds only the vault.

## 2. Network and links

- The manifest has no `INTERNET` permission, so the WebView makes no network requests: no remote scripts, fonts, images or API calls.
- Links that point away from `vault.local` are stopped, and the app shows "Links to the web are turned off". Links between vault files work.
- The manifest has no camera, microphone, location or clipboard permission, and the app has no clipboard method.
- App backups are off (`allowBackup="false"`).

## 3. The AppHost bridge

Pages call `window.AppHost`. The app id is taken from the page's own address, never from what the page sends.

| Method | What it does |
|---|---|
| `loadState`, `saveState` | Read and write `.htmlvaultlite/<app>/<key>.json`. Writes go through one queue, so a read never sees a half-finished save. |
| `saveFile`, `saveFileStart/Chunk/End` | Write a file into `.htmlvaultlite/<app>/backups/`. |
| `shareFile` | Opens Android's share sheet for a file in the app's own `backups/` folder. The user picks where it goes. |
| `saveSelf` | Overwrites the `.html` the page was loaded from, using the path the app recorded for the page. Capped at 64 M characters. It writes `<name>.html.tmp` first, then the original, then deletes the `.tmp`, so a failed write leaves a complete copy. |
| `pickFile`, `fileUrl`, `fileInfo`, `releaseFile` | Open Android's file picker. The page gets only the files the user chose. |
| `nowPlaying`, `stopPlaying` | Show a media notification with the text the page gives (up to 200 characters, with the app name beside it). The first call per app asks the user. This is the only permission in the app (`Grants`, default off). |

File and folder names the page gives are cleaned to `A-Z a-z 0-9 . _ -` before they touch the vault.

## 4. Cards (zip files)

- **Import** checks every entry before writing anything. It rejects `..`, absolute paths, backslashes and control characters, and caps the unpacked size at 1 GB and the file count at 5000. Dotfiles are skipped, and an existing app is never overwritten.
- **Export** zips an app without `.htmlvaultlite`, so saved data isn't sent with a card.
- A card can rewrite its own `.html` with `saveSelf`. That is the only file it can overwrite.

## 5. Before every release (about 15 minutes)

1. Search the code for new `@JavascriptInterface` methods and new manifest permissions. Each needs a line in section 2 or 3.
2. Check the manifest still has no `INTERNET`, `CAMERA`, `RECORD_AUDIO` or location permission.
3. On a phone with the release APK, open an app that uses images, audio and saved data. It must load with no network permission.
4. Open three small test pages from a vault:
   - one that calls `fetch("https://example.com")` (must fail);
   - one that links to `https://example.com` (must show the "turned off" message);
   - one that calls `fetch("/.htmlvaultlite/x/state.json")` and `fetch("/../x")` (must return 404).
5. Import a zip with an entry named `../evil.txt`, one with a 2 GB entry and one with 6000 files. Each must be refused.
6. Run the unit tests (`CardsTest`, `FileRangeTest`) with the Gradle test task.

## 6. Reporting

Report a problem through the repository's issues. Say what the page did and the Android version.
