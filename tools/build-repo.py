#!/usr/bin/env python3
"""Builds repo/index.json from the signed release APKs of every ext-* module.

Usage: python3 tools/build-repo.py [--base-url URL]

Expects each module's release APK at <module>/build/outputs/apk/release/*.apk, copies it to
repo/apk/<package>-<versionName>.apk and writes repo/index.json (schema 1).
The version, package, formats and title are read from the module's own files, so there is
a single source of truth.
"""
import hashlib, json, re, shutil, sys, glob, os
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ANDROID = "{http://schemas.android.com/apk/res/android}"
DESCRIPTIONS = {
    "ext-docx": "Own layout engine for Word files. Keeps page size, fonts, tables and images as in the original.",
    "ext-mupdf": "PDF, XPS, EPUB, MOBI, FB2, comics, SVG, plain text and images. Also shows Word files as plain text if the Word reader is not installed.",
}

def read(p):
    with open(p, encoding="utf-8") as f:
        return f.read()

def main():
    base = "apk"  # relative to index.json's folder; the app resolves it against the index URL
    if "--base-url" in sys.argv:
        base = sys.argv[sys.argv.index("--base-url") + 1].rstrip("/")
    out = []
    for mod in sorted(glob.glob(os.path.join(ROOT, "ext-*"))):
        name = os.path.basename(mod)
        gradle = read(os.path.join(mod, "build.gradle.kts"))
        pkg = re.search(r'applicationId\s*=\s*"([^"]+)"', gradle).group(1)
        vc = int(re.search(r'versionCode\s*=\s*(\d+)', gradle).group(1))
        vn = re.search(r'versionName\s*=\s*"([^"]+)"', gradle).group(1)
        manifest = ET.parse(os.path.join(mod, "src/main/AndroidManifest.xml")).getroot()
        meta = {m.get(ANDROID + "name"): m.get(ANDROID + "value")
                for m in manifest.iter("meta-data")}
        apks = glob.glob(os.path.join(mod, "build/outputs/apk/release/*.apk"))
        if not apks:
            sys.exit(f"{name}: no release APK found (build with ./gradlew assembleRelease)")
        if any(a.endswith("-unsigned.apk") for a in apks) and len(apks) == 1:
            sys.exit(f"{name}: APK is unsigned; set LR_KEYSTORE* variables")
        src = apks[0]
        os.makedirs(os.path.join(ROOT, "repo/apk"), exist_ok=True)
        fname = f"{pkg}-{vn}.apk"
        dst = os.path.join(ROOT, "repo/apk", fname)
        shutil.copyfile(src, dst)
        data = open(dst, "rb").read()
        out.append({
            "id": name.removeprefix("ext-"),
            "name": meta["litereader.title"],
            "description": DESCRIPTIONS.get(name, ""),
            "package": pkg,
            "versionCode": vc,
            "versionName": vn,
            "apiVersion": int(meta["litereader.api"]),
            "formats": [f for f in meta["litereader.formats"].split(",") if f],
            "apk": f"{base}/{fname}",
            "sha256": hashlib.sha256(data).hexdigest(),
            "size": len(data),
        })
    with open(os.path.join(ROOT, "repo/index.json"), "w", encoding="utf-8") as f:
        json.dump({"schema": 1, "extensions": out}, f, indent=2)
        f.write("\n")
    print(f"wrote repo/index.json with {len(out)} extension(s)")

if __name__ == "__main__":
    main()
