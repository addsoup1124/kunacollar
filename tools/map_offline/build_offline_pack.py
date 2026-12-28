#!/usr/bin/env python3
"""Build an offline POI pack from public Overture + Foursquare OS Places snapshots.

No API key is needed. Run on a workstation; the app only consumes the resulting
local JSON later. This script does not call commercial map APIs and does not
change the app's map network consent.

Examples:
  python build_offline_pack.py --name wenzhou_city \
    --bbox 120.62,27.97,120.74,28.03 \
    --overture-geojson places_wenzhou.geojson \
    --fsq-parquet https://huggingface.co/datasets/do-me/foursquare_places_100M/resolve/main/foursquare_places.parquet \
    --out wenzhou_city_pack.json

Requires Python 3.9+; DuckDB (pip install duckdb) only when reading FSQ parquet.
"""
import argparse, json, math, os, re, sys, time
from collections import Counter

FSQ_DEFAULT = "https://huggingface.co/datasets/do-me/foursquare_places_100M/resolve/main/foursquare_places.parquet"

def haversine_m(lat1, lon1, lat2, lon2):
    r = 6371000.0
    dlat = math.radians(lat2 - lat1); dlon = math.radians(lon2 - lon1)
    a = math.sin(dlat / 2) ** 2 + math.cos(math.radians(lat1)) * math.cos(math.radians(lat2)) * math.sin(dlon / 2) ** 2
    return r * 2 * math.atan2(math.sqrt(a), math.sqrt(1 - a))

def norm_name(s):
    if not s: return ""
    return re.sub(r"[\s\-_()（）【】\[\]·.,，。'\"&]+", "", s.lower())

def map_text(s):
    s = (s or "").lower()
    if any(k in s for k in ("coffee", "cafe", "café", "tea house", "tea room")): return "food.cafe"
    if "fast food" in s: return "food.fast_food"
    if any(k in s for k in ("restaurant", "dining and drinking > restaurant", "noodle", "hotpot", "snack place", "dim sum", "bbq", "seafood restaurant", "japanese restaurant", "chinese restaurant")): return "food.restaurant"
    if any(k in s for k in ("bar", "pub", "beer garden", "nightclub", "karaoke")): return "food.bar"
    if any(k in s for k in ("pharmacy", "chemist")): return "shopping.pharmacy"
    if "convenience" in s: return "shopping.convenience"
    if any(k in s for k in ("supermarket", "grocery")): return "shopping.supermarket"
    if "department store" in s: return "shopping.department_store"
    if "mall" in s: return "shopping.mall"
    if any(k in s for k in ("bakery", "cake shop")): return "shopping.bakery"
    if any(k in s for k in ("cosmetic", "beauty", "cosmetics")): return "shopping.beauty"
    if any(k in s for k in ("hair salon", "hairdresser", "barber")): return "shopping.hairdresser"
    if any(k in s for k in ("hotel", "lodging", "hostel", "guest house", "inn")): return "tourism.hotel"
    if any(k in s for k in ("museum", "gallery")): return "tourism.museum"
    if any(k in s for k in ("attraction", "tourist attraction", "landmark", "scenic spot")): return "tourism.attraction"
    if any(k in s for k in ("hospital", "medical center", "clinic")): return "public.hospital"
    if "kindergarten" in s: return "public.kindergarten"
    if "university" in s or "college" in s: return "public.university"
    if "school" in s: return "public.school"
    if any(k in s for k in ("library",)): return "public.library"
    if any(k in s for k in ("toilet", "restroom")): return "public.toilets"
    if any(k in s for k in ("community centre", "community center", "cultural center", "housing development")): return "public.community_centre"
    if any(k in s for k in ("parking",)): return "transport.parking"
    if any(k in s for k in ("metro", "rail station", "train station", "subway")): return "transport.train_station"
    if any(k in s for k in ("bus stop", "bus station")): return "transport.bus_stop"
    if any(k in s for k in ("park", "garden", "playground", "fitness")): return "public.park"
    if any(k in s for k in ("repair", "automotive", "bank", "office", "finance", "service")): return "office.other"
    if any(k in s for k in ("retail", "store", "shop", "boutique", "market", "furniture", "electronics", "clothing", "jewelry")): return "shopping.other"
    return "poi.other"

def is_noise_place(raw_cats):
    joined = " ".join(raw_cats).lower()
    return any(k in joined for k in ("states and municipalities", " > town", " > farm", "surf spot"))

def inside(lat, lon, bbox):
    xmin, ymin, xmax, ymax = bbox
    return xmin <= lon <= xmax and ymin <= lat <= ymax

def load_overture(path, bbox):
    if not path or not os.path.isfile(path): return []
    fc = json.load(open(path, encoding="utf-8"))
    out = []
    for f in fc.get("features", []):
        g = f.get("geometry") or {}
        if g.get("type") != "Point": continue
        lon, lat = g["coordinates"][0], g["coordinates"][1]
        if not inside(lat, lon, bbox): continue
        p = f.get("properties") or {}
        names = p.get("names") or {}
        name = names.get("primary") if isinstance(names, dict) else None
        if not name: continue
        tax = p.get("taxonomy") or {}
        basic = p.get("basic_category") or ""
        hierarchy = tax.get("hierarchy") if isinstance(tax, dict) else []
        raw_cats = [" > ".join(hierarchy)] if hierarchy else ([basic] if basic else [])
        if is_noise_place(raw_cats): continue
        cat = "poi.other"
        for item in raw_cats + [basic]:
            c = map_text(item)
            if c != "poi.other": cat = c; break
        addr = None
        adds = p.get("addresses") or []
        if isinstance(adds, list) and adds:
            a = adds[0] or {}
            addr = a.get("freeform") or " ".join(x for x in [a.get("locality"), a.get("postcode")] if x) or None
        srcs = p.get("sources") or []
        src0 = srcs[0] if isinstance(srcs, list) and srcs else {}
        brand = p.get("brand") or {}
        brand_name = (brand.get("names") or {}).get("primary") if isinstance(brand, dict) else None
        out.append({
            "id": "overture:" + str(f.get("id") or (p.get("id") or "")),
            "source": "overture", "sourceId": f.get("id"),
            "name": name, "brand": brand_name, "lat": lat, "lon": lon,
            "categories": [cat], "rawCategories": raw_cats,
            "address": addr, "locality": (adds[0] or {}).get("locality") if isinstance(adds, list) and adds else None,
            "tel": None, "website": None,
            "snapshot": src0.get("version") or src0.get("update_time"),
            "license": src0.get("license") or "see Overture per-source notices",
            "updatedAt": src0.get("update_time"),
        })
    return out

