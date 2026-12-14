# ESA/Webb detailed photo regression

Public observation: [NIRCam Image of the “Cosmic Cliffs” in Carina](https://esawebb.org/images/weic2205a/).
Credit: **NASA, ESA, CSA, and STScI**. [ESA/Webb asset terms: CC BY 4.0](https://esawebb.org/copyright/).
Released 12 July 2022, ESA image ID `weic2205a`. This is the unmodified
full-size published 14,575 × 8,441 image (123,027,575 pixels), not an
upscale, repeated image, or the telescope's raw instrument data.

The original is not bundled. The tests create losslessly re-encoded TIFF
variants in temporary scratch: classic strip Deflate and tiled BigTIFF LZW.
These derivations are tests and are not published on their own.

```sh
# Set scratch to a disk with 2 GiB free; public 143,651,652-byte download.
set -e
src=/large/scratch/weic2205a.tif
hash=591c5b9f712816805c3dc4a6ff17844bbb41b27cd455a9ca3f85e0c53c24beed
curl -fL --max-filesize 180000000 \
  https://esawebb.org/media/archives/images/original/weic2205a.tif -o "$src"
printf '%s  %s\n' "$hash" "$src" | sha256sum -c
python3 -m venv /tmp/ultraview-photo31
. /tmp/ultraview-photo31/bin/activate
pip install pyvips==3.1.1 pyvips-binary==8.17.3
VIPS_CONCURRENCY=2 python3 tests/deepzoom-photo/verify_esa.py \
  --source "$src" --expect-sha256 "$hash" --scratch /large/scratch
```

The expected SHA-256 appears beside Fullsize Original on the ESA page.
The original release TIFF encoding and the derived compression/tag choices
are checked from the bytes in the first IFD. Equal highest-level tile hashes
and exact shared strips between tile neighbors show consistency of the
stored tile pixels. They cannot reveal seams introduced when Android draws
textures, tint handling, an ICC mismatch, or device timing.
