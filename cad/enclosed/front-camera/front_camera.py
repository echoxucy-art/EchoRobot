"""Replacement Galaxy S4 faceplate with corrected camera and Home cutouts (mm)."""

from pathlib import Path
import sys

import cadquery as cq


OUT = Path(__file__).resolve().parent
sys.path.insert(0, str(OUT.parent))
from enclosure import (CASE_FASTENERS, COVER_BOTTOM, COVER_TOP, LID_PIN_BOTTOM,
                       export, front_bezel, rear_shell)


# Registered to the active screen corners in the photo of the installed handset.
# The portrait top is at -X and the portrait right side is at +Y in the case.
LENS_X, LENS_Y = -63.9, 22.2
LENS_RADIUS, FACE_RADIUS = 3.05, 4.35
# Keep the revised slot centerline and extend the ends over the light sensor
# and the two proximity/gesture windows, with a bridge to the camera flare.
EARPIECE = (-67.5, -62.9, -14.3, 16.2)
# The close-up shows that the Home key sits about 1.1 mm toward the display.
# The 18.8 × 6.5 mm opening leaves a 1.85 mm web by the display opening.
HOME_BUTTON = (58.65, 65.15, -9.4, 9.4)
HOME_CORNER = 2.6


def faceplate():
    bezel = front_bezel(earpiece=EARPIECE, home_button=HOME_BUTTON, home_corner=HOME_CORNER)
    flare = cq.Solid.makeCone(LENS_RADIUS - 0.06, FACE_RADIUS + 0.06,
                              COVER_TOP - COVER_BOTTOM + 0.20,
                              cq.Vector(LENS_X, LENS_Y, COVER_BOTTOM - 0.10))
    cover = bezel.cut(flare).clean()
    assert cover.intersect(rear_shell()).Volume() < 0.01
    # The four existing insert posts, including their full bores, are preserved.
    for x, y in CASE_FASTENERS:
        post_region = cq.Solid.makeCylinder(2.24, COVER_BOTTOM - LID_PIN_BOTTOM,
                                            cq.Vector(x, y, LID_PIN_BOTTOM))
        assert bezel.intersect(post_region).cut(cover).Volume() < 0.001
    return cover


if __name__ == "__main__":
    plate = faceplate()
    print_model = plate.rotate((0, 0, 0), (1, 0, 0), 180).translate((0, 0, COVER_TOP))
    # The existing exporter targets the original part directory, so save the
    # revision beside this source with the same geometry used in Studio.
    import enclosure
    enclosure.OUT = OUT
    export("S4_closed_bezel_front_camera", print_model)
