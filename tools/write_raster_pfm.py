# SPDX-License-Identifier: GPL-3.0-or-later
"""Write a small little-endian color PFM raster fixture for the rasterfile host proof.

Usage: write_raster_pfm.py OUT.pfm [size] [split]

Writes a size x size "PF" (RGB float) PFM with scale -1 (little-endian): the left
`split` fraction of the width is 1.0, the rest 0.0, on all three channels, so the
raster mask is unambiguous. dt_read_pfm reads this format (src/common/pfm.c).
"""

import struct
import sys


def main():
    out = sys.argv[1]
    size = int(sys.argv[2]) if len(sys.argv) > 2 else 64
    split = float(sys.argv[3]) if len(sys.argv) > 3 else 0.5
    data = bytearray()
    for y in range(size):
        for x in range(size):
            v = 1.0 if x < size * split else 0.0
            data += struct.pack("<fff", v, v, v)
    with open(out, "wb") as f:
        f.write(b"PF\n%d %d\n-1.000000\n" % (size, size))
        f.write(data)


if __name__ == "__main__":
    main()
