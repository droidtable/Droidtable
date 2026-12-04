# SPDX-License-Identifier: GPL-3.0-or-later
"""Build one mask-edit probe for the host default probe (Roadmap_mask.md M2).

Reads the opened sidecar, resolves the target module instance (operation, priority) and the
image's current effective mask forms (the masks_history rows with the highest mask_num below
history_end), then writes, next to OUT_PREFIX:

  OUT_PREFIX.params.bin   the instance's native params, unchanged (a mask edit does not touch them)
  OUT_PREFIX.blend.bin    the new 420-byte blendop_params (develop blend version 14)
  OUT_PREFIX.forms.tlv    the complete resulting form list in the M1 TLV wire format
                          (only for drawn edits; parametric/invert edits leave forms unchanged
                          and no .forms.tlv is written)

SPEC is a JSON object with "action":
  draw       + "shape": {"kind": circle|ellipse|path|brush|gradient, "formid", "name",
                         "points": [[per-point floats, see POINT_FIELDS]], "state" (default 3 =
                         USE|SHOW), "opacity" (default 1.0), "union" (bool, adds UNION to state)}
             Appends the shape to the instance's group (created when mask_id is 0) and sets
             mask_mode's MASK bit. With "drop_group": true the group form is left out of the
             form list (a rejection probe: mask_id set but no group form in the list).
  clear      Removes the instance's group and its child forms from the list and sets mask_id 0.
             With "keep_id": true mask_id is left non-zero (a rejection probe: empty/short list
             with mask_id set).
  invert     Toggles the DEVELOP_COMBINE_INV bit of mask_combine; forms unchanged.
  parametric ORs "bit" (default 1) into blendif and sets the CONDITIONAL mode bit; forms unchanged.
             (Roadmap_mask.md M4: a parametric mask edit — optionally with "set_blend_float" ramp points.)
  raster     Points the blend at a raster mask (Roadmap_mask.md M6), like the desktop raster combo
             (blend_gui.c): "source" is the op name of a WRITE_RASTER module (<=19 bytes, empty clears
             the raster and sets the id to INVALID_MASKID), "instance" its multi_priority, "mask_id"
             (default BLEND_RASTER_ID = 0) the raster mask id, "invert" the polarity. mask_mode becomes
             ENABLED|RASTER (or ENABLED alone when clearing); forms unchanged.
  blend      The blending box (blend_gui.c): "mode" (dt_develop_blend_mode_t value), "reverse" (bool, the
             DEVELOP_BLEND_REVERSE flag) and "parameter" (the fulcrum in EV, default 0); mask_mode DISABLED
             becomes ENABLED ("uniformly"), any other mask mode is kept; forms unchanged.

Any action also accepts "set_float"/"set_int": [[byte_offset, value], ...] overrides applied to the
instance's params (a mask edit passes the params along, e.g. an exposure EV for a raster-masked blend),
and "set_blend_float"/"set_blend_int": the same overrides applied to the 420-byte blend blob (e.g. a
blendif ramp point at 68 + (channel*4 + slot)*4, or a boost factor at 324 + channel*4).

Prints a JSON summary with the file paths (forms = null when no .forms.tlv was written).
"""

import argparse
import json
import struct
from pathlib import Path
import xml.etree.ElementTree as ET

import compare_xmp_semantics as cx

DT, RDF = f"{{{cx.DT_NS}}}", f"{{{cx.RDF_NS}}}"
MASK_VERSION = 6  # DEVELOP_MASKS_VERSION
SHAPE_TYPE = {"circle": 1, "path": 2, "group": 4, "gradient": 16, "ellipse": 32, "brush": 64}
POINT_FIELDS = {
    "circle": ["cx", "cy", "radius", "border"],
    "ellipse": ["cx", "cy", "rx", "ry", "rotation", "border", "flags"],
    "path": ["cx", "cy", "c1x", "c1y", "c2x", "c2y", "bx", "by", "state"],
    "brush": ["cx", "cy", "c1x", "c1y", "c2x", "c2y", "bx", "by", "density", "hardness", "state"],
    "gradient": ["ax", "ay", "rotation", "compression", "steepness", "curvature", "state"],
}
# blend param offsets (dt_develop_blend_params_t, DEVELOP_BLEND_VERSION 14)
OFF_MODE, OFF_OPACITY, OFF_COMBINE, OFF_MASK_ID, OFF_BLENDIF = 0, 16, 20, 24, 28
OFF_BLEND_MODE, OFF_BLEND_PARAMETER = 8, 12
BLEND_REVERSE = 0x80000000  # DEVELOP_BLEND_REVERSE
OFF_RASTER_SOURCE, OFF_RASTER_INSTANCE, OFF_RASTER_ID, OFF_RASTER_INVERT = 388, 408, 412, 416
MODE_ENABLED, MODE_MASK, MODE_CONDITIONAL, MODE_RASTER = 1, 2, 4, 8
COMBINE_INV = 0x01  # DEVELOP_COMBINE_INV
BLEND_RASTER_ID, INVALID_MASKID = 0, -1
STATE_USE_SHOW = 3
STATE_UNION = 8


