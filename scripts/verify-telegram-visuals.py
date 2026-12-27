#!/usr/bin/env python3
"""Verify actual disposable Android instrumentation screenshot evidence.

No screenshot is generated here. Runtime-view metadata proves which genuine
screen/visible header produced the exact PNG hash; pixel checks reject black,
blank, duplicate, malformed and clipped evidence. This does not claim OCR or
a complete subjective visual review.
"""
import argparse
import collections
import hashlib
import json
import math
import struct
import sys
import zlib
from pathlib import Path

SCREENS = {
    "setup": ("org.telegram.ui.LoginActivity", "setup-node-field"),
    "account": ("org.telegram.ui.LoginActivity", "account-username-field"),
    "contacts": ("org.telegram.ui.ContactsActivity", "contacts-title"),
    "dialogs": ("org.telegram.ui.DialogsActivity", "dialogs-title"),
    "chat": ("org.telegram.ui.ChatActivity", "chat-title"),
    "drawer": ("org.telegram.ui.DialogsActivity", "drawer-address"),
    "settings": ("org.telegram.ui.SettingsActivity", "settings-display-name"),
}
SIGNATURE = b"\x89PNG\r\n\x1a\n"
MAX_FILE = 24 * 1024 * 1024
MAX_PIXELS = 5_000_000

def require(condition, message):
    if not condition:
        raise ValueError(message)

def u32(data, offset):
    return struct.unpack_from(">I", data, offset)[0]

def paeth(a, b, c):
    p=a+b-c
    da,db,dc=abs(p-a),abs(p-b),abs(p-c)
    return a if da<=db and da<=dc else b if db<=dc else c

