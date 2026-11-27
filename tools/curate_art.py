#!/usr/bin/env python3
"""Builds the abstract-art candidate list for MyFrame from open sources.

Run:  python tools/curate_art.py candidates   # query sources, write candidates.json (no downloads)
      python tools/curate_art.py sheets       # download thumbnails and build contact sheets for review
      python tools/curate_art.py manifest     # write art-manifest.json from reviewed keepers.txt

Only public-domain / CC0 works are kept. API keys are read from the environment or from the .env file named by
MYFRAME_ENV (default: ../.env beside the repo). Keys are never written into any output file.
Everything is saved under MYFRAME_WORK (default: a temp folder outside the repo).
"""
import json, os, sys, time, re, urllib.parse, urllib.request, urllib.error, pathlib

UA = "MyFrameArtCuration/1.4 (personal TV art frame; github.com/reaanv/MyFrame)"
WORK = pathlib.Path(os.environ.get("MYFRAME_WORK", pathlib.Path(os.environ.get("TEMP", "/tmp")) / "myframe-art"))
WORK.mkdir(parents=True, exist_ok=True)
MIN_EDGE = 1920          # long edge in pixels
ASPECT = (1.2, 2.2)      # width / height, landscape suits a 16:9 TV; portraits are handled by the viewer's backdrop
ASPECT_PORTRAIT = (0.5, 0.85)


def load_env():
    path = pathlib.Path(os.environ.get("MYFRAME_ENV", pathlib.Path(__file__).resolve().parents[2] / ".env"))
    out = {}
    if path.exists():
        for line in path.read_text(encoding="utf-8").splitlines():
            if "=" in line and not line.strip().startswith("#"):
                k, v = line.split("=", 1)
                out[k.strip()] = v.strip().strip('"')
    out.update({k: v for k, v in os.environ.items() if k in ("SMITHSONIAN_API_KEY", "EUROPEANA_API_KEY")})
    return out


ENV = load_env()


def get(url, headers=None, retries=5, pause=1.1):
    """GET with a polite pause and back-off on 429 / 5xx. Returns bytes."""
    h = {"User-Agent": UA}
    h.update(headers or {})
    delay = 4.0
    for attempt in range(retries):
        try:
            time.sleep(pause)
            with urllib.request.urlopen(urllib.request.Request(url, headers=h), timeout=45) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504):
                wait = int(e.headers.get("Retry-After", "0") or 0) or delay
                time.sleep(min(wait, 120))
                delay *= 2
                continue
            raise
        except Exception:
            time.sleep(delay)
            delay *= 2
    raise RuntimeError("gave up: " + re.sub(r"(api_key|wskey|key)=[^&]+", r"\1=***", url))


def jget(url, headers=None):
    return json.loads(get(url, headers))


def ok_size(w, h):
    if not w or not h:
        return False
    long_edge = max(w, h)
    a = w / h
    return long_edge >= MIN_EDGE and (ASPECT[0] <= a <= ASPECT[1] or ASPECT_PORTRAIT[0] <= a <= ASPECT_PORTRAIT[1])


# ---------------------------------------------------------------- Wikimedia Commons
COMMONS_CATS = [
    "Abstract paintings", "Abstract art", "Suprematism", "De Stijl", "Op art", "Orphism (art)", "Constructivism (art)",
    "Geometric abstraction", "Color field painting", "Abstract expressionism", "Futurism (art)", "Cubism",
    "Paintings by Wassily Kandinsky", "Paintings by Piet Mondrian", "Paintings by Kazimir Malevich",
    "Paintings by Paul Klee", "Paintings by Robert Delaunay", "Paintings by Hilma af Klint", "Paintings by Theo van Doesburg",
    "Paintings by Sonia Delaunay", "Paintings by El Lissitzky", "Paintings by Lyubov Popova", "Paintings by Alexander Rodchenko",
    "Paintings by Francis Picabia", "Paintings by Umberto Boccioni", "Paintings by Giacomo Balla", "Paintings by Arthur Dove",
    "Paintings by Marsden Hartley", "Paintings by Georgia O'Keeffe", "Paintings by Joaquín Torres García",
]
PD_OK = re.compile(r"^(public domain|pd[- ]|cc0|cc[- ]zero|no restrictions)", re.I)
PD_NO = re.compile(r"(cc[- ]by|by-sa|attribution|fair use|copyrighted|gfdl)", re.I)


