#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Helpers for tools/Test-HostFilmic.ps1.

  gray PNG          prints OK when the 16-bit RGB PNG is gray (R = G = B) and not uniform (filmic's highlight mask)
  mean PNG          prints the mean of the first channel in [0, 1] (the mask's coverage)
  params XMP OP     prints the hex params of OP's last history item in the sidecar (gz-blobs decoded)
"""
import base64
import re
import struct
import sys
import zlib


def png_rows(path):
    data = open(path, 'rb').read()
    i, idat, width, height, depth, ctype = 8, b'', 0, 0, 0, 0
    while i < len(data):
        n = struct.unpack('>I', data[i:i + 4])[0]
        kind, chunk = data[i + 4:i + 8], data[i + 8:i + 8 + n]
        if kind == b'IHDR':
            width, height, depth, ctype = struct.unpack('>IIBB', chunk[:10])
        elif kind == b'IDAT':
            idat += chunk
        i += 12 + n
    channels = {2: 3, 6: 4}[ctype]
    bpp = channels * depth // 8
    stride = width * bpp
    raw = zlib.decompress(idat)
    prev = bytearray(stride)
    rows = []
    for y in range(height):
        f = raw[y * (stride + 1)]
        line = bytearray(raw[y * (stride + 1) + 1:(y + 1) * (stride + 1)])
        for x in range(stride):
            a = line[x - bpp] if x >= bpp else 0
            b = prev[x]
            c = prev[x - bpp] if x >= bpp else 0
            if f == 1:
                line[x] = (line[x] + a) & 255
            elif f == 2:
                line[x] = (line[x] + b) & 255
            elif f == 3:
                line[x] = (line[x] + (a + b) // 2) & 255
            elif f == 4:
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                line[x] = (line[x] + (a if pa <= pb and pa <= pc else (b if pb <= pc else c))) & 255
        prev = line
        rows.append(bytes(line))
    return rows, bpp, depth // 8


def gray(path):
    rows, bpp, size = png_rows(path)
    for row in rows[::5]:
        for k in range(0, len(row), bpp * 7):
            r, g, b = row[k:k + size], row[k + size:k + 2 * size], row[k + 2 * size:k + 3 * size]
            if not (r == g == b):
                return 'BAD'
    return 'OK' if len(set(rows)) > 1 else 'UNIFORM'


def mean(path):
    rows, bpp, size = png_rows(path)
    total, count = 0, 0
    for row in rows:
        for k in range(0, len(row), bpp):
            total += int.from_bytes(row[k:k + size], 'big')
            count += 1
    return '%.6f' % (total / count / (256 ** size - 1))


def params(path, op):
    text = open(path, encoding='utf-8').read()
    found = ''
    for item in re.finditer(r'<rdf:li\b([^>]*)/?>', text, re.S):
        attrs = item.group(1)
        if re.search(r'darktable:operation="%s"' % re.escape(op), attrs):
            m = re.search(r'darktable:params="([^"]+)"', attrs)
            if m:
                found = m.group(1)
    if found.startswith('gz'):
        found = zlib.decompress(base64.b64decode(found[4:])).hex()
    return found


if __name__ == '__main__':
    if sys.argv[1] == 'gray':
        print(gray(sys.argv[2]))
    elif sys.argv[1] == 'mean':
        print(mean(sys.argv[2]))
    elif sys.argv[1] == 'params':
        print(params(sys.argv[2], sys.argv[3]))
    else:
        sys.exit('unknown command')
