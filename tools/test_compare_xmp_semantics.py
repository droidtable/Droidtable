# SPDX-License-Identifier: GPL-3.0-or-later
import base64
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

from compare_xmp_semantics import XmpError, canonical_xmp, compare_xmp, compare_edit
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
            item = history_item(payload.hex()).replace('dt:modversion="4"', 'dt:modversion="7"')
            xmp.write_bytes(sidecar(item))
            prepare(xmp, "exposure", params)
            self.assertEqual(struct.unpack_from("<f", params.read_bytes(), 8)[0], 1.5)
            xmp.write_bytes(sidecar(item.replace('dt:modversion="7"', 'dt:modversion="6"')))
            with self.assertRaises(ValueError):
                prepare(xmp, "exposure", params)
            disabled = item.replace('dt:num="0"', 'dt:num="1"').replace('dt:enabled="1"', 'dt:enabled="0"')
            xmp.write_bytes(sidecar(item + disabled).replace(b'dt:history_end="1"', b'dt:history_end="2"'))
            with self.assertRaises(ValueError):
                prepare(xmp, "exposure", params)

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


if __name__ == "__main__":
    unittest.main()
