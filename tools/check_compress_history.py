# SPDX-License-Identifier: GPL-3.0-or-later
"""Verify that a compressed darktable XMP sidecar matches darktable's compress-history semantics.

Usage: check_compress_history.py ORIGINAL COMPRESSED [--json]

Checks (darktable 5.6.2, src/common/history.c: dt_history_compress_on_image / dt_history_compress,
reached from the darkroom history panel's "compress history stack" button):

  - history_end equals the item count and the nums are 0..n-1 in file order
  - exactly one item per (operation, multi_priority), carrying the full state (params, blend,
    enabled, names, modversion) of the original's last active item of that instance
  - all mask_manager entries removed; when active masks remain, exactly one mask_manager item
    at num 0, disabled
  - masks_history reduced to the last active snapshot (max mask_num < history_end), every row
    re-owned to mask_num 0, otherwise identical
  - everything outside the history stack, masks_history, history_end and the history hashes
    is semantically unchanged

Exit code 0 when all checks pass, 1 with a report of the failed checks, 2 on parse errors.
"""

import argparse
import copy
import json
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

from compare_xmp_semantics import DT_NS, RDF_NS, XmpError, _decode_payload, _differences, canonical_xmp

DT = f"{{{DT_NS}}}"
RDF = f"{{{RDF_NS}}}"
HASH_ATTRIBUTES = {"history_basic_hash", "history_auto_hash", "history_current_hash"}
MASK_MANAGER = "mask_manager"


def _parse(source):
    if isinstance(source, (str, Path)):
        data = Path(source).read_bytes()
    else:
        data = bytes(source)
    canonical_xmp(data)  # the same strict parse the comparator uses
    root = ET.fromstring(data)
    descriptions = root.findall(f".//{RDF}Description[@{DT}xmp_version]")
    if len(descriptions) != 1:
        raise XmpError("expected exactly one darktable description")
    return descriptions[0]


def _history(description):
    seq = description.find(f"./{DT}history/{RDF}Seq")
    return list(seq) if seq is not None else []


def _masks(description):
    seq = description.find(f"./{DT}masks_history/{RDF}Seq")
    return list(seq) if seq is not None else []


def _int(item, name, default=None):
    value = item.get(DT + name)
    if value is None:
        return default
    try:
        return int(value)
    except ValueError:
        return default


def _state(item):
    """The instance-defining state of a history item, blobs decoded for comparison."""
    return {
        "operation": item.get(DT + "operation"),
        "multi_priority": _int(item, "multi_priority", 0),
        "modversion": _int(item, "modversion"),
        "enabled": item.get(DT + "enabled"),
        "multi_name": item.get(DT + "multi_name", ""),
        "multi_name_hand_edited": item.get(DT + "multi_name_hand_edited", "0"),
        "params": _decode_payload(item.get(DT + "params", "")),
        "blendop_version": _int(item, "blendop_version"),
        "blendop_params": _decode_payload(item.get(DT + "blendop_params", "")),
    }


def _mask_state(row):
    return {
        "mask_id": _int(row, "mask_id"),
        "mask_type": _int(row, "mask_type"),
        "mask_name": row.get(DT + "mask_name", ""),
        "mask_version": _int(row, "mask_version"),
        "mask_nb": _int(row, "mask_nb"),
        "mask_points": _decode_payload(row.get(DT + "mask_points", "")),
        "mask_src": _decode_payload(row.get(DT + "mask_src", "")),
    }


