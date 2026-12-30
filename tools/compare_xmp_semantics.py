# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare darktable XMP sidecars by RDF/XMP semantics, not serialized bytes."""

import argparse
import base64
import binascii
import copy
import hashlib
import json
import re
import struct
import sys
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path


DT_NS = "http://darktable.sf.net/"
RDF_NS = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
XML_NS = "http://www.w3.org/XML/1998/namespace"
CONTROL_ATTRIBUTES = {
    f"{{{RDF_NS}}}about",
    f"{{{RDF_NS}}}nodeID",
    f"{{{RDF_NS}}}ID",
}
RDF_CONTAINERS = {
    f"{{{RDF_NS}}}Alt",
    f"{{{RDF_NS}}}Bag",
    f"{{{RDF_NS}}}Description",
    f"{{{RDF_NS}}}Seq",
}
MAX_SIDECAR_BYTES = 4 * 1024 * 1024
MAX_PARAMETER_BYTES = 16 * 1024 * 1024
PARAMETER_PROPERTIES = {
    "params", "blendop_params", "mask_points", "mask_src",
    "history_basic_hash", "history_auto_hash", "history_current_hash",
}
DTD_DECLARATION = re.compile(br"<!\s*(?:DOCTYPE|ENTITY)\b")


class XmpError(ValueError):
    """The sidecar cannot be safely parsed or its native payload is invalid."""


def _decode_payload(value):
    try:
        if value.startswith("gz"):
            if len(value) < 5 or not value[2:4].isdigit() or value[2:4] == "00":
                raise XmpError("invalid compressed native parameter encoding")
            compressed = base64.b64decode(value[4:], validate=True)
            decoder = zlib.decompressobj()
            payload = decoder.decompress(compressed, MAX_PARAMETER_BYTES + 1)
            if (len(payload) > MAX_PARAMETER_BYTES or not decoder.eof
                    or decoder.unused_data or decoder.unconsumed_tail):
                raise XmpError("compressed native parameter payload exceeds limits or is incomplete")
        else:
            payload = binascii.unhexlify(value)
    except (ValueError, binascii.Error, zlib.error) as error:
        raise XmpError("invalid native parameter payload") from error
    return payload


def _parameter_payload(value):
    payload = _decode_payload(value)
    return {
        "$bytes": len(payload),
        "sha256": hashlib.sha256(payload).hexdigest(),
    }


def _value(name, value):
    namespace, separator, local_name = name[1:].partition("}") if name.startswith("{") else ("", "", name)
    if separator and namespace == DT_NS and local_name in PARAMETER_PROPERTIES:
        return _parameter_payload(value)
    return value


def _property_element_value(element):
    if not element.attrib and not len(element) and element.tag not in RDF_CONTAINERS:
        value = element.text or ""
        return _value(element.tag, value)
    return _canonical_element(element)


def _canonical_element(element):
    if not isinstance(element.tag, str):
        return None

    name = element.tag
    attributes = []
    children = []

    if name == f"{{{RDF_NS}}}Description":
        subject = {}
        properties = {}
        for key, value in element.attrib.items():
            canonical_value = _value(key, value)
            if key in CONTROL_ATTRIBUTES or key == f"{{{XML_NS}}}lang":
                subject[key] = canonical_value
            else:
                properties.setdefault(key, []).append(canonical_value)
        for child in element:
            canonical_child = _property_element_value(child)
            if canonical_child is not None:
                properties.setdefault(child.tag, []).append(canonical_child)
        for values in properties.values():
            values.sort(key=_json_key)
        return {
            "name": name,
            "subject": subject,
            "properties": properties,
        }

    for key, value in element.attrib.items():
        attributes.append((key, _value(key, value)))
    for child in element:
        canonical_child = _canonical_element(child)
        if canonical_child is not None:
            children.append(canonical_child)

    if name == f"{{{RDF_NS}}}RDF":
        children.sort(key=_json_key)
    elif name in (f"{{{RDF_NS}}}Bag", f"{{{RDF_NS}}}Alt"):
        children.sort(key=_json_key)

    text = element.text
    if children and text is not None and not text.strip():
        text = None
    if text is not None:
        text = _value(name, text)
    tail = element.tail
    if tail is not None and not tail.strip():
        tail = None

    return {
        "name": name,
        "attributes": dict(attributes),
        "text": text,
        "children": children,
        "tail": tail,
    }


