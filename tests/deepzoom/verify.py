#!/usr/bin/env python3
"""Host-side Deep Zoom acceptance; never launches or claims to test Android UI."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import resource
import shutil
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

os.environ.setdefault("VIPS_CONCURRENCY", "2")
import pyvips as v

v.cache_set_max(0)
v.cache_set_max_mem(32 << 20)

TILE = 256
OVERLAP = 1

def ensure(value, message):
    if not value:
        raise AssertionError(message)

def fixture_small(path, kind):
    w, h = 777, 513
    raw = bytes(c for y in range(h) for x in range(w)
                for c in (x % 251, y % 253, (x * 5 + y * 7) % 256))
    image = v.Image.new_from_memory(raw, w, h, 3, "uchar").copy(interpretation="srgb")
    if kind in ("jpg", "progressive_rotated.jpg"):
        if kind.startswith("progressive"):
            image.set_type(v.GValue.gint_type, "orientation", 6)
        image.jpegsave(str(path), Q=94, interlace=kind.startswith("progressive"))
    elif kind in ("png", "adam7.png"):
        image.pngsave(str(path), compression=3, interlace=kind.startswith("adam7"))
    elif kind in ("tif", "tiled_bigtiff.tif"):
        tiled = kind.startswith("tiled")
        image.tiffsave(str(path), tile=tiled, bigtiff=tiled, compression="deflate")
    else:
        raise ValueError(kind)

def fixture_large(path, *, interlaced=False, jpeg=False):
    w, h = 12288, 10240
    xy = v.Image.xyz(w, h)
    x, y = xy[0], xy[1]
    a = (x / 16).floor()
    b = (y / 32).floor()
    image = (((a + 3 * b) % 256).bandjoin([((b + 5 * a) % 256), ((a + b) % 256)])
             .cast("uchar").copy(interpretation="srgb"))
    if jpeg:
        image.jpegsave(str(path), Q=90, interlace=interlaced)
    else:
        image.pngsave(str(path), compression=1, interlace=interlaced)
    return w, h

def original(path, *, sequential):
    access = "sequential" if sequential else "random"
    img = v.Image.new_from_file(str(path), access=access, fail_on="error")
    if sequential and img.get_typeof("orientation") and img.get("orientation") not in (1, 2):
        # EXIF autorotation/vertical flip cannot issue monotonic row requests.
        img = v.Image.new_from_file(str(path), access="random", fail_on="error")
    img = img.autorot()
    if img.format != "uchar" or img.interpretation != "srgb":
        img = img.colourspace("srgb").cast("uchar")
    return img

def child(action, path, out):
    started = time.monotonic()
    if action == "pyramid":
        img = original(path, sequential=True)
        img.dzsave(str(out), layout="dz", tile_size=TILE, overlap=OVERLAP, depth="onepixel",
                   suffix=".png[compression=3]", skip_blanks=-1, keep="none")
    elif action == "preview":
        # Independent alternative; not app first-paint or a claim of cache bypass.
        v.Image.thumbnail(str(path), 512, height=512, size="down").pngsave(str(out), compression=1)
    elif action == "hash":
        with path.open("rb") as src:
            digest = hashlib.file_digest(src, "sha256").hexdigest()
        out.write_text(digest + "\n", encoding="ascii")
    elif action == "stage":
        with path.open("rb") as src, out.open("wb") as dst:
            shutil.copyfileobj(src, dst, 1024 * 1024)
            dst.flush()
            os.fsync(dst.fileno())
    else:
        raise ValueError(action)
    elapsed = time.monotonic() - started
    # Linux VmHWM is tied to the current process image. getrusage(RUSAGE_SELF)
    # can include the larger Python parent's pre-exec RSS on a fork+exec.
    vmhwm = next((line for line in Path("/proc/self/status").read_text().splitlines()
                  if line.startswith("VmHWM:")), None) if Path("/proc/self/status").is_file() else None
    peak = int(vmhwm.split()[1]) if vmhwm else resource.getrusage(resource.RUSAGE_SELF).ru_maxrss
    print(json.dumps({"seconds": round(elapsed, 6), "peak_rss_kib": peak,
                      "rss_measure": "proc_self_VmHWM" if vmhwm else "getrusage_fallback"}))

def exec_child(action, input_path, output_path, scratch):
    env = dict(os.environ, TMPDIR=str(scratch))
    return json.loads(subprocess.check_output(
        [sys.executable, __file__, "--child", action, str(input_path), str(output_path)],
        env=env, text=True))

def disk(path):
    stats = [f.stat() for f in path.rglob("*") if f.is_file()] if path.is_dir() else [path.stat()]
    return {"bytes": sum(s.st_size for s in stats), "allocated_bytes": sum(s.st_blocks * 512 for s in stats)}

def bounds(x, y, w, h):
    left, top = max(0, TILE * x - OVERLAP), max(0, TILE * y - OVERLAP)
    right, bottom = min(w, TILE * (x + 1) + OVERLAP), min(h, TILE * (y + 1) + OVERLAP)
    return left, top, right-left, bottom-top

def verify_tiles(input_path, base, cases, dims, every_tile=False, giant_oracle=False):
    xml = ET.parse(base.with_suffix(".dzi")).getroot()
    size = xml.find("{*}Size")
    w, h = int(size.attrib["Width"]), int(size.attrib["Height"])
    ensure((w, h) == dims, f"{input_path}: dimensions {(w, h)} != {dims}")
    ensure(xml.attrib["Format"] == "png" and int(xml.attrib["TileSize"]) == TILE
           and int(xml.attrib["Overlap"]) == OVERLAP, "DZI tile metadata")
    maximum = (max(w, h)-1).bit_length()
    folder = base.with_name(base.name+"_files")
    ensure({int(x.name) for x in folder.iterdir() if x.is_dir()} == set(range(maximum+1)), "missing pyramid levels")
    count = 0
    for z in range(maximum+1):
        shift = 1 << (maximum-z)
        wz, hz = (w+shift-1)//shift, (h+shift-1)//shift
        nx, ny = (wz+TILE-1)//TILE, (hz+TILE-1)//TILE
        level = folder/str(z)
        files = set(f.name for f in level.glob("*.png"))
        ensure(files == {f"{x}_{y}.png" for x in range(nx) for y in range(ny)}, f"wrong tile coverage at {z}")
        count += len(files)
        candidates = ((x, y) for y in range(ny) for x in range(nx)) if every_tile else {(0, 0), (nx-1, ny-1)}
        for x, y in candidates:
            _, _, width, height = bounds(x, y, wz, hz)
            im = v.Image.new_from_file(str(level/f"{x}_{y}.png"))
            ensure((im.width, im.height) == (width, height), f"wrong tile extents {z}/{x}_{y}")
    reference = None if giant_oracle else original(input_path, sequential=False)
    hashes = {}
    for x, y in cases:
        left, top, width, height = bounds(x, y, w, h)
        result = bytes(v.Image.new_from_file(str(folder/str(maximum)/f"{x}_{y}.png")).write_to_memory())
        if giant_oracle:
            expected = bytes(c for yp in range(top, top+height) for xp in range(left, left+width)
                             for c in ((xp//16+3*(yp//64))%256, (yp//32+5*(xp//64))%256,
                                       ((xp//16)^(yp//16))%256, 128+(xp//64+yp//64)%128))
        else:
            expected = bytes(reference.crop(left, top, width, height).write_to_memory())
        ensure(result == expected, f"highest level pixels differ at {x}_{y}: {input_path}")
        hashes[f"{x}_{y}"] = hashlib.sha256(result).hexdigest()
    return {"dimensions": [w, h], "levels": maximum+1, "total_tiles": count, "source_pixels_sha256": hashes}

def timed_case(source, dims, cases, tmp, stage=False, giant=False, do_preview=True):
    base = tmp / "pyramid"
    local_src = tmp / ("staged"+source.suffix)
    out = {"source": disk(source)}
    out["full_source_sha256_scan"] = exec_child("hash", source, tmp / "source-sha256.txt", tmp)
    if stage:
        out["stage"] = exec_child("stage", source, local_src, tmp) | disk(local_src)
    else:
        local_src = source
    if do_preview:
        out["thumbnail_512_alternative"] = exec_child("preview", local_src, tmp / "preview.png", tmp)
    out["pyramid"] = exec_child("pyramid", local_src, base, tmp)
    out["pyramid"].update(disk(base.with_name(base.name+"_files")))
    out["verification"] = verify_tiles(local_src, base, cases, dims, every_tile=not giant and dims[0]<1000, giant_oracle=giant)
    return out

def giant_fixture(path):
    cmd = [os.environ.get("CXX", "c++"), "-std=c++17", "-O2", str(Path(__file__).with_name("make_bigtiff.cpp"))]
    import shlex
    for env_name, args in (("TIFF_CFLAGS", ["--cflags"]), ("TIFF_LIBS", ["--libs"])):
        value = os.environ.get(env_name)
        if value is None:
            value = subprocess.check_output(["pkg-config", *args, "libtiff-4"], text=True)
        cmd += shlex.split(value)
    out = path.parent/"make-bigtiff"
    subprocess.run(cmd+["-o",str(out)],check=True)
    return json.loads(subprocess.check_output([out,path], cwd=path.parent, text=True))

def main(args):
    print(json.dumps({"pyvips": v.__version__, "libvips": [v.version(i) for i in range(3)],
                      "VIPS_CONCURRENCY": os.environ["VIPS_CONCURRENCY"]}), flush=True)
    with tempfile.TemporaryDirectory(prefix="ultraview-dz-", dir=args.scratch) as ts:
        root = Path(ts)
        if args.suite in ("basic","all"):
            for kind in ("jpg", "progressive_rotated.jpg", "png", "adam7.png", "tif", "tiled_bigtiff.tif"):
                with tempfile.TemporaryDirectory(dir=root) as name:
                    tmp = Path(name)
                    src = tmp / ("source."+kind)
                    fixture_small(src, kind)
                    dims = (513,777) if kind.startswith("progressive") else (777,513)
                    final_tile = ((dims[0]-1)//TILE, (dims[1]-1)//TILE)
                    print(json.dumps({"case": kind} | timed_case(src,dims,[(0,0),(1,1),final_tile],tmp)), flush=True)
        if args.suite in ("large","all"):
            with tempfile.TemporaryDirectory(dir=root) as name:
                tmp=Path(name)
                src=tmp/"source.png"
                dims=fixture_large(src)
                print(json.dumps({"case":"PNG-125MP"} | timed_case(src,dims,[(0,0),(1,1),(47,39)],tmp,stage=args.stage)), flush=True)
        if args.suite=="codec-stress":
            for name,jpeg in (("JPEG-progressive-125MP",True),("PNG-Adam7-125MP",False)):
                with tempfile.TemporaryDirectory(dir=root) as dirname:
                    tmp=Path(dirname)
                    source=tmp/("source.jpg" if jpeg else "source.png")
                    dims=fixture_large(source, interlaced=True, jpeg=jpeg)
                    print(json.dumps({"case":name} | timed_case(source,dims,[(0,0),(1,1),(47,39)],tmp,do_preview=False)),flush=True)
        if args.suite in ("giant","all"):
            with tempfile.TemporaryDirectory(dir=root) as name:
                tmp=Path(name)
                if args.stage:
                    ensure(shutil.disk_usage(tmp).free > 10*(1<<30), "use at least 10 GiB of free scratch with --stage and giant")
                src=tmp/"source.tif"
                stage_result=giant_fixture(src)
                print(json.dumps({"case":"BigTIFF-1.08GP-4.03GiB", "fixture":stage_result} |
                    timed_case(src,(33024,32768),[(0,0),(1,1),(127,126),(128,127)],tmp,stage=args.stage,giant=True)),flush=True)

if __name__ == "__main__":
    if len(sys.argv)>1 and sys.argv[1]=="--child":
        child(sys.argv[2], Path(sys.argv[3]), Path(sys.argv[4]))
    else:
        parser=argparse.ArgumentParser(description=__doc__)
        parser.add_argument("--suite", choices=("basic","large","giant","all","codec-stress"), default="basic")
        parser.add_argument("--scratch", type=Path)
        parser.add_argument("--stage", action="store_true", help="stage a full copy for the large/giant case")
        main(parser.parse_args())
