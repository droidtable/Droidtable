# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks dd_host_module_geometry for graduatednd against the rendered filter.

  check_graduatednd_geometry.py MODULE_GEOMETRY_TXT [--before PNG --after PNG --density D --hardness H
                                --rotation R --offset O] [--mask-geometry MASK_GEOMETRY_TXT] [--expect-identity]

MODULE_GEOMETRY_TXT is the probe's module-geometry.txt (same layout as mask-geometry.txt, but out[0..1] are the
graduatednd instance's buffer size and the grid maps that buffer <-> the preview). --before is the preview with the
instance at density 0, --after the same line at density D (> 0); everything else is identical.

graduatednd.c process(): in per-axis buffer fractions (u, w) the line coordinate is
    length = (sin(v)*(2u-1) - 2*cos(v)*w + cos(v) - 1 + 2*offset/100) * filter_hardness,  v = -rotation,
    filter_hardness = (1/R) / (1 - (0.5 + hardness/100*0.9/2)) * 0.5,  R = hypot(w, h) / h of the buffer,
and the pixel is divided by 2^(D * clip(0.5 + length)).

Checks (PASS/FAIL, non-zero exit on any FAIL):
  roundTrip  backward then forward bilinear interpolation returns preview points within 2e-3.
  identity   with --expect-identity (no distorting module after graduatednd): every forward node is the identity.
  line       of the preview pixels the filter predicts clearly unchanged (0.5+length < -0.02) or clearly darkened
             (0.5+length > 0.3), at least 99 % are classified the same by the rendered before/after difference
             (pixels darker than 3 % of the range in --before are skipped: black stays black). Skipped without
             --before/--after (a geometry-only check, e.g. a dump from the phone).
With --mask-geometry the same line check is printed for the pipe-input mapping (the pre-fix app frame) as
"line-pipe-input" for the record; it is not a verdict.
"""

import argparse
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from check_mask_geometry import bilinear, read_geometry, read_png  # noqa: E402


def classify(grid, backward, bw, bh, width, height, before, after, scale, args):
    v = math.radians(-args.rotation)
    sinv, cosv = math.sin(v), math.cos(v)
    radius = math.hypot(bw, bh) / bh
    hardness = (1.0 / radius) / (1.0 - (0.5 + args.hardness / 100.0 * 0.9 / 2.0)) * 0.5
    dark = 0.03 * 3 * scale
    threshold = 0.01 * 3 * scale
    agree = total = 0
    for y in range(0, height, 2):
        for x in range(0, width, 2):
            k = y * width + x
            if before[k] < dark:
                continue
            u, w = bilinear(grid, backward, (x + 0.5) / width, (y + 0.5) / height)
            t = 0.5 + (sinv * (2 * u - 1) - 2 * cosv * w + cosv - 1 + 2 * args.offset / 100.0) * hardness
            if -0.02 <= t <= 0.3:
                continue
            predicted = t > 0.3
            observed = before[k] - after[k] > threshold
            total += 1
            agree += predicted == observed
    return agree, total


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("geometry")
    parser.add_argument("--before")
    parser.add_argument("--after")
    parser.add_argument("--density", type=float, default=0.0)
    parser.add_argument("--hardness", type=float, default=0.0)
    parser.add_argument("--rotation", type=float, default=0.0)
    parser.add_argument("--offset", type=float, default=50.0)
    parser.add_argument("--mask-geometry")
    parser.add_argument("--expect-identity", action="store_true")
    args = parser.parse_args()

    grid, bw, bh, pw, ph, forward, backward = read_geometry(args.geometry)
    print(f"grid={grid} module buffer={bw:.0f}x{bh:.0f} preview={pw:.0f}x{ph:.0f}")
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

    if args.expect_identity:
        error = max(max(abs(forward[j * grid + i][0] - i / (grid - 1)), abs(forward[j * grid + i][1] - j / (grid - 1)))
                    for j in range(grid) for i in range(grid))
        verdict("identity", error < 2e-3 and abs(bw - pw) <= 1 and abs(bh - ph) <= 1,
                f"max node error {error:.2e}, buffer {bw:.0f}x{bh:.0f} vs preview {pw:.0f}x{ph:.0f}")

    if not args.before or not args.after:
        print("line: SKIP (no --before/--after: geometry only)")
        return 1 if failed else 0
    width, height, before, scale = read_png(args.before)
    _w, _h, after, _s = read_png(args.after)
    agree, total = classify(grid, backward, bw, bh, width, height, before, after, scale, args)
    share = agree / total if total else 0.0
    verdict("line", total > 1000 and share >= 0.99, f"{100 * share:.2f} % of {total} sampled pixels agree")

    if args.mask_geometry:
        mgrid, iw, ih, _pw, _ph, _f, mbackward = read_geometry(args.mask_geometry)
        agree, total = classify(mgrid, mbackward, iw, ih, width, height, before, after, scale, args)
        print(f"line-pipe-input: {100 * (agree / total if total else 0):.2f} % of {total} sampled pixels agree "
              f"(pre-fix app frame, for the record)")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
