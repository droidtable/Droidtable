# SPDX-License-Identifier: GPL-3.0-or-later
"""Decode the final edit state of every available fixture sidecar.

Prints a markdown module coverage table (all IOP modules of the pinned darktable
source) and a JSON feature summary used by docs/test-coverage.md.

usage: python fixture_coverage.py <darktable-src> <Darkdroid-root> [--json out.json]
"""
import base64, binascii, json, os, re, struct, sys, zlib
import xml.etree.ElementTree as ET

DT = '{http://darktable.sf.net/}'
RDF = '{http://www.w3.org/1999/02/22-rdf-syntax-ns#}'
SHAPES = {1: 'circle', 2: 'path', 4: 'group', 8: 'clone', 16: 'gradient', 32: 'ellipse',
          64: 'brush', 128: 'non-clone', 256: 'object'}
RETOUCH = {1: 'clone', 2: 'heal', 3: 'blur', 4: 'fill'}
RETOUCH_FORM_SIZE, RETOUCH_FORMS = 44, 300  # dt_iop_retouch_params_t v3 (darktable 5.6.2)


def decode(blob):
    return zlib.decompress(base64.b64decode(blob[4:])) if blob.startswith('gz') else binascii.unhexlify(blob)


def modules(src):
    """(operation, UI name, deprecated) for every add_iop entry."""
    out = []
    cmake = open(os.path.join(src, 'iop', 'CMakeLists.txt'), encoding='utf-8').read()
    for op, source in re.findall(r'^\s*add_iop\((\w+) "([^"]+)"', cmake, re.M):
        text = open(os.path.join(src, 'iop', source), encoding='utf-8', errors='replace').read()
        m = re.search(r'name\(\)\s*\{\s*return\s+(?:C_\("[^"]*",\s*|_\()"([^"]+)"', text)
        out.append((op, m.group(1) if m else op, 'IOP_FLAGS_DEPRECATED' in text))
    return sorted(set(out))


def analyse(path):
    d = ET.parse(path).getroot().find('.//' + RDF + 'Description')
    end = int(d.get(DT + 'history_end'))
    final = {}
    for item in d.findall('./' + DT + 'history/' + RDF + 'Seq/' + RDF + 'li')[:end]:
        final[(item.get(DT + 'operation'), int(item.get(DT + 'multi_priority')))] = item
    state = {'active': {}, 'disabled': set(), 'mask_modes': set(), 'blend_modes': set(), 'opacities': set(),
             'combine': set(), 'retouch': set(), 'named_instances': [], 'shapes': set(),
             'order_version': int(d.get(DT + 'iop_order_version'))}
    for (op, priority), item in final.items():
        if item.get(DT + 'enabled') != '1':
            state['disabled'].add(op)
            continue
        state['active'][op] = state['active'].get(op, 0) + 1
        if priority and item.get(DT + 'multi_name'):
            state['named_instances'].append(f"{op}: {item.get(DT + 'multi_name')}")
        mask_mode, _, blend_mode, _, opacity, combine = struct.unpack('<IiIffI', decode(item.get(DT + 'blendop_params'))[:24])
        if mask_mode > 1:
            state['mask_modes'].add(mask_mode)
            state['blend_modes'].add(blend_mode)
            state['opacities'].add(round(opacity, 3))
            state['combine'].add(combine)
        if op == 'retouch':
            params = decode(item.get(DT + 'params'))
            for k in range(RETOUCH_FORMS):
                formid, _, algorithm = struct.unpack('<iii', params[k * RETOUCH_FORM_SIZE:k * RETOUCH_FORM_SIZE + 12])
                if formid:
                    state['retouch'].add(RETOUCH.get(algorithm, str(algorithm)))
    masks = d.findall('./' + DT + 'masks_history/' + RDF + 'Seq/' + RDF + 'li')
    numbers = [int(m.get(DT + 'mask_num')) for m in masks if int(m.get(DT + 'mask_num')) < end]
    if numbers:
        last = max(numbers)
        for m in masks:
            if int(m.get(DT + 'mask_num')) == last:
                kind = int(m.get(DT + 'mask_type'))
                state['shapes'].add('+'.join(v for k, v in SHAPES.items() if kind & k))
    state['disabled'] -= set(state['active'])
    return state


def main():
    src, root = sys.argv[1], sys.argv[2]
    inventory = json.load(open(os.path.join(root, 'compatibility', 'fixtures.json'), encoding='utf-8'))
    local = os.path.join(root, 'compatibility', inventory['localAssetRoot'])
    fixtures = {}
    for case in inventory['cases']:
        if case.get('status') == 'available':
            fixtures[case['id']] = (os.path.basename(case['rawPath']), analyse(os.path.join(local, case['xmpPath'])))
    print('| Module | Operation | Status | RAW files (active instances) | Notes |')
    print('| --- | --- | --- | --- | --- |')
    for op, name, deprecated in modules(src):
        active = [f"{raw} ({s['active'][op]})" if s['active'][op] > 1 else raw
                  for raw, s in fixtures.values() if op in s['active']]
        disabled = [raw for raw, s in fixtures.values() if op in s['disabled']]
        status = '✅ tested' if active else ('◐ disabled only' if disabled else '— not tested')
        notes = []
        if disabled and active:
            notes.append('also disabled in ' + ', '.join(disabled))
        elif disabled:
            notes.append('present but disabled in ' + ', '.join(disabled))
        if deprecated:
            notes.append('deprecated in darktable')
        print(f"| {name} | `{op}` | {status} | {', '.join(active) or '—'} | {'; '.join(notes)} |")
    if '--json' in sys.argv:
        summary = {fid: {k: (sorted(v) if isinstance(v, set) else v) for k, v in s.items()} | {'raw': raw}
                   for fid, (raw, s) in fixtures.items()}
        json.dump(summary, open(sys.argv[sys.argv.index('--json') + 1], 'w', encoding='utf-8'), indent=1)


if __name__ == '__main__':
    main()
