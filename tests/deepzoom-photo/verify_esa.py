#!/usr/bin/env python3
"""Detailed open-access image and compressed TIFF Deep Zoom regression on Linux."""
import argparse
import hashlib
import json
from pathlib import Path
import struct
import sys
import tempfile
import time
import xml.etree.ElementTree as ET

sys.dont_write_bytecode = True
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "deepzoom"))
from verify import (TILE, disk, ensure, exec_child, original, v, verify_tiles)

DIMS = (14575, 8441)
CASES = [(0, 0), (18, 15), (37, 24), (56, 32)]
CREDIT = "NASA, ESA, CSA, and STScI"
SOURCE = "https://esawebb.org/images/weic2205a/"
DOWNLOAD = "https://esawebb.org/media/archives/images/original/weic2205a.tif"

def ifd(path):
    """Independent first-IFD little/big-endian tag probe; does not decode pixels."""
    with path.open("rb") as src:
        probe = src.read(16)
        prefix = {"II": "<", "MM": ">"}[probe[:2].decode("ascii")]
        magic = struct.unpack_from(prefix + "H", probe, 2)[0]
        ensure(magic in (42, 43), f"not TIFF: {path}")
        big = magic == 43
        offset = struct.unpack_from(prefix + ("Q" if big else "I"), probe, 8 if big else 4)[0]
        src.seek(offset)
        slots = struct.unpack(prefix + ("Q" if big else "H"), src.read(8 if big else 2))[0]
        ensure(slots <= 1000, "unexpectedly large tag table")
        tags = {}
        for _ in range(slots):
            entry = src.read(20 if big else 12)
            tag, dtype = struct.unpack_from(prefix + "HH", entry, 0)
            count = struct.unpack_from(prefix + ("Q" if big else "I"), entry, 4)[0]
            if tag in (256,257,259,277,322,323) and count == 1 and dtype in (3,4,16):
                value = struct.unpack_from(prefix + {3:"H",4:"I",16:"Q"}[dtype], entry, 12 if big else 8)[0]
                tags[tag] = value
        return {"bigtiff":big, "compression_tag":tags.get(259), "samples_per_pixel_tag":tags.get(277),
                "width_tag":tags.get(256),"height_tag":tags.get(257),
                "tile_width_tag":tags.get(322),"tile_height_tag":tags.get(323)}

def validate_overlap(base):
    root = ET.parse(base.with_suffix(".dzi")).getroot()
    size = root.find("{*}Size")
    w, h = int(size.attrib["Width"]), int(size.attrib["Height"])
    high = (max(w, h) - 1).bit_length()
    folder = base.with_name(base.name+"_files")
    hashes = {}
    # Both tiles encode two shared image columns/rows: one per tile's overlap.
    for level, x, y in [(high, 18, 15), (high-1, 9, 7)]:
        left = v.Image.new_from_file(str(folder/str(level)/f"{x}_{y}.png"))
        right = v.Image.new_from_file(str(folder/str(level)/f"{x+1}_{y}.png"))
        down = v.Image.new_from_file(str(folder/str(level)/f"{x}_{y+1}.png"))
        for direction, lhs, rhs in (
            ("column", left.crop(left.width-2,0,2,left.height), right.crop(0,0,2,right.height)),
            ("row", left.crop(0,left.height-2,left.width,2), down.crop(0,0,down.width,2)),
        ):
            a, b = bytes(lhs.write_to_memory()), bytes(rhs.write_to_memory())
            ensure(a == b, f"{direction} overlap differs at level {level}")
            hashes[f"{level}_{direction}"] = hashlib.sha256(a).hexdigest()
    return hashes

def derive(source, variant, dest):
    img = v.Image.new_from_file(str(source), access="sequential", fail_on="error")
    if variant == "deflate_classic_strip":
        img.tiffsave(str(dest), compression="deflate", predictor="horizontal", tile=False, bigtiff=False)
    elif variant == "lzw_bigtiff_tiles":
        img.tiffsave(str(dest), compression="lzw", predictor="horizontal", tile=True, tile_width=TILE,
                     tile_height=TILE, bigtiff=True)
    else:
        raise ValueError(variant)

def test_case(path, work):
    base = work / "pyramid"
    hash_timing = exec_child("hash", path, work/"input-sha256.txt", work)
    sha = (work/"input-sha256.txt").read_text().strip()
    result = {"sha256":sha, "input":disk(path) | ifd(path), "full_source_sha256_scan":hash_timing}
    im = v.Image.new_from_file(str(path), access="random")
    result["image"] = {"format":im.format, "interpretation":im.interpretation, "bands":im.bands}
    result["thumbnail_512"] = exec_child("preview", path, work/"preview.png", work)
    result["pyramid"] = exec_child("pyramid", path, base, work)
    result["pyramid"].update(disk(base.with_name(base.name+"_files")))
    result["verification"] = verify_tiles(path, base, CASES, DIMS)
    result["overlap_sha256"] = validate_overlap(base)
    return result

def main(args):
    source = args.source.resolve()
    with source.open("rb") as stream:
        sha = hashlib.file_digest(stream,"sha256").hexdigest()
    if args.expect_sha256:
        ensure(sha == args.expect_sha256, "unexpected ESA fixture checksum")
    actual = original(source,sequential=False)
    ensure((actual.width,actual.height)==DIMS,"the native full-size ESA TIFF is required")
    del actual
    print(json.dumps({"source":SOURCE,"download":DOWNLOAD,"credit":CREDIT,"asset_license":"CC BY 4.0",
                      "sha256":sha,"libvips":[v.version(i) for i in range(3)]}),flush=True)
    matrix = ("esa_original", "deflate_classic_strip", "lzw_bigtiff_tiles")
    first = None
    for variant in matrix:
        with tempfile.TemporaryDirectory(prefix="ultraview-photo31-",dir=args.scratch) as dirname:
            work = Path(dirname)
            path = source
            derived = None
            if variant != "esa_original":
                path = work / "variant.tif"
                t = time.monotonic()
                subprocess_args = [sys.executable, __file__, "--derive", str(source), variant, str(path)]
                import subprocess
                subprocess.run(subprocess_args,check=True)
                derived = round(time.monotonic()-t,6)
            row = test_case(path,work)
            if variant == matrix[0]:
                first = row["verification"]["source_pixels_sha256"], row["overlap_sha256"]
            else:
                ensure((row["verification"]["source_pixels_sha256"], row["overlap_sha256"]) == first,
                       f"{variant}: pixel / overlap checks must equal published original")
            if variant == "deflate_classic_strip":
                ensure(not row["input"]["bigtiff"] and row["input"]["compression_tag"] in (8,32946)
                       and row["input"]["tile_width_tag"] is None, "not the requested strip Deflate TIFF")
            elif variant == "lzw_bigtiff_tiles":
                ensure(row["input"]["bigtiff"] and row["input"]["compression_tag"] == 5
                       and row["input"]["tile_width_tag"] == 256, "not the requested tiled LZW BigTIFF")
            print(json.dumps({"case":variant,"derive_seconds":derived} | row),flush=True)

if __name__ == "__main__":
    if len(sys.argv)>1 and sys.argv[1]=="--derive":
        derive(Path(sys.argv[2]), sys.argv[3], Path(sys.argv[4]))
    else:
        cli = argparse.ArgumentParser(description=__doc__)
        cli.add_argument("--source",type=Path,required=True)
        cli.add_argument("--scratch",type=Path)
        cli.add_argument("--expect-sha256")
        main(cli.parse_args())