def read_instance(description, operation, priority):
    history = description.find(f"./{DT}history/{RDF}Seq")
    if history is None:
        raise ValueError("no darktable history")
    end = int(description.get(DT + "history_end"))
    match = None
    for item in list(history)[:end]:
        if item.get(DT + "operation") == operation and int(item.get(DT + "multi_priority")) == priority:
            match = item
    if match is None:
        raise ValueError(f"no active history item for {operation} priority {priority}")
    params = cx._decode_payload(match.get(DT + "params"))
    blend = bytearray(cx._decode_payload(match.get(DT + "blendop_params")))
    if len(blend) != 420:
        raise ValueError(f"blendop_params is {len(blend)} bytes, expected 420")
    return params, blend


def effective_forms(description):
    end = int(description.get(DT + "history_end"))
    seq = description.find(f"./{DT}masks_history/{RDF}Seq")
    rows = []
    if seq is not None:
        for li in seq:
            num = int(li.get(DT + "mask_num"))
            if num >= end:
                continue
            src = bytes.fromhex(li.get(DT + "mask_src", ""))
            rows.append({
                "num": num,
                "formid": int(li.get(DT + "mask_id")),
                "type": int(li.get(DT + "mask_type")),
                "name": li.get(DT + "mask_name"),
                "version": int(li.get(DT + "mask_version")),
                "source": struct.unpack("<ff", src) if len(src) == 8 else (0.0, 0.0),
                "nb": int(li.get(DT + "mask_nb")),
                "points": cx._decode_payload(li.get(DT + "mask_points")),
            })
    if not rows:
        return []
    top = max(r["num"] for r in rows)
    return [r for r in rows if r["num"] == top]


def pack_shape_points(kind, points):
    """Pack per-point value lists into the shape's point struct blob; every field is a float
    except the trailing int state/flags of path/brush/gradient/ellipse."""
    fields = POINT_FIELDS[kind]
    out = bytearray()
    for point in points:
        if len(point) != len(fields):
            raise ValueError(f"{kind} point needs {len(fields)} values ({fields}), got {point}")
        for name, value in zip(fields, point):
            out += struct.pack("<i", int(value)) if name in ("state", "flags") else struct.pack("<f", float(value))
    return bytes(out)


def group_point(formid, parent, state, opacity):
    return struct.pack("<iiif", formid, parent, state, opacity)


def children_of(group_form):
    out = []
    blob, size = group_form["points"], cx.MASK_POINT_SIZES[group_form["type"] & cx.MASK_SHAPE_MASK]
    for i in range(group_form["nb"]):
        out.append(struct.unpack_from("<iiif", blob, i * size))
    return out


