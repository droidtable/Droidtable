# SPDX-License-Identifier: GPL-3.0-or-later
"""Tests for check_compress_history.py (darktable compress-history semantics)."""

import unittest

from check_compress_history import check_compress

DT = "http://darktable.sf.net/"
RDF = "http://www.w3.org/1999/02/22-rdf-syntax-ns#"


def item(num, op, priority, params, enabled="1", name="", blend="00", modversion="4", hand="0"):
    return (f'<rdf:li dt:num="{num}" dt:operation="{op}" dt:modversion="{modversion}" dt:multi_priority="{priority}" '
            f'dt:multi_name="{name}" dt:multi_name_hand_edited="{hand}" dt:enabled="{enabled}" dt:params="{params}" '
            f'dt:blendop_params="{blend}" dt:blendop_version="14"/>')


def mask_row(num, mask_id, points="0011"):
    return (f'<rdf:li dt:mask_num="{num}" dt:mask_id="{mask_id}" dt:mask_type="72" dt:mask_name="brush" '
            f'dt:mask_version="5" dt:mask_points="{points}" dt:mask_nb="1" dt:mask_src="0000000000000000"/>')


def sidecar(items, masks=(), end=None, rights="owner"):
    end = len(items) if end is None else end
    return f"""<?xml version="1.0"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/" xmlns:rdf="{RDF}" xmlns:dt="{DT}" xmlns:dc="http://purl.org/dc/elements/1.1/">
  <rdf:RDF><rdf:Description rdf:about="" dt:xmp_version="5" dt:history_end="{end}"
    dt:history_current_hash="00112233445566778899aabbccddeeff" dt:iop_order_version="4">
    <dc:rights><rdf:Alt><rdf:li xml:lang="x-default">{rights}</rdf:li></rdf:Alt></dc:rights>
    <dt:history><rdf:Seq>{''.join(items)}</rdf:Seq></dt:history>
    <dt:masks_history><rdf:Seq>{''.join(masks)}</rdf:Seq></dt:masks_history>
  </rdf:Description></rdf:RDF>
</x:xmpmeta>""".encode()


# original: duplicate exposure, a disabled bilat, a mid-stack mask_manager, mask snapshots at nums 1..3
ORIGINAL = sidecar(
    items=[
        item(0, "rawprepare", 0, "00"),
        item(1, "exposure", 0, "aa"),
        item(2, "exposure", 0, "bb"),  # the last exposure item wins
        item(3, "bilat", 0, "cc", enabled="0"),
        item(4, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
    ],
    masks=[mask_row(1, 11), mask_row(2, 12), mask_row(3, 13)],
)

# what darktable's compress produces: the slot-0 manager, then the last item per instance, the last mask snapshot
COMPRESSED = sidecar(
    items=[
        item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
        item(1, "rawprepare", 0, "00"),
        item(2, "exposure", 0, "bb"),
        item(3, "bilat", 0, "cc", enabled="0"),
    ],
    masks=[mask_row(0, 13)],
)


class CheckCompressHistoryTest(unittest.TestCase):
    def names(self, report):
        return {c["name"]: c["ok"] for c in report["checks"]}

    def test_accepts_desktop_shaped_compression(self):
        report = check_compress(ORIGINAL, COMPRESSED)
        self.assertTrue(report["ok"], report["checks"])

    def test_rejects_keeping_the_earlier_item(self):
        wrong = sidecar(
            items=[
                item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
                item(1, "rawprepare", 0, "00"),
                item(2, "exposure", 0, "aa"),  # superseded item kept
                item(3, "bilat", 0, "cc", enabled="0"),
            ],
            masks=[mask_row(0, 13)],
        )
        names = self.names(check_compress(ORIGINAL, wrong))
        self.assertFalse(names["each kept item carries its instance's last active state"])

    def test_rejects_duplicate_instances(self):
        dup = sidecar(
            items=[
                item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
                item(1, "rawprepare", 0, "00"),
                item(2, "exposure", 0, "bb"),
                item(3, "exposure", 0, "bb"),
                item(4, "bilat", 0, "cc", enabled="0"),
            ],
            masks=[mask_row(0, 13)],
        )
        names = self.names(check_compress(ORIGINAL, dup))
        self.assertFalse(names["one item per (operation, multi_priority)"])

    def test_rejects_a_missing_mask_manager(self):
        no_manager = sidecar(
            items=[item(0, "rawprepare", 0, "00"), item(1, "exposure", 0, "bb"), item(2, "bilat", 0, "cc", enabled="0")],
            masks=[mask_row(0, 13)],
        )
        names = self.names(check_compress(ORIGINAL, no_manager))
        self.assertFalse(names["exactly one disabled mask_manager at num 0"])

    def test_rejects_keeping_an_older_mask_snapshot(self):
        old_masks = sidecar(
            items=[
                item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
                item(1, "rawprepare", 0, "00"),
                item(2, "exposure", 0, "bb"),
                item(3, "bilat", 0, "cc", enabled="0"),
            ],
            masks=[mask_row(0, 12)],
        )
        names = self.names(check_compress(ORIGINAL, old_masks))
        self.assertFalse(names["masks_history is the last active snapshot re-owned to num 0"])

    def test_rejects_changes_outside_the_history(self):
        changed = COMPRESSED.replace(b"owner", b"someone else")
        names = self.names(check_compress(ORIGINAL, changed))
        self.assertFalse(names["rest of the sidecar is semantically unchanged"])

    def test_rejects_history_end_below_the_item_count(self):
        short = sidecar(
            items=[
                item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
                item(1, "rawprepare", 0, "00"),
                item(2, "exposure", 0, "bb"),
                item(3, "bilat", 0, "cc", enabled="0"),
            ],
            masks=[mask_row(0, 13)],
            end=3,
        )
        names = self.names(check_compress(ORIGINAL, short))
        self.assertFalse(names["history_end equals the item count"])

    def test_no_masks_means_no_mask_manager(self):
        original = sidecar(items=[item(0, "exposure", 0, "aa"), item(1, "exposure", 0, "bb")])
        compressed = sidecar(items=[item(0, "exposure", 0, "bb")])
        report = check_compress(original, compressed)
        self.assertTrue(report["ok"], report["checks"])
        # a leftover mask_manager would be rejected
        with_manager = sidecar(items=[item(0, "mask_manager", 0, "00000000", enabled="0", modversion="2"),
                                      item(1, "exposure", 0, "bb")])
        names = self.names(check_compress(original, with_manager))
        self.assertFalse(names["no mask_manager entries remain"])


if __name__ == "__main__":
    unittest.main()
