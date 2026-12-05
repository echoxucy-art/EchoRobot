"""One-piece Galaxy S4 display mount for the two Mini T V1.1 cover slots (mm)."""

from pathlib import Path
import sys

import cadquery as cq
import trimesh


OUT = Path(__file__).resolve().parent
sys.path.insert(0, str(OUT.parent))
from enclosure import CASE_ANGLE, MOUNT_FASTENERS, block, drill, rear_shell


# Local coordinates of the original part L6, as stored in the V1.1 3MF.
DECK_TOP = 8.10
SLOT_X = 11.85035
SLOTS = ((-34.51789, 7.00, 3.20), (5.83598, 5.00, 3.00))
CASE_CENTRE = (0, 0.8, 51.4)
ARM_BOTTOM, ARM_TOP = 8.20, 13.50


def on_deck(shape):
    return shape.rotate((0, 0, 0), (1, 0, 0), CASE_ANGLE).translate(CASE_CENTRE)


def arm(sy, width, depth):
    half = depth / 2
    inner_edge = 3.35 if sy > 0 else sy - half - 2.0
    bearing_pad = block(-14.6, 17.4, inner_edge, sy + half + 2.0,
                        ARM_BOTTOM, ARM_TOP, 1.6)
    flex_clearance = block(SLOT_X - width / 2 - 0.50, SLOT_X + width / 2 + 0.50,
                           sy - half - 0.30, sy + half + 0.30, ARM_BOTTOM - 0.1, 11.40)
    return bearing_pad.cut(flex_clearance)


def clip(sy, width, depth):
    edge = width / 2
    outside = edge - 0.31
    inside = outside - (1.25 if width == 7 else 1.08)
    thickness = depth - 0.48
    prongs = []
    for side in (-1, 1):
        profile = [(inside - 0.25, 12.8), (outside + 0.10, 12.8),
                   (outside, 10.5), (outside, 4.17), (edge + 0.30, 3.78),
                   (edge + 0.30, 3.51), (inside + 0.48, 1.65),
                   (inside, 1.65), (inside, 10.55)]
        points = [(SLOT_X + side * x, z) for x, z in profile]
        prongs.append(cq.Workplane("XZ", origin=(0, sy + thickness / 2, 0))
                      .polyline(points).close().extrude(thickness).val())
    return prongs


def section(z, x0, x1, y0, y1, radius):
    return block(x0, x1, y0, y1, z, z + 0.1, radius).faces("<Z").Wires()[0]


def phone_mount_holes(*, stock_screws=False):
    radius, depth = (1.10, 6.0) if stock_screws else (2.04, 5.65)
    holes = [drill(x, y, radius, -depth, 0.1) for x, y in MOUNT_FASTENERS]
    if stock_screws:
        holes.extend(cq.Solid.makeCone(radius, 1.40, 0.36, cq.Vector(x, y, -0.30))
                     for x, y in MOUNT_FASTENERS)
    return [on_deck(hole) for hole in holes]


def display_mount(*, stock_screws=False):
    spine = block(-17.4, 2.6, -37.3, 8.7, ARM_BOTTOM, ARM_TOP, 2.4)
    profiles = [
        (12.4, -16.5, 2.2, -17.0, 7.4, 2.6),
        (25.0, -16.0, 2.4, -10.6, 4.8, 2.5),
        (32.0, -18.7, 14.9, -8.7, 4.0, 2.7),
        (42.0, -20.7, 20.7, -6.8, 2.8, 2.6),
        (54.0, -20.7, 20.7, -6.7, 1.5, 2.6),
        (65.1, -20.3, 20.3, -5.5, -0.9, 1.9),
    ]
    upright = cq.Solid.makeLoft([section(*profile) for profile in profiles], True)
    flange = on_deck(block(-21.6, 21.6, -17.2, 17.2, -6.9, 0, 2.9))
    near_screen = on_deck(block(-75, 75, -38.2, 38.2, 0, 35))
    hardware = phone_mount_holes(stock_screws=stock_screws)
    base = spine.fuse(upright, flange).cut(near_screen, *hardware).clean()
    anchors = [piece for slot in SLOTS for piece in (arm(*slot), *clip(*slot))]
    servo_space = block(4.8, 19.1, -30.65, 3.25, 7.9, 28.0)
    result = base.fuse(*anchors).cut(servo_space).clean()
    assert result.isValid() and len(result.Solids()) == 1
    assert on_deck(rear_shell()).intersect(result).Volume() < 0.01
    return result


def save_stl(part, filename):
    part = part.translate((0, 0, -part.BoundingBox().zmin))
    cq.exporters.export(part, str(filename), tolerance=0.014, angularTolerance=0.08)
    mesh = trimesh.load_mesh(filename)
    assert mesh.is_volume and len(mesh.split()) == 1
    print(filename.name, mesh.extents.round(2), round(mesh.volume, 1))


def on_print_face(part):
    # The phone mounting face goes on the bed. The snap arms flex along the layers.
    return (part.translate(tuple(-v for v in CASE_CENTRE))
            .rotate((0, 0, 0), (1, 0, 0), 180 - CASE_ANGLE))


if __name__ == "__main__":
    mount = display_mount()
    cq.exporters.export(mount, str(OUT / "MiniT_S4_Two_Slot_Base.step"))
    save_stl(on_print_face(mount), OUT / "MiniT_S4_Two_Slot_Base.stl")
    if "--compare" in sys.argv:
        alt = mount.rotate((0, 0, 0), (0, 1, 0), -90)
        save_stl(alt, OUT / "MiniT_S4_Two_Slot_Side.stl")