def _json_key(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))


def canonical_xmp(source):
    """Return a deterministic representation of an XMP file or XML byte string."""
    if isinstance(source, (str, Path)):
        try:
            data = Path(source).read_bytes()
        except OSError as error:
            raise XmpError(f"cannot read sidecar: {error}") from error
    else:
        data = bytes(source)

    if not data or len(data) > MAX_SIDECAR_BYTES:
        raise XmpError(f"sidecar must be nonempty and at most {MAX_SIDECAR_BYTES} bytes")
    if DTD_DECLARATION.search(data):
        raise XmpError("DTD and entity declarations are not supported")
    try:
        root = ET.fromstring(data)
    except ET.ParseError as error:
        raise XmpError(f"invalid XML: {error}") from error

    versioned_descriptions = root.findall(f".//{{{RDF_NS}}}Description[@{{{DT_NS}}}xmp_version]")
    if len(versioned_descriptions) != 1 or versioned_descriptions[0].get(f"{{{DT_NS}}}xmp_version") != "5":
        raise XmpError("expected exactly one darktable xmp_version=5 description")

    model = _canonical_element(root)
    if model is None:
        raise XmpError("sidecar has no document element")
    return model


def _differences(left, right, path=""):
    if type(left) is not type(right):
        yield path or "/"
    elif isinstance(left, dict):
        for key in sorted(left.keys() | right.keys()):
            child_path = f"{path}/{key.replace('~', '~0').replace('/', '~1')}"
            if key not in left or key not in right:
                yield child_path
            else:
                yield from _differences(left[key], right[key], child_path)
    elif isinstance(left, list):
        if len(left) != len(right):
            yield f"{path}/length"
        for index, (left_item, right_item) in enumerate(zip(left, right)):
            yield from _differences(left_item, right_item, f"{path}/{index}")
    elif left != right:
        yield path or "/"


def compare_xmp(left, right):
    """Return equality and changed semantic paths without exposing property values."""
    left_model = canonical_xmp(left)
    right_model = canonical_xmp(right)
    paths = list(_differences(left_model, right_model))
    return {"equal": not paths, "differenceCount": len(paths), "differences": paths}


def compare_edit(before, after, operation, params_path, priority):
    """Allow exactly one new history entry with the requested native parameters."""
    if operation not in {"exposure", "bilat"}:
        raise XmpError("unsupported edit operation")
    # Validate both inputs before constructing the independent expected model.
    canonical_xmp(before)
    canonical_xmp(after)
    source = ET.parse(before).getroot()
    candidate = ET.parse(after).getroot()
    dt, rdf = f"{{{DT_NS}}}", f"{{{RDF_NS}}}"
    description = source.find(f".//{rdf}Description[@{dt}xmp_version]")
    actual = candidate.find(f".//{rdf}Description[@{dt}xmp_version]")
    history = description.find(f"./{dt}history/{rdf}Seq")
    if history is None or int(description.get(dt + "history_end")) != len(history):
        raise XmpError("edit requires a complete active history")
    matches = [item for item in history if item.get(dt + "operation") == operation
               and int(item.get(dt + "multi_priority")) == priority]
    if not matches:
        raise XmpError("edited instance is not present")
    appended = copy.deepcopy(matches[-1])
    appended.set(dt + "num", str(len(history)))
    appended.set(dt + "params", Path(params_path).read_bytes().hex())
    history.append(appended)
    description.set(dt + "history_end", str(len(history)))
    current_hash = actual.get(dt + "history_current_hash")
    if current_hash is None or _parameter_payload(current_hash)["$bytes"] != 16:
        raise XmpError("edited sidecar must contain a native 16-byte current history hash")
    description.set(dt + "history_current_hash", current_hash)
    return compare_xmp(ET.tostring(source), ET.tostring(candidate))


