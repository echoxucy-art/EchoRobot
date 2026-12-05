"""One-piece landscape cradle for the existing Mini T stock-screw stand."""

import argparse
from pathlib import Path
import sys

import cadquery as cq
import trimesh


HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "servo-mount"))
from servo_hood import on_deck, shrouded_mount
from enclosure import MOUNT_FASTENERS, block, drill


RING_OUTER = 60.4
RING_RECESS = 0.40
RING_FACE = 8.0
PHONE_BOTTOM = 37.0
FLEX_THICKNESS = 1.72
FLEX_HEIGHT = 2.80
FLEX_TIP_X = 46.5
FLEX_FOLD_R = 3.30
FLEX_FIXED_Y = -33.55
BAND_ANCHORS = [(x, y) for x in (-31.9, 31.9) for y in (-20.5, 24.5)]
HIDDEN_BAND_ANCHORS = [(side * x, y) for side in (-1, 1)
                       for x, y in ((33.8, -12.5), (31.9, 24.5))]
HIDDEN_FLEX_FIXED_Y = -21.25
HIDDEN_FLEX_TIP_X = 64.0


def along_x(x0, x1, profile):
    return (cq.Workplane("YZ", origin=(x0, 0, 0))
            .polyline(profile).close().extrude(x1 - x0).val())


def spring_side(hidden_arms=False):
    """Folded flexure. Both legs deflect along Y in the layer plane."""
    r = FLEX_FOLD_R
    x = HIDDEN_FLEX_TIP_X if hidden_arms else FLEX_TIP_X
    fixed_y = HIDDEN_FLEX_FIXED_Y if hidden_arms else FLEX_FIXED_Y
    moving_y = fixed_y - 2 * r
    y = (fixed_y + moving_y) / 2
    half = FLEX_THICKNESS / 2
    bend = (cq.Workplane("XY").moveTo(x - 0.23, y - r - half)
            .lineTo(x, y - r - half)
            .threePointArc((x + r + half, y), (x, y + r + half))
            .lineTo(x - 0.23, y + r + half).lineTo(x - 0.23, y + r - half)
            .lineTo(x, y + r - half)
            .threePointArc((x + r - half, y), (x, y - r + half))
            .lineTo(x - 0.23, y - r + half).close().extrude(FLEX_HEIGHT).val())
    fixed_end = 20.5 if hidden_arms else 5.3
    moving_end = 25.0 if hidden_arms else 8.0
    fixed_leg = block(fixed_end, x, fixed_y - half, fixed_y + half, 0, FLEX_HEIGHT)
    moving_leg = block(moving_end, x, moving_y - half, moving_y + half, 0, FLEX_HEIGHT)
    root = (cq.Workplane("XY").polyline([
        (fixed_end - .8, fixed_y - 1.48), (fixed_end + .7, fixed_y - 1.48),
        (fixed_end + 3.8, fixed_y - half), (fixed_end + 3.8, fixed_y + half),
        (fixed_end + .7, fixed_y + 1.48), (fixed_end - .8, fixed_y + 1.48),
    ]).close().extrude(FLEX_HEIGHT).val())
    return bend.fuse(fixed_leg, moving_leg, root).clean()


def lower_toes():
    # Relief along the long edge keeps either foot from bearing on a side key.
    profile = [
        (30.0, 0), (43.3, 0), (43.3, 21.1), (41.4, 23.0),
        (35.0, 23.0), (35.0, 22.6), (PHONE_BOTTOM, 20.6),
        (PHONE_BOTTOM, 19.0), (39.2, 16.8), (39.2, 11.6),
        (PHONE_BOTTOM, 9.4), (PHONE_BOTTOM, 7.6), (30.0, 7.6),
    ]
    foot = along_x(22.0, 32.0, profile)
    rib = block(16.0, 34.0, 22.5, 36.2, 0, 3.0, 1.6)
    foot = foot.fuse(rib)
    return foot, foot.mirror("YZ")


def upper_clip(hidden_arms=False):
    if hidden_arms:
        jaw = along_x(24.1, 32.9, [
            (-32.35, 0), (-26.05, 0), (-26.05, 2.85), (-28.70, 3.45),
            (-32.0, 6.75), (-32.0, 8.95), (-33.1, 10.05), (-33.1, 16.6),
            (-32.0, 17.7), (-32.0, 20.6), (-30.25, 22.35), (-30.25, 22.85),
            (-33.70, 22.85), (-34.65, 21.90), (-34.65, 9.2), (-32.35, 5.4),
        ])
        return cq.Compound.makeCompound([jaw, jaw.mirror("YZ")])
    return along_x(-10.2, 10.2, [
        (-43.7, 0), (-37.7, 0), (-37.7, 10.1), (-32.0, 15.8),
        (-32.0, 20.6), (-30.2, 22.4), (-30.2, 23.0),
        (-40.6, 23.0), (-43.7, 19.9),
    ])


