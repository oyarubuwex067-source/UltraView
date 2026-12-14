#!/usr/bin/env python3
"""Create DZI test tiles with libvips-style 1px overlap on both inner edges."""
from pathlib import Path
import sys
from PIL import Image
W,H,S,O=1600,1150,256,1
m=(max(W,H)-1).bit_length()
root=Path(sys.argv[1])
for kind in ('opaque','alpha','stripes'):
    dst=root/kind
    dst.mkdir(parents=True,exist_ok=True)
    src=Image.new('RGBA',(W,H),(174,135,212,128 if kind=='alpha' else 255))
    if kind=='stripes':
        import itertools
        src.putdata(list(itertools.chain.from_iterable(
            [(120+x%2*85,120+y%2*95,140+(x+y)%2*90,255) for x in range(W)]
            for y in range(H))))
    src.save(dst/'reference.png')
    (dst/'image.dzi').write_text(f'<Image TileSize="{S}" Overlap="{O}" Format="png" xmlns="http://schemas.microsoft.com/deepzoom/2008"><Size Width="{W}" Height="{H}"/></Image>')
    for l in range(m+1):
        f=2**(m-l)
        w,h=(W+f-1)//f,(H+f-1)//f
        lev=dst/'image_files'/str(l)
        lev.mkdir(parents=True,exist_ok=True)
        im=src if f==1 else src.resize((w,h),Image.Resampling.BOX)
        for y in range(0,h,S):
            for x in range(0,w,S):
                im.crop((max(x-O,0),max(y-O,0),min(x+S+O,w),min(y+S+O,h))).save(lev/f'{x//S}_{y//S}.png')