# Native default blend state of a module enabled by its first edit (bilat, sharpen), as written by desktop
# darktable 5.6.2 in the fixtures; blendop_version 14.
DEFAULT_BLEND_PARAMS = (
    "000000000200000018000000000000000000c84200000000000000000000000000000000"
    "050000000000000000000000000000000000000001000000000000000000000000000000"
    "000000000000803f0000803f00000000000000000000803f0000803f0000000000000000"
    "0000803f0000803f00000000000000000000803f0000803f00000000000000000000803f"
    "0000803f00000000000000000000803f0000803f00000000000000000000803f0000803f"
    "00000000000000000000803f0000803f00000000000000000000803f0000803f00000000"
    "000000000000803f0000803f00000000000000000000803f0000803f0000000000000000"
    "0000803f0000803f00000000000000000000803f0000803f00000000000000000000803f"
    "0000803f00000000000000000000803f0000803f00000000000000000000803f0000803f"
    "000000000000000000000000000000000000000000000000000000000000000000000000"
    "000000000000000000000000000000000000000000000000000000000000000000000000"
    "00000000000000000000000000000000ffffffff00000000"
)
DEFAULT_BLEND_VERSION = "14"


RGB_BLEND_OPERATIONS = {"colorbalancergb", "exposure", "channelmixerrgb", "vignette", "toneequal", "sigmoid", "primaries", "colorequal", "hazeremoval", "cacorrectrgb", "censorize", "blurs", "colorharmonizer", "retouch", "denoiseprofile", "graduatednd", "agx", "filmicrgb", "diffuse", "rgbcurve", "rgblevels"}
NO_BLEND_OPERATIONS = {"temperature", "crop", "ashift", "lens", "cacorrect", "enlargecanvas", "borders", "rasterfile", "rawprepare", "demosaic", "colorin", "colorout"}
# Modules whose blend_colorspace() is raw (highlights and hotpixels: default_colorspace without a pipe), in every workflow.
RAW_BLEND_OPERATIONS = {"highlights", "hotpixels"}


def default_blend_params(operation, colorspace=4):
    """darktable blend.c default: Lab (2) for Lab modules, none (0) without blending, raw (1) for raw modules,
    display/scene RGB (3/4)."""
    params = bytearray.fromhex(DEFAULT_BLEND_PARAMS)
    if operation in NO_BLEND_OPERATIONS:
        struct.pack_into("<i", params, 4, 0)
        return params.hex()
    if operation in RAW_BLEND_OPERATIONS:
        struct.pack_into("<i", params, 4, 1)
        return params.hex()
    if operation not in RGB_BLEND_OPERATIONS:
        return DEFAULT_BLEND_PARAMS
    if colorspace not in (3, 4):
        raise XmpError("unexpected default RGB blend colorspace")
    struct.pack_into("<i", params, 4, colorspace)
    if colorspace == 4:
        for offset in (356, 360, 372, 376):
            struct.pack_into("<f", params, offset, -6.64385619)
    return params.hex()


EDITABLE_OPERATIONS = {"exposure", "bilat", "sharpen", "temperature", "channelmixerrgb", "colorbalancergb", "flip", "crop",
                       "highlights", "ashift", "lens", "vignette", "toneequal", "sigmoid", "primaries", "colorequal", "nlmeans", "hazeremoval", "hotpixels", "cacorrect", "cacorrectrgb", "grain", "censorize", "blurs", "enlargecanvas", "borders", "colorharmonizer", "retouch", "denoiseprofile", "rasterfile", "graduatednd", "agx", "filmicrgb", "atrous", "diffuse", "rawprepare", "demosaic", "colorin", "colorout", "rgbcurve", "rgblevels", "bloom"}


# --- mask form list TLV (Roadmap_mask.md M1/M2; the same wire format the Kotlin side uses in
# droidtable.storage.Masks.encodeForms/decodeForms) -------------------------------------
# u32 version (=1), u32 count, then per form: i32 formid, i32 type, char[128] name (UTF-8,
# zero-padded), i32 version, f32 source[2], i32 nb, u8 points[nb * pointStructSize(shape)].
MASK_POINT_SIZES = {1: 16, 2: 36, 4: 16, 16: 28, 32: 28, 64: 44}  # circle, path, group, gradient, ellipse, brush
MASK_SHAPE_MASK = 0x77  # the shape bits of dt_masks_type_t, CLONE/NON_CLONE stripped
MASK_TLV_VERSION = 1
MASK_TLV_MAX_FORMS = 1024
MASK_TLV_MAX_BYTES = 1024 * 1024
MASK_GROUP = 4


