"""Mini T cradle with the grips moved out of the iPhone 17 Pro button zones."""

import argparse
from math import isclose

import cadquery as cq
import trimesh

from universal_mount import (HERE, HIDDEN_BAND_ANCHORS, MOUNT_FASTENERS,
                             PHONE_BOTTOM, RING_FACE, RING_OUTER, RING_RECESS,
                             along_x, block, drill, mount_interface, on_deck)


GRIP_INNER = 54.5
GRIP_OUTER = 63.5
UPPER_EDGE = -32.0
FLEX_Z = 2.95
CAMERA_GAP = 3.30
RING_FROM_PORTRAIT_TOP = 77.74
IPHONE_LENGTH = 150.01
BUTTON_END_PAD = 4.0

# Portrait-side, centre from top, and half length, from Apple's drawing.
# The Camera Control uses the full 25 mm tactile keepout on drawing sheet 2.
BUTTONS = (
    ("Action", "left", 34.28, 3.45),
    ("Volume up", "left", 48.43, 5.60),
    ("Volume down", "left", 62.63, 5.60),
    ("Power", "right", 55.53, 8.85),
    ("Camera Control", "right", 98.40, 12.50),
)


def flat_outline(points, height=FLEX_Z):
    return cq.Workplane("XY").polyline(points).close().extrude(height).val()


def flexure():
    # The stationary end is braced at the outer edge. The U-bend is nearer
    # the centre so the returning leaf can carry the far-outboard clip.
    fold_x, outer_x, r, half = 34.25, 61.55, 3.25, 0.68
    fixed_y = -19.15
    moving_y = fixed_y - 2 * r
    cy = fixed_y - r
    bend = (cq.Workplane("XY").moveTo(fold_x + .20, cy - r - half)
            .lineTo(fold_x, cy - r - half)
            .threePointArc((fold_x - r - half, cy), (fold_x, cy + r + half))
            .lineTo(fold_x + .20, cy + r + half).lineTo(fold_x + .20, cy + r - half)
            .lineTo(fold_x, cy + r - half)
            .threePointArc((fold_x - r + half, cy), (fold_x, cy - r + half))
            .lineTo(fold_x + .20, cy - r + half).close().extrude(FLEX_Z).val())
    fixed_leg = block(fold_x, outer_x, fixed_y - half, fixed_y + half, 0, FLEX_Z)
    moving_leg = block(fold_x, outer_x, moving_y - half, moving_y + half, 0, FLEX_Z)
    fixed_brace = flat_outline([
        (18.5, -14.0), (35.0, -16.2), (57.6, -16.2), (59.1, -17.6),
        (59.7, -20.4), (63.0, -20.4), (63.0, -10.2), (35.0, -10.2),
        (18.5, -9.2),
    ])
    moving_brace = flat_outline([
        (53.0, -26.4), (57.2, -25.0), (59.4, -24.35), (62.1, -24.35),
        (63.2, -26.0), (62.5, -29.15), (54.1, -29.15),
    ])
    return bend.fuse(fixed_leg, moving_leg, fixed_brace, moving_brace).clean()


def upper_grips():
    jaw = along_x(GRIP_INNER, GRIP_OUTER, [
        (-34.65, 0), (-25.5, 0), (-25.5, FLEX_Z), (UPPER_EDGE, FLEX_Z),
        (UPPER_EDGE, 20.60), (-30.25, 22.35), (-30.25, 22.85),
        (-33.70, 22.85), (-34.65, 21.90),
    ])
    return cq.Compound.makeCompound([jaw, jaw.mirror("YZ")])


def lower_grips():
    toe = along_x(GRIP_INNER, GRIP_OUTER, [
        (33.4, 0), (42.5, 0), (42.5, 20.6), (40.6, 22.5),
        (35.2, 22.5), (35.2, 22.3), (PHONE_BOTTOM, 20.5),
        (PHONE_BOTTOM, FLEX_Z), (33.4, FLEX_Z),
    ])
    rib = flat_outline([
        (13, 25), (29, 24), (38, 33.4), (63.0, 33.4), (63.0, 38.0),
        (35.3, 38.0), (25, 31.7), (13, 31.7),
    ])
    foot = toe.fuse(rib).clean()
    return foot, foot.mirror("YZ")


def iphone_mount(recess_diameter=RING_OUTER, recess_depth=RING_RECESS):
    spring = flexure()
    return mount_interface([spring, spring.mirror("YZ"), upper_grips(), *lower_grips()],
                           recess_diameter, recess_depth, HIDDEN_BAND_ANCHORS, eye_height=3.2)