def decode_png(data):
    require(10000 < len(data) <= MAX_FILE, "PNG screenshot file size outside limits")
    require(data.startswith(SIGNATURE), "Invalid PNG signature")
    offset=len(SIGNATURE)
    width=height=bpp=None
    idat=[]
    past_idat=False
    ended=False
    while offset<len(data):
        require(offset+12<=len(data), "Truncated PNG chunk")
        length=u32(data,offset)
        kind=data[offset+4:offset+8]
        end=offset+12+length
        require(end<=len(data), "Truncated PNG payload")
        chunk=data[offset+8:end-4]
        require(zlib.crc32(kind+chunk)&0xffffffff==u32(data,end-4), "PNG checksum mismatch")
        if width is None:
            require(kind==b"IHDR" and length==13, "Missing first PNG IHDR")
            width,height,depth,color,compression,filter_method,interlace=struct.unpack(">IIBBBBB",chunk)
            require(300<width<height and height>400 and width*height<=MAX_PIXELS, "Unexpected screenshot geometry")
            require(depth==8 and color in (2,6) and compression==0 and filter_method==0 and interlace==0,
                    "Unexpected Android PNG encoding")
            bpp=3 if color==2 else 4
        elif kind==b"IHDR":
            raise ValueError("Duplicate PNG header")
        elif kind==b"IDAT":
            require(not past_idat, "Noncontiguous PNG data chunks")
            idat.append(chunk)
        elif kind==b"IEND":
            require(length==0 and idat and end==len(data), "Invalid PNG end")
            ended=True
        else:
            if idat: past_idat=True
            require(97<=kind[0]<=122 or kind==b"PLTE", "Unsupported critical PNG chunk")
        offset=end
        if ended: break
    require(ended and width and height and bpp, "Incomplete PNG screenshot")
    stride=width*bpp
    expected=(stride+1)*height
    decoder=zlib.decompressobj()
    raw=decoder.decompress(b"".join(idat),expected+1)
    require(len(raw)==expected and decoder.eof and not decoder.unconsumed_tail and not decoder.unused_data,
            "PNG decompressed size mismatch")
    pixels=bytearray(stride*height)
    previous=bytearray(stride)
    pos=0
    for y in range(height):
        mode=raw[pos]
        require(0<=mode<=4,"Unsupported PNG row filter")
        row=bytearray(raw[pos+1:pos+stride+1]);pos+=stride+1
        if mode==1:
            for i in range(bpp,stride): row[i]=(row[i]+row[i-bpp])&255
        elif mode==2:
            for i in range(stride): row[i]=(row[i]+previous[i])&255
        elif mode==3:
            for i in range(stride):
                row[i]=(row[i]+((row[i-bpp] if i>=bpp else 0)+previous[i])//2)&255
        elif mode==4:
            for i in range(stride):
                a=row[i-bpp] if i>=bpp else 0
                b=previous[i]
                c=previous[i-bpp] if i>=bpp else 0
                row[i]=(row[i]+paeth(a,b,c))&255
        pixels[y*stride:(y+1)*stride]=row
        previous=row
    return width,height,bpp,pixels

def region_stats(width,height,bpp,pixels,rect):
    x1,y1,x2,y2=rect
    area=(x2-x1)*(y2-y1)
    step=max(1,int(math.sqrt(max(1,area//120000))))
    colors=collections.Counter()
    total=total2=opaque=0
    low,high=255,0
    for y in range(y1,y2,step):
        for x in range(x1,x2,step):
            i=(y*width+x)*bpp
            r,g,b=pixels[i],pixels[i+1],pixels[i+2]
            alpha=pixels[i+3] if bpp==4 else 255
            if alpha>=250: opaque+=1
            color=(r>>4,g>>4,b>>4)
            colors[color]+=1
            luma=(299*r+587*g+114*b)//1000
            low=min(low,luma);high=max(high,luma)
            total+=luma;total2+=luma*luma
    n=sum(colors.values())
    require(n>0,"Empty screenshot region")
    variance=max(0,total2/n-(total/n)**2)
    return {
        "sampleCount":n,"quantizedColors":len(colors),"lumaSpan":high-low,
        "lumaStddev":round(math.sqrt(variance),3),
        "dominantColorFraction":round(max(colors.values())/n,6),
        "opaqueFraction":round(opaque/n,6),
    }

def check_pixels(stats,header=False,sparse=False):
    require(stats["opaqueFraction"]>.98,"Transparent or blank screenshot")
    if header:
        require(stats["quantizedColors"]>=3 and stats["lumaSpan"]>=25 and
                stats["lumaStddev"]>=2.0 and stats["dominantColorFraction"]<.995,
                "Actual header region has no visible pixel contrast")
    elif sparse:
        # The real empty onboarding form may intentionally use a large flat
        # background. Still require visible foreground and independent anchor
        # contrast; do not mistake minimal design for a blank secure frame.
        require(stats["quantizedColors"]>=5 and stats["lumaSpan"]>=30 and
                stats["lumaStddev"]>=3.0 and stats["dominantColorFraction"]<.997,
                "Blank or nearly uniform empty setup screenshot")
    else:
        require(stats["quantizedColors"]>=8 and stats["lumaSpan"]>=40 and
                stats["lumaStddev"]>=7 and stats["dominantColorFraction"]<.985,
                "Blank or nearly uniform screenshot")

def validate_one(root,role,fragment,anchor):
    filename=f"loom-ci-{role}.png"
    path=root/filename
    metadata=root/f"loom-ci-{role}.json"
    require(path.is_file() and metadata.is_file(),"Missing actual screenshot or runtime-view evidence")
    require(metadata.stat().st_size<=4096,"Unexpected screenshot metadata size")
    # Reject duplicate keys instead of allowing an ambiguous evidence record.
    def unique(pairs):
        result={}
        for k,v in pairs:
            require(k not in result,"Duplicate screenshot metadata key")
            result[k]=v
        return result
    meta=json.loads(metadata.read_text(encoding="utf-8"),object_pairs_hook=unique)
    require(type(meta) is dict and set(meta)=={"image","sha256","width","height","fragment","anchorRole","headerRect","statusBarBottom","emptyVisibleFields"},
            "Invalid screenshot evidence schema")
    require(meta["image"]==filename and meta["fragment"]==fragment and meta["anchorRole"]==anchor,
            "Screenshot is not bound to the expected actual upstream screen/header")
    empty=meta["emptyVisibleFields"]
    require(type(empty) is int and (1<=empty<=16 if role in ("setup","account") else empty==0),
            "Empty LoginActivity form evidence missing or invalid")
    require(path.stat().st_size<=MAX_FILE,"Screenshot file exceeds bound")
    data=path.read_bytes()
    digest=hashlib.sha256(data).hexdigest()
    require(meta["sha256"]==digest,"Screenshot hash differs from captured runtime evidence")
    width,height,bpp,pixels=decode_png(data)
    require(type(meta["width"]) is int and type(meta["height"]) is int and
            (meta["width"],meta["height"])==(width,height),"Screenshot/runtime dimensions disagree")
    rect=meta["headerRect"]
    require(type(rect) is list and len(rect)==4 and all(type(v) is int for v in rect),"Invalid visible header rectangle")
    x1,y1,x2,y2=rect
    status=meta["statusBarBottom"]
    require(type(status) is int and 0<=status<=height//4 and
            0<=x1<x2<=width and status<=y1<y2<=height and x2-x1>=12 and y2-y1>=8,
            "Actual visible header is clipped, outside screen or under status bar")
    # Setup/account anchor the actual visible outlined input of LoginActivity,
    # whose page may place inputs around the middle rather than an ActionBar.
    # The other screens must have an actual header near the top.
    if role in ("setup","account"):
        require(y1<=height*3//4 and y2<=height*7//8,"Actual LoginActivity field is not in the form area")
    else:
        require(y1<=height//2 and y2<=height*3//4,"Runtime header anchor is not in the header area")
    overall=region_stats(width,height,bpp,pixels,(0,0,width,height))
    header=region_stats(width,height,bpp,pixels,rect)
    check_pixels(overall,sparse=role in ("setup","account"));check_pixels(header,header=True)
    return {"image":filename,"sha256":digest,"width":width,"height":height,
            "fragment":fragment,"anchorRole":anchor,"headerRect":rect,"statusBarBottom":status,
            "emptyVisibleFields":empty,"screenPixels":overall,"headerPixels":header}

def verify(directory):
    root=Path(directory)
    results=[validate_one(root,role,*expected) for role,expected in SCREENS.items()]
    require(len({x["sha256"] for x in results})==len(results),"Duplicate screenshot evidence")
    require(len({(x["width"],x["height"]) for x in results})==1,"Screenshot geometry changed across the same emulator run")
    return {"schema":1,"passed":True,
            "scope":"Actual disposable upstream Android screens; runtime anchors and nonblank pixels, not OCR or subjective design scoring.",
            "screens":results}

if __name__=="__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("directory")
    parser.add_argument("--output",required=True)
    args=parser.parse_args()
    try:
        result=verify(args.directory)
        Path(args.output).write_text(json.dumps(result,indent=2)+"\n",encoding="utf-8")
    except (ValueError,OSError,struct.error,zlib.error) as error:
        print("Visual screenshot gate failed: "+str(error),file=sys.stderr)
        sys.exit(1)
    print("All seven actual screenshot hashes, runtime header anchors and visible pixel checks passed")
