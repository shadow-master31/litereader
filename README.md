# LiteReader

A tiny, read-only document reader for Android. The app itself is small; **the readers for
each file type are separate extensions you download from a GitHub repository** (the same
idea as Mihon/Tachiyomi extensions).

- Native Kotlin + Jetpack Compose. No WebView, no Electron.
- Documents are drawn onto a bitmap in their original layout, never converted to HTML.
- On first start the app shows a list of readers; tick the ones you want, Android asks you
  to confirm each install.

## Status: not built or run on a device yet

Written and checked without an Android SDK. What has been verified:

- The DOCX engine (pure Kotlin) compiles and was compared with LibreOffice on two test files
  (page count and word positions match within about 0.1 pt horizontally).
- The Android-specific code was type-checked only against hand-written API stubs.

Not verified: Gradle sync, MuPDF API names, loading extension code, the installer flow, the UI.
Expect some compile errors on the first build. Send them over and they get fixed.

## How extensions work

```
GitHub repo  --repo/index.json + repo/apk/*.apk-->  app  --PackageInstaller-->  Android confirms
```

1. The app downloads `index.json` (https only) and lists the readers.
2. You tap **Install**; the APK is downloaded, its SHA-256 and package name are checked, and
   **its signing certificate must equal the app's own**. Then Android shows its normal install dialog.
3. Installed readers are found through an intent filter (`app.litereader.EXTENSION`), signature
   checked again, and loaded with a `PathClassLoader`.

Because an extension is executable code, the signature rule is the security boundary:
**sign the app and all extensions with the same key**, and keep that key private.

| Module | Package | Reads |
|---|---|---|
| `:ext-docx` | `app.litereader.ext.docx` | DOCX/DOCM/DOTX with the own layout engine |
| `:ext-mupdf` | `app.litereader.ext.mupdf` | PDF, XPS, EPUB, MOBI, FB2, CBZ, SVG, TXT, HTML, images, XLSX/PPTX (text only). Fallback for DOCX if the Word reader is absent |

`:api` is the small interface between app and extensions (`app/litereader/api/Engine.kt`).
To add a format: copy an `ext-*` module, implement `ReaderExtension`, add it to `settings.gradle.kts`.

## Set up your repository

1. Create a GitHub repo and push this project. In `gradle.properties` replace `OWNER/REPO`
   in `EXTENSION_INDEX_URL` (users can also change the source inside the app).
2. Make a signing key once: `keytool -genkeypair -v -keystore release.jks -alias lr -keyalg RSA -keysize 4096 -validity 10000`
3. Add repository secrets: `LR_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `LR_KEYSTORE_PASSWORD`,
   `LR_KEY_ALIAS`, `LR_KEY_PASSWORD`.
4. Run the **Build reader extensions** workflow. It builds signed APKs, runs
   `tools/build-repo.py` and commits `repo/index.json` and `repo/apk/` to `main`.
5. Build the app with the same key, using the same four variables as environment variables
   (`LR_KEYSTORE=/path/release.jks ./gradlew :app:assembleRelease`).
   Debug builds all use the local debug key, so they work together on your own phone.

Local test without CI: build the readers (`./gradlew :ext-docx:assembleRelease :ext-mupdf:assembleRelease`
with the variables set), run `python3 tools/build-repo.py`, serve `repo/` over https.

## Things you should know

- **Google Play does not allow apps that download executable code.** Distribute through GitHub
  Releases or F-Droid-style sideloading. `REQUEST_INSTALL_PACKAGES` is also heavily restricted there.
- Permissions: INTERNET (only for the extension list/downloads), REQUEST_INSTALL_PACKAGES,
  REQUEST_DELETE_PACKAGES. No storage permission.
- MuPDF is AGPL-3.0, so `ext-mupdf` (and what you publish of it) must be AGPL with source available.
- The app reads the readers' version from each module's `build.gradle.kts`; bump `versionCode`
  to publish an update.
- MuPDF coordinate: if it does not resolve use `MUPDF_COORD=net.timelegend.mupdf:fitz:1.24.9.2`.

## DOCX reader: what it does and doesn't do

Does: page size and margins, styles, themes, fonts (metric-compatible Carlito, Caladea,
Liberation bundled), paragraph spacing, justification, tabs and leaders, bullet/numbered
lists, tables (spans, borders, shading, repeated header rows), inline images, line and page breaks.

Does not yet: **headers and footers (parsed, not drawn)**, page-number fields, footnotes,
floating images and text wrap, columns, text boxes, table banding styles, right-to-left text.
Tools: `tools/make-fonts.py` (font subsetting), `tools/preview` (desktop preview/comparison).

## Project map

```
api/        interface between app and extensions
app/        the host: file picking, reader UI, extension manager/installer/screen
ext-docx/   DOCX layout engine + bundled fonts
ext-mupdf/  MuPDF-based reader
repo/       index.json + APKs published by CI
tools/      build-repo.py, make-fonts.py, preview
```
