# SPDX-License-Identifier: GPL-3.0-or-later
"""Create the white balance / color calibration probe params from the active instances of one XMP history.

Writes, next to the given prefix:
  <prefix>-cc-5000k.bin   color calibration: illuminant D (daylight) at 5000 K, x/y from the daylight locus
  <prefix>-cc-none.bin    color calibration: adaptation "none (bypass)", everything else unchanged
  <prefix>-wb-user.bin    white balance: red * 1.1, blue * 0.9, preset "user defined"
Prints the instance priorities as JSON. Layouts are the pinned 5.6.2 ones: temperature v4 (20 bytes),
channelmixerrgb v3 (160 bytes).
"""

import argparse
import json
import struct
import xml.etree.ElementTree as ET
from pathlib import Path

from prepare_host_edit_params import DT, RDF, decode_params


def active_instance(xmp_path, operation, version, size):
    description = ET.parse(xmp_path).getroot().find(".//" + RDF + "Description")
    history_end = int(description.get(DT + "history_end", ""))
    history = description.find("./" + DT + "history/" + RDF + "Seq")
    final = {}
    for item in list(history)[:history_end]:
        if item.get(DT + "operation") == operation:
            final[int(item.get(DT + "multi_priority", ""))] = item
    candidates = [(p, i) for p, i in final.items() if i.get(DT + "enabled") == "1"]
    if not candidates:
        raise ValueError(f"no active {operation} instance")
    priority, item = candidates[-1]
    params = bytearray(decode_params(item.get(DT + "params", "")))
    if len(params) != size or int(item.get(DT + "modversion", "")) != version:
        raise ValueError(f"{operation}: parameter version or size differs from the pinned layout")
    return priority, params


def daylight_xy(t):
    # darktable's illuminants.h (4000..7000 K branch); the probe uses 5000 K
    x = ((-4.6070e9 / t + 2.9678e6) / t + 0.09911e3) / t + 0.244063
    return x, (-3.0 * x + 2.87) * x - 0.275


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("xmp", type=Path)
    parser.add_argument("prefix")
    args = parser.parse_args()

    cc_priority, cc = active_instance(args.xmp, "channelmixerrgb", 3, 160)
    wb_priority, wb = active_instance(args.xmp, "temperature", 4, 20)

    cc5000 = bytearray(cc)
    x, y = daylight_xy(5000.0)
    struct.pack_into("<i", cc5000, 120, 2)
    struct.pack_into("<fff", cc5000, 136, x, y, 5000.0)
    Path(args.prefix + "-cc-5000k.bin").write_bytes(cc5000)

    ccnone = bytearray(cc)
    struct.pack_into("<i", ccnone, 132, 4)
    Path(args.prefix + "-cc-none.bin").write_bytes(ccnone)

    wbuser = bytearray(wb)
    red, green, blue = struct.unpack_from("<fff", wb, 0)
    struct.pack_into("<fff", wbuser, 0, red * 1.1, green, blue * 0.9)
    struct.pack_into("<i", wbuser, 16, 2)
    Path(args.prefix + "-wb-user.bin").write_bytes(wbuser)

    print(json.dumps({
        "channelmixerrgbPriority": cc_priority,
        "temperaturePriority": wb_priority,
        "ccAdaptation": struct.unpack_from("<i", cc, 132)[0],
        "ccIlluminant": struct.unpack_from("<i", cc, 120)[0],
        "wbPreset": struct.unpack_from("<i", wb, 16)[0],
    }))


if __name__ == "__main__":
    main()