def check_compress(original, compressed):
    """Return {ok, checks: [{name, ok, detail}]} for a compressed sidecar against its original."""
    before = _parse(original)
    after = _parse(compressed)
    checks = []

    def record(name, ok, detail=""):
        checks.append({"name": name, "ok": bool(ok), "detail": detail})

    before_items = _history(before)
    after_items = _history(after)
    before_end = _int(before, "history_end", len(before_items))
    after_end = _int(after, "history_end", len(after_items))
    active = [item for item in before_items if _int(item, "num", before_items.index(item)) < before_end]

    record("history_end equals the item count",
           after_end == len(after_items), f"history_end={after_end} items={len(after_items)}")
    record("nums are 0..n-1 in file order",
           [_int(item, "num", i) for i, item in enumerate(after_items)] == list(range(len(after_items))))

    groups = {}
    for item in active:
        groups.setdefault((item.get(DT + "operation"), _int(item, "multi_priority", 0)), []).append(item)
    after_groups = {}
    duplicate = False
    for item in after_items:
        key = (item.get(DT + "operation"), _int(item, "multi_priority", 0))
        if key in after_groups:
            duplicate = True
        after_groups.setdefault(key, []).append(item)
    record("one item per (operation, multi_priority)", not duplicate)

    mismatched = []
    for key, items in groups.items():
        if key[0] == MASK_MANAGER:
            continue  # mask_manager entries are handled below
        kept = after_groups.get(key, [])
        if len(kept) != 1:
            mismatched.append(f"{key}: {len(kept)} items")
            continue
        if _state(kept[0]) != _state(items[-1]):
            mismatched.append(f"{key}: state differs from the last active item")
    record("each kept item carries its instance's last active state", not mismatched, "; ".join(mismatched))

    before_masks = [r for r in _masks(before) if _int(r, "mask_num", 1 << 30) < before_end]
    after_masks = _masks(after)
    max_mask_num = max((_int(r, "mask_num", 1 << 30) for r in before_masks), default=None)
    expected_masks = [r for r in before_masks if _int(r, "mask_num", 1 << 30) == max_mask_num] if max_mask_num is not None else []
    record("masks_history is the last active snapshot re-owned to num 0",
           len(after_masks) == len(expected_masks)
           and all(_int(r, "mask_num") == 0 for r in after_masks)
           and [_mask_state(r) for r in after_masks] == [_mask_state(r) for r in expected_masks])

    after_managers = [i for i in after_items if i.get(DT + "operation") == MASK_MANAGER]
    if expected_masks:
        record("exactly one disabled mask_manager at num 0",
               len(after_managers) == 1 and _int(after_managers[0], "num") == 0
               and after_managers[0].get(DT + "enabled") == "0")
    else:
        record("no mask_manager entries remain", not after_managers)

    # everything outside the history stack, masks_history, history_end and the hashes is unchanged
    def stripped_model(description):
        doc = copy.deepcopy(description)
        for tag in ("history", "masks_history"):
            element = doc.find(f"./{DT}{tag}")
            if element is not None:
                doc.remove(element)
        doc.attrib.pop(DT + "history_end", None)
        for name in HASH_ATTRIBUTES:
            doc.attrib.pop(DT + name, None)
        wrapper = (
            '<?xml version="1.0"?><x:xmpmeta xmlns:x="adobe:ns:meta/" '
            f'xmlns:rdf="{RDF_NS}" xmlns:dt="{DT_NS}"><rdf:RDF>'
            + ET.tostring(doc, encoding="unicode")
            + "</rdf:RDF></x:xmpmeta>"
        )
        return canonical_xmp(wrapper.encode())

    outside = list(_differences(stripped_model(before), stripped_model(after)))
    record("rest of the sidecar is semantically unchanged", not outside, "; ".join(outside[:5]))

    return {"ok": all(c["ok"] for c in checks), "checks": checks}


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("original", type=Path, help="the sidecar before the compression")
    parser.add_argument("compressed", type=Path, help="the sidecar after the compression")
    parser.add_argument("--json", action="store_true", help="print a JSON report")
    arguments = parser.parse_args(argv)
    try:
        report = check_compress(arguments.original, arguments.compressed)
    except (XmpError, OSError, ET.ParseError) as error:
        print(f"compress check failed to parse: {error}", file=sys.stderr)
        return 2
    if arguments.json:
        print(json.dumps(report, indent=2))
    else:
        for check in report["checks"]:
            print(f"{'PASS' if check['ok'] else 'FAIL'} {check['name']}" + (f" ({check['detail']})" if check["detail"] and not check["ok"] else ""))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    sys.exit(main())
