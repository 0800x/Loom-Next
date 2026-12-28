#!/usr/bin/env python3
"""Verify approved original brand assets and actual native XML geometry.

Optional --svg-render validates already-rendered SVG PNGs (e.g. Inkscape).
This is a static asset test, not Android APK/emulator evidence.
"""
import argparse,hashlib,math
from pathlib import Path
import xml.etree.ElementTree as ET
from PIL import Image
NS='{http://schemas.android.com/apk/res/android}'
APPROVED={
    'loom-next-readme-512.png':'950f311eb22988ed92e4831703e8196f38fe54656edc2656963100f7cf817ef0',
    'loom-next-motion-concept.gif':'1005a9f354dc412477bfae9b820db503578d39e8b222ec9cf4c5f990cfcd7d2e',
}
def point(t,k):
    x=(t-.5)*250;y=(1 if k==0 else -1)*47*math.cos(2*math.pi*t);a=math.radians(-28)
    return round(256+x*math.cos(a)-y*math.sin(a)),round(256+x*math.sin(a)+y*math.cos(a))
def iou(a,b):return len(a&b)/len(a|b)
def white(im):
    return {i for i,(r,g,b,a) in enumerate(im.convert('RGBA').getdata()) if min(r,g,b)>200 and a>200}
def verify(root,render):
    brand=root/'assets/brand';res=root/'loom-android/app/src/main/res'
    for name,want in APPROVED.items():
        assert hashlib.sha256((brand/name).read_bytes()).hexdigest()==want,name
    image=Image.open(brand/'loom-next-readme-512.png').convert('RGBA')
    assert image.size==(512,512) and image.getpixel((256,64))==(36,147,221,255)
    gif=Image.open(brand/'loom-next-motion-concept.gif');assert gif.size==(512,512) and gif.n_frames>1
    paths=[]
    for name,width,viewport,color in (
      ('foreground',108,768,'#FFFFFFFF'),('monochrome',108,768,'#FF000000'),
      ('splash',192,512,'#FFFFFFFF'),('notification',24,352,'#FFFFFFFF')):
        el=ET.parse(res/'drawable'/f'loom_next_{name}.xml').getroot()
        assert el.tag=='vector' and el.get(NS+'width')==f'{width}dp' and el.get(NS+'height')==f'{width}dp'
        assert el.get(NS+'viewportWidth')==str(viewport) and el.get(NS+'viewportHeight')==str(viewport)
        path=el.find('.//path');assert path.get(NS+'fillType')=='evenOdd' and path.get(NS+'fillColor')==color
        paths.append(path.get(NS+'pathData'))
        assert len(el.findall('.//path'))==1
    assert len(set(paths))==1,'Native vector geometry differs'
    for name in ('launcher','brand-tile','round','master','white'):
        el=ET.parse(brand/f'loom-next-{name}.svg').getroot()
        p=el.find('{http://www.w3.org/2000/svg}path')
        assert p.get('d')==paths[0] and p.get('fill-rule')=='evenodd'
    for density,size in [('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)]:
        for name in ('loom_next_launcher','loom_next_launcher_round'):
            im=Image.open(res/f'mipmap-{density}'/f'{name}.png').convert('RGBA')
            assert im.size==(size,size) and im.getpixel((0,0))[3]==0
            assert im.getpixel((size//2,size//8))[:3]==(36,147,221)
    colors={e.get('name'):e.text for e in ET.parse(res/'values/loom_next_brand_colors.xml').getroot()}
    assert colors=={'loom_next_launcher_background':'#2493DD','loom_next_splash_background':'#2493DD'}
    # Existing adaptive XML is not changed. If validating a real complete repo,
    # verify the exact old declared resources still select these new assets.
    for api in (26,33):
        for name in ('loom_next_launcher','loom_next_launcher_round'):
            p=res/f'mipmap-anydpi-v{api}'/f'{name}.xml'
            if not p.exists():continue
            e=ET.parse(p).getroot()
            assert e.find('background').get(NS+'drawable')=='@color/loom_next_launcher_background'
            assert e.find('foreground').get(NS+'drawable')=='@drawable/loom_next_foreground'
            if api==33:assert e.find('monochrome').get(NS+'drawable')=='@drawable/loom_next_monochrome'
    if render:
        launcher=Image.open(render/'launcher-svg.png').convert('RGBA')
        alpha=Image.open(render/'alpha-svg.png').convert('RGBA')
        assert launcher.size==alpha.size==(512,512)
        mask={i for i,(_,_,_,a) in enumerate(alpha.getdata()) if a>200}
        a,b=iou(white(image),white(launcher)),iou(white(image),mask)
        assert a>.97 and b>.97,(a,b)
        assert alpha.getpixel((0,0))[3]==0 and launcher.getpixel((256,64))==(36,147,221,255)
        # Exact two alternating over/under crossings retain clear alpha gaps.
        for t,k in ((.25,0),(.75,1)):
            assert alpha.getpixel(point(t,k))[3]>200
            assert alpha.getpixel(point(t-.04,1-k))[3]<100
            assert alpha.getpixel(point(t+.04,1-k))[3]<100
        print(f'Independent rendered SVG white-geometry IoU: {a:.4%}; alpha silhouette IoU: {b:.4%}')
    print('Exact approved artwork, native transparent vector geometry, colors, density fallbacks and SVGs verified.')
if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('--root',required=True,type=Path);p.add_argument('--svg-render',type=Path)
    a=p.parse_args();verify(a.root,a.svg_render)