def commons_files(cat, limit=500):
    out, cont = [], None
    while len(out) < limit:
        q = dict(action="query", format="json", generator="categorymembers", gcmtitle="Category:" + cat, gcmtype="file",
                 gcmlimit="50", prop="imageinfo", iiprop="url|size|mime|extmetadata", iiurlwidth="2560",
                 iiextmetadatafilter="LicenseShortName|Artist|ObjectName|DateTimeOriginal|Credit|Copyrighted|UsageTerms")
        if cont:
            q.update(cont)
        d = jget("https://commons.wikimedia.org/w/api.php?" + urllib.parse.urlencode(q))
        for p in (d.get("query", {}).get("pages", {})).values():
            ii = (p.get("imageinfo") or [{}])[0]
            m = ii.get("extmetadata") or {}
            lic = (m.get("LicenseShortName", {}) or {}).get("value", "")
            if not lic or PD_NO.search(lic) or not PD_OK.search(lic):
                continue
            if (m.get("Copyrighted", {}) or {}).get("value", "").lower() == "true":
                continue
            if ii.get("mime") not in ("image/jpeg", "image/png"):
                continue
            w, h = ii.get("width", 0), ii.get("height", 0)
            if not ok_size(w, h):
                continue
            strip = lambda s: re.sub(r"<[^>]+>", "", s or "").strip()
            title = strip((m.get("ObjectName", {}) or {}).get("value", "")) or re.sub(r"^File:|\.\w+$", "", p["title"])
            out.append(dict(
                source="commons", id=str(p["pageid"]), title=title, artist=strip((m.get("Artist", {}) or {}).get("value", ""))[:120],
                year=strip((m.get("DateTimeOriginal", {}) or {}).get("value", ""))[:30], licence=lic,
                credit="Wikimedia Commons, " + lic, page="https://commons.wikimedia.org/wiki/" + urllib.parse.quote(p["title"].replace(" ", "_")),
                image=ii.get("thumburl") or ii.get("url"), width=w, height=h, category=cat))
        cont = d.get("continue")
        if not cont:
            break
    return out


# ---------------------------------------------------------------- Europeana (key)
def europeana(terms, per_term=120):
    key = ENV.get("EUROPEANA_API_KEY")
    if not key:
        print("Europeana: no key, skipped")
        return []
    out = []
    for t in terms:
        start = 1
        while start <= per_term:
            q = dict(wskey=key, query=t, reusability="open", media="true", rows="40", start=str(start), profile="standard",
                     qf="TYPE:IMAGE")
            d = jget("https://api.europeana.eu/record/v2/search.json?" + urllib.parse.urlencode(q))
            items = d.get("items") or []
            for it in items:
                rights = " ".join(it.get("rights") or [])
                if not ("publicdomain/zero" in rights or "publicdomain/mark" in rights):
                    continue
                img = (it.get("edmIsShownBy") or [None])[0]
                if not img:
                    continue
                out.append(dict(
                    source="europeana", id=it.get("id", ""), title=(it.get("title") or [""])[0][:160],
                    artist=((it.get("dcCreator") or [""])[0])[:120], year=((it.get("year") or [""])[0]),
                    licence="PD" if "mark" in rights else "CC0", credit="Europeana, " + ((it.get("dataProvider") or ["provider"])[0]),
                    page=it.get("guid", ""), image=img, width=0, height=0, category=t))
            if len(items) < 40:
                break
            start += 40
    return out


