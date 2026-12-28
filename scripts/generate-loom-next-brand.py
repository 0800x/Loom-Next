#!/usr/bin/env python3
"""Approved Loom Next blue woven-network concept, source-native static assets.

Run only for the Loom-owned asset refresh, not during Android builds.
Reproduction environment: Pillow 13.0.0, Shapely 2.1.2.
The approved PNG/GIF are source artwork, not application screenshots.
"""
from pathlib import Path
import argparse, hashlib, math
from PIL import Image, ImageDraw
from shapely.geometry import LineString, Point
from shapely.ops import unary_union

N=512
S=3
BLUE=(36,147,221,255)
WHITE=(255,255,255,255)
BLUE_HEX="#2493DD"
APPROVED_PNG="950f311eb22988ed92e4831703e8196f38fe54656edc2656963100f7cf817ef0"
APPROVED_GIF="1005a9f354dc412477bfae9b820db503578d39e8b222ec9cf4c5f990cfcd7d2e"

def point(t,which):
    # Exact approved renderer coordinates, before 3x raster supersampling.
    x=(t-.5)*250
    y=(1 if which==0 else -1)*47*math.cos(2*math.pi*t)
    a=math.radians(-28)
    return 256+x*math.cos(a)-y*math.sin(a),256+x*math.sin(a)+y*math.cos(a)

def scaled_point(t,which):
    x,y=point(t,which)
    return x*S,y*S

def samples(which,lo,hi):
    steps=max(3,int((hi-lo)*200))
    return [point(lo+(hi-lo)*i/steps,which) for i in range(steps+1)]

def raster_path(draw,which,lo,hi,width,color):
    if hi <= lo:return
    steps=max(3,int((hi-lo)*200))
    pts=[scaled_point(lo+(hi-lo)*i/steps,which) for i in range(steps+1)]
    w=int(width*S)
    draw.line([(round(x),round(y)) for x,y in pts],fill=color,width=w)
    for x,y in pts:
        r=w/2;draw.ellipse((x-r,y-r,x+r,y+r),fill=color)

def dot(draw,t,which,r,fill):
    x,y=scaled_point(t,which);r*=S;draw.ellipse((x-r,y-r,x+r,y+r),fill=fill)

def ease(x):
    x=max(0,min(1,x));return x*x*(3-2*x)

def render(progress=1,pulse=0,round_icon=False):
    im=Image.new('RGBA',(N*S,N*S),(0,0,0,0))
    draw=ImageDraw.Draw(im)
    if round_icon:
        draw.ellipse((0,0,N*S-1,N*S-1),fill=BLUE)
    else:
        draw.rounded_rectangle((0,0,N*S-1,N*S-1),radius=112*S,fill=BLUE)
    p0=ease(progress/0.85)
    p1=ease((progress-.10)/0.85)
    p=[p0,p1]
    for k in (0,1):raster_path(draw,k,0,p[k],25,WHITE)
    for t,k in ((.25,0),(.75,1)):
        lo=t-.06;hi=min(t+.06,p[k])
        if hi>lo and p[1-k]>lo:
            raster_path(draw,k,lo,hi,41,BLUE)
            raster_path(draw,k,max(0,lo-.035),min(p[k],hi+.035),25,WHITE)
    for k in (0,1):
        if p[k]>.01:dot(draw,0,k,17,WHITE)
        if p[k]>.02:
            rr=17 if p[k]>.975 else 15
            dot(draw,p[k],k,rr,WHITE)
    if pulse>0:
        for i,k in enumerate((0,1,0,1)):
            t=0 if i<2 else 1
            q=max(0,1-abs(pulse-(.22+i*.17))/.27)
            if q>0:
                x,y=scaled_point(t,k);r=(17+13*q)*S
                draw.ellipse((x-r,y-r,x+r,y+r),outline=(195,232,255,255),width=max(1,int(2.5*S*q)))
    return im.resize((N,N),Image.Resampling.LANCZOS)

def silhouette():
    # Vector equivalent of the *same* paint operations. Subtract the blue
    # crossing strokes and then restore the white overpass rather than baking
    # blue opaque paint into the foreground. This preserves actual transparent
    # weave gaps through adaptive launcher and monochrome tinting.
    def stroke(k,lo,hi,width):
        return LineString(samples(k,lo,hi)).buffer(width/2,quad_segs=32,cap_style='round',join_style='round')
    shape=unary_union([stroke(0,0,1,25),stroke(1,0,1,25)])
    for t,k in ((.25,0),(.75,1)):
        lo=t-.06;hi=t+.06
        shape=shape.difference(stroke(k,lo,hi,41)).union(stroke(k,max(0,lo-.035),min(1,hi+.035),25))
    shape=shape.union(unary_union([Point(point(t,k)).buffer(17,quad_segs=32) for t in (0,1) for k in (0,1)]))
    # Smooth polygon approximation error <0.025 pixels in 512-unit artwork.
    shape=shape.simplify(.025,preserve_topology=True)
    if not shape.is_valid or shape.is_empty:
        raise ValueError("Invalid brand silhouette")
    return shape

