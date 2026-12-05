"""One-piece Mini T display stand with a hollow servo and cable shroud (mm)."""

from pathlib import Path
import sys

import cadquery as cq

from servo_mount import (ARM_BOTTOM, SLOTS, block, clip, display_mount,
                         on_deck, on_print_face, phone_mount_holes,
                         rear_shell, save_stl, section)


OUT = Path(__file__).resolve().parent


def shrouded_mount(*, stock_screws=False):
    base = display_mount(stock_screws=stock_screws)
    # Start the full-width skirt at the clip pads. The rear wall follows the
    # servo envelope and then tapers into the back of the phone mounting plate.
    outer_profiles = [
        (ARM_BOTTOM, -20.4, 20.4, -38.75, 10.2, 2.8),
        (26.5, -20.4, 20.4, -38.75, 8.6, 2.8),
        (31.5, -20.7, 20.7, -37.6, 7.2, 2.8),
        (36.5, -21.1, 21.1, -33.2, 4.9, 2.8),
        (49.0, -21.6, 21.6, -15.2, 2.4, 2.8),
        (54.5, -21.6, 21.6, -9.0, 1.6, 2.6),
        (61.5, -21.6, 21.6, -7.58, 0.6, 2.4),
        (65.5, -21.6, 21.6, -8.15, 0.0, 2.4),
    ]
    shell = cq.Solid.makeLoft([section(*profile) for profile in outer_profiles], True)
    skin = 1.9
    inner_profiles = [
        (z if i else z - 0.3, x0 + skin, x1 - skin, y0 + skin, y1 - skin, radius - skin)
        for i, (z, x0, x1, y0, y1, radius) in enumerate(outer_profiles[:-1])
    ]
    inside = cq.Solid.makeLoft([section(*profile) for profile in inner_profiles], True)
    phone_clearance = on_deck(block(-75, 75, -38.2, 38.2, 0, 35))
    fastener_clearance = phone_mount_holes(stock_screws=stock_screws)

    # The original upper servo is mounted upside down. Its mounting ears are
    # near the deck, and the cable runs down just ahead of the larger clip.
    motor_cavity = block(3.9, 18.8, -32.95, 1.2, 7.2, 29.2, 1.15)
    ear_clearance = block(4.55, 18.8, -32.95, 3.25, 7.2, 13.2, 0.7)
    cable_relief = block(7.65, 16.05, -33.06, -26.7, 7.2, 16.4, 0.85)
    shell = shell.cut(inside, phone_clearance, *fastener_clearance).clean()
    mount = base.fuse(shell).cut(motor_cavity, ear_clearance, cable_relief).clean()

    assert mount.isValid() and len(mount.Solids()) == 1
    assert on_deck(rear_shell(stock_screws=stock_screws)).intersect(mount).Volume() < 0.01
    for slot in SLOTS:
        for prong in clip(*slot):
            assert base.intersect(prong).cut(mount).Volume() < 0.001
    return mount


if __name__ == "__main__":
    stock_screws = "--stock-screws" in sys.argv
    mount = shrouded_mount(stock_screws=stock_screws)
    name = "MiniT_S4_Stock_Screw_Base" if stock_screws else "MiniT_S4_Shrouded_Base"
    cq.exporters.export(mount, str(OUT / f"{name}.step"))
    save_stl(on_print_face(mount), OUT / f"{name}.stl")
    if stock_screws:
        import enclosure
        enclosure.OUT = OUT
        enclosure.export("S4_Stock_Screw_Back", rear_shell(stock_screws=True))
    if "--compare" in sys.argv:
        side = mount.rotate((0, 0, 0), (0, 1, 0), -90)
        save_stl(side, OUT / "Shrouded_Base_Side.stl")
