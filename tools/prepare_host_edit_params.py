# SPDX-License-Identifier: GPL-3.0-or-later
"""Create a private native-parameter edit probe from one active XMP history item."""

import argparse
import base64
import binascii
import json
import struct
import zlib
from pathlib import Path
import xml.etree.ElementTree as ET

DT = "{http://darktable.sf.net/}"
RDF = "{http://www.w3.org/1999/02/22-rdf-syntax-ns#}"


def decode_params(encoded):
    if encoded.startswith("gz"):
        if len(encoded) < 5 or not encoded[2:4].isdigit():
            raise ValueError("invalid compressed parameter prefix")
        return zlib.decompress(base64.b64decode(encoded[4:], validate=True))
    return binascii.unhexlify(encoded)


def prepare(xmp_path, operation, output_path, priority=None):
    root = ET.parse(xmp_path).getroot()
    description = root.find(".//" + RDF + "Description")
    if description is None:
        raise ValueError("XMP has no RDF description")
    history_end = int(description.get(DT + "history_end", ""))
    history = description.find("./" + DT + "history/" + RDF + "Seq")
    if history is None:
        raise ValueError("XMP has no darktable history sequence")

    final_instances = {}
    for item in list(history)[:history_end]:
        if item.get(DT + "operation") != operation:
            continue
        instance = int(item.get(DT + "multi_priority", ""))
        if priority is None or instance == priority:
            final_instances[instance] = item
    candidates = [(instance, item) for instance, item in final_instances.items()
                  if item.get(DT + "enabled") == "1"]
    if not candidates:
        raise ValueError(f"no active {operation} history instance matches the requested priority")

    selected_priority, item = candidates[-1]
    params = bytearray(decode_params(item.get(DT + "params", "")))
    if not params:
        raise ValueError("native module params are empty")
    # Pinned 5.6.2 introspected layouts: exposure v7, bilat v3.
    offsets = {"exposure": (7, 28, 8, 0.5), "bilat": (3, 20, 12, 0.2)}
    if operation not in offsets:
        raise ValueError("only exposure and local contrast have verified probe layouts")
    version, size, offset, delta = offsets[operation]
    if len(params) != size or int(item.get(DT + "modversion", "")) != version:
        raise ValueError("parameter version or size differs from the pinned probe layout")
    Path(str(output_path) + ".original").write_bytes(params)
    current = struct.unpack_from("<f", params, offset)[0]
    struct.pack_into("<f", params, offset, current + delta)
    Path(output_path).write_bytes(params)
    return {
        "operation": operation,
        "instancePriority": selected_priority,
        "instanceNamed": bool(item.get(DT + "multi_name")),
        "maskMode": struct.unpack_from("<I", decode_params(item.get(DT + "blendop_params", "")))[0],
        "parameterBytes": len(params),
        "probe": "exposure +0.5 EV" if operation == "exposure" else "local contrast detail +0.2",
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("xmp", type=Path)
    parser.add_argument("operation")
    parser.add_argument("output", type=Path)
    parser.add_argument("--priority", type=int)
    args = parser.parse_args()
    print(json.dumps(prepare(args.xmp, args.operation, args.output, args.priority)))


if __name__ == "__main__":
    main()
