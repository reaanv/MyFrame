"""Regenerates docs/ARTWORK_CREDITS.md from the bundled catalog and the reviewed art list. Run: python tools/make_credits.py"""
import json, pathlib
root = pathlib.Path(__file__).resolve().parent.parent
cat = json.loads((root / "app/src/main/assets/art/catalog.json").read_text(encoding="utf-8"))["items"]
man = json.loads((root / "site/public/art-manifest.json").read_text(encoding="utf-8"))["items"]
def cell(t): return str(t).replace("|", "/").replace("\n", " ").strip()
out = ["# Artwork credits", "",
       f"MyFrame bundles {len(cat)} paintings from The Metropolitan Museum of Art's [Open Access](https://www.metmuseum.org/hubs/open-access) "
       "programme (CC0), and downloads more over Wi-Fi from a reviewed list of public-domain and CC0 pictures "
       "(`art-manifest.json`, served by the project site). The same credit is shown in each work's caption on the TV.", "",
       "## Bundled paintings", "", "| Title | Artist | Date | Credit | Source |", "|---|---|---|---|---|"]
for i in sorted(cat, key=lambda x: x["title"]):
    out.append(f"| {cell(i['title'])} | {cell(i['artist'])} | {cell(i['date'])} | {cell(i['credit'])} | [Met]({i['source']}) |")
out += ["", f"## Reviewed online list ({len(man)} pictures)", "",
        "Sources: Smithsonian Open Access (CC0), Europeana (public domain), Wikimedia Commons (public domain).", "",
        "| Title | Artist | Kind | Licence | Credit |", "|---|---|---|---|---|"]
for i in sorted(man, key=lambda x: (x["kind"], x["title"])):
    out.append(f"| {cell(i['title'])} | {cell(i['artist'])} | {i['kind']} | {cell(i['licence'])} | {cell(i['credit'])} |")
(root / "docs/ARTWORK_CREDITS.md").write_text("\n".join(out) + "\n", encoding="utf-8")
print("credits written:", len(cat), "bundled,", len(man), "online")
