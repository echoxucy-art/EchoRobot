"""Open Mini T screw clamp with split magnetic seat. Dimensions are millimetres."""

from pathlib import Path

import cadquery as cq
import numpy as np
import trimesh

from iphone_mount import BUTTONS, IPHONE_LENGTH, RING_FROM_PORTRAIT_TOP
from universal_mount import HERE, MOUNT_FASTENERS, along_x, block, drill, on_deck


FACE = 14.0
SEAT_OUTER = 59.6
SEAT_POCKET = 57.0
SEAT_DEPTH = 0.40
BOTTOM = 36.2
TRAVEL_MIN = 63.0
TRAVEL_MAX = 83.0
JAW_INNER, JAW_OUTER = 52.0, 58.4
RAIL_Z = 1.52
AXLE = 5.70
WHEEL_START, WHEEL_END = -29.55, -24.25
WHEEL_RADIUS = 5.97
SCREW_LENGTH = 30.5
SCREW_PITCH = 1.60
ROOT_RADIUS = 2.07
CREST_RADIUS = 2.65
NUT_WIDTH = 8.20
NUT_DEPTH = 4.40
NUT_Y = 1.12
GUIDE_HOLES = ((-15.5, -19.40), (15.5, -19.40))
RING_HOLES = ((-18.7, 0.0), (18.7, 0.0))


def plate(points, z0, z1):
    return cq.Workplane("XY", origin=(0, 0, z0)).polyline(points).close().extrude(z1-z0).val()


def axial(radius, start, end):
    return cq.Solid.makeCylinder(radius, end-start, cq.Vector(0,start,AXLE), cq.Vector(0,1,0))


def jaw_pair(edge, foot_z, *, upper=False):
    # The contact bevel varies progressively with the phone's thickness.
    form = [
        (edge-2.55,foot_z), (edge+2.5,foot_z), (edge+2.5,FACE+12.2),
        (edge+1.25,FACE+13.45), (edge-1.48,FACE+13.45),
        (edge-1.65,FACE+12.9), (edge,FACE+7.502),
        (edge,foot_z+2.7), (edge-2.55,foot_z+2.7),
    ]
    right = along_x(JAW_INNER,JAW_OUTER,form)
    if upper:
        right = right.mirror("XZ")
    return right,right.mirror("YZ")


def body():
    disc=drill(0,0,SEAT_OUTER/2,0,1.32)
    arm=plate([(17,22.1),(24.8,24.0),(37.5,31.0),(55.5,34.55),
               (57.8,37.9),(51.8,37.7),(34.8,34.6),(17,27.1)],0,3.0)
    rail=block(12.8,15.2,-20.45,9.8,0,6.30,.8)
    mount=[]
    for x,y in GUIDE_HOLES:
        mount.append(block(x-2.7,x+2.7,y-2.0,y+2.25,0,6.34,.75))
    for x,y in RING_HOLES:
        mount.append(block(x-3.1,x+3.1,y-3.45,y+3.45,0,12.0,1.2))

    # These three open walls support the wheel directly from the bed.
    stop=block(-7.25,7.25,-31.8,-29.88,0,6.28)
    wings=block(7.04,7.82,-31.8,-23.72,0,6.28)
    bearing=block(-7.8,7.8,-24.0,-22.44,0,6.30)
    opening=axial(2.95,-24.15,-21.9).fuse(block(-2.95,2.95,-24.12,-21.9,AXLE,8.0))
    bearing=bearing.cut(opening)

    anchors=[piece for x,y in MOUNT_FASTENERS
             for piece in (drill(x,y,1.4,-.1,.65),drill(x,y,2.62,.60,15.0))]
    pilots=[drill(x,y,1.04,1.90,6.45) for x,y in GUIDE_HOLES]
    pilots += [drill(x,y,1.04,6.17,12.07) for x,y in RING_HOLES]
    # Full-depth rear window and shallow clearance under the moving nut.
    wheel_window=block(-6.55,6.55,-29.85,-24.05,-.1,1.4,.4)
    nut_path=block(-5.05,5.05,-22.05,5.2,-.1,1.46,1.0)
    return disc.fuse(arm,arm.mirror("YZ"),rail,rail.mirror("YZ"),
                     *jaw_pair(BOTTOM,0),*mount,stop,wings,wings.mirror("YZ"),bearing
                    ).cut(wheel_window,nut_path,*anchors,*pilots).clean()


