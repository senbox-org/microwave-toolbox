#!/usr/bin/env python3
"""
Extract reference pixel values for SNAP reader tests, decoding the raw files independently of SNAP.

A spec (JSON) says, for each SNAP band, which file holds the data and how a SNAP pixel (x, y) maps to
it: format, sample/component, scale, transpose and flips. The mapping is written from the product
format specification, not from the reader's code, so the result is an independent reference.

Usage:
    python extract_pixels.py SPEC.json --data-root E:/TestData/s1tbx/SAR --out OUT.json

Output is the PixelExpectations JSON read by eu.esa.sar.commons.test.PixelExpectations.

Spec layout:
{
  "description": "what is checked and why the mapping is right (cite the format spec)",
  "tolerance": 1e-6, "relativeTolerance": 1e-6,           # optional
  "points": {"count": 24, "seed": 1, "border": 0, "avoidZero": "i_HH", "corners": true}
            or {"explicit": [[x, y], ...]},
  "bands": {
    "i_HH": {"source": "tiff", "file": "Capella/x.tif", "page": 0,
             "sample": null, "component": "real", "scale": 1.0, "offset": 0.0,
             "transpose": false, "flipX": false, "flipY": false},
    "q_HH": {... "component": "imag"},
    "x_HDF": {"source": "hdf5", "file": "...h5", "dataset": "/science/.../HH", "index": [0],
              "component": "real"},
    "x_RAW": {"source": "raw", "file": "...", "dtype": ">i2", "headerBytes": 720,
              "recordBytes": 10000, "prefixBytes": 192, "samplesPerPixel": 2, "sample": 0,
              "width": 4000, "height": 5000},
    "Intensity_HH": {"derived": "intensity", "of": ["i_HH", "q_HH"]}
    (derived: "intensity" | "amplitude" of [real, imag], "square" of [band]; "hidden": true keeps an
     input band out of the output)
  }
}
Coordinate mapping: SNAP (x, y) -> (col, row) = (y, x) if transpose else (x, y); then
col = W_file-1-col if flipX; row = H_file-1-row if flipY.
Components: "real", "imag" (complex dtype or compound r/i fields), "abs", "value" (default).
"""
import argparse
import json
import math
import os
import random
import sys

import numpy as np


def open_source(spec, root):
    src = spec.get("source", "tiff")
    path = os.path.join(root, spec["file"])
    if src == "tiff":
        import tifffile
        import zarr
        tif = tifffile.TiffFile(path)
        store = tif.pages[spec.get("page", 0)].aszarr()
        arr = zarr.open(store, mode="r")
        return arr, (tif, store)
    if src == "hdf5":
        import h5py
        f = h5py.File(path, "r")
        ds = f[spec["dataset"]]
        return ds, (f,)
    if src == "raw":
        return RawImage(path, spec), ()
    raise ValueError("unknown source " + src)


class RawImage:
    """Line-record binary image (e.g. CEOS): header, then fixed-size records with a per-line prefix."""

    def __init__(self, path, spec):
        self.path = path
        self.dtype = np.dtype(spec["dtype"])
        self.header = spec.get("headerBytes", 0)
        self.record = spec["recordBytes"]
        self.prefix = spec.get("prefixBytes", 0)
        self.spp = spec.get("samplesPerPixel", 1)
        self.shape = (spec["height"], spec["width"]) + ((self.spp,) if self.spp > 1 else ())

        # "member": the image is a member of the zip at path (deflated members are decompressed
        # forward on seek, so the open member is kept and only reopened to seek backwards)
        self.member = spec.get("member")
        self._zip = None
        self._f = None

    def _read(self, pos, n):
        if self.member is None:
            with open(self.path, "rb") as f:
                f.seek(pos)
                return f.read(n)
        import zipfile
        if self._zip is None:
            self._zip = zipfile.ZipFile(self.path)
        if self._f is None or self._f.tell() > pos:
            self._f = self._zip.open(self.member)
        self._f.seek(pos)
        return self._f.read(n)

    def __getitem__(self, idx):
        row, col = idx[0], idx[1]
        pos = self.header + row * self.record + self.prefix + col * self.spp * self.dtype.itemsize
        vals = np.frombuffer(self._read(pos, self.spp * self.dtype.itemsize), dtype=self.dtype)
        return vals if self.spp > 1 else vals[0]


def file_dims(arr, spec):
    shape = arr.shape
    lead = len(spec.get("index", []))
    shape = shape[lead:]
    if spec.get("sampleAxis", "last") == "first" and len(shape) == 3:
        return shape[1], shape[2]
    return shape[0], shape[1]


def snap_dims(arr, spec):
    h, w = file_dims(arr, spec)
    return (h, w) if not spec.get("transpose") else (w, h)


def raw_value(arr, spec, x, y):
    fh, fw = file_dims(arr, spec)
    col, row = (y, x) if spec.get("transpose") else (x, y)
    if spec.get("flipX"):
        col = fw - 1 - col
    if spec.get("flipY"):
        row = fh - 1 - row
    lead = tuple(spec.get("index", []))
    if spec.get("sampleAxis", "last") == "first" and spec.get("sample") is not None:
        v = arr[lead + (spec["sample"], row, col)]
    else:
        v = arr[lead + (row, col)]
        if spec.get("sample") is not None:
            v = np.asarray(v)[spec["sample"]]
    comp = spec.get("component", "value")
    if isinstance(v, np.void) or (hasattr(v, "dtype") and v.dtype.names):
        names = v.dtype.names
        re_, im_ = v[names[0]], v[names[1]]
        v = complex(float(re_), float(im_))
    v = complex(v) if np.iscomplexobj(v) else v
    if comp == "real":
        v = v.real if isinstance(v, complex) else v
    elif comp == "imag":
        if not isinstance(v, complex):
            raise ValueError("component imag requested for real data in " + spec["file"])
        v = v.imag
    elif comp == "abs":
        v = abs(v)
    elif isinstance(v, complex):
        raise ValueError("complex data needs component real/imag/abs in " + spec["file"])
    return float(v) * spec.get("scale", 1.0) + spec.get("offset", 0.0)


