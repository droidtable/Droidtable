# SPDX-License-Identifier: GPL-3.0-or-later
"""Build one retouch mask-edit probe for the host default probe.

Unlike the other modules, retouch v3 keeps each drawn form's per-form settings (scale,
algorithm, blur, fill, distort_mode) inside its 13260-byte params blob (rt_forms[300] x 44
bytes at offset 0), while the drawn shapes themselves and the clone/heal source point
(mask_src) live in the ordinary blend/forms payload. This script writes, next to
OUT_PREFIX:

  OUT_PREFIX.params.bin   the 13260-byte retouch v3 params: the module scalars plus one
                          rt_forms entry per spec form (distort_mode 2, as the app writes)
  OUT_PREFIX.blend.bin    the new 420-byte blendop_params (default RGB blend for the chosen
                          colorspace, mask mode on, mask_id = the group form)
  OUT_PREFIX.forms.tlv    the complete resulting form list (group + shapes, with mask_src)

SPEC is a JSON object with:
  "colorspace": 4 (scene) or 3 (display) RGB for the blend blob
  module scalars: "algorithm" (default 2 = heal), "num_scales", "curr_scale", "merge_from",
                  "blur_type", "blur_radius", "fill_mode", "fill_color" [r,g,b], "fill_brightness"
  "forms": [{"formid", "kind": circle|ellipse|path|brush|gradient, "name", "points",
             "scale", "algorithm", "blur_type", "blur_radius", "fill_mode", "fill_color",
             "fill_brightness", "source": [x, y] (clone/heal source, mask_src), "state",
             "opacity"}]

Prints a JSON summary with the file paths.
"""

import argparse
import json
import struct
from pathlib import Path

import compare_xmp_semantics as cx
from prepare_mask_edit import MASK_VERSION, SHAPE_TYPE, STATE_USE_SHOW, group_point, pack_shape_points

RETOUCH_SIZE = 13260
FORM_SLOTS, FORM_SIZE = 300, 44
OFF_ALGORITHM, OFF_NUM_SCALES, OFF_CURR_SCALE, OFF_MERGE_FROM = 13200, 13204, 13208, 13212
OFF_BLUR_TYPE, OFF_BLUR_RADIUS, OFF_FILL_MODE, OFF_FILL_COLOR, OFF_FILL_BRIGHTNESS = 13228, 13232, 13236, 13240, 13252

OFF_MODE, OFF_MASK_ID = 0, 24
MODE_ENABLED, MODE_MASK = 1, 2


def rt_form_entry(spec_form):
    color = list(spec_form.get("fill_color", [0.0, 0.0, 0.0]))
    return struct.pack(
        "<iiii f i fff f i".replace(" ", ""),
        int(spec_form["formid"]), int(spec_form.get("scale", 0)), int(spec_form.get("algorithm", 2)),
        int(spec_form.get("blur_type", 0)), float(spec_form.get("blur_radius", 10.0)),
        int(spec_form.get("fill_mode", 0)),
        float(color[0]), float(color[1]), float(color[2]),
        float(spec_form.get("fill_brightness", 0.0)), 2,  # distort_mode 2: written after v1
    )


def build(spec):
    params = bytearray(RETOUCH_SIZE)
    struct.pack_into("<i", params, OFF_ALGORITHM, int(spec.get("algorithm", 2)))
    struct.pack_into("<i", params, OFF_NUM_SCALES, int(spec.get("num_scales", 0)))
    struct.pack_into("<i", params, OFF_CURR_SCALE, int(spec.get("curr_scale", 0)))
    struct.pack_into("<i", params, OFF_MERGE_FROM, int(spec.get("merge_from", 0)))
    struct.pack_into("<i", params, OFF_BLUR_TYPE, int(spec.get("blur_type", 0)))
    struct.pack_into("<f", params, OFF_BLUR_RADIUS, float(spec.get("blur_radius", 10.0)))
    struct.pack_into("<i", params, OFF_FILL_MODE, int(spec.get("fill_mode", 0)))
    color = list(spec.get("fill_color", [0.0, 0.0, 0.0]))
    for i, c in enumerate(color[:3]):
        struct.pack_into("<f", params, OFF_FILL_COLOR + 4 * i, float(c))
    struct.pack_into("<f", params, OFF_FILL_BRIGHTNESS, float(spec.get("fill_brightness", 0.0)))
    struct.pack_into("<i", params, 13256, 2000)  # max_heal_iter, no slider

    forms = []
    formids = [int(f["formid"]) for f in spec["forms"]]
    if len(set(formids)) != len(formids) or any(i <= 0 for i in formids):
        raise ValueError("form ids must be positive and unique")
    group_id = max(formids + [0]) + 1
    kids = []
    for f in spec["forms"]:
        kind = f["kind"]
        if kind not in SHAPE_TYPE or kind == "group":
            raise ValueError(f"unsupported shape kind {kind}")
        state = int(f.get("state", STATE_USE_SHOW))
        if f.get("union"):
            state |= 8
        kids.append((int(f["formid"]), group_id, state, float(f.get("opacity", 1.0))))
        forms.append({
            "formid": int(f["formid"]), "type": SHAPE_TYPE[kind], "name": f.get("name", f"{kind} #1"),
            "version": MASK_VERSION, "source": tuple(f.get("source", [0.0, 0.0])),
            "nb": len(f["points"]), "points": pack_shape_points(kind, f["points"]),
        })
        slot = formids.index(int(f["formid"]))
        params[slot * FORM_SIZE:(slot + 1) * FORM_SIZE] = rt_form_entry(f)
    group = {
        "formid": group_id, "type": SHAPE_TYPE["group"], "name": "group `retouch'",
        "version": MASK_VERSION, "source": (0.0, 0.0), "nb": len(kids),
        "points": b"".join(group_point(*k) for k in kids),
    }
    forms.insert(0, group)

    blend = bytearray.fromhex(cx.default_blend_params("retouch", int(spec.get("colorspace", 4))))
    struct.pack_into("<I", blend, OFF_MODE, MODE_ENABLED | MODE_MASK)
    struct.pack_into("<i", blend, OFF_MASK_ID, group_id)
    return bytes(params), bytes(blend), cx.encode_mask_forms(forms), group_id


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out_prefix", type=Path)
    parser.add_argument("--spec", type=Path, required=True, help="JSON edit spec")
    args = parser.parse_args()
    spec = json.loads(args.spec.read_text(encoding="utf-8"))
    params, blend, forms, group_id = build(spec)
    args.out_prefix.with_suffix(".params.bin").write_bytes(params)
    args.out_prefix.with_suffix(".blend.bin").write_bytes(blend)
    forms_path = args.out_prefix.with_suffix(".forms.tlv")
    forms_path.write_bytes(forms)
    print(json.dumps({
        "params": str(args.out_prefix.with_suffix(".params.bin")),
        "blend": str(args.out_prefix.with_suffix(".blend.bin")),
        "forms": str(forms_path),
        "maskId": group_id, "formCount": len(cx.decode_mask_forms(forms)),
    }))


if __name__ == "__main__":
    main()