def rider():
    runner=block(8.0,12.35,-26.45,10.8,RAIL_Z,5.68,.8)
    arm=plate([(8.5,-26.52),(23.6,-26.52),(40.0,-26.80),(57.8,-27.37),
               (57.8,-24.9),(51.9,-24.48),(39.0,-23.20),
               (23.3,-22.85),(8.5,-22.85)],RAIL_Z,4.55)
    cross=block(-10.7,10.7,NUT_Y-3.27,NUT_Y+3.27,RAIL_Z,10.15,.7)
    cavity=block(-4.27,4.27,NUT_Y-2.29,NUT_Y+2.29,1.48,10.2)
    shaft=axial(2.95,NUT_Y-3.35,NUT_Y+3.35)
    shaft=shaft.fuse(block(-2.95,2.95,NUT_Y-3.35,NUT_Y+3.35,AXLE,10.2))
    # Keeper pins ride in these wide, vertical slots. Ends set both limits.
    slots=[block(x-1.07,x+1.07,-25.72,-2.72,RAIL_Z-.05,5.8,.67)
           for x in (-10.2,10.2)]
    return runner.fuse(runner.mirror("YZ"),arm,arm.mirror("YZ"),cross,
                       *jaw_pair(TRAVEL_MIN-BOTTOM,RAIL_Z,upper=True)
                      ).cut(cavity,shaft,*slots).clean()


def keeper():
    cap=block(-18.6,18.6,-32.28,-16.95,6.34,8.19,1.45)
    window=block(-6.65,6.65,-29.80,-20.78,6.12,8.30,.65)
    crossbar_clearance=block(-11.0,11.0,-22.65,-16.84,6.22,8.28)
    holes=[drill(x,y,1.43,6.24,8.3) for x,y in GUIDE_HOLES]
    pins=[block(x-.60,x+.60,-25.03,-23.76,3.97,6.42,.29) for x in (-10.2,10.2)]
    # The complete keeper is turned over for printing, with the pins pointing up.
    return cap.cut(window,crossbar_clearance,*holes).fuse(*pins).clean()


def seat():
    ring=drill(0,0,SEAT_OUTER/2,12,FACE)
    ring=ring.cut(drill(0,0,20.65,11.9,FACE+.1))
    ears=[block(x-2.75,x+2.75,-3.2,3.2,12,FACE,1.0) for x,y in RING_HOLES]
    cuts=[tool for x,y in RING_HOLES
          for tool in (drill(x,y,1.43,11.93,FACE+.15),
                       drill(x,y,2.45,12.4,FACE+.15))]
    # Only the annulus receives the recess, so both attachment tabs stay thick.
    ring=ring.cut(drill(0,0,SEAT_POCKET/2,FACE-SEAT_DEPTH,FACE+.2))
    return ring.fuse(*ears).cut(*cuts).clean()


def screw_envelope():
    return axial(WHEEL_RADIUS,WHEEL_START,WHEEL_END).fuse(
        axial(CREST_RADIUS,WHEEL_END-.03,WHEEL_END+SCREW_LENGTH))


def nut_envelope(gap):
    y=NUT_Y+TRAVEL_MIN-gap
    return block(-NUT_WIDTH/2,NUT_WIDTH/2,y-NUT_DEPTH/2,y+NUT_DEPTH/2,
                 AXLE-NUT_WIDTH/2,AXLE+NUT_WIDTH/2)


def volume(a,b):
    return sum(s.Volume() for s in a.intersect(b).Solids())


