"""Measure dark coverage and transparency anomalies inside the proven image area."""
from PIL import Image
from collections import Counter
import json,sys
im=Image.open(sys.argv[1]).convert('RGB')
w,h=im.size
# Exclude coordinate perimeter regardless of screen orientation.
roi=im.crop((int(w*.31),int(h*.34),int(w*.69),int(h*.66)))
rgb=Counter(roi.get_flattened_data() if hasattr(roi, 'get_flattened_data') else roi.getdata())
if sys.argv[2]=='alpha':
    # CSS background (16,18,22), expected 8-bit alpha blend approximately
    # (95,77,117), tolerance 2 channels covers color rounding on different GPU.
    def anomalous(rr,gg,bb):
        return abs(rr-95)>2 or abs(gg-77)>2 or abs(bb-117)>2
    alpha=sum(n for c,n in rgb.items() if anomalous(*c))
else: alpha=0
opaque=sum(n for c,n in rgb.items() if max(abs(a-b) for a,b in zip(c,(174,135,212)))>2) if sys.argv[2]=='opaque' else 0
palette={(120,120,140),(120,215,230),(205,120,230),(205,215,140)}
non_source=sum(n for c,n in rgb.items() if c not in palette) if sys.argv[2]=='stripes' else 0
print(json.dumps(dict(dark=sum(n for c,n in rgb.items() if max(c)<65),alphaDeviation=alpha,opaqueDeviation=opaque,nonSource=non_source,pixels=sum(rgb.values()),common=rgb.most_common(4))))
