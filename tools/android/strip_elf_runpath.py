"""Remove DT_RUNPATH/DT_RPATH entries from 64-bit little-endian ELF files.

usage: strip_elf_runpath.py [--check] PATH...
PATH may be a file or a directory (all *.so files below it, recursively).
--check only reports files that still have an entry and exits with 1 if any do.

Meson writes build-machine library directories into the RUNPATH of the
Android dependencies, and vcpkg only cleans RUNPATHs on Linux hosts. Android
resolves libraries from the APK's native library directory, so the entries are
dead weight that makes bionic log "unable to normalize". The dynamic array is
compacted in place and padded with DT_NULL, so no offsets or sizes change. The
path string itself stays in .dynstr, unreferenced.
"""
import os
import struct
import sys

PT_DYNAMIC = 2
DT_NULL, DT_RPATH, DT_RUNPATH = 0, 15, 29


def dynamic_ranges(data):
    if data[:4] != b'\x7fELF' or data[4] != 2 or data[5] != 1:
        raise ValueError('not a 64-bit little-endian ELF file')
    phoff, = struct.unpack_from('<Q', data, 0x20)
    phentsize, phnum = struct.unpack_from('<HH', data, 0x36)
    for i in range(phnum):
        base = phoff + i * phentsize
        p_type, = struct.unpack_from('<I', data, base)
        if p_type == PT_DYNAMIC:
            offset, = struct.unpack_from('<Q', data, base + 8)
            filesz, = struct.unpack_from('<Q', data, base + 32)
            yield offset, filesz // 16


def process(path, check):
    data = bytearray(open(path, 'rb').read())
    removed = 0
    for offset, count in dynamic_ranges(data):
        entries = [struct.unpack_from('<qQ', data, offset + 16 * i) for i in range(count)]
        end = next((i for i, (tag, _) in enumerate(entries) if tag == DT_NULL), count)
        kept = [e for e in entries[:end] if e[0] not in (DT_RPATH, DT_RUNPATH)]
        removed += end - len(kept)
        if not check and len(kept) != end:
            kept += [(DT_NULL, 0)] * (count - len(kept))
            for i, (tag, val) in enumerate(kept):
                struct.pack_into('<qQ', data, offset + 16 * i, tag, val)
    if removed and not check:
        with open(path, 'r+b') as f:
            f.write(data)
    return removed


def files(paths):
    for p in paths:
        if os.path.isdir(p):
            for root, _, names in os.walk(p):
                for n in sorted(names):
                    if n.endswith('.so') or '.so.' in n:
                        full = os.path.join(root, n)
                        if not os.path.islink(full):
                            yield full
        else:
            yield p


def main(argv):
    check = '--check' in argv
    paths = [a for a in argv if a != '--check']
    if not paths:
        sys.exit(__doc__)
    found = 0
    for f in files(paths):
        n = process(f, check)
        if n:
            found += 1
            print(('has RUNPATH: ' if check else 'stripped: ') + f)
    print(f'{found} file(s) ' + ('with RUNPATH' if check else 'stripped'))
    return 1 if check and found else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