# ---------------------------------------------------------------- Smithsonian (key)
def smithsonian(terms, per_term=200):
    key = ENV.get("SMITHSONIAN_API_KEY")
    if not key:
        print("Smithsonian: no key, skipped")
        return []
    out = []
    for t in terms:
        for unit in ("SAAM", "HMSG", "CHNDM"):
            start = 0
            while start < per_term:
                q = urllib.parse.urlencode(dict(api_key=key, q=f'{t} AND unit_code:"{unit}" AND online_media_type:"Images"', start=start, rows=100))
                d = jget("https://api.si.edu/openaccess/api/v1.0/search?" + q)
                rows = (d.get("response") or {}).get("rows") or []
                for r in rows:
                    c = r.get("content", {})
                    media = ((c.get("descriptiveNonRepeating") or {}).get("online_media") or {}).get("media") or []
                    for m in media:
                        if m.get("type") == "Images" and (m.get("usage") or {}).get("access") == "CC0":
                            out.append(dict(
                                source="smithsonian-" + unit.lower(), id=r.get("id", ""), title=((c.get("descriptiveNonRepeating") or {}).get("title") or {}).get("content", "")[:160],
                                artist="", year="", licence="CC0", credit="Smithsonian " + unit,
                                page=(c.get("descriptiveNonRepeating") or {}).get("record_link", ""),
                                image=m.get("content", "") + "&max=2560", width=0, height=0, category=t))
                            break
                if len(rows) < 100:
                    break
                start += 100
    return out


# Family-TV rule: nothing nude, sexual or graphic. Applied to title, artist, category and page name, then every
# surviving image is still reviewed by eye on contact sheets before it is kept.
SENSITIVE = re.compile(
    r"(nude|naked|nudity|erotic|sexual|sex|porn|odalisque|bather|bathing|venus|bacchanal|maenad|satyr|torso|reclining|"
    r"voluptu|lust|brothel|prostitut|harem|undress|topless|breast|genital|phallus|penis|vagina|"
    r"corpse|dead body|murder|massacre|beheading|decapitat|torture|crucifix|execution|hanging|gore|bloody|war crime|"
    r"battle|skull|suicide|rape|slave|lynch)", re.I)


def clean(items):
    keep, dropped = [], 0
    for c in items:
        blob = " ".join(str(c.get(k, "")) for k in ("title", "artist", "category", "page"))
        if SENSITIVE.search(blob):
            dropped += 1
            continue
        keep.append(c)
    return keep, dropped


def cmd_clean():
    path = WORK / "candidates.json"
    items = json.loads(path.read_text(encoding="utf-8"))
    keep, dropped = clean(items)
    (WORK / "candidates-clean.json").write_text(json.dumps(keep, indent=1), encoding="utf-8")
    print(f"kept {len(keep)}, dropped {dropped} by keyword -> candidates-clean.json")


def thumb_url(c):
    """Commons serves any width through its thumbnail path; other sources are downloaded and resized."""
    if c["source"] == "commons" and "/thumb/" in c["image"]:
        return re.sub(r"/\d+px-", "/500px-", c["image"], count=1)
    return c["image"]


