"""Kaynaktan derlenen .cs3 dosyalarının plugins.json kayıtlarını günceller.

Kullanım: katalog_guncelle.py <builds klasörü> <derlenmiş .cs3> [<derlenmiş .cs3> ...]

Her .cs3 için manifest.json'daki ad ve sürüm okunur; builds/plugins.json içindeki
aynı internalName'li kaydın version, fileSize ve fileHash alanları güncellenir.
"""
import hashlib
import json
import os
import sys
import zipfile


def main() -> int:
    builds = sys.argv[1]
    katalog_yolu = os.path.join(builds, "plugins.json")
    with open(katalog_yolu, encoding="utf-8") as f:
        metin = f.read()
    katalog = json.loads(metin)
    kayitlar = {p["internalName"]: p for p in katalog}

    for cs3 in sys.argv[2:]:
        with zipfile.ZipFile(cs3) as z:
            manifest = json.loads(z.read("manifest.json"))
        ad = manifest["name"]
        veri = open(cs3, "rb").read()
        kayit = kayitlar.get(ad)
        if kayit is None:
            print(f"UYARI: {ad} plugins.json içinde yok, atlandı")
            continue
        eski = kayit.get("version")
        kayit["version"] = manifest["version"]
        kayit["fileSize"] = len(veri)
        kayit["fileHash"] = "sha256-" + hashlib.sha256(veri).hexdigest()
        print(f"{ad}: {eski} -> {manifest['version']} ({len(veri)} bayt)")

    with open(katalog_yolu, "w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(katalog, ensure_ascii=False, indent=2))
        if metin.endswith("\n"):
            f.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