def path_data(shape):
    polygons=[shape] if shape.geom_type=='Polygon' else list(shape.geoms)
    def ring(coords):
        pts=list(coords)[:-1]
        return "M"+" L".join(f"{x:.3f},{y:.3f}" for x,y in pts)+" Z"
    out=[]
    for poly in sorted(polygons,key=lambda p:p.bounds):
        out.append(ring(poly.exterior.coords))
        out.extend(ring(i.coords) for i in poly.interiors)
    return " ".join(out)

def write_text(path,s):
    path.parent.mkdir(parents=True,exist_ok=True)
    path.write_text(s,encoding='utf-8')

def svg(path,d,background='',ink='#FFFFFF'):
    write_text(path,'<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512" role="img" aria-label="Loom Next woven network mark">\n'
        '  <title>Loom Next — woven network</title>\n'+('  '+background+'\n' if background else '')+
        f'  <path fill="{ink}" fill-rule="evenodd" d="{d}"/>\n</svg>\n')

def vector(path,d,size,viewport,shift,ink):
    group_start=f'    <group android:translateX="{shift}" android:translateY="{shift}">\n' if shift else ''
    group_end='    </group>\n' if shift else ''
    indentation='        ' if shift else '    '
    write_text(path,'<?xml version="1.0" encoding="utf-8"?>\n'
        f'<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{size}dp" android:height="{size}dp"\n'
        f'    android:viewportWidth="{viewport}" android:viewportHeight="{viewport}">\n'+group_start+
        f'{indentation}<path android:fillColor="{ink}" android:fillType="evenOdd" android:pathData="{d}" />\n'+
        group_end+'</vector>\n')

def generate(root):
    root=root.resolve()
    brand=root/'assets/brand';brand.mkdir(parents=True,exist_ok=True)
    static=render()
    static.save(brand/'loom-next-readme-512.png')
    frames=[]
    for i in range(60):
        time=i/25;progress=min(1,time/1.05);pulse=(time-1.10)/.75 if 1.10<time<1.85 else 0
        im=render(progress,pulse)
        bg=Image.new('RGB',(N,N),(19,30,46));bg.paste(im,mask=im.getchannel('A'));frames.append(bg)
    frames[0].save(brand/'loom-next-motion-concept.gif',save_all=True,append_images=frames[1:],duration=40,loop=0,optimize=True)
    # Exact approved original source artwork bytes in the pinned reproduction
    # environment. No generated screenshot or alternate concept.
    for name,want in [('loom-next-readme-512.png',APPROVED_PNG),('loom-next-motion-concept.gif',APPROVED_GIF)]:
        got=hashlib.sha256((brand/name).read_bytes()).hexdigest()
        if got!=want:raise ValueError(f"{name} differs from approved source artwork: {got}")
    shape=silhouette();d=path_data(shape)
    svg(brand/'loom-next-launcher.svg',d,f'<rect width="512" height="512" rx="112" fill="{BLUE_HEX}"/>')
    svg(brand/'loom-next-brand-tile.svg',d,f'<rect width="512" height="512" fill="{BLUE_HEX}"/>')
    svg(brand/'loom-next-round.svg',d,f'<circle cx="256" cy="256" r="256" fill="{BLUE_HEX}"/>')
    svg(brand/'loom-next-master.svg',d,ink=BLUE_HEX)
    svg(brand/'loom-next-white.svg',d)
    res=root/'loom-android/app/src/main/res'
    drawable=res/'drawable'
    # Adaptive icons contain 108dp layer bounds; Android normally clips their
    # visible central 72dp to the launcher mask. Mapping a 512-unit approved
    # tile to that 72dp zone preserves its optical size inside the OEM mask.
    vector(drawable/'loom_next_foreground.xml',d,108,768,128,'#FFFFFFFF')
    vector(drawable/'loom_next_monochrome.xml',d,108,768,128,'#FF000000')
    vector(drawable/'loom_next_splash.xml',d,192,512,0,'#FFFFFFFF')
    # Same geometry, tighter 24dp alpha-only notification glyph viewport.
    vector(drawable/'loom_next_notification.xml',d,24,352,-80,'#FFFFFFFF')
    write_text(res/'values/loom_next_brand_colors.xml','<?xml version="1.0" encoding="utf-8"?>\n<resources>\n'
        f'    <color name="loom_next_launcher_background">{BLUE_HEX}</color>\n'
        f'    <color name="loom_next_splash_background">{BLUE_HEX}</color>\n</resources>\n')
    circular=render(round_icon=True)
    for density,size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
        target=res/f'mipmap-{density}';target.mkdir(parents=True,exist_ok=True)
        static.resize((size,size),Image.Resampling.LANCZOS).save(target/'loom_next_launcher.png')
        circular.resize((size,size),Image.Resampling.LANCZOS).save(target/'loom_next_launcher_round.png')
    print("Approved source artwork hashes matched; silhouette bounds:",shape.bounds,"path bytes:",len(d.encode()))

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--root',type=Path,required=True)
    generate(p.parse_args().root)
