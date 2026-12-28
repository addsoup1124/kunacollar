#!/usr/bin/env python3
"""Build China province batches from a local FSQ China parquet snapshot.

Usage: python build_china_province_batch.py --fsq china_fsq2026.parquet --out out_dir
No network is used after the China parquet exists; packs are written locally.
"""
import argparse, importlib.util, json, os, time, hashlib
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
spec = importlib.util.spec_from_file_location("builder", os.path.join(HERE, "build_offline_pack.py"))
builder = importlib.util.module_from_spec(spec); spec.loader.exec_module(builder)

# Approximate bounding boxes for province-level packs (lon/lat). Overlaps are acceptable:
# the app later chooses the best pack; this first batch deliberately groups by province for speed.
PROVINCES = {
 "beijing": ("北京", (115.4,39.4,117.5,41.1)),
 "tianjin": ("天津", (116.7,38.55,118.1,40.25)),
 "hebei": ("河北", (113.4,36.0,119.9,42.7)),
 "shanxi": ("山西", (110.2,34.5,114.6,40.8)),
 "inner_mongolia": ("内蒙古", (97.3,37.4,126.1,53.4)),
 "liaoning": ("辽宁", (118.8,38.7,125.8,43.5)),
 "jilin": ("吉林", (121.6,40.8,131.3,46.3)),
 "heilongjiang": ("黑龙江", (121.1,43.4,135.1,53.6)),
 "shanghai": ("上海", (120.85,30.67,122.0,31.88)),
 "jiangsu": ("江苏", (116.3,30.7,122.0,35.2)),
 "zhejiang": ("浙江", (118.0,27.0,123.0,31.3)),
 "anhui": ("安徽", (114.8,29.4,119.7,34.7)),
 "fujian": ("福建", (115.8,23.5,120.8,28.4)),
 "jiangxi": ("江西", (113.5,24.4,118.5,30.1)),
 "shandong": ("山东", (114.8,34.3,122.8,38.4)),
 "henan": ("河南", (110.3,31.3,116.7,36.4)),
 "hubei": ("湖北", (108.3,29.0,116.2,33.3)),
 "hunan": ("湖南", (108.7,24.6,114.4,30.2)),
 "guangdong": ("广东", (109.6,20.2,117.4,25.6)),
 "guangxi": ("广西", (104.4,20.8,112.1,26.4)),
 "hainan": ("海南", (108.5,18.1,111.2,20.2)),
 "chongqing": ("重庆", (105.2,28.1,110.2,32.2)),
 "sichuan": ("四川", (97.3,26.0,108.6,34.4)),
 "guizhou": ("贵州", (103.5,24.6,109.6,29.3)),
 "yunnan": ("云南", (97.5,21.1,106.2,29.3)),
 "shaanxi": ("陕西", (105.4,31.7,111.3,39.6)),
 "gansu": ("甘肃", (92.3,32.6,108.8,42.8)),
 "qinghai": ("青海", (89.4,31.6,103.1,39.2)),
 "ningxia": ("宁夏", (104.2,35.2,107.7,39.4)),
 "xinjiang": ("新疆", (73.4,34.3,96.5,49.2)),
 "tibet": ("西藏", (78.4,26.9,99.2,36.5)),
}

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--fsq', required=True)
    ap.add_argument('--out', required=True)
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    manifest = {"schemaVersion":1, "generatedAt":time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()), "packs":[]}
    for key,(name,bbox) in PROVINCES.items():
        t=time.time()
        places = builder.load_fsq(args.fsq, bbox, country='CN')
        if not places:
            print('skip', key, '0 rows', flush=True); continue
        places = builder.dedupe(places)
        pack_id = 'cn_' + key
        out = os.path.join(args.out, pack_id + '.json')
        obj = {
          'schemaVersion':1, 'packId':pack_id, 'bbox':bbox,
          'generatedAt':time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
          'coordinateCrs':'WGS84',
          'attribution':'© OpenStreetMap contributors (ODbL); Foursquare OS Places (Apache-2.0); Overture Places per-source notices where present',
          'sources':[{'id':'foursquare-os-places','license':'Apache-2.0','snapshot':'2026-12-17'},{'id':'overture-places','license':'per-source','snapshot':'where present'}],
          'places':places,
        }
        raw=json.dumps(obj,ensure_ascii=False,separators=(',',':')).encode('utf-8')
        open(out,'wb').write(raw)
        sha=hashlib.sha256(raw).hexdigest()
        manifest['packs'].append({
          'id':pack_id,'name':name,'file':pack_id+'.json','sha256':sha,'sizeBytes':len(raw),'version':1,
          'bbox':list(bbox),'region':'CN-'+key,'sources':['foursquare-os-places@2026-12-17'],'licenses':['Apache-2.0','ODbL'],'minAppVersion':1,
        })
        print('built',key,len(places),len(raw),'bytes',round(time.time()-t,1),'sec',flush=True)
    open(os.path.join(args.out,'manifest.json'),'w',encoding='utf-8').write(json.dumps(manifest,ensure_ascii=False,indent=2))
    print('batch packs',len(manifest['packs']),'totalMB',round(sum(x['sizeBytes'] for x in manifest['packs'])/1048576.0,1),flush=True)

if __name__ == '__main__':
    main()