def decode_mask_forms(data):
    """Decode the mask form list TLV; every byte must be consumed and form ids unique and positive."""
    if len(data) < 8 or len(data) > MASK_TLV_MAX_BYTES:
        raise XmpError("invalid mask forms TLV size")
    version, count = struct.unpack_from("<II", data, 0)
    if version != MASK_TLV_VERSION:
        raise XmpError("unsupported mask forms TLV version")
    if count > MASK_TLV_MAX_FORMS:
        raise XmpError("invalid mask forms count")
    pos = 8
    forms = []
    for _ in range(count):
        if pos + 152 > len(data):
            raise XmpError("truncated mask form header")
        formid, ftype = struct.unpack_from("<ii", data, pos)
        name = data[pos + 8:pos + 136].split(b"\0", 1)[0].decode("utf-8")
        fversion, = struct.unpack_from("<i", data, pos + 136)
        source = struct.unpack_from("<ff", data, pos + 140)
        nb, = struct.unpack_from("<i", data, pos + 148)
        blob_len = nb * MASK_POINT_SIZES.get(ftype & MASK_SHAPE_MASK, 0)
        if nb < 0 or pos + 152 + blob_len > len(data):
            raise XmpError("truncated mask form points")
        forms.append({
            "formid": formid, "type": ftype, "name": name, "version": fversion,
            "source": source, "nb": nb, "points": bytes(data[pos + 152:pos + 152 + blob_len]),
        })
        pos += 152 + blob_len
    if pos != len(data):
        raise XmpError("trailing bytes in mask forms TLV")
    ids = [f["formid"] for f in forms]
    if any(i <= 0 for i in ids) or len(set(ids)) != len(ids):
        raise XmpError("invalid or duplicate mask form id")
    return forms


def encode_mask_forms(forms):
    """Encode a form list (dicts as returned by decode_mask_forms) to the TLV wire format."""
    if len(forms) > MASK_TLV_MAX_FORMS:
        raise XmpError("too many mask forms")
    out = bytearray(struct.pack("<II", MASK_TLV_VERSION, len(forms)))
    for f in forms:
        name = f["name"].encode("utf-8")[:128].ljust(128, b"\0")
        out += struct.pack("<ii", f["formid"], f["type"])
        out += name
        out += struct.pack("<i", f["version"])
        out += struct.pack("<ff", *f["source"])
        out += struct.pack("<i", f["nb"])
        out += f["points"]
    if len(out) > MASK_TLV_MAX_BYTES:
        raise XmpError("mask forms TLV too large")
    return bytes(out)


def _append_mask_rows(description, forms, num):
    """Append the expected masks_history rows of a mask edit: one per form, all with [num]."""
    if not forms:
        return
    dt, rdf = f"{{{DT_NS}}}", f"{{{RDF_NS}}}"
    masks = description.find(f"./{dt}masks_history")
    if masks is None:
        masks = ET.SubElement(description, f"{dt}masks_history")
    seq = masks.find(f"./{rdf}Seq")
    if seq is None:
        seq = ET.SubElement(masks, f"{rdf}Seq")
    for f in forms:
        li = ET.SubElement(seq, f"{rdf}li")
        li.set(dt + "mask_num", str(num))
        li.set(dt + "mask_id", str(f["formid"]))
        li.set(dt + "mask_type", str(f["type"]))
        li.set(dt + "mask_name", f["name"])
        li.set(dt + "mask_version", str(f["version"]))
        li.set(dt + "mask_points", f["points"].hex())
        li.set(dt + "mask_nb", str(f["nb"]))
        li.set(dt + "mask_src", struct.pack("<ff", *f["source"]).hex())


