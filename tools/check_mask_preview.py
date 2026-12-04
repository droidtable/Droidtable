#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks a mask-preview PNG (dd_host_render_mask output, RGB48) for the host proof.

Decodes the PNG with the stdlib only (darktable writes 8-bit or 16-bit RGB PNGs) and reports
statistics of the red channel (a plain mask render is the mask as gray, 1 where the mask is 1): the fraction of
pixels that are clearly 0, clearly 1, and strictly between (a parametric blendif ramp). Exit 1 when the checks
fail.

usage: check_mask_preview.py PNG [--expect-area MIN MAX] [--expect-ramp MIN]
"""
import struct
import sys
import zlib


def decode_png_rgb(path):
    with open(path, "rb") as f:
        data = f.read()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError("not a PNG")
    pos = 8
    width = height = bitdepth = colortype = None
    idat = b""
    while pos < len(data):
        (length,) = struct.unpack(">I", data[pos:pos + 4])
        ctype = data[pos + 4:pos + 8]
        chunk = data[pos + 8:pos + 8 + length]
        if ctype == b"IHDR":
            width, height, bitdepth, colortype = struct.unpack(">IIBB", chunk[:10])
        elif ctype == b"IDAT":
            idat += chunk
        elif ctype == b"IEND":
            break
        pos += 12 + length
    if colortype != 2 or bitdepth not in (8, 16):
        raise ValueError(f"expected RGB PNG, got color type {colortype}, depth {bitdepth}")
    bpp = 6 if bitdepth == 16 else 3
    raw = zlib.decompress(idat)
    stride = width * bpp
    out = bytearray()
    prev = bytearray(stride)
    p = 0
    for _y in range(height):
        f = raw[p]
        p += 1
        line = bytearray(raw[p:p + stride])
        p += stride
        if f == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 0xFF
        elif f == 2:
            for i in range(stride):
                line[i] = (line[i] + prev[i]) & 0xFF
        elif f == 3:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((a + prev[i]) >> 1)) & 0xFF
        elif f == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = prev[i]
                c = prev[i - bpp] if i >= bpp else 0
                pa, pb, pc = abs(b - c), abs(a - c), abs(a + b - 2 * c)
                pr = a if (pa <= pb and pa <= pc) else (b if pb <= pc else c)
                line[i] = (line[i] + pr) & 0xFF
        out += line
        prev = line
    # red channel, normalized to 0..1
    vals = []
    for k in range(width * height):
        if bitdepth == 16:
            vals.append(struct.unpack(">H", out[6 * k:6 * k + 2])[0] / 65535.0)
        else:
            vals.append(out[3 * k] / 255.0)
    return width, height, vals


def main():
    path = sys.argv[1]
    area = (0.0, 1.0)
    ramp = 0.0
    compare = None
    same_size = None
    args = sys.argv[2:]
    for i, a in enumerate(args):
        if a == "--expect-area":
            area = (float(args[i + 1]), float(args[i + 2]))
        elif a == "--expect-ramp":
            ramp = float(args[i + 1])
        elif a == "--compare":
            compare = args[i + 1]
        elif a == "--same-size-as":
            same_size = args[i + 1]
    if same_size is not None:
        w1, h1, _ = decode_png_rgb(path)
        w2, h2, _ = decode_png_rgb(same_size)
        print(f"size {path}: {w1}x{h1} vs {same_size}: {w2}x{h2} -> {'same' if (w1, h1) == (w2, h2) else 'DIFFER'}")
        sys.exit(0 if (w1, h1) == (w2, h2) else 1)
    if compare is not None:
        w1, h1, v1 = decode_png_rgb(path)
        w2, h2, v2 = decode_png_rgb(compare)
        same = (w1, h1) == (w2, h2) and v1 == v2
        print(f"compare {path} vs {compare}: {'identical' if same else 'DIFFER'}")
        sys.exit(0 if same else 1)
    w, h, vals = decode_png_rgb(path)
    n = len(vals)
    zero = sum(1 for v in vals if v < 0.02)
    one = sum(1 for v in vals if v > 0.98)
    mid = n - zero - one
    frac_one = one / n
    frac_mid = mid / n
    centroid_x = sum((k % w) * v for k, v in enumerate(vals)) / max(sum(vals), 1e-9) / w
    centroid_y = sum((k // w) * v for k, v in enumerate(vals)) / max(sum(vals), 1e-9) / h
    print(f"{path}: {w}x{h} mask>0.98={frac_one:.4f} 0<mask<0.98={frac_mid:.4f} "
          f"centroid=({centroid_x:.3f},{centroid_y:.3f})")
    ok = True
    if not (area[0] <= frac_one <= area[1]):
        print(f"FAIL: mask area fraction {frac_one:.4f} outside [{area[0]}, {area[1]}]")
        ok = False
    if frac_mid < ramp:
        print(f"FAIL: parametric ramp fraction {frac_mid:.4f} < {ramp}")
        ok = False
    if frac_one <= 0.0 and frac_mid <= 0.0:
        print("FAIL: the mask is empty")
        ok = False
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
