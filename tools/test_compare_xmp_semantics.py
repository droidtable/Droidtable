# SPDX-License-Identifier: GPL-3.0-or-later
import base64
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

from compare_xmp_semantics import (DEFAULT_BLEND_PARAMS, XmpError, canonical_xmp, compare_edit, compare_edits,
                                   compare_xmp, decode_mask_forms, encode_mask_forms)
from prepare_host_edit_params import prepare


DT = "http://darktable.sf.net/"
RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"


def sidecar(history, metadata="", order="0"):
    return f"""<?xml version="1.0"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" xmlns:rdf="{RDF}" xmlns:dt="{DT}" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <rdf:RDF><rdf:Description rdf:about="" dt:xmp_version="5" dt:history_end="1" dt:iop_order_version="{order}">
    <dt:history><rdf:Seq>{history}</rdf:Seq></dt:history>{metadata}
  </rdf:Description></rdf:RDF>
</x:xmpmeta>""".encode()


def history_item(params, blend="00", number="0"):
    return f"""<rdf:li dt:num="{number}" dt:operation="exposure" dt:modversion="4"
      dt:multi_priority="0" dt:multi_name="" dt:enabled="1" dt:params="{params}"
      dt:blendop_params="{blend}" dt:blendop_version="5"/>"""


class CompareXmpSemanticsTest(unittest.TestCase):
    def test_ignores_xml_formatting_and_namespace_prefixes(self):
        first = sidecar(history_item("00"), '<dc:title><rdf:Alt><rdf:li xml:lang="en">Title</rdf:li></rdf:Alt></dc:title>')
        second = first.replace(b"x:", b"meta:").replace(
            b'xmlns:x="adobe:ns:meta/"',
            b'xmlns:meta="adobe:ns:meta/"',
        ).replace(b'xmlns:dt=', b'xmlns:darktable=').replace(
            b"dt:", b"darktable:",
        ).replace(b'<rdf:Description', b'<rdf:Description').replace(
            b'<rdf:Description rdf:about="" dt:xmp_version="5" dt:history_end="1" dt:iop_order_version="0">',
            b'<rdf:Description rdf:about="" dt:xmp_version="5" dt:history_end="1" dt:iop_order_version="0">\n',
        )
        self.assertTrue(compare_xmp(first, second)["equal"])

    def test_treats_description_properties_and_rdf_bag_items_as_unordered(self):
        first = sidecar(
            history_item("00"),
            '<dc:subject><rdf:Bag><rdf:li>one</rdf:li><rdf:li>two</rdf:li></rdf:Bag></dc:subject>'
            '<dc:title><rdf:Alt><rdf:li xml:lang="fr">Titre</rdf:li><rdf:li xml:lang="en">Title</rdf:li></rdf:Alt></dc:title>',
        )
        second = sidecar(
            history_item("00"),
            '<dc:title><rdf:Alt><rdf:li xml:lang="en">Title</rdf:li><rdf:li xml:lang="fr">Titre</rdf:li></rdf:Alt></dc:title>'
            '<dc:subject><rdf:Bag><rdf:li>two</rdf:li><rdf:li>one</rdf:li></rdf:Bag></dc:subject>',
        )
        self.assertTrue(compare_xmp(first, second)["equal"])

    def test_treats_simple_description_attribute_and_property_element_as_equivalent(self):
        first = sidecar(history_item("00"), '<dc:title>Title</dc:title>')
        second = sidecar(history_item("00"), '').replace(
            b'dt:iop_order_version="0"',
            b'dt:iop_order_version="0" dc:title="Title"',
        )
        self.assertTrue(compare_xmp(first, second)["equal"])

    def test_does_not_collapse_empty_rdf_container_to_empty_literal(self):
        first = sidecar(history_item("00"), "<dc:subject><rdf:Seq /></dc:subject>")
        second = sidecar(history_item("00"), "<dc:subject />")
        self.assertFalse(compare_xmp(first, second)["equal"])

    def test_preserves_rdf_sequence_order_and_reports_changed_path(self):
        first = sidecar(history_item("00", number="0") + history_item("11", number="1"))
        second = sidecar(history_item("11", number="0") + history_item("00", number="1"))
        report = compare_xmp(first, second)
        self.assertFalse(report["equal"])
        self.assertGreater(report["differenceCount"], 0)
        self.assertTrue(any("/children" in path or "/properties" in path for path in report["differences"]))

    def test_compares_native_parameter_bytes_across_hex_and_compressed_encodings(self):
        payload = bytes.fromhex("001122aaff")
        hex_value = payload.hex()
        compressed_value = "gz09" + base64.b64encode(zlib.compress(payload)).decode()
        first = canonical_xmp(sidecar(history_item(hex_value)))
        second = canonical_xmp(sidecar(history_item(compressed_value)))
        self.assertEqual(first, second)

    def test_decodes_mask_payloads_without_ignoring_real_changes(self):
        payload = b"\x00\x11\xaa"
        compressed = "gz09" + base64.b64encode(zlib.compress(payload)).decode()
        for field in ("mask_points", "mask_src"):
            original = sidecar(history_item("00"), f"<dt:{field}>{payload.hex()}</dt:{field}>")
            rewritten = sidecar(history_item("00"), f"<dt:{field}>{compressed}</dt:{field}>")
            self.assertTrue(compare_xmp(original, rewritten)["equal"])
            changed = sidecar(history_item("00"), f"<dt:{field}>0011ab</dt:{field}>")
            self.assertFalse(compare_xmp(original, changed)["equal"])
            with self.assertRaises(XmpError):
                canonical_xmp(sidecar(history_item("00"), f"<dt:{field}>gz00AAAA</dt:{field}>"))

    def test_edit_allows_only_requested_appended_params_and_current_hash(self):
        with tempfile.TemporaryDirectory() as directory:
            before, after, params = [Path(directory) / name for name in ("before.xmp", "after.xmp", "params")]
            before.write_bytes(sidecar(history_item("00"), "<dc:title>Keep</dc:title>"))
            params.write_bytes(b"\x11")
            candidate = sidecar(history_item("00") + history_item("11", number="1"),
                                "<dc:title>Keep</dc:title>").replace(
                b'dt:history_end="1"', b'dt:history_end="2" dt:history_current_hash="' + b"00" * 16 + b'"')
            after.write_bytes(candidate)
            self.assertTrue(compare_edit(before, after, "exposure", params, 0)["equal"])
            for modified in (candidate.replace(b">Keep<", b">Lost<"),
                             candidate.replace(b'dt:blendop_params="00"', b'dt:blendop_params="11"'),
                             candidate.replace(b'dt:params="11"', b'dt:params="22"')):
                after.write_bytes(modified)
                self.assertFalse(compare_edit(before, after, "exposure", params, 0)["equal"])

    def test_meaningful_probe_layout_and_disabled_instance_guards(self):
        with tempfile.TemporaryDirectory() as directory:
            xmp, params = [Path(directory) / name for name in ("input.xmp", "params")]
            payload = struct.pack("<iff ffii", 0, 0.0, 1.0, 50.0, -4.0, 0, 1)
            item = history_item(payload.hex(), blend="00000000").replace(
                'dt:modversion="4"', 'dt:modversion="7"')
            xmp.write_bytes(sidecar(item))
            prepare(xmp, "exposure", params)
            self.assertEqual(struct.unpack_from("<f", params.read_bytes(), 8)[0], 1.5)
            self.assertEqual(Path(str(params) + ".original").read_bytes(), payload)
            xmp.write_bytes(sidecar(item.replace('dt:modversion="7"', 'dt:modversion="6"')))
            with self.assertRaises(ValueError):
                prepare(xmp, "exposure", params)
            disabled = item.replace('dt:num="0"', 'dt:num="1"').replace('dt:enabled="1"', 'dt:enabled="0"')
            xmp.write_bytes(sidecar(item + disabled).replace(b'dt:history_end="1"', b'dt:history_end="2"'))
            with self.assertRaises(ValueError):
                prepare(xmp, "exposure", params)

    def test_probe_targets_requested_named_instance_not_last_operation(self):
        with tempfile.TemporaryDirectory() as directory:
            xmp, params = [Path(directory) / name for name in ("input.xmp", "params")]
            first_payload = struct.pack("<iff ffii", 0, 0.0, 1.0, 50.0, -4.0, 0, 1)
            second_payload = struct.pack("<iff ffii", 0, 0.0, 2.0, 50.0, -4.0, 0, 1)
            first = history_item(first_payload.hex(), blend="00000000").replace(
                'dt:modversion="4"', 'dt:modversion="7"')
            second = history_item(second_payload.hex(), blend="07000000", number="1").replace(
                'dt:modversion="4"', 'dt:modversion="7"').replace(
                'dt:multi_priority="0"', 'dt:multi_priority="1"').replace(
                'dt:multi_name=""', 'dt:multi_name="masked instance"')
            xmp.write_bytes(sidecar(first + second).replace(b'dt:history_end="1"', b'dt:history_end="2"'))
            for priority, expected_exposure, named, mask_mode in ((0, 1.5, False, 0), (1, 2.5, True, 7)):
                report = prepare(xmp, "exposure", params, priority)
                self.assertEqual(report["instancePriority"], priority)
                self.assertEqual(report["instanceNamed"], named)
                self.assertEqual(report["maskMode"], mask_mode)
                self.assertEqual(struct.unpack_from("<f", params.read_bytes(), 8)[0], expected_exposure)
            with self.assertRaises(ValueError):
                prepare(xmp, "exposure", params, 2)

    def test_edit_preserves_named_masked_instances_and_custom_order(self):
        with tempfile.TemporaryDirectory() as directory:
            before, after, params = [Path(directory) / name for name in ("before.xmp", "after.xmp", "params")]
            first = history_item("00").replace('dt:multi_name=""', 'dt:multi_name="first"')
            second = history_item("22", blend="aabb", number="1").replace(
                'dt:multi_priority="0"', 'dt:multi_priority="1"').replace(
                'dt:multi_name=""', 'dt:multi_name="masked"')
            masks = '<dt:masks_history><rdf:Seq><rdf:li dt:mask_points="0011"/></rdf:Seq></dt:masks_history>'
            original = sidecar(first + second, masks, order="0").replace(
                b'dt:history_end="1"', b'dt:history_end="2" dt:iop_order_list="exposure,1,exposure,0"')
            before.write_bytes(original)
            params.write_bytes(b"\x33")
            appended = second.replace('dt:num="1"', 'dt:num="2"').replace('dt:params="22"', 'dt:params="33"')
            candidate = original.replace(b'</rdf:Seq></dt:history>', appended.encode() + b'</rdf:Seq></dt:history>').replace(
                b'dt:history_end="2"', b'dt:history_end="3" dt:history_current_hash="' + b"00" * 16 + b'"')
            after.write_bytes(candidate)
            self.assertTrue(compare_edit(before, after, "exposure", params, 1)["equal"])
            corruptions = (
                (b'dt:mask_points="0011"', b'dt:mask_points="0012"'),
                (b'dt:multi_name="masked"', b'dt:multi_name="renamed"'),
                (b'dt:iop_order_list="exposure,1,exposure,0"', b'dt:iop_order_list="exposure,0,exposure,1"'),
                (b'dt:blendop_params="aabb"', b'dt:blendop_params="aabc"'),
            )
            for old, new in corruptions:
                after.write_bytes(candidate.replace(old, new))
                self.assertFalse(compare_edit(before, after, "exposure", params, 1)["equal"])
            after.write_bytes(candidate)
            self.assertFalse(compare_edit(before, after, "exposure", params, 0)["equal"])

    def test_detects_parameter_version_and_metadata_changes(self):
        original = sidecar(history_item("00"), '<dc:title>Before</dc:title>')
        changed = sidecar(history_item("00").replace('dt:modversion="4"', 'dt:modversion="5"'), '<dc:title>After</dc:title>')
        report = compare_xmp(original, changed)
        self.assertFalse(report["equal"])
        self.assertTrue(any("modversion" in path for path in report["differences"]))
        self.assertTrue(any("title" in path for path in report["differences"]))

    def test_rejects_malformed_xml_dtd_and_invalid_payloads(self):
        for source in (
            b"<not-closed>",
            b'<!DOCTYPE x [<!ENTITY e "expanded">]><x>&e;</x>',
            sidecar(history_item("not-hex")),
        ):
            with self.subTest(source=source[:40]):
                with self.assertRaises(XmpError):
                    canonical_xmp(source)

    def test_rejects_unsupported_serialization_version_and_oversized_payload(self):
        wrong_version = sidecar(history_item("00")).replace(b'dt:xmp_version="5"', b'dt:xmp_version="6"')
        oversized = "gz09" + base64.b64encode(zlib.compress(b"x" * (16 * 1024 * 1024 + 1))).decode()
        for source in (wrong_version, sidecar(history_item(oversized))):
            with self.subTest(source_size=len(source)):
                with self.assertRaises(XmpError):
                    canonical_xmp(source)

    def test_report_does_not_disclose_metadata_values(self):
        report = compare_xmp(
            sidecar(history_item("00"), '<dc:title>Private before</dc:title>'),
            sidecar(history_item("00"), '<dc:title>Private after</dc:title>'),
        )
        self.assertNotIn("Private before", str(report))
        self.assertNotIn("Private after", str(report))