def verify_solids(parts):
    fixed,move,hold,ring=parts
    old=cq.importers.importStep(str(HERE.parents[2]/"print"/"galaxy-s4"/"MiniT_S4_Stock_Screw_Base.step")).val()
    driver=screw_envelope()
    for piece in (*parts,driver):
        assert piece.isValid() and len(piece.Solids())==1
        placed=(piece if piece!=move else move.translate((0,TRAVEL_MIN-70,0)))
        assert volume(on_deck(placed),old)<.01
    for a,b in ((fixed,hold),(fixed,ring),(hold,ring),(fixed,driver),(hold,driver),(ring,driver)):
        assert volume(a,b)<.01,(volume(a,b),a.BoundingBox(),b.BoundingBox())
    for x,y in MOUNT_FASTENERS:
        assert volume(fixed,drill(x,y,1.23,-.1,.62))<.001
    for x,y in RING_HOLES:
        assert volume(ring,drill(x,y,2.34,12.41,13.99))<.001

    for gap in (63,64,69.8,71.85,76,80,83):
        shifted=move.translate((0,TRAVEL_MIN-gap,0))
        n=nut_envelope(gap)
        for name,q in (("base",fixed),("keeper",hold),("ring",ring),("drive",driver),("nut",n)):
            assert volume(shifted,q)<.01,(gap,name,volume(shifted,q))
        for q in (fixed,hold,ring):
            assert volume(n,q)<.01
        assert n.BoundingBox().ymin>WHEEL_END+2.4
        assert n.BoundingBox().ymax<WHEEL_END+SCREW_LENGTH

    for gap in (60.7,86.1):
        assert volume(move.translate((0,TRAVEL_MIN-gap,0)),hold)>.18

    # The drive and nut can be loaded from the open side before the keeper is on.
    m=move.translate((0,TRAVEL_MIN-78,0))
    for dz in (.25,1.,2.,4.,10.):
        for p in (m,driver,nut_envelope(78)):
            assert volume(p.translate((0,0,dz)),fixed)<.02,("drop",dz,volume(p.translate((0,0,dz)),fixed))

    # The screw pulls the slider through the phone width and into the bevel.
    # The bevel contact offsets are solved from the nominal phone thickness.
    for length,width,thick,name in ((136.6,69.8,7.9,"S4"),(150.01,71.85,8.75,"iPhone")):
        inset=1.65*(thick-7.502)/(12.9-7.502)
        target=width+2*inset+.08
        assert target>TRAVEL_MIN+1 and target<TRAVEL_MAX-2
        top=BOTTOM-inset-.04-width
        shift=move.translate((0,TRAVEL_MIN-target,0))
        for sign in (-1,1):
            center_x=(RING_FROM_PORTRAIT_TOP-IPHONE_LENGTH/2)*sign if name=="iPhone" else 0
            phone=block(center_x-length/2, center_x+length/2, top,top+width, FACE,FACE+thick,7)
            for p in (fixed,shift,hold,ring,driver):
                assert volume(phone,p)<.01,(name,volume(phone,p))
            front=phone.translate((0,0,3.4))
            assert min(volume(front,p) for p in (fixed,shift))>3
            if name=="iPhone":
                for key,side,d,half in BUTTONS:
                    x=(d-RING_FROM_PORTRAIT_TOP)*sign
                    upper=(side=="right")== (sign==1)
                    y0,y1=(top-8,top+1) if upper else (top+width-1,top+width+8)
                    box=block(x-half-4,x+half+4,y0,y1,8,FACE+14)
                    assert all(volume(p,box)<.001 for p in (fixed,shift,hold,ring,driver)),key
        print(f"{name}: working gap {target:.2f} mm",flush=True)


