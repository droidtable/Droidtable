#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Checks a module-focus probe run (protocol 18, dd_host_set_focus / dd_host_focus_frame) against the plain run.

usage: check_focus.py PLAIN_DIR FOCUS_DIR --expect-hidden | --expect-unchanged

Both directories hold a host_default_probe run with DD_PROBE_MASK_GEOMETRY (mask-geometry.txt); FOCUS_DIR also
holds focus-frame.txt. With --expect-hidden (a crop after the focus module): the focused pipe is larger than the
plain one, the frame is a proper sub-rectangle of the unit square, and every grid point's plain preview fraction is
the focused one mapped through the frame ((f - tl) / (br - tl)), i.e. geometry and frame agree. With
--expect-unchanged (nothing after the focus is hidden): equal sizes, a unit-square frame and identical grids.
Exit 1 when a check fails.
"""
import sys

TOL = 2e-3


def read_floats(path):
    with open(path, encoding="utf-8") as f:
        return [float(line) for line in f if line.strip()]


def geometry(directory):
    values = read_floats(f"{directory}/mask-geometry.txt")
    grid = int(values[0])
    sizes = values[1:5]
    count = grid * grid
    forward = values[5:5 + 2 * count]
    return grid, sizes, forward


def main():
    plain_dir, focus_dir, mode = sys.argv[1], sys.argv[2], sys.argv[3]
    grid, plain_sizes, plain_fwd = geometry(plain_dir)
    _, focus_sizes, focus_fwd = geometry(focus_dir)
    frame = read_floats(f"{focus_dir}/focus-frame.txt")
    ok = True

    def check(cond, what):
        nonlocal ok
        print(("  PASS " if cond else "  FAIL ") + what)
        ok = ok and cond

    edge = len(frame) // 8
    xs, ys = frame[0::2], frame[1::2]
    tl = (frame[0], frame[1])
    br = (frame[2 * 2 * edge], frame[2 * 2 * edge + 1])
    print(f"plain {plain_sizes[2]:.0f}x{plain_sizes[3]:.0f}, focused {focus_sizes[2]:.0f}x{focus_sizes[3]:.0f}, "
          f"frame x {min(xs):.4f}..{max(xs):.4f} y {min(ys):.4f}..{max(ys):.4f}")
    check(len(frame) == 128, "frame has 4 x 16 points")
    check(plain_sizes[:2] == focus_sizes[:2], "same pipe input")
    if mode == "--expect-hidden":
        check(focus_sizes[2] > plain_sizes[2] or focus_sizes[3] > plain_sizes[3], "the focused preview is larger")
        check(min(xs) > -TOL and max(xs) < 1 + TOL and min(ys) > -TOL and max(ys) < 1 + TOL, "frame inside the focused preview")
        check(max(xs) - min(xs) < 1 - TOL or max(ys) - min(ys) < 1 - TOL, "frame smaller than the focused preview")
        worst = 0.0
        for k in range(grid * grid):
            fx, fy = focus_fwd[2 * k], focus_fwd[2 * k + 1]
            px, py = plain_fwd[2 * k], plain_fwd[2 * k + 1]
            ex = (fx - tl[0]) / (br[0] - tl[0])
            ey = (fy - tl[1]) / (br[1] - tl[1])
            worst = max(worst, abs(ex - px), abs(ey - py))
        check(worst < TOL, f"plain grid = focused grid through the frame (max error {worst:.2e})")
    else:
        check(plain_sizes == focus_sizes, "same preview size")
        on_border = all(
            (min(abs(x), abs(x - 1)) < TOL or min(abs(y), abs(y - 1)) < TOL) and -TOL < x < 1 + TOL and -TOL < y < 1 + TOL
            for x, y in zip(xs, ys))
        check(on_border, "frame is the unit square")
        worst = max(abs(a - b) for a, b in zip(plain_fwd, focus_fwd))
        check(worst < 1e-5, f"identical grids (max difference {worst:.2e})")
    sys.exit(0 if ok else 1)


if __name__ == "__main__":
    main()