def cmd_thumbs():
    from PIL import Image
    import io
    from concurrent.futures import ThreadPoolExecutor
    items = json.loads((WORK / "candidates-clean.json").read_text(encoding="utf-8"))
    tdir = WORK / "thumbs"
    tdir.mkdir(exist_ok=True)

    def one(c, pause, retries):
        out = tdir / (re.sub(r"[^A-Za-z0-9_-]", "_", c["source"] + "_" + c["id"])[:120] + ".jpg")
        if out.exists():
            return True
        try:
            raw = get(thumb_url(c), pause=pause, retries=retries)
            im = Image.open(io.BytesIO(raw)).convert("RGB")
            if c["source"] != "commons":
                c["width"], c["height"] = im.size      # the full image was downloaded, so this is its real size
            im.thumbnail((480, 480))
            im.save(out, "JPEG", quality=82)
            return True
        except Exception as e:
            print("thumb failed", c["source"], c["id"], str(e)[:90], flush=True)
            return False

    # Smithsonian and Europeana: parallel, one retry (provider servers differ; a dead one is simply skipped).
    others = [c for c in items if c["source"] != "commons"]
    with ThreadPoolExecutor(max_workers=8) as ex:
        okc = sum(ex.map(lambda c: one(c, 0.05, 2), others))
    print(f"non-commons thumbs: {okc}/{len(others)}", flush=True)
    # Commons is throttled: sequential and slow.
    commons = [c for c in items if c["source"] == "commons"]
    okm = sum(one(c, 2.5, 4) for c in commons)
    print(f"commons thumbs: {okm}/{len(commons)}", flush=True)
    (WORK / "candidates-clean.json").write_text(json.dumps(items, indent=1), encoding="utf-8")
    print("done", flush=True)


TERMS = ["abstract", "geometric abstraction", "colour field", "non-objective", "op art", "suprematism", "constructivism",
         "de stijl", "orphism", "bauhaus"]


def cmd_candidates():
    allc = []
    for c in COMMONS_CATS:
        try:
            got = commons_files(c)
        except Exception as e:
            print("commons", c, "failed:", e)
            continue
        print(f"commons {c}: {len(got)}", flush=True)
        allc += got
    for fn, name in ((europeana, "europeana"), (smithsonian, "smithsonian")):
        try:
            got = fn(TERMS)
            print(name, len(got))
            allc += got
        except Exception as e:
            print(name, "failed:", e)
    seen, uniq = set(), []
    for c in allc:
        k = (c["source"], c["id"])
        t = re.sub(r"\W+", "", (c["artist"] + c["title"]).lower())
        if k in seen or (t and t in seen):
            continue
        seen.add(k)
        if t:
            seen.add(t)
        uniq.append(c)
    (WORK / "candidates.json").write_text(json.dumps(uniq, indent=1), encoding="utf-8")
    print("candidates:", len(uniq), "->", WORK / "candidates.json")


GATE_MIN, GATE_MAX = 1.4, 2.3   # wide enough for 16:9 with a little crop; anything else is a poor fit for the TV
KEY_PARAM = re.compile(r"[?&](key|apikey|api_key|wskey|token|access_token|secret)=", re.I)