def thread_mesh(is_nut=False):
    # Lathing directly on the helical surface keeps both printed meshes closed.
    divisions=96
    theta=np.arange(divisions)*2*np.pi/divisions
    unit=np.column_stack((np.cos(theta),np.sin(theta)))
    def band(z,rad):
        return np.column_stack((unit*np.broadcast_to(rad,(divisions,))[:,None],
                                np.full(divisions,z)))
    def threaded(z):
        phase=np.abs((z/SCREW_PITCH-theta/(2*np.pi)+.5)%1-.5)
        if is_nut:
            edge=.17*max(0,1-min(z,NUT_DEPTH-z)/.36)
            return ROOT_RADIUS+.16+edge+(CREST_RADIUS-ROOT_RADIUS)*np.clip((.44-phase)/.24,0,1)
        engagement=min(1,max(0,(z-2.55)/1.1),max(0,(SCREW_LENGTH-z)/.95))
        shoulder=CREST_RADIUS if z<=2.55 else ROOT_RADIUS
        blend=max(0,1-(z-2.55)/.75) if z>2.55 else 0
        root=shoulder if z<=2.55 else ROOT_RADIUS+(CREST_RADIUS-ROOT_RADIUS)*blend
        return np.minimum(CREST_RADIUS,root+(CREST_RADIUS-ROOT_RADIUS)*engagement*np.clip((.37-phase)/.24,0,1))
    if is_nut:
        sq=(NUT_WIDTH/2)/np.maximum(np.abs(unit[:,0]),np.abs(unit[:,1]))
        layers=[band(-.001,sq-.14),band(.20,sq),band(NUT_DEPTH-.16,sq),
                band(NUT_DEPTH,sq-.13)]
        layers += [band(z,threaded(z)) for z in np.linspace(NUT_DEPTH,0,112)]
    else:
        ridged=WHEEL_RADIUS-.31*(1+np.cos(24*theta))/2
        floor=-(WHEEL_END-WHEEL_START)
        layers=[band(floor,ridged-.23),band(floor+.23,ridged),band(-.25,ridged),
                band(0,ridged-.28)]
        layers += [band(z,threaded(z)) for z in np.linspace(0,SCREW_LENGTH,650)]
    verts=list(np.concatenate(layers))
    faces=[]
    for i in range(len(layers)-1+int(is_nut)):
        a=i*divisions
        b=(a+divisions)%len(verts)
        for u in range(divisions):
            v=(u+1)%divisions
            faces.extend(((a+u,a+v,b+v),(a+u,b+v,b+u)))
    if not is_nut:
        k=len(verts)-divisions
        end=len(verts)
        verts += [[0,0,layers[0][0,2]],[0,0,layers[-1][0,2]]]
        faces += [(end,(i+1)%divisions,i) for i in range(divisions)]
        faces += [(end+1,k+i,k+(i+1)%divisions) for i in range(divisions)]
    mesh=trimesh.Trimesh(verts,faces,process=True)
    assert mesh.is_volume and len(mesh.split())==1
    mesh.apply_translation((0,0,-mesh.bounds[0,2]))
    return mesh


def export(out):
    out.mkdir(parents=True,exist_ok=True)
    parts=(body(),rider(),keeper(),seat())
    verify_solids(parts)
    names=("01_Fixed_Base","02_Upper_Clamp","03_Open_Keeper","04_Magnetic_Ring_Seat")
    for part,name in zip(parts,names):
        if name==names[2]:
            part=part.rotate((0,0,0),(1,0,0),180)
        part=part.translate((0,0,-part.BoundingBox().zmin))
        cq.exporters.export(part,str(out/f"{name}.stl"),tolerance=.04,angularTolerance=.12)
        m=trimesh.load_mesh(out/f"{name}.stl")
        assert m.is_volume and len(m.split())==1
    thread_mesh().export(out/"05_Dial_and_Lead_Screw.stl")
    thread_mesh(is_nut=True).export(out/"06_Square_Nut.stl")
    a=cq.Assembly(name="Mini T compact open clamp")
    colors=((.39,.49,.56),(.2,.4,.39),(.33,.42,.46),(.18,.48,.55),(.71,.46,.24),(.69,.55,.35))
    posed=(parts[0],parts[1].translate((0,TRAVEL_MIN-70.15,0)),parts[2],parts[3],
           screw_envelope(),nut_envelope(70.15))
    for name,part,col in zip((*names,"05_Drive_Envelope","06_Nut_Envelope"),posed,colors):
        a.add(part,name=name,color=cq.Color(*col))
    a.export(str(out/"MiniT_Compact_Open_Clamp.step"))


if __name__=="__main__":
    import argparse
    parser=argparse.ArgumentParser()
    parser.add_argument("output",type=Path)
    export(parser.parse_args().output)
