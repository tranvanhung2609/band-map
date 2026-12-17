# -*- coding: utf-8 -*-
"""Tạo kiểu bản đồ tối cho điện thoại từ kiểu VersaTiles colorful-dark:
đổi màu nền/đất/nước/đường, đường dày hơn và có viền tối, nhãn trắng viền đen.
Chạy: python -X utf8 data/make_style.py  → android/app/src/main/assets/map-dark.json"""
import json, re, sys, urllib.request, pathlib
SRC = 'https://tiles.versatiles.org/assets/styles/colorful-dark/style.json'
OUT = pathlib.Path(__file__).resolve().parents[1] / 'android/app/src/main/assets/map-dark.json'
s = json.loads(urllib.request.urlopen(SRC, timeout=30).read().decode('utf-8'))
BG = '#202020'
GREEN = '#243521'; WATER = '#0d1b2a'; BUILD = '#2b2b2b'; BUILD_OUT = '#353535'
GRAY = '#6a6a6a'; GRAY_OUT = '#161616'          # đường nhỏ / tertiary
SEC = '#7a7a7a'; SEC_OUT = '#161616'           # secondary
PRI = '#b5675f'; PRI_OUT = '#4a2521'           # primary / trunk (hồng gạch)
MOT = '#a98a45'; MOT_OUT = '#4a3a14'           # motorway (vàng nâu)
PATH = '#444444'
def scale_width(w, k):
    if isinstance(w, (int, float)): return w * k
    if isinstance(w, list) and w and w[0] == 'interpolate':
        out = w[:3]; rest = w[3:]
        for i in range(0, len(rest), 2): out += [rest[i], rest[i + 1] * k]
        return out
    return w
for l in s['layers']:
    i = l['id']; t = l['type']; p = l.setdefault('paint', {}); lay = l.get('layout', {})
    if t == 'background': p['background-color'] = BG; continue
    if t == 'fill':
        if i.startswith(('landcover-water', 'water-', 'land-glacier')): p['fill-color'] = WATER if 'water' in i else BG
        elif any(k in i for k in ('forest', 'grass', 'park', 'garden', 'vegetation', 'wetland', 'leisure')): p['fill-color'] = GREEN
        elif i == 'building': p['fill-color'] = BUILD
        elif i == 'building:outline': p['fill-color'] = BUILD_OUT
        elif i.startswith('site-'): p['fill-color'] = '#262626'
        elif i.startswith(('land', 'bridge', 'water-dam-area', 'water-pier-area', 'airport-area')): p['fill-color'] = BG if 'airport' not in i else '#2a2a2a'
        elif 'pedestrian-zone' in i: p['fill-color'] = '#2e2e2e'
        p.pop('fill-outline-color', None); continue
    if t == 'line':
        if i.startswith('water-'): p['line-color'] = WATER; continue
        if i.startswith('boundary'): continue
        if 'transport' in i or 'aerialway' in i or 'ferry' in i: continue
        is_out = i.endswith(':outline') or i.endswith(':bridge')
        core = re.sub(r'^(tunnel-|bridge-)', '', i).replace(':outline', '').replace(':bridge', '')
        if core.startswith('way-'): p['line-color'] = PATH; continue
        if core.startswith('airport'): continue
        kind = core.replace('street-', '')
        if kind.startswith(('motorway',)): c, o = MOT, MOT_OUT
        elif kind.startswith(('primary', 'trunk', 'arterial')): c, o = PRI, PRI_OUT
        elif kind.startswith('secondary'): c, o = SEC, SEC_OUT
        else: c, o = GRAY, GRAY_OUT
        p['line-color'] = o if is_out else c
        if 'line-width' in p: p['line-width'] = scale_width(p['line-width'], 1.35)
        p.pop('line-dasharray', None) if kind.startswith(('service', 'track')) else None
        if i.startswith('tunnel-'): p['line-opacity'] = 0.5
        continue
    if t == 'symbol':
        if l.get('source-layer') == 'street_labels' or i.startswith('label-place'):
            p['text-color'] = '#ffffff'; p['text-halo-color'] = '#000000'; p['text-halo-width'] = 1.6; p['text-halo-blur'] = 0.6
            if l.get('source-layer') == 'street_labels': lay['text-size'] = ['interpolate', ['linear'], ['zoom'], 13, 11, 16, 13, 19, 16]
        if l.get('source-layer') == 'pois':
            p['icon-color'] = '#d8d8d8'; p['text-color'] = '#d8d8d8'; p['icon-opacity'] = ['interpolate', ['linear'], ['zoom'], 15, 0, 16, 0.9]
            p['text-opacity'] = ['interpolate', ['linear'], ['zoom'], 17, 0, 17.5, 0.9]
s['name'] = 'bandmap-dark'
OUT.write_text(json.dumps(s, ensure_ascii=False, separators=(',', ':')), encoding='utf-8')
print('ok', OUT, OUT.stat().st_size, 'B')
