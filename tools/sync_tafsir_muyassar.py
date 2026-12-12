#!/usr/bin/env python3
"""Sync the unmodified Arabic At-Tafsir Al-Muyassar payloads from QuranEnc.

Run from any directory: python3 tools/sync_tafsir_muyassar.py
The API payloads are retained as returned; the adjacent metadata file records
attribution and source version. This script does not edit tafsir wording.
"""
from __future__ import annotations

import concurrent.futures
import json
import shutil
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KEY = "arabic_moyassar"
API = "https://quranenc.com/api/v1"
COUNTS = [7, 286, 200, 176, 120, 165, 206, 75, 129, 109, 123, 111, 43, 52, 99, 128, 111, 110, 98, 135, 112, 78, 118, 64, 77, 227, 93, 88, 69, 60, 34, 30, 73, 54, 45, 83, 182, 88, 75, 85, 54, 53, 89, 59, 37, 35, 38, 29, 18, 45, 60, 49, 62, 55, 78, 96, 29, 22, 24, 13, 14, 11, 11, 18, 12, 12, 30, 52, 52, 44, 28, 28, 20, 56, 40, 31, 50, 40, 46, 42, 29, 19, 36, 25, 22, 17, 19, 26, 30, 20, 15, 21, 11, 8, 8, 19, 5, 8, 8, 11, 11, 8, 3, 9, 5, 4, 7, 3, 6, 3, 5, 4, 5, 6]
EXPECTED_AYAHS = 6236


def get_bytes(url: str) -> bytes:
    last_error = None
    for attempt in range(3):
        req = urllib.request.Request(url, headers={"User-Agent": "quran-slides-book/tafseer-sync"})
        try:
            with urllib.request.urlopen(req, timeout=30) as response:
                if response.status != 200:
                    raise RuntimeError(f"HTTP {response.status}: {url}")
                return response.read()
        except (OSError, urllib.error.URLError, RuntimeError) as exc:
            last_error = exc
            if attempt < 2:
                time.sleep(1.5 * (attempt + 1))
    raise RuntimeError(f"Could not fetch {url}: {last_error}")


def fetch_surah(surah: int) -> tuple[int, bytes, dict]:
    raw = get_bytes(f"{API}/translation/sura/{KEY}/{surah}")
    payload = json.loads(raw)
    rows = payload.get("result")
    if not isinstance(rows, list) or len(rows) != COUNTS[surah - 1]:
        raise RuntimeError(f"Surah {surah}: expected {COUNTS[surah - 1]} ayahs, got {len(rows) if isinstance(rows, list) else 'invalid'}")
    for ayah, row in enumerate(rows, start=1):
        if str(row.get("sura")) != str(surah) or str(row.get("aya")) != str(ayah) or not row.get("translation"):
            raise RuntimeError(f"Surah {surah}, ayah {ayah}: missing, unordered, or empty source row")
        if not all(field in row for field in ("id", "sura", "aya", "arabic_text", "translation", "footnotes")):
            raise RuntimeError(f"Surah {surah}, ayah {ayah}: source transcript fields changed")
    return surah, raw, payload


def main() -> int:
    if len(COUNTS) != 114 or sum(COUNTS) != EXPECTED_AYAHS:
        raise RuntimeError("Internal surah count table is invalid")
    version_info = json.loads(get_bytes(f"{API}/translations/updates?key={KEY}"))
    if version_info.get("key") != KEY or not version_info.get("version"):
        raise RuntimeError("The QuranEnc version endpoint did not confirm arabic_moyassar")

    target = ROOT / "site" / "tafsir"
    app_target = ROOT / "app" / "src" / "main" / "assets" / "tafsir"
    target.mkdir(parents=True, exist_ok=True)
    app_target.mkdir(parents=True, exist_ok=True)

    fetched: dict[int, tuple[bytes, dict]] = {}
    with concurrent.futures.ThreadPoolExecutor(max_workers=6) as pool:
        futures = [pool.submit(fetch_surah, surah) for surah in range(1, 115)]
        for future in concurrent.futures.as_completed(futures):
            surah, raw, payload = future.result()
            fetched[surah] = (raw, payload)
            print(f"Validated surah {surah:03d}/114 ({len(payload['result'])} ayahs)", flush=True)

    total = sum(len(fetched[surah][1]["result"]) for surah in range(1, 115))
    if len(fetched) != 114 or total != EXPECTED_AYAHS:
        raise RuntimeError(f"Corpus incomplete: {len(fetched)} surahs, {total} ayahs")

    for surah in range(1, 115):
        raw = fetched[surah][0]
        filename = f"{surah:03d}.json"
        (target / filename).write_bytes(raw)
        shutil.copyfile(target / filename, app_target / filename)

    metadata = {
        "title": "التفسير الميسر",
        "publisher": "مجمع الملك فهد لطباعة المصحف الشريف بالمدينة المنورة",
        "provider": "QuranEnc.com",
        "translationKey": KEY,
        "version": version_info["version"],
        "lastUpdate": version_info.get("last_update"),
        "surahCount": 114,
        "ayahCount": EXPECTED_AYAHS,
        "sourcePage": "https://quranenc.com/ar/browse/arabic_moyassar",
        "apiBase": API,
        "apiRoute": "/translation/sura/arabic_moyassar/{surah_number}",
        "reuseTerms": "https://quranenc.com/ar/home/about/conditions",
        "transcriptNote": "Per-surah JSON files preserve the complete QuranEnc API result rows and their transcript fields (id, sura, aya, arabic_text, translation, footnotes). Tafsir wording is unmodified."
    }
    encoded_metadata = (json.dumps(metadata, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    (target / "metadata.json").write_bytes(encoded_metadata)
    shutil.copyfile(target / "metadata.json", app_target / "metadata.json")
    print(f"Synced QuranEnc {KEY} v{version_info['version']}: {total} ayahs across 114 surahs")
    print(f"Website data: {target}")
    print(f"Android data: {app_target}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise SystemExit(1)