def mount_interface(cradle, recess_diameter, recess_depth, band_anchors, *, eye_height=3.4):
    """Join a cradle to the original four-hole interface and the ring seat."""
    if not 53.0 <= recess_diameter <= 61.2 or not 0.25 <= recess_depth <= 1.8:
        raise ValueError("Use a 53–61.2 mm pocket and a 0.25–1.8 mm depth.")

    flange = drill(0, 0, 32.3, 0, 2.50)
    ring = drill(0, 0, 32.3, 2.30, RING_FACE).cut(drill(0, 0, 22.5, 2.28, RING_FACE + 0.1))

    # Each side's two eyes take one flat elastic band around the short end.
    # Both pairs are accessible even when the existing stand is installed.
    eyes = []
    bands = []
    for x, y in band_anchors:
        eyes.append(block(x - 4.9, x + 4.9, y - 6.3, y + 6.3, 0, eye_height, 2.3))
        bands.append(block(x - 1.6, x + 1.6, y - 4.0, y + 4.0, -0.12, eye_height + .25, 1.45))
    body = flange.fuse(ring, *cradle, *eyes)
    pocket = drill(0, 0, recess_diameter / 2, RING_FACE - recess_depth, RING_FACE + 0.15)
    screw_cuts = []
    for x, y in MOUNT_FASTENERS:
        # Same installation direction and head seat as the previous rear cover.
        screw_cuts.extend((drill(x, y, 1.40, -0.1, 0.65), drill(x, y, 2.62, 0.60, RING_FACE + 0.2)))
    # A small access notch helps lift an adhesive ring for replacement.
    notch = drill(0, 31.35, 2.4, RING_FACE - recess_depth - 0.22, RING_FACE + 0.10)
    return body.cut(pocket, notch, *bands, *screw_cuts).clean()


def universal_mount(recess_diameter=RING_OUTER, recess_depth=RING_RECESS, *, hidden_arms=False):
    springs = spring_side(hidden_arms)
    pieces = [springs, springs.mirror("YZ"), upper_clip(hidden_arms), *lower_toes()]
    if not hidden_arms:
        pieces.append(block(-5.8, 5.8, -35.1, -29.1, 0, FLEX_HEIGHT, 0.65))
    anchors = HIDDEN_BAND_ANCHORS if hidden_arms else BAND_ANCHORS
    return mount_interface(pieces, recess_diameter, recess_depth, anchors)


def validate(holder, recess_diameter, recess_depth, *, hidden_arms=False):
    assert holder.isValid() and len(holder.Solids()) == 1
    existing = shrouded_mount(stock_screws=True)
    assert on_deck(holder).intersect(existing).Volume() < 0.005
    for x, y in HIDDEN_BAND_ANCHORS if hidden_arms else BAND_ANCHORS:
        strap_path = block(x - 0.9, x + 0.9, y - 2.8, y + 2.8, -2.5, 5)
        assert holder.intersect(strap_path).Volume() < 0.001
        assert existing.intersect(on_deck(strap_path)).Volume() < 0.001
    for x, y in MOUNT_FASTENERS:
        shaft = drill(x, y, 1.25, -5.40, 0.60)
        head = drill(x, y, 2.50, 0.60, 2.25)
        assert holder.intersect(shaft.fuse(head)).Volume() < 0.001
        assert existing.intersect(on_deck(shaft)).Volume() > 3.0
    ring = drill(0, 0, recess_diameter / 2 - 0.18, RING_FACE - recess_depth, RING_FACE + 0.06)
    ring = ring.cut(drill(0, 0, 23.1, RING_FACE - recess_depth - 0.1, RING_FACE + 0.1))
    assert holder.intersect(ring).Volume() < 0.001

    # Check the rectangular phone envelope with the clip at its seated position.
    # The dimensions bound the intended fit; real flexure force is a print test.
    clip = upper_clip(hidden_arms)
    fixed = holder.cut(clip)
    for width, thickness in ((70, 8), (72, 8.75), (76, 11), (80.5, 9.8), (81.5, 12.4)):
        top = PHONE_BOTTOM - width
        handset = block(-67, 67, top, PHONE_BOTTOM, RING_FACE, RING_FACE + thickness)
        clip_shift = top + 32.0
        deflected_clip = clip.translate((0, clip_shift, 0))
        assert fixed.intersect(handset).Volume() < 0.001
        assert deflected_clip.intersect(handset).Volume() < 0.001
        # The front lips stop straight pull-out even without the steel ring.
        lift = handset.translate((0, 0, 23.0 - RING_FACE - thickness))
        assert fixed.intersect(lift).Volume() > 10
        assert deflected_clip.intersect(lift).Volume() > 10

    if hidden_arms:
        # Even allowing maximum upward movement everywhere, both flat springs
        # remain inside the 150 mm iPhone's front outline with margin.
        flex = spring_side(True).BoundingBox()
        assert flex.xmax < 69
        assert flex.ymin > -29.5
        assert 32.0 + flex.ymin > 2.0

    # Conservative keepout boxes for a raised camera at either short end,
    # 3.8 mm proud of the flat back and starting 34 mm from the centre.
    for left, right in ((-85, -34), (34, 85)):
        bump = block(left, right, -44, PHONE_BOTTOM, RING_FACE - 3.8, RING_FACE)
        assert holder.intersect(bump).Volume() < 0.001


if __name__ == "__main__":
    options = argparse.ArgumentParser()
    options.add_argument("--recess-diameter", type=float, default=RING_OUTER)
    options.add_argument("--recess-depth", type=float, default=RING_RECESS)
    options.add_argument("--hidden-arms", action="store_true")
    args = options.parse_args()
    part = universal_mount(args.recess_diameter, args.recess_depth, hidden_arms=args.hidden_arms)
    validate(part, args.recess_diameter, args.recess_depth, hidden_arms=args.hidden_arms)
    stem = HERE / ("MiniT_Universal_Phone_Mount_Hidden" if args.hidden_arms
                   else "MiniT_Universal_Phone_Mount_Dual")
    cq.exporters.export(part, str(stem.with_suffix(".step")))
    path = stem.with_suffix(".stl")
    cq.exporters.export(part, str(path), tolerance=0.025, angularTolerance=0.10)
    mesh = trimesh.load_mesh(path)
    assert mesh.is_volume and len(mesh.split()) == 1
    assert abs(mesh.bounds[0, 2]) < 1e-6
    print(f"{path.name}: {mesh.extents.round(2)} mm, {mesh.volume:.0f} mm³")
