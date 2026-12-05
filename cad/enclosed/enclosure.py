"""Enclosed Galaxy S4 mount for the CyberBrick Mini T V1.1. Units are mm."""

from pathlib import Path
import sys

import cadquery as cq
import trimesh


OUT = Path(__file__).resolve().parent
if not (OUT / "cradle.py").exists():
    sys.path.insert(0, str(OUT.parent))
from cradle import PATTERN_X, PATTERN_Y, block, drill
from vehicle_adapter import BEAM_BOTTOM, SHOE_X, SLOT_CENTRES


POCKET_LENGTH, POCKET_WIDTH, POCKET_DEPTH = 137.3, 70.3, 10.3
POCKET_CORNER = 7.0
BACK = 2.25
COVER_BOTTOM = BACK + POCKET_DEPTH
COVER_TOP = COVER_BOTTOM + 2.20
LID_PIN_BOTTOM = COVER_BOTTOM - 4.5
OUTER_X, OUTER_Y = 73.9, 38.05
OUTER_RADIUS = 10.8
CASE_ANGLE = -82.0
CASE_Y, CASE_Z = 17.0, 37.1
PEDESTAL_FOOT_TOP = BEAM_BOTTOM + 5.0
CASE_FASTENERS = [(x, y) for x in (-71.0, 71.0) for y in (-24.6, 24.6)]
MOUNT_FASTENERS = [(x, y) for x in (-PATTERN_X/2, PATTERN_X/2) for y in (-PATTERN_Y/2, PATTERN_Y/2)]
STOCK_SCREW_HEAD_DIAMETER = 5.0
STOCK_SCREW_HEAD_DEPTH = 1.65


def phone_boundary(z0, z1):
    return block(-POCKET_LENGTH/2, POCKET_LENGTH/2, -POCKET_WIDTH/2, POCKET_WIDTH/2,
                 z0, z1, POCKET_CORNER)


def case_envelope(z0, z1):
    return block(-OUTER_X, OUTER_X, -OUTER_Y, OUTER_Y, z0, z1, OUTER_RADIUS)


def chamfer_border(shape, selector, distance):
    return cq.Workplane("XY").newObject([shape]).edges(selector).chamfer(distance).val()


def rear_shell(*, stock_screws=False):
    outer = chamfer_border(case_envelope(0, COVER_BOTTOM), "<Z", 0.28)
    cuts = [phone_boundary(BACK, COVER_BOTTOM + 0.1)]
    cuts.extend([
        # Rear camera, lens bump, and flash share a wide opening.
        block(-66, -36, -9.5, 9.5, -0.1, BACK+0.1, 4.1),
        block(67, 76, -9.2, 9.2, BACK+0.15, COVER_BOTTOM+0.1, 1.5),
        block(-54, -25, -42, -34.1, BACK+1.35, COVER_BOTTOM+0.1, 1.0),
        block(-58, -18, 34.1, 42, BACK+1.35, COVER_BOTTOM+0.1, 1.0),
    ])
    for x, y in CASE_FASTENERS:
        cuts.extend([
            drill(x, y, 1.41, -0.1, COVER_BOTTOM+0.1),
            drill(x, y, 2.44, LID_PIN_BOTTOM-0.15, COVER_BOTTOM+0.1),
            cq.Solid.makeCone(2.48, 1.4, 1.08, cq.Vector(x, y, 0)),
        ])
    for x, y in MOUNT_FASTENERS:
        if stock_screws:
            # The kit's button-head screw needs a flat seat and a recessed head.
            cuts.extend([
                drill(x, y, 1.4, -0.1, BACK+0.1),
                drill(x, y, STOCK_SCREW_HEAD_DIAMETER/2, BACK-STOCK_SCREW_HEAD_DEPTH, BACK+0.1),
            ])
        else:
            cuts.extend([
                drill(x, y, 1.65, -0.1, BACK+0.1),
                cq.Solid.makeCone(1.65, 3.45, 1.8, cq.Vector(x, y, BACK-1.8)),
            ])
    for side in (-1, 1):
        for x in (44, 51, 58):
            low, high = sorted((side * 13.5, side * 29.0))
            cuts.append(block(x-1.45, x+1.45, low, high, -0.1, BACK+0.1, 1.15))
    return outer.cut(*cuts).clean()