class MaskEditsTest(unittest.TestCase):
    """Roadmap_mask.md M1: mask edits (blend blob + form list TLV) in compare_edits and the TLV codec."""

    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def write(self, name, data):
        path = self.root / name
        path.write_bytes(data if isinstance(data, bytes) else data.encode())
        return path

    def mask_li(self, formid, ftype, name, points, nb, num, version="6", src="0000000000000000"):
        return (f'<rdf:li dt:mask_num="{num}" dt:mask_id="{formid}" dt:mask_type="{ftype}" '
                f'dt:mask_name="{name}" dt:mask_version="{version}" dt:mask_points="{points.hex()}" '
                f'dt:mask_nb="{nb}" dt:mask_src="{src}"/>')

    def document(self, items, end, masks="", current_hash="00112233445566778899aabbccddeeff"):
        return sidecar("".join(items), masks).replace(
            b'dt:history_end="1"', f'dt:history_end="{end}" dt:history_current_hash="{current_hash}"'.encode())

    def item(self, operation, params, number, priority="0", blend=DEFAULT_BLEND_PARAMS, modversion="7"):
        return (f'<rdf:li dt:num="{number}" dt:operation="{operation}" dt:enabled="1" dt:modversion="{modversion}" '
                f'dt:params="{params}" dt:multi_name="" dt:multi_name_hand_edited="0" dt:multi_priority="{priority}" '
                f'dt:blendop_version="14" dt:blendop_params="{blend}"/>')

    @staticmethod
    def blend(mask_mode, mask_id, blendif=0):
        b = bytearray.fromhex(DEFAULT_BLEND_PARAMS)
        struct.pack_into("<I", b, 0, mask_mode)
        struct.pack_into("<i", b, 24, mask_id)
        struct.pack_into("<I", b, 28, blendif)
        return bytes(b)

    def circle_form(self, formid, num, cx=0.5, cy=0.5, r=0.1, border=0.02):
        return self.mask_li(formid, 1, f"circle #{formid}", struct.pack("<ffff", cx, cy, r, border), 1, num)

    def group_form(self, formid, num, children):
        points = b"".join(struct.pack("<iiif", fid, formid, state, 1.0) for fid, state in children)
        return self.mask_li(formid, 12, f"group `{formid}'", points, len(children), num)

    def test_tlv_round_trip_and_rejections(self):
        forms = [
            {"formid": 101, "type": 1, "name": "circle #1", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<ffff", 0.25, 0.5, 0.1, 0.02)},
            {"formid": 102, "type": 12, "name": "group `x'", "version": 6, "source": (0.5, 0.25), "nb": 2,
             "points": struct.pack("<iiif", 101, 102, 3, 1.0) + struct.pack("<iiif", 103, 102, 11, 0.5)},
            {"formid": 103, "type": 64, "name": "brush #1", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<10fi", *([0.1] * 10), 1)},
        ]
        tlv = encode_mask_forms(forms)
        decoded = decode_mask_forms(tlv)
        self.assertEqual([f["formid"] for f in forms], [f["formid"] for f in decoded])
        self.assertEqual(forms, decoded)
        self.assertEqual(tlv, encode_mask_forms(decoded))
        with self.assertRaises(XmpError):
            decode_mask_forms(tlv[:-1])
        with self.assertRaises(XmpError):
            decode_mask_forms(tlv + b"\x00")
        with self.assertRaises(XmpError):
            decode_mask_forms(struct.pack("<II", 2, 0))
        with self.assertRaises(XmpError):
            decode_mask_forms(encode_mask_forms([forms[0], forms[0]]))
        with self.assertRaises(XmpError):
            decode_mask_forms(encode_mask_forms([dict(forms[0], formid=0)]))

    def test_drawn_mask_edit_on_last_item_appends_item_and_rows_at_new_num(self):
        # include_masks never merges: even with params equal to the last item, the native writer appends
        # a new history item (num 2) and snapshots one masks_history row per form at num 2
        drawn = self.blend(3, 100)  # ENABLED | MASK, group 100
        base = [self.item("exposure", "0000803f", 0), self.item("exposure", "22", 1, blend=drawn.hex())]
        old_masks = self.circle_form(50, 1) + self.group_form(100, 1, [(50, 3)])
        before = self.write("before.xmp", self.document(base, 2, f"<dt:masks_history><rdf:Seq>{old_masks}</rdf:Seq></dt:masks_history>"))

        new_blend = self.blend(7, 100, blendif=0x400)  # drawn + parametric
        params = self.write("params.bin", bytes.fromhex("22"))  # unchanged params -> still appended
        blend_file = self.write("blend.bin", new_blend)
        forms = [
            {"formid": 50, "type": 1, "name": "circle #50", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<ffff", 0.6, 0.6, 0.2, 0.02)},
            {"formid": 100, "type": 12, "name": "group `100'", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<iiif", 50, 100, 3, 1.0)},
        ]
        masks_tlv = self.write("masks.tlv", encode_mask_forms(forms))

        new_rows = self.circle_form(50, 2, 0.6, 0.6, 0.2, 0.02) + self.group_form(100, 2, [(50, 3)])
        after = self.write("after.xmp", self.document(
            base + [self.item("exposure", "22", 2, blend=new_blend.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{old_masks}{new_rows}</rdf:Seq></dt:masks_history>"))
        edits = [{"operation": "exposure", "params": str(params), "priority": 0,
                  "blend": str(blend_file), "masks_tlv": str(masks_tlv)}]
        self.assertTrue(compare_edits(before, after, edits)["equal"])

        # the folded variant (rows at the old num 1, no appended item) is not accepted
        folded_rows = self.circle_form(50, 1, 0.6, 0.6, 0.2, 0.02) + self.group_form(100, 1, [(50, 3)])
        folded = self.write("folded.xmp", self.document(
            [base[0], self.item("exposure", "22", 1, blend=new_blend.hex())], 2,
            f"<dt:masks_history><rdf:Seq>{old_masks}{folded_rows}</rdf:Seq></dt:masks_history>"))
        self.assertFalse(compare_edits(before, folded, edits)["equal"])

        # wrong blend bytes in the staged item
        wrong = after.read_bytes().replace(new_blend.hex().encode(), self.blend(3, 100).hex().encode())
        after.write_bytes(wrong)
        self.assertFalse(compare_edits(before, after, edits)["equal"])
        after.write_bytes(self.document(
            base + [self.item("exposure", "22", 2, blend=new_blend.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{old_masks}{new_rows}</rdf:Seq></dt:masks_history>"))
        # a missing form row
        short = self.circle_form(50, 2, 0.6, 0.6, 0.2, 0.02)
        after.write_bytes(self.document(
            base + [self.item("exposure", "22", 2, blend=new_blend.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{old_masks}{short}</rdf:Seq></dt:masks_history>"))
        self.assertFalse(compare_edits(before, after, edits)["equal"])
        # rows at the wrong num
        wrong_num = self.circle_form(50, 1, 0.6, 0.6, 0.2, 0.02) + self.group_form(100, 1, [(50, 3)])
        after.write_bytes(self.document(
            base + [self.item("exposure", "22", 2, blend=new_blend.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{old_masks}{wrong_num}</rdf:Seq></dt:masks_history>"))
        self.assertFalse(compare_edits(before, after, edits)["equal"])

    def test_heal_source_change_with_equal_params_appends_item_and_moves_src_row(self):
        # retouch stores the clone/heal source only in mask_src: moving it is a drawn-mask edit whose
        # params equal the last history item — the writer still appends a new item and snapshots the
        # forms (with the new source) at the new num
        drawn = self.blend(3, 100)
        base = [self.item("exposure", "0000803f", 0), self.item("exposure", "22", 1, blend=drawn.hex())]
        old_masks = self.circle_form(50, 1) + self.group_form(100, 1, [(50, 3)])
        before = self.write("before.xmp", self.document(base, 2, f"<dt:masks_history><rdf:Seq>{old_masks}</rdf:Seq></dt:masks_history>"))

        params = self.write("params.bin", bytes.fromhex("22"))
        blend_file = self.write("blend.bin", drawn)
        new_src = struct.pack("<ff", 0.7, 0.7).hex()
        circle_points = struct.pack("<ffff", 0.5, 0.5, 0.1, 0.02)
        forms = [
            {"formid": 50, "type": 1, "name": "circle #50", "version": 6, "source": (0.7, 0.7), "nb": 1,
             "points": circle_points},
            {"formid": 100, "type": 12, "name": "group `100'", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<iiif", 50, 100, 3, 1.0)},
        ]
        masks_tlv = self.write("masks.tlv", encode_mask_forms(forms))

        new_rows = self.mask_li(50, 1, "circle #50", circle_points, 1, 2, src=new_src) \
            + self.group_form(100, 2, [(50, 3)])
        after = self.write("after.xmp", self.document(
            base + [self.item("exposure", "22", 2, blend=drawn.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{old_masks}{new_rows}</rdf:Seq></dt:masks_history>"))
        edits = [{"operation": "exposure", "params": str(params), "priority": 0,
                  "blend": str(blend_file), "masks_tlv": str(masks_tlv)}]
        self.assertTrue(compare_edits(before, after, edits)["equal"])

        # folded into the last item (src row at the old num, no appended item): not accepted, and the
        # difference count is the 4 the app reported (history_end, history length, two mask_num rows)
        folded_rows = self.mask_li(50, 1, "circle #50", circle_points, 1, 1, src=new_src) \
            + self.group_form(100, 1, [(50, 3)])
        folded = self.write("folded.xmp", self.document(
            [base[0], self.item("exposure", "22", 1, blend=drawn.hex())], 2,
            f"<dt:masks_history><rdf:Seq>{old_masks}{folded_rows}</rdf:Seq></dt:masks_history>"))
        report = compare_edits(before, folded, edits)
        self.assertFalse(report["equal"])
        self.assertEqual(4, report["differenceCount"])

    def test_mask_edit_with_new_params_appends_item_and_rows_at_new_num(self):
        drawn = self.blend(3, 100)
        base = [self.item("exposure", "0000803f", 0), self.item("exposure", "22", 1, blend=drawn.hex())]
        before = self.write("before.xmp", self.document(base, 2))
        new_blend = self.blend(3, 200)
        params = self.write("params.bin", bytes.fromhex("33"))
        blend_file = self.write("blend.bin", new_blend)
        forms = [
            {"formid": 150, "type": 1, "name": "circle #150", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<ffff", 0.3, 0.3, 0.05, 0.01)},
            {"formid": 200, "type": 12, "name": "group `200'", "version": 6, "source": (0.0, 0.0), "nb": 1,
             "points": struct.pack("<iiif", 150, 200, 3, 1.0)},
        ]
        masks_tlv = self.write("masks.tlv", encode_mask_forms(forms))
        rows = self.circle_form(150, 2, 0.3, 0.3, 0.05, 0.01) + self.group_form(200, 2, [(150, 3)])
        after = self.write("after.xmp", self.document(
            base + [self.item("exposure", "33", 2, blend=new_blend.hex())], 3,
            f"<dt:masks_history><rdf:Seq>{rows}</rdf:Seq></dt:masks_history>"))
        edits = [{"operation": "exposure", "params": str(params), "priority": 0,
                  "blend": str(blend_file), "masks_tlv": str(masks_tlv)}]
        self.assertTrue(compare_edits(before, after, edits)["equal"])

    def test_parametric_only_edit_changes_no_mask_rows(self):
        drawn = self.blend(3, 100)
        base = [self.item("exposure", "0000803f", 0, blend=drawn.hex())]
        old_masks = self.circle_form(50, 0) + self.group_form(100, 0, [(50, 3)])
        before = self.write("before.xmp", self.document(base, 1, f"<dt:masks_history><rdf:Seq>{old_masks}</rdf:Seq></dt:masks_history>"))
        new_blend = self.blend(7, 100, blendif=0x600)
        params = self.write("params.bin", bytes.fromhex("0000803f"))
        blend_file = self.write("blend.bin", new_blend)
        after = self.write("after.xmp", self.document(
            [self.item("exposure", "0000803f", 0, blend=new_blend.hex())], 1,
            f"<dt:masks_history><rdf:Seq>{old_masks}</rdf:Seq></dt:masks_history>"))
        edits = [{"operation": "exposure", "params": str(params), "priority": 0, "blend": str(blend_file)}]
        self.assertTrue(compare_edits(before, after, edits)["equal"])
        # extra rows the edit did not request are rejected
        extra = self.document(
            [self.item("exposure", "0000803f", 0, blend=new_blend.hex())], 1,
            f"<dt:masks_history><rdf:Seq>{old_masks}{self.circle_form(50, 0, 0.9, 0.9, 0.3, 0.02)}</rdf:Seq></dt:masks_history>")
        after.write_bytes(extra)
        self.assertFalse(compare_edits(before, after, edits)["equal"])

    def test_mask_edit_payload_rules_are_enforced(self):
        base = [self.item("exposure", "0000803f", 0)]
        before = self.write("before.xmp", self.document(base, 1))
        after = self.write("after.xmp", self.document(base, 1))
        params = self.write("params.bin", bytes.fromhex("0000803f"))
        blend_file = self.write("blend.bin", self.blend(3, 100))
        short_blend = self.write("short.bin", self.blend(3, 100)[:-1])
        forms = [{"formid": 50, "type": 1, "name": "c", "version": 6, "source": (0.0, 0.0), "nb": 1,
                  "points": struct.pack("<ffff", 0.5, 0.5, 0.1, 0.02)}]
        masks_tlv = self.write("masks.tlv", encode_mask_forms(forms))
        with self.assertRaises(XmpError):  # masks without blend
            compare_edits(before, after, [{"operation": "exposure", "params": str(params), "priority": 0,
                                           "masks_tlv": str(masks_tlv)}])
        with self.assertRaises(XmpError):  # blend of the wrong size
            compare_edits(before, after, [{"operation": "exposure", "params": str(params), "priority": 0,
                                           "blend": str(short_blend), "masks_tlv": str(masks_tlv)}])
        with self.assertRaises(XmpError):  # mask id 100 has no group in the list
            compare_edits(before, after, [{"operation": "exposure", "params": str(params), "priority": 0,
                                           "blend": str(blend_file), "masks_tlv": str(masks_tlv)}])
        with self.assertRaises(XmpError):  # two mask edits in one save
            compare_edits(before, after, [
                {"operation": "exposure", "params": str(params), "priority": 0,
                 "blend": str(blend_file), "masks_tlv": str(masks_tlv)},
                {"operation": "bilat", "params": str(params), "priority": 0,
                 "blend": str(blend_file), "masks_tlv": str(masks_tlv)}])
        # empty form list with a stale mask id
        empty_tlv = self.write("empty.tlv", encode_mask_forms([]))
        with self.assertRaises(XmpError):
            compare_edits(before, after, [{"operation": "exposure", "params": str(params), "priority": 0,
                                           "blend": str(blend_file), "masks_tlv": str(empty_tlv)}])


if __name__ == "__main__":
    unittest.main()


class CompareEditsTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)

    def write(self, name, data):
        path = self.root / name
        path.write_bytes(data)
        return path

    def document(self, items, end, current_hash="00112233445566778899aabbccddeeff"):
        return sidecar("".join(items), "").replace(
            b'dt:history_end="1"', f'dt:history_end="{end}" dt:history_current_hash="{current_hash}"'.encode())

    def item(self, operation, params, number, priority="0", blend=DEFAULT_BLEND_PARAMS, modversion="3", extra=""):
        return (f'<rdf:li dt:num="{number}" dt:operation="{operation}" dt:enabled="1" dt:modversion="{modversion}" '
                f'dt:params="{params}" dt:multi_name="" dt:multi_name_hand_edited="0" dt:multi_priority="{priority}" '
                f'dt:blendop_version="14" dt:blendop_params="{blend}"{extra}/>')

    def test_new_instance_and_existing_instance_edits_in_order(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        sharpen = self.root / "sharpen.bin"; sharpen.write_bytes(struct.pack("<fff", 2.0, 0.8, 0.5))
        exposure = self.root / "exposure.bin"; exposure.write_bytes(struct.pack("<f", 2.0))
        after_items = base + [
            self.item("exposure", struct.pack("<f", 2.0).hex(), 1, modversion="7"),
            self.item("sharpen", sharpen.read_bytes().hex(), 2, modversion="1"),
        ]
        after = self.write("after.xmp", self.document(after_items, 3, "ffeeddccbbaa99887766554433221100"))
        edits = [{"operation": "exposure", "params": str(exposure), "priority": 0},
                 {"operation": "sharpen", "params": str(sharpen), "priority": 0, "new": True, "modversion": 1}]
        self.assertTrue(compare_edits(before, after, edits)["equal"])

    def test_new_crop_instance_has_blending_off(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        crop = self.root / "crop.bin"; crop.write_bytes(struct.pack("<ffffii", 0.1, 0.2, 0.9, 0.8, 0, 0))
        none_blend = bytearray.fromhex(DEFAULT_BLEND_PARAMS); struct.pack_into("<i", none_blend, 4, 0)
        edit = {"operation": "crop", "params": str(crop), "priority": 0, "new": True, "modversion": 3}
        good = base + [self.item("crop", crop.read_bytes().hex(), 1, modversion="3", blend=none_blend.hex())]
        lab = base + [self.item("crop", crop.read_bytes().hex(), 1, modversion="3")]
        self.assertTrue(compare_edits(before, self.write("good.xmp", self.document(good, 2)), [edit])["equal"])
        self.assertFalse(compare_edits(before, self.write("lab.xmp", self.document(lab, 2)), [edit])["equal"])

    def test_new_highlights_instance_blends_in_raw(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        highlights = self.root / "highlights.bin"
        highlights.write_bytes(struct.pack("<ifffffiiffif", 0, 1, 0, 0, 0.9, 0, 30, 6, 0.4, 2, 0, 0))
        raw_blend = bytearray.fromhex(DEFAULT_BLEND_PARAMS); struct.pack_into("<i", raw_blend, 4, 1)
        edit = {"operation": "highlights", "params": str(highlights), "priority": 0, "new": True, "modversion": 4}
        good = base + [self.item("highlights", highlights.read_bytes().hex(), 1, modversion="4", blend=raw_blend.hex())]
        lab = base + [self.item("highlights", highlights.read_bytes().hex(), 1, modversion="4")]
        self.assertTrue(compare_edits(before, self.write("good.xmp", self.document(good, 2)), [edit])["equal"])
        self.assertFalse(compare_edits(before, self.write("lab.xmp", self.document(lab, 2)), [edit])["equal"])

    def test_new_color_harmonizer_instance_blends_in_rgb(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        ch = self.root / "colorharmonizer.bin"
        params = bytearray(60)
        struct.pack_into("<i", params, 0, 3)              # rule: complementary
        struct.pack_into("<f", params, 4, 0.1)            # anchor hue (UCS)
        struct.pack_into("<f", params, 12, 0.5)           # neutral protection
        struct.pack_into("<f", params, 16, 1.0)           # pull width
        struct.pack_into("<i", params, 36, 4)             # num custom nodes
        for off in (40, 44, 48, 52):
            struct.pack_into("<f", params, off, 1.0)      # node saturation
        ch.write_bytes(bytes(params))
        scene_blend = bytearray.fromhex(DEFAULT_BLEND_PARAMS)
        struct.pack_into("<i", scene_blend, 4, 4)
        for off in (356, 360, 372, 376):
            struct.pack_into("<f", scene_blend, off, -6.64385619)
        edit = {"operation": "colorharmonizer", "params": str(ch), "priority": 0, "new": True, "modversion": 1}
        good = base + [self.item("colorharmonizer", params.hex(), 1, modversion="1", blend=scene_blend.hex())]
        self.assertTrue(compare_edits(before, self.write("good.xmp", self.document(good, 2)), [edit])["equal"])

    def test_new_ashift_instance_has_no_blending(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        ashift = self.root / "ashift.bin"
        params = bytearray(892)
        struct.pack_into("<8f2i4f", params, 0, 2, 0, 0, 0, 28, 1, 100, 1, 0, 1, 0.03, 0.97, 0.04, 0.96)
        ashift.write_bytes(bytes(params))
        none_blend = bytearray.fromhex(DEFAULT_BLEND_PARAMS); struct.pack_into("<i", none_blend, 4, 0)
        edit = {"operation": "ashift", "params": str(ashift), "priority": 0, "new": True, "modversion": 5}
        good = base + [self.item("ashift", params.hex(), 1, modversion="5", blend=none_blend.hex())]
        lab = base + [self.item("ashift", params.hex(), 1, modversion="5")]
        self.assertTrue(compare_edits(before, self.write("good.xmp", self.document(good, 2)), [edit])["equal"])
        self.assertFalse(compare_edits(before, self.write("lab.xmp", self.document(lab, 2)), [edit])["equal"])
    def test_rejects_wrong_blend_state_wrong_order_and_missing_edits(self):
        base = [self.item("exposure", "0000803f", 0, modversion="7")]
        before = self.write("before.xmp", self.document(base, 1))
        sharpen = self.root / "sharpen.bin"; sharpen.write_bytes(b"\x01" * 12)
        edit = {"operation": "sharpen", "params": str(sharpen), "priority": 0, "new": True, "modversion": 1}
        good = base + [self.item("sharpen", sharpen.read_bytes().hex(), 1, modversion="1")]
        wrong_blend = base + [self.item("sharpen", sharpen.read_bytes().hex(), 1, modversion="1", blend="00")]
        self.assertTrue(compare_edits(before, self.write("good.xmp", self.document(good, 2)), [edit])["equal"])
        self.assertFalse(compare_edits(before, self.write("blend.xmp", self.document(wrong_blend, 2)), [edit])["equal"])
        self.assertFalse(compare_edits(before, self.write("none.xmp", self.document(base, 1)), [edit])["equal"])

    def test_new_instance_must_not_exist_and_hash_must_be_native(self):
        base = [self.item("sharpen", "0000803f", 0, modversion="1")]
        before = self.write("before.xmp", self.document(base, 1))
        params = self.root / "p.bin"; params.write_bytes(b"\x01" * 12)
        edit = {"operation": "sharpen", "params": str(params), "priority": 0, "new": True, "modversion": 1}
        with self.assertRaises(XmpError):
            compare_edits(before, before, [edit])
        existing = {**edit, "new": False}
        after_items = base + [self.item("sharpen", params.read_bytes().hex(), 1, modversion="1")]
        with self.assertRaises(XmpError):
            compare_edits(before, self.write("short.xmp", self.document(after_items, 2, "0011")), [existing])

    def test_switching_a_module_off_or_on_is_an_edit_of_the_enabled_state(self):
        # another module is last, so the switch is appended as a new item
        base = [self.item("sharpen", "0000803f", 0, modversion="1"), self.item("exposure", "0000803f", 1, modversion="7")]
        before = self.write("before.xmp", self.document(base, 2))
        params = self.root / "p.bin"; params.write_bytes(bytes.fromhex("0000803f"))
        off_item = self.item("sharpen", "0000803f", 2, modversion="1").replace('dt:enabled="1"', 'dt:enabled="0"')
        after = self.write("off.xmp", self.document(base + [off_item], 3, "ffeeddccbbaa99887766554433221100"))
        off = {"operation": "sharpen", "params": str(params), "priority": 0, "enabled": False}
        self.assertTrue(compare_edits(before, after, [off])["equal"])
        # the same file is not the result of an edit that keeps the module on
        self.assertFalse(compare_edits(before, after, [{**off, "enabled": True}])["equal"])
        # and back on from a history that has it off
        # (the last item is the module's own, so it changes in place)
        again = self.write("on.xmp", self.document(base + [self.item("sharpen", "0000803f", 2, modversion="1")],
                                                    3, "ffeeddccbbaa99887766554433221100"))
        self.assertTrue(compare_edits(after, again, [{**off, "enabled": True}])["equal"])

    def test_equal_params_on_the_last_item_of_the_instance_change_it_in_place(self):
        base = [self.item("sharpen", "0000803f", 0, modversion="1")]
        before = self.write("before.xmp", self.document(base, 1))
        params = self.root / "p.bin"; params.write_bytes(bytes.fromhex("0000803f"))
        off_item = self.item("sharpen", "0000803f", 0, modversion="1").replace('dt:enabled="1"', 'dt:enabled="0"')
        after = self.write("off.xmp", self.document([off_item], 1, "ffeeddccbbaa99887766554433221100"))
        off = {"operation": "sharpen", "params": str(params), "priority": 0, "enabled": False}
        self.assertTrue(compare_edits(before, after, [off])["equal"])
        # an appended item is not what darktable writes in this case
        appended = self.write("appended.xmp", self.document(base + [off_item.replace('dt:num="0"', 'dt:num="1"')], 2,
                                                            "ffeeddccbbaa99887766554433221100"))
        self.assertFalse(compare_edits(before, appended, [off])["equal"])
