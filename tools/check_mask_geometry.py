# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks one dd_host_mask_geometry dump (Roadmap_mask.md M3) against independent oracles.

  check_mask_geometry.py GEOMETRY_TXT --xmp SIDECAR --raw RAW [--crop cx,cy,cw,ch]
                         [--circle cx,cy,r | --path JSON | --brush JSON] [--before PNG --after PNG]

GEOMETRY_TXT is the probe's mask-geometry.txt: the grid size, then 4 + 4*grid*grid floats (input width,
input height, preview width, preview height, the forward grid input->preview, the backward grid
preview->input; see droidtable_host.h).

Checks (each prints PASS/FAIL, the exit code is non-zero on any FAIL):
  roundTrip   backward then forward bilinear interpolation returns preview points within 2e-3.
  golden      only when the sidecar's history has no other geometric module on (lens, ashift, clipping,
              liquify, enlarge canvas, framing, crop unless --crop): every forward node equals the
              analytic map rawprepare border crop -> orientation (flip) -> --crop box, computed from the
              sidecar's rawprepare params and the RAW's EXIF orientation; the preview size equals the
              cropped sensor size.
  circle      at least 97 % of the pixels a circle mask (input fractions, darktable's radius *
              MIN(iwidth, iheight)) changed between --before and --after lie inside the outline the grid
              predicts (or within 1.5 % of the preview size of it), and at least half of the outline's
              pixels changed (highlights may clip). Also prints the same numbers for the pre-fix Kotlin
              mapping (orientation only, radius per axis), for the record.
  path        the same check for a drawn path (Roadmap_mask.md M3b): JSON is the path's points
              [[cx, cy, c1x, c1y, c2x, c2y, bx, by, state], ...] in input fractions; the outline is the
              closed cubic Bezier through them (path.c), mapped point by point through the grid.
  brush       the same for one brush stroke: JSON [[cx, cy, c1x, c1y, c2x, c2y, bx, by, density, hardness,
              state], ...]; the outline is the open Bezier widened by each node's border * MIN(iwidth,
              iheight) on both sides (eased by path.c's smoothstep) with round caps (brush.c).
"""

import argparse
import json
import math
import re
import struct
import sys
import zlib
from pathlib import Path


def read_geometry(path):
    values = [float(line) for line in Path(path).read_text().split()]
    grid = int(values[0])
    data = values[1:]
    if len(data) != 4 + 4 * grid * grid:
        raise ValueError(f"expected {4 + 4 * grid * grid} floats, got {len(data)}")
    n = grid * grid
    forward = [(data[4 + 2 * k], data[5 + 2 * k]) for k in range(n)]
    backward = [(data[4 + 2 * n + 2 * k], data[5 + 2 * n + 2 * k]) for k in range(n)]
    return grid, data[0], data[1], data[2], data[3], forward, backward


def bilinear(grid, nodes, u, v):
    """Bilinear interpolation on the lattice over 0..1, linear extrapolation outside (as the app does)."""
    def cell(t):
        s = t * (grid - 1)
        i = min(max(int(math.floor(s)), 0), grid - 2)
        return i, s - i
    i, fx = cell(u)
    j, fy = cell(v)
    a, b = nodes[j * grid + i], nodes[j * grid + i + 1]
    c, d = nodes[(j + 1) * grid + i], nodes[(j + 1) * grid + i + 1]
    x = (a[0] * (1 - fx) + b[0] * fx) * (1 - fy) + (c[0] * (1 - fx) + d[0] * fx) * fy
    y = (a[1] * (1 - fx) + b[1] * fx) * (1 - fy) + (c[1] * (1 - fx) + d[1] * fx) * fy
    return x, y


# ---- sidecar and RAW facts --------------------------------------------------------------------

DT = "http://darktable.sf.net/"


def effective_history(xmp_text):
    """(operation, multi_priority) -> (enabled, params hex) at history_end."""
    end = int(re.search(r'darktable:history_end="(\d+)"', xmp_text).group(1))
    state = {}
    for item in re.finditer(r"<rdf:li\b([^>]*?)/?>", xmp_text, re.S):
        attrs = dict(re.findall(r'darktable:(\w+)="([^"]*)"', item.group(1)))
        if "operation" not in attrs or "num" not in attrs:
            continue
        if int(attrs["num"]) >= end:
            continue
        key = (attrs["operation"], int(attrs.get("multi_priority", "0")))
        state[key] = (attrs.get("enabled") == "1", attrs.get("params", ""))
    return state


def rawprepare_crop(history):
    entry = history.get(("rawprepare", 0))
    if not entry or not entry[0]:
        return 0, 0, 0, 0
    blob = bytes.fromhex(entry[1])
    return struct.unpack_from("<4i", blob, 0)


def exif_orientation(raw_path):
    """EXIF Orientation (tag 0x0112) from a TIFF-based RAW's IFD0; 1 when absent."""
    data = Path(raw_path).read_bytes()[:65536]
    endian = "<" if data[:2] == b"II" else ">"
    offset = struct.unpack_from(endian + "I", data, 4)[0]
    count = struct.unpack_from(endian + "H", data, offset)[0]
    for k in range(count):
        tag, kind, _n, value = struct.unpack_from(endian + "HHI4s", data, offset + 2 + 12 * k)
        if tag == 0x0112:
            return struct.unpack_from(endian + "H", value, 0)[0]
    return 1


FLIP_Y, FLIP_X, SWAP_XY = 1, 2, 4
EXIF_FLAGS = {1: 0, 2: FLIP_X, 3: FLIP_Y | FLIP_X, 4: FLIP_Y, 5: SWAP_XY, 6: FLIP_Y | SWAP_XY,
              7: FLIP_Y | FLIP_X | SWAP_XY, 8: FLIP_X | SWAP_XY}


def orientation_flags(history, raw_path):
    entry = history.get(("flip", 0))
    if entry and entry[0]:
        value = struct.unpack_from("<i", bytes.fromhex(entry[1]), 0)[0]
        if value >= 0:
            return value
    return EXIF_FLAGS.get(exif_orientation(raw_path), 0)


def map_flip(x, y, o):
    """flip.c distort_transform on fractions: flips first, then the transpose."""
    if o & FLIP_X:
        x = 1 - x
    if o & FLIP_Y:
        y = 1 - y
    return (y, x) if o & SWAP_XY else (x, y)


GEOMETRIC = {"lens", "ashift", "clipping", "liquify", "enlargecanvas", "borders", "crop", "rotatepixels",
             "scalepixels"}


# ---- PNG ------------------------------------------------------------------------------------------

def read_png(path):
    """Width, height and a flat list of per-pixel luminance-ish sums (R+G+B), 8 or 16 bit RGB/RGBA."""
    blob = Path(path).read_bytes()
    if blob[:8] != b"\x89PNG\r\n\x1a\n":
        raise ValueError(f"{path} is not a PNG")
    pos, idat = 8, bytearray()
    width = height = depth = color = None
    while pos < len(blob):
        length, kind = struct.unpack_from(">I4s", blob, pos)
        chunk = blob[pos + 8:pos + 8 + length]
        if kind == b"IHDR":
            width, height, depth, color = struct.unpack_from(">IIBB", chunk, 0)
        elif kind == b"IDAT":
            idat += chunk
        pos += 12 + length
    channels = {2: 3, 6: 4}[color]
    bpp = channels * depth // 8
    stride = width * bpp
    raw = zlib.decompress(bytes(idat))
    previous = bytearray(stride)
    sums = []
    for row in range(height):
        kind = raw[row * (stride + 1)]
        line = bytearray(raw[row * (stride + 1) + 1:(row + 1) * (stride + 1)])
        if kind == 1:
            for i in range(bpp, stride):
                line[i] = (line[i] + line[i - bpp]) & 0xFF
        elif kind == 2:
            line = bytearray((a + b) & 0xFF for a, b in zip(line, previous))
        elif kind == 3:
            for i in range(stride):
                left = line[i - bpp] if i >= bpp else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif kind == 4:
            for i in range(stride):
                a = line[i - bpp] if i >= bpp else 0
                b = previous[i]
                c = previous[i - bpp] if i >= bpp else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                line[i] = (line[i] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 0xFF
        previous = line
        if depth == 16:
            values = struct.unpack(f">{width * channels}H", bytes(line))
        else:
            values = tuple(line)
        for x in range(width):
            base = x * channels
            sums.append(values[base] + values[base + 1] + values[base + 2])
    return width, height, sums, (65535 if depth == 16 else 255)


# ---- checks -----------------------------------------------------------------------------------------

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("geometry")
    parser.add_argument("--xmp", required=True)
    parser.add_argument("--raw", required=True)
    parser.add_argument("--crop")
    parser.add_argument("--circle")
    parser.add_argument("--path")
    parser.add_argument("--brush")
    parser.add_argument("--before")
    parser.add_argument("--after")
    args = parser.parse_args()

    grid, iw, ih, pw, ph, forward, backward = read_geometry(args.geometry)
    history = effective_history(Path(args.xmp).read_text(encoding="utf-8"))
    left, top, right, bottom = rawprepare_crop(history)
    orientation = orientation_flags(history, args.raw)
    crop = [float(v) for v in args.crop.split(",")] if args.crop else None
    print(f"grid={grid} input={iw:.0f}x{ih:.0f} preview={pw:.0f}x{ph:.0f} rawprepare=({left},{top},{right},{bottom}) "
          f"orientation={orientation}")
    failed = False

    def verdict(name, ok, detail):
        nonlocal failed
        failed |= not ok
        print(f"{name}: {'PASS' if ok else 'FAIL'} {detail}")

    worst = 0.0
    for j in range(21):
        for i in range(21):
            p = (0.02 + 0.96 * i / 20, 0.02 + 0.96 * j / 20)
            q = bilinear(grid, backward, *p)
            r = bilinear(grid, forward, *q)
            worst = max(worst, abs(r[0] - p[0]), abs(r[1] - p[1]))
    verdict("roundTrip", worst < 2e-3, f"max error {worst:.2e}")

    others = sorted(op for (op, _), (on, _) in history.items() if on and op in GEOMETRIC and not (op == "crop" and crop))
    if others:
        print(f"golden: SKIP (geometric modules on: {', '.join(others)})")
    else:
        sw, sh = iw - left - right, ih - top - bottom
        dims = (sh, sw) if orientation & SWAP_XY else (sw, sh)
        if crop:
            dims = (dims[0] * (crop[2] - crop[0]), dims[1] * (crop[3] - crop[1]))

        def analytic(u, v):
            x, y = map_flip((u * iw - left) / sw, (v * ih - top) / sh, orientation)
            if crop:
                x, y = (x - crop[0]) / (crop[2] - crop[0]), (y - crop[1]) / (crop[3] - crop[1])
            return x, y

        node_error = 0.0
        for j in range(grid):
            for i in range(grid):
                ex = analytic(i / (grid - 1), j / (grid - 1))
                got = forward[j * grid + i]
                node_error = max(node_error, abs(ex[0] - got[0]), abs(ex[1] - got[1]))
        size_ok = abs(dims[0] - pw) <= 2 and abs(dims[1] - ph) <= 2
        verdict("golden", node_error < 2e-3 and size_ok,
                f"max node error {node_error:.2e}, preview {pw:.0f}x{ph:.0f} vs analytic {dims[0]:.0f}x{dims[1]:.0f}")

    if args.circle:
        cx, cy, radius = (float(v) for v in args.circle.split(","))
        width, height, before, scale = read_png(args.before)
        _w, _h, after, _s = read_png(args.after)
        threshold = 0.02 * 3 * scale
        xs, ys = [], []
        for k, (a, b) in enumerate(zip(before, after)):
            if abs(b - a) > threshold:
                xs.append(k % width)
                ys.append(k // width)
        if not xs:
            verdict("circle", False, "no changed pixels")
        else:
            m = min(iw, ih)
            outline = [(cx + radius * m / iw * math.cos(t), cy + radius * m / ih * math.sin(t))
                       for t in (2 * math.pi * k / 360 for k in range(360))]
            mapped = [bilinear(grid, forward, u, v) for u, v in outline]
            polygon = [(p[0] * width, p[1] * height) for p in mapped]
            tolerance = 0.015 * max(width, height)
            inside, near, area = shape_stats(polygon, xs, ys, width, height, tolerance)
            precision = near / len(xs)
            coverage = inside / area if area else 0.0
            verdict("circle", precision >= 0.97 and coverage >= 0.5,
                    f"{100 * precision:.1f} % of {len(xs)} changed pixels within the predicted outline +- "
                    f"{tolerance:.0f} px, {100 * coverage:.1f} % of the outline's pixels changed")
            old = [map_flip(cx + radius * math.cos(t), cy + radius * math.sin(t), orientation)
                   for t in (2 * math.pi * k / 360 for k in range(360))]
            if crop:
                old = [((x - crop[0]) / (crop[2] - crop[0]), (y - crop[1]) / (crop[3] - crop[1])) for x, y in old]
            old_polygon = [(x * width, y * height) for x, y in old]
            old_inside, old_near, old_area = shape_stats(old_polygon, xs, ys, width, height, tolerance)
            print(f"circle-old-mapping: {100 * old_near / len(xs):.1f} % within, "
                  f"{100 * (old_inside / old_area if old_area else 0):.1f} % covered (pre-fix Kotlin MaskMapping)")
    for name, spec in (("path", args.path), ("brush", args.brush)):
        if not spec:
            continue
        points = json.loads(spec)
        outline = path_outline(points) if name == "path" else brush_outline(points, iw, ih)
        width, height, before, scale = read_png(args.before)
        _w, _h, after, _s = read_png(args.after)
        threshold = 0.02 * 3 * scale
        xs, ys = [], []
        for k, (a, b) in enumerate(zip(before, after)):
            if abs(b - a) > threshold:
                xs.append(k % width)
                ys.append(k // width)
        if not xs:
            verdict(name, False, "no changed pixels")
            continue
        mapped = [bilinear(grid, forward, u, v) for u, v in outline]
        polygon = [(p[0] * width, p[1] * height) for p in mapped]
        tolerance = 0.015 * max(width, height)
        inside, near, area = shape_stats(polygon, xs, ys, width, height, tolerance)
        if name == "path":
            # the path's feather lies outside its curve (path.c: the clockwise side, each corner's border eased
            # along the segments): changed pixels must lie within that outer outline
            outer = [bilinear(grid, forward, u, v) for u, v in path_border(points, iw, ih)]
            _i, near, _a = shape_stats([(p[0] * width, p[1] * height) for p in outer], xs, ys, width, height, tolerance)
        precision = near / len(xs)
        coverage = inside / area if area else 0.0
        verdict(name, precision >= 0.97 and coverage >= 0.5,
                f"{100 * precision:.1f} % of {len(xs)} changed pixels within the predicted outline +- "
                f"{tolerance:.0f} px, {100 * coverage:.1f} % of the outline's pixels changed")
    return 1 if failed else 0


def cubic(p0, p1, p2, p3, t):
    u = 1 - t
    a, b, c, d = u * u * u, 3 * u * u * t, 3 * u * t * t, t * t * t
    return (a * p0[0] + b * p1[0] + c * p2[0] + d * p3[0], a * p0[1] + b * p1[1] + c * p2[1] + d * p3[1])


def cubic_derivative(p0, p1, p2, p3, t):
    u = 1 - t
    a, b, c, d = 3 * u * u, 3 * (u * u - 2 * t * u), 3 * (2 * t * u - t * t), 3 * t * t
    return (-a * p0[0] + b * p1[0] + c * p2[0] + d * p3[0], -a * p0[1] + b * p1[1] + c * p2[1] + d * p3[1])


def path_outline(points, steps=48):
    """path.c: closed cubic segments corner(k), ctrl2(k), ctrl1(k+1), corner(k+1), in input fractions."""
    out = []
    n = len(points)
    for s in range(n):
        a, b = points[s], points[(s + 1) % n]
        for k in range(steps):
            out.append(cubic((a[0], a[1]), (a[4], a[5]), (b[2], b[3]), (b[0], b[1]), k / steps))
    return out


def path_border(points, iw, ih, steps=48):
    """path.c `_path_get_pts_border`: the curve offset by each corner's border * MIN(iw, ih) (corner k's border[1]
    eased into corner k+1's border[0] by `_smoothstep`) to the side `_path_is_clockwise` picks; input fractions."""
    m = min(iw, ih)
    n = len(points)
    total = sum((points[(k + 1) % n][0] - points[k][0]) * (points[(k + 1) % n][1] + points[k][1]) for k in range(n))
    cw = 1 if total < 0 else -1
    out = []
    for s in range(n):
        a, b = points[s], points[(s + 1) % n]
        pa = [(a[0] * iw, a[1] * ih), (a[4] * iw, a[5] * ih), (b[2] * iw, b[3] * ih), (b[0] * iw, b[1] * ih)]
        for k in range(steps):
            t = k / steps
            x, y = cubic(*pa, t)
            dx, dy = cubic_derivative(*pa, t)
            length = math.hypot(dx, dy)
            if length == 0:
                continue
            r = cw * (a[7] + (b[6] - a[7]) * t * t * (3 - 2 * t)) * m
            out.append(((x + r * dy / length) / iw, (y - r * dx / length) / ih))
    return out


def brush_outline(points, iw, ih, steps=48):
    """brush.c: the open stroke widened by border * MIN(iw, ih) to both sides, round caps; input fractions."""
    m = min(iw, ih)
    rows = []
    for s in range(len(points) - 1):
        a, b = points[s], points[s + 1]
        pa = [(a[0] * iw, a[1] * ih), (a[4] * iw, a[5] * ih), (b[2] * iw, b[3] * ih), (b[0] * iw, b[1] * ih)]
        for k in range(steps + (1 if s == len(points) - 2 else 0)):
            t = k / steps
            x, y = cubic(*pa, t)
            dx, dy = cubic_derivative(*pa, t)
            length = math.hypot(dx, dy)
            if length == 0:
                continue
            r = (a[6] + (b[6] - a[6]) * t * t * (3 - 2 * t)) * m
            rows.append((x, y, dx / length, dy / length, r))
    left = [(x + r * ty, y - r * tx) for x, y, tx, ty, r in rows]
    right = [(x - r * ty, y + r * tx) for x, y, tx, ty, r in reversed(rows)]

    def cap(row, sign):
        x, y, tx, ty, r = row
        out = []
        for i in range(1, 24):
            th = math.pi * i / 24
            c, s = math.cos(th), math.sin(th)
            out.append((x + sign * r * (c * ty + s * tx), y + sign * r * (-c * tx + s * ty)))
        return out
    polygon = left + cap(rows[-1], 1) + right + cap(rows[0], -1)
    return [(x / iw, y / ih) for x, y in polygon]


def inside_polygon(polygon, x, y):
    result = False
    j = len(polygon) - 1
    for i in range(len(polygon)):
        xi, yi = polygon[i]
        xj, yj = polygon[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            result = not result
        j = i
    return result


def shape_stats(polygon, xs, ys, width, height, tolerance):
    """Changed pixels inside [polygon], changed pixels inside or within [tolerance] of it, polygon area in pixels."""
    t2 = tolerance * tolerance
    inside = near = 0
    for x, y in zip(xs, ys):
        px, py = x + 0.5, y + 0.5
        if inside_polygon(polygon, px, py):
            inside += 1
            near += 1
        elif min((px - a) ** 2 + (py - b) ** 2 for a, b in polygon) <= t2:
            near += 1
    x0, x1 = max(int(min(p[0] for p in polygon)), 0), min(int(max(p[0] for p in polygon)) + 1, width)
    y0, y1 = max(int(min(p[1] for p in polygon)), 0), min(int(max(p[1] for p in polygon)) + 1, height)
    area = sum(1 for y in range(y0, y1) for x in range(x0, x1) if inside_polygon(polygon, x + 0.5, y + 0.5))
    return inside, near, area


if __name__ == "__main__":
    sys.exit(main())