def front_bezel(earpiece=(-65.1, -61.8, -10.8, 10.8),
                home_button=(59.2, 66.8, -12.4, 12.4), home_corner=3.1):
    blank = chamfer_border(case_envelope(COVER_BOTTOM, COVER_TOP), ">Z", 0.80)
    posts = [drill(x, y, 2.24, LID_PIN_BOTTOM, COVER_BOTTOM+0.26) for x, y in CASE_FASTENERS]
    solid = blank.fuse(*posts).clean()
    openings = [
        block(-56.8, 56.8, -32.1, 32.1, COVER_BOTTOM-0.1, COVER_TOP+0.1, 1.25),
        block(*home_button, COVER_BOTTOM-0.1, COVER_TOP+0.1, home_corner),
        block(*earpiece, COVER_BOTTOM-0.1, COVER_TOP+0.1, 1.45),
    ]
    openings.extend(drill(x, y, 1.66, LID_PIN_BOTTOM-0.1, COVER_BOTTOM-0.08)
                    for x, y in CASE_FASTENERS)
    return solid.cut(*openings).clean()


def fit_ring():
    x, y = POCKET_LENGTH/2 + 2.15, POCKET_WIDTH/2 + 2.05
    return block(-x, x, -y, y, 0, 3.2, 8.0).cut(phone_boundary(-0.1, 3.3)).clean()


def on_vehicle(shape):
    return shape.rotate((0, 0, 0), (1, 0, 0), CASE_ANGLE).translate((0, CASE_Y, CASE_Z))


def loft_section(z, width, y0, y1, radius):
    # Keep section vertices in identical order so the side boundaries loft smoothly.
    return block(-width/2, width/2, y0, y1, z, z+0.1, radius).faces("<Z").Wires()[0]


def saddle():
    foot = block(-36.4, 36.4, -15.5, 20.1, BEAM_BOTTOM, PEDESTAL_FOOT_TOP, 4.2)
    sections = [
        (PEDESTAL_FOOT_TOP-0.2, 64., -12.5, 20.1, 3.10),
        (25.0, 54., -4.9, 19.8, 3.10),
        (46.0, 46., 4.5, 17.5, 3.10),
        (55.7, 45., 8.0, 16.0, 3.10),
    ]
    curved = cq.Solid.makeLoft([loft_section(*s) for s in sections], True)
    flange = on_vehicle(block(-22.2, 22.2, -15.85, 15.85, -5.5, 0, 1.5))
    clearance = on_vehicle(block(-90, 90, -49, 49, 0, 30))
    pedestal = foot.fuse(curved, flange).cut(clearance).clean()
    core_sections = [
        (BEAM_BOTTOM-0.2, 41.0, -8.3, 14.0, 3.1),
        (24.0, 24.0, 0.0, 13.0, 3.0),
        (37.0, 15.0, 5.4, 11.2, 1.6),
        (50.0, 1.5, 8.6, 9.9, 0.49),
    ]
    core = cq.Solid.makeLoft([loft_section(*s) for s in core_sections], True)
    fasteners = []
    for x in (-SHOE_X, SHOE_X):
        for y in SLOT_CENTRES:
            fasteners.append(drill(x, y, 1.70, BEAM_BOTTOM-0.1, PEDESTAL_FOOT_TOP+0.2))
            fasteners.append(drill(x, y, 3.15, PEDESTAL_FOOT_TOP, 37.5))
    for x, y in MOUNT_FASTENERS:
        fastener = on_vehicle(drill(x, y, 2.04, -5.35, 0.1))
        assert fastener.intersect(core).Volume() < 0.001
        fasteners.append(fastener)
    return pedestal.cut(core, *fasteners).clean()


def export(name, solid):
    assert solid.isValid() and len(solid.Solids()) == 1, name
    cq.exporters.export(solid, str(OUT / f"{name}.step"))
    cq.exporters.export(solid, str(OUT / f"{name}.stl"), tolerance=0.018, angularTolerance=0.09)
    m = trimesh.load_mesh(OUT / f"{name}.stl")
    assert m.is_volume and len(m.split()) == 1 and abs(m.bounds[0, 2]) < 0.001, name
    print(f"{name}  {m.extents.round(2)} mm  {m.volume:.1f} mm³")


if __name__ == "__main__":
    tray, lid, base = rear_shell(), front_bezel(), saddle()
    pocket = phone_boundary(BACK, COVER_BOTTOM)
    bounds = pocket.BoundingBox()
    assert tuple(round(n, 3) for n in (bounds.xlen, bounds.ylen, bounds.zlen)) == (
        POCKET_LENGTH, POCKET_WIDTH, POCKET_DEPTH
    )
    for a, b in [(tray, pocket), (lid, pocket), (fit_ring(), pocket.translate((0, 0, -BACK))),
                 (tray, lid), (on_vehicle(tray), base), (on_vehicle(lid), base)]:
        assert a.intersect(b).Volume() < 0.001
    export("S4_closed_back", tray)
    export("S4_closed_bezel", lid.rotate((0, 0, 0), (1, 0, 0), 180).translate((0, 0, COVER_TOP)))
    export("S4_closed_saddle", base.translate((0, 0, -BEAM_BOTTOM)))
    export("S4_closed_fit_ring", fit_ring())
