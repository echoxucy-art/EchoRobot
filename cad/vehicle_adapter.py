"""Fixed Mini T phone adapter, dimensioned from DDWMAKER's Mini T V1.1 3MF.

Assembly frame is the original source frame, with X shifted to the vehicle centre.
Positive Y faces the front. Exports are moved to Z=0 for printing.
"""

import cadquery as cq

from cradle import PATTERN_X, PATTERN_Y, block, captive_nut, drill, export


SLOT_CENTRES = (-7.303, 9.697)
SLOT_WIDTH = 7.0
SLOT_Z_BOTTOM = -10.83
SLOT_Z_TOP = -8.03
OUTER_BODY_FACE = 24.72
SHOE_X = 30.0
SHOE_BOTTOM = SLOT_Z_BOTTOM + 0.2
BEAM_BOTTOM = 5.5
BEAM_TOP = 10.5
UPRIGHT_FACE = 17.0
PHONE_CENTRE_Z = 40.5


def tongue(y):
    """A closed leading bar with two flexible arms and shallow latch ramps."""
    z0, z1 = SHOE_BOTTOM, SLOT_Z_TOP - 0.2
    width = SLOT_WIDTH - 0.64
    lip = width / 2
    arm = 0.95
    nose = block(18.58, 19.53, y - lip, y + lip, z0, z1, 0.24)
    parts = [nose]
    for side in (-1, 1):
        low, high = sorted((y + side * (lip - arm), y + side * lip))
        parts.append(block(19.34, OUTER_BODY_FACE + 0.38, low, high, z0, z1))
        points = [(19.42, y + side * (lip - 0.10)),
                  (19.99, y + side * (lip + 0.51)),
                  (20.57, y + side * (lip - 0.10))]
        ramp = cq.Workplane("XY", origin=(0, 0, z0)).polyline(points).close().extrude(z1-z0).val()
        parts.append(ramp)
    return parts[0].fuse(*parts[1:]).clean()


def shoe():
    base = block(OUTER_BODY_FACE + 0.18, 34.6, -13.0, 15.5,
                 SHOE_BOTTOM, BEAM_BOTTOM, 0.85)
    holes = []
    for y in SLOT_CENTRES:
        holes.append(drill(SHOE_X, y, 1.7, SHOE_BOTTOM - 0.1, BEAM_BOTTOM + 0.1))
        holes.append(captive_nut(SHOE_X, y).translate((0, 0, SHOE_BOTTOM)))
    return base.fuse(*(tongue(y) for y in SLOT_CENTRES)).cut(*holes).clean()


def gusset(x0, x1):
    return (cq.Workplane("YZ", origin=(x0, 0, 0))
            .polyline([(-12, BEAM_TOP - 0.3), (13.5, BEAM_TOP - 0.3), (13.5, 55.0)])
            .close().extrude(x1-x0).val())


def beam():
    foot = block(-35.0, 35.0, -14.0, 21.5, BEAM_BOTTOM, BEAM_TOP, 2.2)
    wall = block(-22.7, 22.7, UPRIGHT_FACE - 5.0, UPRIGHT_FACE,
                 BEAM_TOP - 0.22, 59.6, 1.05)
    solid = foot.fuse(wall, gusset(-22.4, -19.1), gusset(19.1, 22.4)).clean()
    holes = [drill(x, y, 1.7, BEAM_BOTTOM - 0.1, BEAM_TOP + 0.1)
             for x in (-SHOE_X, SHOE_X) for y in SLOT_CENTRES]
    for x in (-PATTERN_X / 2, PATTERN_X / 2):
        for z in (PHONE_CENTRE_Z - PATTERN_Y/2, PHONE_CENTRE_Z + PATTERN_Y/2):
            holes.append(cq.Solid.makeCylinder(1.7, 5.2, cq.Vector(x, UPRIGHT_FACE-5.1, z), cq.Vector(0, 1, 0)))
    return solid.cut(*holes).clean()


if __name__ == "__main__":
    right = shoe()
    left = right.mirror("YZ")
    bridge = beam()
    assert right.intersect(bridge).Volume() < 0.001
    assert left.intersect(bridge).Volume() < 0.001
    export("MiniT_adapter_right", right.translate((0, 0, -SHOE_BOTTOM)))
    export("MiniT_adapter_left", left.translate((0, 0, -SHOE_BOTTOM)))
    export("MiniT_adapter_bridge", bridge.translate((0, 0, -BEAM_BOTTOM)))