def cmd_sheets():
    """Contact sheets of every thumbnail whose shape can fill the screen; the review is done by eye."""
    from PIL import Image, ImageDraw
    items = json.loads((WORK / "candidates-clean.json").read_text(encoding="utf-8"))
    tdir = WORK / "thumbs"
    review = WORK / "review"
    review.mkdir(exist_ok=True)
    index, n = [], 0
    for c in items:
        out = tdir / (re.sub(r"[^A-Za-z0-9_-]", "_", c["source"] + "_" + c["id"])[:120] + ".jpg")
        if not out.exists():
            continue
        with Image.open(out) as im:
            aspect = im.size[0] / im.size[1]
        if not (GATE_MIN <= aspect <= GATE_MAX):
            continue
        n += 1
        index.append({"n": n, "source": c["source"], "id": c["id"], "title": c.get("title", ""), "artist": c.get("artist", ""),
                      "thumb": str(out), "aspect": round(aspect, 3)})
    (review / "index.json").write_text(json.dumps(index, indent=1, ensure_ascii=False), encoding="utf-8")
    cols, rows, cell = 4, 4, 300
    for s in range(0, len(index), cols * rows):
        page = index[s:s + cols * rows]
        sheet = Image.new("RGB", (cols * cell, rows * (cell + 22)), (24, 24, 24))
        d = ImageDraw.Draw(sheet)
        for k, e in enumerate(page):
            x, y = (k % cols) * cell, (k // cols) * (cell + 22)
            with Image.open(e["thumb"]) as im:
                im = im.copy()
            im.thumbnail((cell - 6, cell - 6))
            sheet.paste(im, (x + 3, y + 3))
            d.text((x + 4, y + cell - 2), f"#{e['n']}  {e['source'][:4]}  {e['title'][:34]}", fill=(255, 230, 120))
        sheet.save(review / f"sheet-{s // (cols * rows) + 1:02d}.jpg", quality=85)
    print(f"{len(index)} thumbnails in gate {GATE_MIN}-{GATE_MAX}; sheets in {review}")


def cmd_manifest():
    """Writes site/public/art-manifest.json from keepers.txt ("<n> <kind>" per line, kinds from ManifestParser)."""
    index = {e["n"]: e for e in json.loads((WORK / "review" / "index.json").read_text(encoding="utf-8"))}
    items = json.loads((WORK / "candidates-clean.json").read_text(encoding="utf-8"))
    by_key = {(c["source"], c["id"]): c for c in items}
    out, seen, dropped = [], set(), []
    for line in (WORK / "review" / "keepers.txt").read_text(encoding="utf-8").splitlines():
        parts = line.split()
        if len(parts) != 2 or not parts[0].isdigit():
            continue
        e = index.get(int(parts[0]))
        kind = parts[1]
        if e is None or kind not in ("abstract", "pattern", "landscape"):
            dropped.append((line, "bad index or kind"))
            continue
        c = by_key.get((e["source"], e["id"]))
        if c is None or not c.get("image", "").startswith("https://") or KEY_PARAM.search(c["image"]):
            dropped.append((line, "no safe https image url"))
            continue
        if SENSITIVE.search(" ".join([c.get("title", ""), c.get("artist", ""), c.get("category", "")])):
            dropped.append((line, "content keyword"))
            continue
        lic = c.get("licence") or ""
        if not re.match(r"^(cc0|public domain|pd)\b", lic, re.I):
            dropped.append((line, f"licence not PD/CC0: {lic}"))
            continue
        key = (c["source"], c["id"])
        if key in seen:
            continue
        seen.add(key)
        out.append({
            "id": re.sub(r"[^A-Za-z0-9_-]", "_", c["source"] + "_" + c["id"])[-80:],
            "title": c.get("title", "")[:200], "artist": c.get("artist", "")[:200], "year": str(c.get("year", ""))[:20],
            "source": c["source"], "licence": lic, "credit": c.get("credit", "")[:300], "url": c["image"],
            "width": 0, "height": 0, "kind": kind,
        })
    # Real pixel sizes come from the picture itself; an item that cannot be fetched is left out rather than guessed.
    from PIL import Image
    import io
    Image.MAX_IMAGE_PIXELS = None
    sized = []
    for it in out:
        try:
            it["width"], it["height"] = Image.open(io.BytesIO(get(it["url"], pause=0.5, retries=4))).size
            sized.append(it)
        except Exception as ex:
            dropped.append((it["id"], f"image could not be read: {str(ex)[:60]}"))
    out = sized
    dest = pathlib.Path(__file__).resolve().parent.parent / "site" / "public" / "art-manifest.json"
    dest.write_text(json.dumps({"version": 1, "items": out}, indent=1, ensure_ascii=False), encoding="utf-8")
    from collections import Counter
    print("manifest items:", len(out), "->", dest)
    print("by source:", dict(Counter(i["source"] for i in out)))
    print("by kind:", dict(Counter(i["kind"] for i in out)))
    print("dropped:", len(dropped))
    for line, why in dropped:
        print("  ", line, "-", why)


if __name__ == "__main__":
    {"candidates": cmd_candidates, "clean": cmd_clean, "thumbs": cmd_thumbs,
     "sheets": cmd_sheets, "manifest": cmd_manifest}.get(sys.argv[1] if len(sys.argv) > 1 else "", lambda: print(__doc__))()
