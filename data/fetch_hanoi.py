# Tải một lần dữ liệu OSM Hà Nội: đường có maxspeed (geometry) + camera tốc độ → JSON gọn cho app (assets).
import json, sys, time, urllib.request, urllib.parse, gzip
BBOX = "20.90,105.70,21.15,105.95"   # nội + ven đô Hà Nội
SERVERS = ["https://overpass-api.de/api/interpreter", "https://lz4.overpass-api.de/api/interpreter", "https://z.overpass-api.de/api/interpreter", "https://overpass.kumi.systems/api/interpreter"]
def ask(q):
    wait = 15
    for attempt in range(40):
        for s in SERVERS:
            try:
                r = urllib.request.Request(s, data=("data=" + urllib.parse.quote(q)).encode(), headers={"User-Agent": "BandMap/0.1 (personal one-time export)"})
                body = urllib.request.urlopen(r, timeout=180).read().decode("utf-8")
                if body.lstrip().startswith("{"): return json.loads(body)
                print("not json from", s, body[:80].replace("\n"," "), flush=True)
            except Exception as e: print("err", s, str(e)[:80], flush=True)
        print(f"retry in {wait}s", flush=True); time.sleep(wait); wait = min(wait * 2, 300)
    sys.exit("gave up")
ways = ask(f"[out:json][timeout:180][maxsize:536870912];way({BBOX})[highway][maxspeed];out geom;")
cams = ask(f"[out:json][timeout:60];(node({BBOX})[highway=speed_camera];node({BBOX})[enforcement~'maxspeed|speed'];);out;")
out = {"bbox": [float(x) for x in BBOX.split(",")], "ways": [], "cams": []}
import re
for e in ways["elements"]:
    t = e.get("tags", {}); m = re.search(r"\d+", t.get("maxspeed", "")); g = e.get("geometry")
    if not m or not g: continue
    out["ways"].append({"s": int(m.group()), "n": t.get("name", ""), "p": [round(v, 5) for pt in g for v in (pt["lat"], pt["lon"])]})
for e in cams["elements"]:
    out["cams"].append([round(e["lat"], 5), round(e["lon"], 5)])
raw = json.dumps(out, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
open("d:/Workspaces/bandmap/data/hanoi_roads.json", "wb").write(raw)   # chép vào android/app/src/main/assets/
print("ways", len(out["ways"]), "cams", len(out["cams"]), "raw", len(raw), "bytes")
