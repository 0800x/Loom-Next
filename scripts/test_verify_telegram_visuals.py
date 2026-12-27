#!/usr/bin/env python3
"""Synthetic PNG/parser fixtures only, never actual UI evidence."""
import hashlib
import importlib.util
import json
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

spec=importlib.util.spec_from_file_location("visual_gate",Path(__file__).with_name("verify-telegram-visuals.py"))
gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)

W,H=360,640
RECT=[35,65,215,105]

def chunk(kind,data):
    return struct.pack(">I",len(data))+kind+data+struct.pack(">I",zlib.crc32(kind+data)&0xffffffff)

def fixture_pixels(seed,blank=False,blank_header=False,width=W,height=H,bpp=3):
    pixels=bytearray()
    for y in range(height):
        for x in range(width):
            if blank or blank_header and RECT[0]<=x<RECT[2] and RECT[1]<=y<RECT[3]:
                rgb=(240,240,240)
            else:
                index=((x//19+y//13+seed)%10)
                rgb=[(28,78,130),(225,232,241),(60,110,160),(25,40,52),(180,210,220),(190,90,54),(250,250,250),(55,175,96),(109,36,178),(10,22,44)][index]
            pixels.extend(rgb)
            if bpp==4:pixels.append(255)
    return bytes(pixels)

def png(pixels,width=W,height=H,bpp=3,all_filters=False):
    stride=width*bpp;raw=bytearray();last=bytes(stride)
    for y in range(height):
        mode=y%5 if all_filters else 0
        row=pixels[y*stride:(y+1)*stride]
        raw.append(mode)
        if mode==0:raw.extend(row)
        else:
            for i,current in enumerate(row):
                a=row[i-bpp] if i>=bpp else 0
                b=last[i]
                c=last[i-bpp] if i>=bpp else 0
                pred=[0,a,b,(a+b)//2,gate.paeth(a,b,c)][mode]
                raw.append((current-pred)&255)
        last=row
    return gate.SIGNATURE+chunk(b"IHDR",struct.pack(">IIBBBBB",width,height,8,2 if bpp==3 else 6,0,0,0))+chunk(b"IDAT",zlib.compress(raw,level=0))+chunk(b"IEND",b"")

def write_fixture(root,role,seed,**kwargs):
    width=kwargs.pop("width",W);height=kwargs.pop("height",H)
    image=png(fixture_pixels(seed,width=width,height=height,**kwargs),width,height)
    row={"image":f"loom-ci-{role}.png","sha256":hashlib.sha256(image).hexdigest(),
         "width":width,"height":height,"fragment":gate.SCREENS[role][0],
         "anchorRole":gate.SCREENS[role][1],"headerRect":RECT.copy(),"statusBarBottom":24,
         "emptyVisibleFields":1 if role in ("setup","account") else 0}
    (root/row["image"]).write_bytes(image)
    (root/f"loom-ci-{role}.json").write_text(json.dumps(row),encoding="utf-8")
    return row

class VisualTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.root=Path(self.temp.name)
        for i,role in enumerate(gate.SCREENS):write_fixture(self.root,role,i)
    def tearDown(self):
        self.temp.cleanup()
    def edit_meta(self,role,**changes):
        path=self.root/f"loom-ci-{role}.json";row=json.loads(path.read_text())
        row.update(changes);path.write_text(json.dumps(row))
    def test_exact_seven_fixtures(self):
        result=gate.verify(self.root)
        self.assertTrue(result["passed"])
        self.assertEqual(len(result["screens"]),7)
    def test_blank_rejected_even_when_valid_hash_and_geometry(self):
        write_fixture(self.root,"chat",1,blank=True)
        with self.assertRaisesRegex(ValueError,"Blank"):gate.verify(self.root)
    def test_blank_header_rejected_even_with_colored_body(self):
        write_fixture(self.root,"settings",3,blank_header=True)
        with self.assertRaisesRegex(ValueError,"header region"):gate.verify(self.root)
    def test_hash_mismatch(self):
        self.edit_meta("chat",sha256="0"*64)
        with self.assertRaisesRegex(ValueError,"hash"):gate.verify(self.root)
    def test_wrong_fragment(self):
        self.edit_meta("chat",fragment="fake.Activity")
        with self.assertRaisesRegex(ValueError,"upstream"):gate.verify(self.root)
    def test_header_under_status_bar(self):
        self.edit_meta("dialogs",statusBarBottom=100)
        with self.assertRaisesRegex(ValueError,"under status bar"):gate.verify(self.root)
    def test_duplicate_screens(self):
        original=(self.root/"loom-ci-dialogs.png").read_bytes()
        (self.root/"loom-ci-drawer.png").write_bytes(original)
        self.edit_meta("drawer",sha256=hashlib.sha256(original).hexdigest())
        with self.assertRaisesRegex(ValueError,"Duplicate"):gate.verify(self.root)
    def test_chunk_crc_even_when_updated_hash(self):
        target=self.root/"loom-ci-dialogs.png"
        data=bytearray(target.read_bytes());data[50]^=1;target.write_bytes(data)
        self.edit_meta("dialogs",sha256=hashlib.sha256(data).hexdigest())
        with self.assertRaisesRegex(ValueError,"checksum"):gate.verify(self.root)
    def test_missing_runtime_metadata(self):
        (self.root/"loom-ci-chat.json").unlink()
        with self.assertRaisesRegex(ValueError,"runtime-view"):gate.verify(self.root)
    def test_geometry_changed_between_screens(self):
        write_fixture(self.root,"settings",3,width=361)
        with self.assertRaisesRegex(ValueError,"geometry changed"):gate.verify(self.root)
    def test_runtime_evidence_schema_does_not_allow_text_secret(self):
        self.edit_meta("settings",accountText="synthetic test value")
        with self.assertRaisesRegex(ValueError,"schema"):gate.verify(self.root)
    def test_setup_requires_empty_visible_form_evidence(self):
        self.edit_meta("setup",emptyVisibleFields=0)
        with self.assertRaisesRegex(ValueError,"Empty LoginActivity"):gate.verify(self.root)
    def test_all_standard_png_filters_and_rgba(self):
        # Decoder fidelity test, not a purported screenshot.
        pixels=fixture_pixels(8,bpp=4)
        width,height,bpp,decoded=gate.decode_png(png(pixels,bpp=4,all_filters=True))
        self.assertEqual((width,height,bpp),(W,H,4))
        self.assertEqual(decoded,pixels)

if __name__=="__main__":unittest.main()
