import sys, re, os, collections
# usage: autoguard.py build.log srcroot  -> guards GUI-only helpers in iop/*.c|cc based on compile errors,
# prints a manual-review list for anything touching module API functions or file scope.
API = set('''process process_cl process_tiling process_tiling_cl commit_params init cleanup init_pipe cleanup_pipe
reload_defaults change_image modify_roi_in modify_roi_out legacy_params distort_transform distort_backtransform
distort_mask init_presets init_global cleanup_global tiling_callback input_format output_format default_colorspace
input_colorspace output_colorspace blend_colorspace name aliases description flags default_group operation_tags
operation_tags_filter masks_selection_changed deprecated_msg introspection_init'''.split())
G = '#ifndef DARKTABLE_ENGINE_ONLY'
log, root = sys.argv[1], sys.argv[2]
errs = collections.defaultdict(list)
pat = re.compile(r'/src/(iop/[\w/]+\.(?:c|cc)):(\d+):\d+: (?:fatal )?error: (.*)$')
raw = open(log, 'rb').read()
enc = 'utf-16' if raw[:2] in (b'\xff\xfe', b'\xfe\xff') else 'utf-8'
for line in raw.decode(enc, errors='replace').splitlines():
    m = pat.search(line)
    if m: errs[m.group(1)].append((int(m.group(2)), m.group(3).strip()))

def functions(L):
    fs = []
    i = 0
    while i < len(L):
        l = L[i]
        if l and re.match(r'[A-Za-z_]', l) and '(' in l and not l.rstrip().endswith(';') \
           and not re.match(r'(typedef|struct|enum|union|#|static const|const \w+ \w+\[)', l):
            k = i
            while k < len(L) and '{' not in L[k] and not L[k].rstrip().endswith(';'):
                k += 1
            if k < len(L) and '{' in L[k] and not L[k].rstrip().endswith(';'):
                e = k
                while e < len(L) and L[e] != '}':
                    e += 1
                pre = l.split('(')[0].split()
                nm = re.sub(r'^\W+', '', pre[-1]) if pre else ''
                s = i
                if i > 0 and re.match(r'^(static|void|int|float|double|gboolean|const|inline|__|GSList|GtkWidget|gchar|char|size_t|uint|dt_)\S*(\s+\S+)*\s*\**$', L[i-1]) and not L[i-1].rstrip().endswith((';', '}', ')')):
                    s = i - 1
                fs.append((s, e, nm))
                i = e + 1
                continue
        i += 1
    return fs

manual = []
total = 0
for rel, el in sorted(errs.items()):
    p = os.path.join(root, rel)
    L = open(p, newline='', encoding='utf-8').read().split('\n')
    fs = functions(L)
    def enclosing(n):
        for s, e, nm in fs:
            if s <= n - 1 <= e: return (s, e, nm)
        return None
    ranges = {}
    for n, msg in el:
        m = re.match(r"'(\w+)' declared 'static' but never defined", msg)
        if m:
            k = n - 1
            while k < len(L) - 1 and not L[k].rstrip().endswith(';'): k += 1
            ranges[(n - 1, k)] = 'decl ' + m.group(1); continue
        m = re.match(r"'(\w+)' defined but not used", msg)
        if m:
            f = [x for x in fs if x[2] == m.group(1)]
            if len(f) == 1: ranges[(f[0][0], f[0][1])] = f[0][2]
            else: manual.append(f'{rel}:{n}: {msg}')
            continue
        if msg.startswith('unused variable') or 'set but not used' in msg:
            manual.append(f'{rel}:{n}: {msg}'); continue
        f = enclosing(n)
        if f is None or f[2] in API or not re.fullmatch(r'[a-z_]\w*', f[2]) or L[f[0]].rstrip().endswith('\\'):
            manual.append(f'{rel}:{n}: [{f[2] if f else "file-scope"}] {msg}')
        else:
            ranges[(f[0], f[1])] = f[2]
    # drop ranges already guarded, and nested ranges
    keep = []
    for (s, e), nm in ranges.items():
        if s > 0 and L[s - 1] == G: continue
        if any(s2 <= s and e <= e2 and (s2, e2) != (s, e) for (s2, e2) in ranges): continue
        keep.append((s, e, nm))
    for s, e, nm in sorted(keep, reverse=True):
        L.insert(e + 1, '#endif')
        L.insert(s, G)
    if keep:
        open(p, 'w', newline='', encoding='utf-8').write('\n'.join(L))
        total += len(keep)
        print(f'{rel}: guarded {", ".join(sorted(set(k[2] for k in keep)))}')
print(f'== guarded {total} ranges; manual items: {len(manual)}')
with open(os.path.join(os.path.dirname(log), 'autoguard-manual.txt'), 'w', encoding='utf-8') as fh:
    fh.write('\n'.join(manual))