def verify_mount(holder, recess_diameter, recess_depth):
    assert holder.isValid() and len(holder.Solids()) == 1
    old_base = HERE.parents[2] / "print" / "galaxy-s4" / "MiniT_S4_Stock_Screw_Base.step"
    existing = cq.importers.importStep(str(old_base)).val()
    assert on_deck(holder).intersect(existing).Volume() < 0.005
    for x, y in MOUNT_FASTENERS:
        shaft = drill(x, y, 1.25, -5.4, 0.60)
        head = drill(x, y, 2.50, 0.60, 2.25)
        assert holder.intersect(shaft.fuse(head)).Volume() < 0.001
        assert existing.intersect(on_deck(shaft)).Volume() > 3.0
    for x, y in HIDDEN_BAND_ANCHORS:
        path = block(x-.9, x+.9, y-2.8, y+2.8, -2.5, 5.0)
        assert holder.intersect(path).Volume() < 0.001
        assert existing.intersect(on_deck(path)).Volume() < 0.001

    ring = drill(0, 0, recess_diameter / 2 - .18, RING_FACE - recess_depth, RING_FACE + .06)
    ring = ring.cut(drill(0, 0, 23.1, RING_FACE - recess_depth - .1, RING_FACE + .1))
    assert ring.intersect(holder).Volume() < 0.001

    clips = upper_grips()
    fixed = holder.cut(clips)
    closest = min(GRIP_INNER - abs(d - RING_FROM_PORTRAIT_TOP) - half
                  for _, _, d, half in BUTTONS)
    print(f"Smallest longitudinal button clearance at a centred ring: {closest:.2f} mm")
    for portrait_top_left in (False, True):
        sign = 1 if portrait_top_left else -1
        a = -RING_FROM_PORTRAIT_TOP * sign
        b = (IPHONE_LENGTH - RING_FROM_PORTRAIT_TOP) * sign
        left, right = sorted((a, b))
        for width, thickness, case_skin in ((71.85, 8.75, 0), (76.0, 11.0, 1.2), (80.5, 12.4, 1.5)):
            top = PHONE_BOTTOM - width
            moved = clips.translate((0, top - UPPER_EDGE, 0))
            phone = block(left - case_skin, right + case_skin, top, PHONE_BOTTOM,
                          RING_FACE, RING_FACE + thickness, 7.5)
            assert moved.intersect(phone).Volume() < .001
            assert fixed.intersect(phone).Volume() < .001
            lifted = phone.translate((0, 0, 22.5 - RING_FACE - thickness))
            assert fixed.intersect(lifted).Volume() > 10
            assert moved.intersect(lifted).Volume() > 10
            for name, side, d, half in BUTTONS:
                x = (d - RING_FROM_PORTRAIT_TOP) * sign
                is_upper = (side == "right") == portrait_top_left
                contact = moved if is_upper else fixed
                y0, y1 = (top - 8, top + 1) if is_upper else (PHONE_BOTTOM - 1, PHONE_BOTTOM + 8)
                # Four millimetres cover case-button length and ring placement
                # variation, with a clear finger approach from the side.
                gauge = block(x-half-BUTTON_END_PAD, x+half+BUTTON_END_PAD,
                              y0, y1, CAMERA_GAP, 24)
                assert contact.intersect(gauge).Volume() < .001, (width, name, is_upper)
            for x0, x1 in ((-86.0, -34.0), (34.0, 86.0)):
                camera_plateau = block(x0, x1, top, PHONE_BOTTOM, CAMERA_GAP, RING_FACE)
                assert fixed.intersect(camera_plateau).Volume() < .001
                assert moved.intersect(camera_plateau).Volume() < .001
    assert isclose(holder.BoundingBox().zmin, 0, abs_tol=.001)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--recess-diameter", type=float, default=RING_OUTER)
    parser.add_argument("--recess-depth", type=float, default=RING_RECESS)
    args = parser.parse_args()
    model = iphone_mount(args.recess_diameter, args.recess_depth)
    verify_mount(model, args.recess_diameter, args.recess_depth)
    stem = HERE / "MiniT_iPhone17Pro_ButtonClear"
    cq.exporters.export(model, str(stem.with_suffix(".step")))
    path = stem.with_suffix(".stl")
    cq.exporters.export(model, str(path), tolerance=.025, angularTolerance=.10)
    mesh = trimesh.load_mesh(path)
    assert mesh.is_volume and len(mesh.split()) == 1
    print(f"{path.name}: {mesh.extents.round(2)} mm, {mesh.volume:.0f} mm³")
