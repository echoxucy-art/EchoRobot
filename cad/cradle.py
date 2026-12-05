"""Galaxy S4 open-back cradle. Dimensions in mm. Run with CadQuery and trimesh."""

from pathlib import Path

import cadquery as cq
import trimesh


OUT = Path(__file__).resolve().parent
PHONE_LENGTH = 136.6
PHONE_WIDTH = 69.8
PHONE_THICKNESS = 7.9
EDGE_CLEARANCE = 0.5  # on each side
PAD_ALLOWANCE = 0.85  # combined thickness and compression allowance
FLOOR = 3.8
TAB_HEIGHT = 2.4
HALF_LENGTH = PHONE_LENGTH / 2 + EDGE_CLEARANCE
HALF_WIDTH = PHONE_WIDTH / 2 + EDGE_CLEARANCE
TOWER_Z = FLOOR + PHONE_THICKNESS + PAD_ALLOWANCE
TOWER_X = HALF_LENGTH + 4.0
TOWER_Y = 17.5
RAIL_Y = 23.5
SIDE_STOP_X = HALF_LENGTH - 14.0
PATTERN_X, PATTERN_Y = 32.0, 26.0  # upper connection to future chassis adapter
NUT_DEPTH = 3.2


def block(x0, x1, y0, y1, z0, z1, radius=0):
    shape = cq.Workplane("XY").box(
        x1 - x0, y1 - y0, z1 - z0, centered=(True, True, False)
    )
    if radius:
        shape = shape.edges("|Z").fillet(radius)
    return shape.val().translate(((x0 + x1) / 2, (y0 + y1) / 2, z0))


def drill(x, y, radius, z0, z1):
    return cq.Solid.makeCylinder(radius, z1 - z0, cq.Vector(x, y, z0))


def captive_nut(x, y):
    return (
        cq.Workplane("XY", origin=(x, y, -0.1))
        .polygon(6, 6.6)
        .extrude(NUT_DEPTH + 0.1)
        .val()
    )


def phone_tray():
    outer = TOWER_X + 4.4
    half_outer_width = HALF_WIDTH + 3.6
    rails = [
        block(-outer, outer, y - 4.5, y + 4.5, 0, FLOOR, 1.5)
        for y in (-RAIL_Y, RAIL_Y)
    ]
    parts = [block(-22, 22, -RAIL_Y - 1, RAIL_Y + 1, 0, FLOOR, 2.5)]
    holes = []
    for x in (-PATTERN_X / 2, PATTERN_X / 2):
        for y in (-PATTERN_Y / 2, PATTERN_Y / 2):
            holes.extend([
                drill(x, y, 1.7, -0.1, FLOOR + 0.1),
                cq.Solid.makeCone(1.65, 3.6, 1.95, cq.Vector(x, y, FLOOR - 1.95)),
            ])

    for side in (-1, 1):
        x0, x1 = sorted((side * HALF_LENGTH, side * outer))
        sx = side * SIDE_STOP_X
        for edge in (-1, 1):
            y = edge * TOWER_Y
            parts.append(block(x0, x1, y - 5.6, y + 5.6, 0, TOWER_Z, 0.9))
            holes.extend([
                drill(side * TOWER_X, y, 1.7, -0.1, TOWER_Z + 0.1),
                captive_nut(side * TOWER_X, y),
            ])
            y0, y1 = sorted((edge * RAIL_Y, edge * half_outer_width))
            parts.append(block(sx - 5.0, sx + 5.0, y0, y1, 0, FLOOR, 1.0))
            y0, y1 = sorted((edge * HALF_WIDTH, edge * half_outer_width))
            parts.append(block(sx - 5.0, sx + 5.0, y0, y1, FLOOR - 0.2, FLOOR + 4.5, 0.8))

    return rails[0].fuse(rails[1], *parts).cut(*holes).clean()


def retainer():
    # The screw is at x=0. The positive-X end covers 2.4 mm of the nominal bezel.
    return block(-4.1, 6.9, -4.2, 4.2, 0, TAB_HEIGHT, 1.2).cut(
        drill(0, 0, 1.7, -0.1, TAB_HEIGHT + 0.1)
    ).clean()


def fit_coupon(tray):
    inner = SIDE_STOP_X - 8.8
    end = tray.intersect(block(inner, TOWER_X + 5, -50, 50, -0.1, TOWER_Z + 0.1))
    link = block(inner, inner + 4.5, -RAIL_Y - 1, RAIL_Y + 1, 0, FLOOR, 0.7)
    return end.fuse(link).clean().translate((-inner, 0, 0))


def export(name, shape):
    assert shape.isValid() and len(shape.Solids()) == 1, name
    cq.exporters.export(shape, str(OUT / f"{name}.step"))
    cq.exporters.export(shape, str(OUT / f"{name}.stl"), tolerance=0.02, angularTolerance=0.08)
    mesh = trimesh.load_mesh(OUT / f"{name}.stl")
    assert mesh.is_watertight and mesh.is_winding_consistent and mesh.is_volume, name
    assert len(mesh.split()) == 1 and abs(mesh.bounds[0, 2]) < 0.001, name
    assert abs(mesh.volume / shape.Volume() - 1) < 0.005, name
    print(f"{name}: {' × '.join(f'{v:.2f}' for v in mesh.extents)} mm | {mesh.volume:.0f} mm³")


def validate_interface(tray, tab):
    # A conservative rectangular handset envelope must be able to seat from above.
    handset = block(-PHONE_LENGTH / 2, PHONE_LENGTH / 2, -PHONE_WIDTH / 2, PHONE_WIDTH / 2,
                    FLOOR + 0.50, FLOOR + 0.50 + PHONE_THICKNESS)
    assert tray.intersect(handset).Volume() < 0.001
    for side in (-1, 1):
        usb_clear = block(-6, 6, -10, 10, FLOOR + 0.5, FLOOR + 7.5).translate(
            (side * (HALF_LENGTH + 5.5), 0, 0)
        )
        assert tray.intersect(usb_clear).Volume() < 0.001
        for y in (-TOWER_Y, TOWER_Y):
            installed = tab.rotate((0, 0, 0), (0, 0, 1), 180 if side > 0 else 0).translate(
                (side * TOWER_X, y, TOWER_Z)
            )
            assert installed.intersect(handset).Volume() < 0.001
            assert installed.intersect(handset.translate((0, 0, 1))).Volume() > 0.1


if __name__ == "__main__":
    cradle = phone_tray()
    tab = retainer()
    validate_interface(cradle, tab)
    export("S4_cradle", cradle)
    export("S4_retainer_x4", tab)
    export("S4_fit_coupon", fit_coupon(cradle))