def build(xmp_path, operation, priority, spec):
    root = ET.parse(xmp_path).getroot()
    description = root.find(f".//{RDF}Description[@{DT}xmp_version]")
    params, blend = read_instance(description, operation, priority)
    params = bytearray(params)
    forms = effective_forms(description)
    mask_id = struct.unpack_from("<i", blend, OFF_MASK_ID)[0]
    action = spec["action"]
    forms_out = None  # None: drawn forms unchanged

    if action == "draw":
        shape = spec["shape"]
        kind = shape["kind"]
        if kind not in SHAPE_TYPE or kind == "group":
            raise ValueError(f"unsupported shape kind {kind}")
        state = int(shape.get("state", STATE_USE_SHOW))
        if shape.get("union"):
            state |= STATE_UNION
        opacity = float(shape.get("opacity", 1.0))
        formid = int(shape["formid"])
        if any(f["formid"] == formid for f in forms):
            raise ValueError(f"formid {formid} already exists")
        blob = pack_shape_points(kind, shape["points"])
        new_form = {"formid": formid, "type": SHAPE_TYPE[kind], "name": shape.get("name", f"{kind} #1"),
                    "version": MASK_VERSION, "source": (0.0, 0.0), "nb": len(shape["points"]), "points": blob}
        forms_out = [f for f in forms if f["formid"] != mask_id]
        group = next((f for f in forms if f["formid"] == mask_id), None)
        if group is None:
            group_id = max([f["formid"] for f in forms] + [0]) + 1
            struct.pack_into("<i", blend, OFF_MASK_ID, group_id)
            group = {"formid": group_id, "type": SHAPE_TYPE["group"], "name": f"group `{operation}'",
                     "version": MASK_VERSION, "source": (0.0, 0.0), "nb": 0, "points": b""}
        else:
            group = dict(group)
        kids = children_of(group) + [(formid, group["formid"], state, opacity)]
        group["nb"] = len(kids)
        group["points"] = b"".join(group_point(*k) for k in kids)
        if not spec.get("drop_group"):
            forms_out.append(group)
        forms_out.append(new_form)
        struct.pack_into("<I", blend, OFF_MODE, struct.unpack_from("<I", blend, OFF_MODE)[0] | MODE_MASK)
    elif action == "clear":
        group = next((f for f in forms if f["formid"] == mask_id), None)
        drop = {mask_id}
        if group is not None:
            drop |= {k[0] for k in children_of(group)}
        forms_out = [f for f in forms if f["formid"] not in drop]
        if not spec.get("keep_id"):
            struct.pack_into("<i", blend, OFF_MASK_ID, 0)
    elif action == "invert":
        combine = struct.unpack_from("<I", blend, OFF_COMBINE)[0]
        struct.pack_into("<I", blend, OFF_COMBINE, combine ^ COMBINE_INV)
    elif action == "parametric":
        bit = int(spec.get("bit", 1))
        struct.pack_into("<I", blend, OFF_BLENDIF, struct.unpack_from("<I", blend, OFF_BLENDIF)[0] | bit)
        struct.pack_into("<I", blend, OFF_MODE, struct.unpack_from("<I", blend, OFF_MODE)[0] | MODE_CONDITIONAL)
    elif action == "raster":
        source = str(spec.get("source", ""))
        encoded = source.encode("utf-8")
        if len(encoded) > 19:
            raise ValueError("raster source longer than 19 bytes")
        blend[OFF_RASTER_SOURCE:OFF_RASTER_SOURCE + 20] = encoded + b"\0" * (20 - len(encoded))
        struct.pack_into("<i", blend, OFF_RASTER_INSTANCE, int(spec.get("instance", 0)))
        if source:
            struct.pack_into("<i", blend, OFF_RASTER_ID, int(spec.get("mask_id", BLEND_RASTER_ID)))
            struct.pack_into("<I", blend, OFF_MODE, MODE_ENABLED | MODE_RASTER)
        else:
            struct.pack_into("<i", blend, OFF_RASTER_ID, INVALID_MASKID)
            struct.pack_into("<I", blend, OFF_MODE, MODE_ENABLED)
        struct.pack_into("<i", blend, OFF_RASTER_INVERT, 1 if spec.get("invert") else 0)
    elif action == "blend":
        # the blending box (blend_gui.c): blend mode + reverse flag + fulcrum; a blend on an instance without any
        # mask turns on "uniformly" (DEVELOP_MASK_ENABLED), like MaskEditor.setBlendMode
        mode = int(spec["mode"]) | (BLEND_REVERSE if spec.get("reverse") else 0)
        struct.pack_into("<I", blend, OFF_BLEND_MODE, mode)
        struct.pack_into("<f", blend, OFF_BLEND_PARAMETER, float(spec.get("parameter", 0.0)))
        if struct.unpack_from("<I", blend, OFF_MODE)[0] == 0:
            struct.pack_into("<I", blend, OFF_MODE, MODE_ENABLED)
    else:
        raise ValueError(f"unknown action {action}")

    for offset, value in spec.get("set_float", []):
        struct.pack_into("<f", params, int(offset), float(value))
    for offset, value in spec.get("set_int", []):
        struct.pack_into("<i", params, int(offset), int(value))
    for offset, value in spec.get("set_blend_float", []):
        struct.pack_into("<f", blend, int(offset), float(value))
    for offset, value in spec.get("set_blend_int", []):
        struct.pack_into("<i", blend, int(offset), int(value))
    if spec.get("opacity") is not None:
        struct.pack_into("<f", blend, OFF_OPACITY, float(spec["opacity"]))
    return params, bytes(blend), forms_out


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("xmp", type=Path)
    parser.add_argument("operation")
    parser.add_argument("priority", type=int)
    parser.add_argument("out_prefix", type=Path)
    parser.add_argument("--spec", type=Path, required=True, help="JSON action spec")
    args = parser.parse_args()
    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    params, blend, forms = build(args.xmp, args.operation, args.priority, spec)
    args.out_prefix.with_suffix(".params.bin").write_bytes(params)
    args.out_prefix.with_suffix(".blend.bin").write_bytes(blend)
    forms_path = None
    if forms is not None:
        forms_path = args.out_prefix.with_suffix(".forms.tlv")
        forms_path.write_bytes(cx.encode_mask_forms(forms))
    print(json.dumps({
        "operation": args.operation, "priority": args.priority,
        "params": str(args.out_prefix.with_suffix(".params.bin")),
        "blend": str(args.out_prefix.with_suffix(".blend.bin")),
        "forms": str(forms_path) if forms_path else None,
        "maskId": struct.unpack_from("<i", blend, OFF_MASK_ID)[0],
        "formCount": len(forms) if forms is not None else None,
    }))


if __name__ == "__main__":
    main()