def load_fsq(parquet, bbox, country=None):
    if not parquet: return []
    try:
        import duckdb
    except Exception as e:
        raise SystemExit("duckdb is required for --fsq-parquet: " + str(e))
    xmin, ymin, xmax, ymax = bbox
    con = duckdb.connect()
    if str(parquet).startswith("http"):
        con.execute("INSTALL httpfs; LOAD httpfs;")
    q = f"""SELECT fsq_place_id, name, latitude, longitude, address, locality,
            fsq_category_labels, tel, website, date_refreshed, date_closed
            FROM read_parquet(?) WHERE latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ?
            AND name IS NOT NULL"""
    params = [parquet, ymin, ymax, xmin, xmax]
    if country:
        q += " AND country = ?"
        params.append(country)
    rows = con.execute(q, params).fetchall()
    out = []
    for r in rows:
        fsq_id, name, lat, lon, addr, locality, labels, tel, website, refreshed, closed = r
        labels = list(labels or [])
        if is_noise_place(labels): continue
        if not inside(float(lat), float(lon), bbox): continue
        cat = "poi.other"
        for lab in labels:
            c = map_text(lab)
            if c != "poi.other": cat = c; break
        out.append({
            "id": "fsq:" + str(fsq_id), "source": "foursquare-os-places", "sourceId": fsq_id,
            "name": name, "brand": None, "lat": float(lat), "lon": float(lon),
            "categories": [cat], "rawCategories": labels,
            "address": addr, "locality": locality, "tel": tel, "website": website,
            "snapshot": "2024-11-19", "license": "Apache-2.0",
            "updatedAt": refreshed, "closedAt": closed,
        })
    return out

def dedupe(places):
    """Name-indexed dedupe (O(n) for common case; no full O(n^2) scan)."""
    out = []
    by_name = {}
    for p in places:
        key = norm_name(p.get("name"))
        dup = False
        if key:
            for idx in by_name.get(key, []):
                q = out[idx]
                if haversine_m(p["lat"], p["lon"], q["lat"], q["lon"]) <= 35.0:
                    # Prefer Overture (newer snapshot) if the same place appears in both sources.
                    if q["source"] != "overture" and p["source"] == "overture":
                        out[idx] = p
                    dup = True
                    break
        if not dup:
            if key:
                by_name.setdefault(key, []).append(len(out))
                if p["source"] != "overture":
                    pass
            out.append(p)
    return out

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--name", required=True)
    ap.add_argument("--bbox", required=True, help="xmin,ymin,xmax,ymax (lon/lat)")
    ap.add_argument("--overture-geojson")
    ap.add_argument("--fsq-parquet", default=FSQ_DEFAULT)
    ap.add_argument("--out", required=True)
    ap.add_argument("--report")
    ap.add_argument("--country", default=None, help="optional ISO country filter, e.g. CN")
    args = ap.parse_args()
    bbox = [float(x) for x in args.bbox.split(",")]
    if len(bbox) != 4: raise SystemExit("bbox must be xmin,ymin,xmax,ymax")
    places = []
    places += load_overture(args.overture_geojson, bbox)
    overture_n = len(places)
    try:
        fsq = load_fsq(args.fsq_parquet, bbox, country=args.country)
    except SystemExit: raise
    except Exception as e:
        print("FSQ load failed:", repr(e), file=sys.stderr); fsq = []
    fsq_n = len(fsq)
    places += fsq
    merged = dedupe(places)
    cat_counts = Counter(c for p in merged for c in p.get("categories", []))
    src_counts = Counter(p["source"] for p in merged)
    pack = {
        "schemaVersion": 1, "packId": args.name, "bbox": bbox,
        "generatedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "coordinateCrs": "WGS84",
        "attribution": "© OpenStreetMap contributors (ODbL); Foursquare OS Places (Apache-2.0); Overture Places (per-source licenses)",
        "sources": [
            {"id": "overture", "license": "per-source: see feature sources; Foursquare-sourced Apache-2.0, others CDLA Permissive-2.0", "snapshot": "current Overture release at build time"},
            {"id": "foursquare-os-places", "license": "Apache-2.0", "snapshot": "2024-11-19 (HF mirror do-me/foursquare_places_100M)"},
        ],
        "places": merged,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    json.dump(pack, open(args.out, "w", encoding="utf-8"), ensure_ascii=False, indent=1)
    report = {"pack": args.name, "bbox": bbox, "overture_input": overture_n, "fsq_input": fsq_n,
              "merged": len(merged), "sources": dict(src_counts), "categories": dict(cat_counts),
              "size_bytes": os.path.getsize(args.out)}
    print(json.dumps(report, ensure_ascii=False, indent=2))
    if args.report:
        json.dump(report, open(args.report, "w", encoding="utf-8"), ensure_ascii=False, indent=2)

if __name__ == "__main__":
    main()