def compare_edits(before, after, edits):
    """Allow exactly the listed edits, in order, one appended history item each.

    Each edit is {"operation", "params" (path), "priority", "enabled" (bool, default true; not for new), "new" (bool),
    "modversion" (new only)}. An edit of an
    instance already in the history copies its last item; a new instance (a module the history did not contain,
    switched on by its first edit) is a copy of the last history item with the documented defaults.

    A mask edit (Roadmap_mask.md M1-M3) additionally carries "blend" (path to the new 420-byte
    blendop_params) and optionally "masks_tlv" (path to the complete resulting form list in the TLV
    format of encode_mask_forms/decode_mask_forms): the appended history item gets the new blendop
    blob, and masks_history gains one row per form with that item's num. A drawn-mask edit never
    folds into the last item (include_masks forces a new item); only a parametric-only edit without
    forms merges when the params are equal."""
    canonical_xmp(before)
    canonical_xmp(after)
    source = ET.parse(before).getroot()
    candidate = ET.parse(after).getroot()
    dt, rdf = f"{{{DT_NS}}}", f"{{{RDF_NS}}}"
    description = source.find(f".//{rdf}Description[@{dt}xmp_version]")
    actual = candidate.find(f".//{rdf}Description[@{dt}xmp_version]")
    history = description.find(f"./{dt}history/{rdf}Seq")
    if history is None or int(description.get(dt + "history_end")) != len(history):
        raise XmpError("edit requires a complete active history")
    if sum(1 for edit in edits if edit.get("masks_tlv")) > 1:
        raise XmpError("at most one edit with drawn mask forms can be saved together")
    for edit in edits:
        operation, priority = edit["operation"], int(edit["priority"])
        if operation not in EDITABLE_OPERATIONS:
            raise XmpError("unsupported edit operation")
        params = Path(edit["params"]).read_bytes().hex()
        blend = None
        mask_forms = None
        if edit.get("blend") is not None:
            blend = Path(edit["blend"]).read_bytes()
            if len(blend) != 420:
                raise XmpError("blend params must be 420 bytes at version 14")
        if edit.get("masks_tlv") is not None:
            if blend is None:
                raise XmpError("mask forms require blend params")
            mask_forms = decode_mask_forms(Path(edit["masks_tlv"]).read_bytes())
            mask_id = struct.unpack_from("<i", blend, 24)[0]
            if not mask_forms:
                if mask_id != 0:
                    raise XmpError("clearing all forms requires mask_id 0")
            elif mask_id != 0 and not any(f["formid"] == mask_id and (f["type"] & MASK_SHAPE_MASK) == MASK_GROUP
                                         for f in mask_forms):
                raise XmpError("drawn mask requires its group form in the list")
        if edit.get("new"):
            if any(item.get(dt + "operation") == operation and int(item.get(dt + "multi_priority")) == priority
                   for item in history):
                raise XmpError("instance is already in the history")
            appended = copy.deepcopy(list(history)[-1])
            appended.set(dt + "operation", operation)
            appended.set(dt + "enabled", "1")
            appended.set(dt + "modversion", str(edit["modversion"]))
            appended.set(dt + "multi_name", "")
            appended.set(dt + "multi_name_hand_edited", "0")
            appended.set(dt + "multi_priority", str(priority))
            appended.set(dt + "blendop_version", DEFAULT_BLEND_VERSION)
            colorspace = 4
            if operation in RGB_BLEND_OPERATIONS:
                actual_history = actual.find(f"./{dt}history/{rdf}Seq")
                if actual_history is None or len(actual_history) <= len(history):
                    raise XmpError("missing new module history item")
                blend = _decode_payload(list(actual_history)[len(history)].get(dt + "blendop_params"))
                if len(blend) != 420:
                    raise XmpError("unexpected default RGB blend size")
                colorspace = struct.unpack_from("<i", blend, 4)[0]
            appended.set(dt + "blendop_params", default_blend_params(operation, colorspace))
        elif edit.get("instance"):
            # a further instance of a module already in the history (darktable's "multiple instances"):
            # clone its last history item (blend state included), retag the new priority, blank the name
            matches = [item for item in history if item.get(dt + "operation") == operation]
            if not matches:
                raise XmpError("operation is not in the history")
            if any(int(item.get(dt + "multi_priority")) == priority for item in matches):
                raise XmpError("instance is already in the history")
            appended = copy.deepcopy(matches[-1])
            appended.set(dt + "multi_priority", str(priority))
            appended.set(dt + "multi_name", "")
            appended.set(dt + "multi_name_hand_edited", "0")
            appended.set(dt + "enabled", "1" if edit.get("enabled", True) else "0")
            # the writer adds iop_order_list once the pipe has multiple instances: adopt the candidate's
            actual_list = actual.get(dt + "iop_order_list")
            if actual_list is not None:
                if f"{operation},{priority}" not in actual_list:
                    raise XmpError("new instance missing from the candidate iop_order_list")
                description.set(dt + "iop_order_list", actual_list)
        else:
            matches = [item for item in history if item.get(dt + "operation") == operation
                       and int(item.get(dt + "multi_priority")) == priority]
            if not matches:
                raise XmpError("edited instance is not present")
            enabled = "1" if edit.get("enabled", True) else "0"
            name = edit.get("name")
            last = list(history)[-1]
            if mask_forms is None and matches[-1] is last and _decode_payload(last.get(dt + "params")) == bytes.fromhex(params):
                # darktable folds an edit with equal params into the last history item of the instance: it changes
                # in place (switching a module on or off right after its last change); nothing is appended.
                # A drawn-mask edit never merges (include_masks forces a new item that snapshots the form
                # set), so it appends below even with equal params.
                last.set(dt + "enabled", enabled)
                if name is not None:
                    last.set(dt + "multi_name", name)
                    last.set(dt + "multi_name_hand_edited", "0" if not name else "1")
                if blend is not None:
                    last.set(dt + "blendop_version", DEFAULT_BLEND_VERSION)
                    last.set(dt + "blendop_params", blend.hex())
                continue
            appended = copy.deepcopy(matches[-1])
            # "enabled" (default true) is the instance's state after the edit; switching a module off or on is an edit
            appended.set(dt + "enabled", enabled)
        appended.set(dt + "num", str(len(history)))
        appended.set(dt + "params", params)
        if edit.get("name") is not None:
            appended.set(dt + "multi_name", edit["name"])
            appended.set(dt + "multi_name_hand_edited", "0" if not edit["name"] else "1")
        if blend is not None:
            appended.set(dt + "blendop_version", DEFAULT_BLEND_VERSION)
            appended.set(dt + "blendop_params", blend.hex())
            if mask_forms is not None:
                _append_mask_rows(description, mask_forms, len(history))
        history.append(appended)
    description.set(dt + "history_end", str(len(history)))
    current_hash = actual.get(dt + "history_current_hash")
    if current_hash is None or _parameter_payload(current_hash)["$bytes"] != 16:
        raise XmpError("edited sidecar must contain a native 16-byte current history hash")
    description.set(dt + "history_current_hash", current_hash)
    return compare_xmp(ET.tostring(source), ET.tostring(candidate))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path, help="original XMP sidecar")
    parser.add_argument("after", type=Path, help="round-tripped XMP sidecar")
    parser.add_argument("--json", action="store_true", help="print a JSON report")
    parser.add_argument("--edit-operation", choices=["exposure", "bilat"])
    parser.add_argument("--edit-params", type=Path)
    parser.add_argument("--instance-priority", type=int, default=0)
    parser.add_argument("--edits-json", type=Path,
                        help="JSON list of edits (operation, params, priority, new, modversion) for several edits")
    arguments = parser.parse_args(argv)
    if arguments.edits_json and arguments.edit_operation:
        parser.error("--edits-json replaces --edit-operation")
    if bool(arguments.edit_operation) != bool(arguments.edit_params):
        parser.error("--edit-operation and --edit-params must be supplied together")

    try:
        if arguments.edits_json:
            report = compare_edits(arguments.before, arguments.after, json.loads(arguments.edits_json.read_text(encoding="utf-8-sig")))
        elif arguments.edit_operation:
            report = compare_edit(arguments.before, arguments.after, arguments.edit_operation,
                                  arguments.edit_params, arguments.instance_priority)
        else:
            report = compare_xmp(arguments.before, arguments.after)
    except XmpError as error:
        print(f"XMP comparison failed: {error}", file=sys.stderr)
        return 2

    if arguments.json:
        print(json.dumps(report, indent=2))
    elif report["equal"]:
        print("XMP sidecars are semantically equal.")
    else:
        print(f"XMP sidecars differ at {report['differenceCount']} semantic path(s):")
        for path in report["differences"]:
            print(f"  {path}")
    return 0 if report["equal"] else 1


if __name__ == "__main__":
    sys.exit(main())