def band_value(name, bands, arrays, x, y, cache):
    key = (name, x, y)
    if key in cache:
        return cache[key]
    spec = bands[name]
    if "derived" in spec:
        vals = [band_value(n, bands, arrays, x, y, cache) for n in spec["of"]]
        a, b = vals[0], (vals[1] if len(vals) > 1 else 0.0)
        if spec["derived"] == "square":  # one band: detected DN -> intensity, e.g. Capella GEO (DN * scale)^2
            v = a * a
        elif spec["derived"] == "intensity":
            v = a * a + b * b
        elif spec["derived"] == "amplitude":
            v = math.sqrt(a * a + b * b)
        else:
            raise ValueError("unknown derived " + spec["derived"])
    else:
        v = raw_value(arrays[name], spec, x, y)
    cache[key] = v
    return v


def format_expectations(out):
    """JSON with one [x, y, value] triple per line, so fixtures stay readable in diffs."""
    lines = ["{"]
    for key in ("description", "source", "tolerance", "relativeTolerance"):
        lines.append("  %s: %s," % (json.dumps(key), json.dumps(out[key])))
    lines.append('  "bands": {')
    names = list(out["bands"])
    for bi, name in enumerate(names):
        lines.append("    %s: [" % json.dumps(name))
        rows = out["bands"][name]
        for ri, (x, y, v) in enumerate(rows):
            lines.append("      [%d, %d, %s]%s" % (x, y, json.dumps(v), "," if ri < len(rows) - 1 else ""))
        lines.append("    ]%s" % ("," if bi < len(names) - 1 else ""))
    lines.append("  }")
    lines.append("}")
    return "\n".join(lines) + "\n"


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("spec")
    ap.add_argument("--data-root", required=True)
    ap.add_argument("--out", required=True)
    args = ap.parse_args()

    with open(args.spec, encoding="utf-8") as f:
        spec = json.load(f)
    bands = spec["bands"]
    arrays, handles = {}, []
    for name, b in bands.items():
        if "derived" not in b:
            arr, h = open_source(b, args.data_root)
            arrays[name] = arr
            handles.extend(h)

    def band_dims(name):
        b = bands[name]
        return band_dims(b["of"][0]) if "derived" in b else snap_dims(arrays[name], b)

    cache = {}
    pts_spec = spec.get("points", {"count": 24})
    points_by_dims = {}

    def points_for(name):
        height, width = band_dims(name)
        key = (height, width)
        if key in points_by_dims:
            return points_by_dims[key]
        if "explicit" in pts_spec:
            pts = [tuple(p) for p in pts_spec["explicit"]]
        else:
            rnd = random.Random(pts_spec.get("seed", 1))
            border = pts_spec.get("border", 0)
            avoid = pts_spec.get("avoidZero")
            # the avoidZero band of this size: the named one, or its counterpart with the same suffix
            avoid_band = avoid if avoid and band_dims(avoid) == key else None
            if avoid and avoid_band is None:
                avoid_band = next((n for n in bands if "derived" not in bands[n] and band_dims(n) == key), None)
            pts, tries = [], 0
            while len(pts) < pts_spec.get("count", 24) and tries < 100000:
                tries += 1
                x = rnd.randrange(border, width - border)
                y = rnd.randrange(border, height - border)
                if avoid_band:
                    v = band_value(avoid_band, bands, arrays, x, y, cache)
                    if v == 0 or math.isnan(v):
                        continue
                pts.append((x, y))
            # the corners and a right-edge pixel: orientation and edge-tile errors show up there first
            if pts_spec.get("corners", True):
                pts += [(0, 0), (width - 1, 0), (0, height - 1), (width - 1, height - 1), (width - 1, height // 2)]
        points_by_dims[key] = pts
        return pts

    out_bands = {}
    for name in bands:
        if bands[name].get("hidden"):  # an input of a derived band, not a band of the product
            continue
        vals = []
        for x, y in points_for(name):
            v = band_value(name, bands, arrays, x, y, cache)
            vals.append([x, y, "NaN" if math.isnan(v) else v])
        out_bands[name] = vals

    import tifffile
    out = {
        "description": spec.get("description", os.path.basename(args.spec)),
        "source": "tools/golden-pixels/extract_pixels.py %s (numpy %s, tifffile %s); band sizes (h, w) %s"
                  % (os.path.basename(args.spec), np.__version__, tifffile.__version__,
                     ", ".join("%dx%d" % k for k in points_by_dims)),
        "tolerance": spec.get("tolerance", 1e-6),
        "relativeTolerance": spec.get("relativeTolerance", 1e-6),
        "bands": out_bands,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8", newline="\n") as f:
        f.write(format_expectations(out))
    print("wrote %d bands, %d point sets to %s" % (len(out_bands), len(points_by_dims), args.out))
    for h in handles:
        try:
            h.close()
        except Exception:
            pass


if __name__ == "__main__":
    main()
