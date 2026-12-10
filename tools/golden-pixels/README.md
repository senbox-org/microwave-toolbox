# Golden pixels

Reference pixel values for SNAP reader tests, decoded **without SNAP** (tifffile + zarr, h5py, raw
binary records). A test loads the output with `eu.esa.sar.commons.test.PixelExpectations` and checks
it with `ProductValidator.validatePixels(...)`.

```
python extract_pixels.py specs/capella_sm_slc.json --data-root E:/TestData/s1tbx/SAR \
    --out ../../sar-io/src/test/resources/eu/esa/sar/io/capella/capella_sm_slc_pixels.json
```

Each spec maps a SNAP band to its file and to the SNAP (x, y) → file (col, row) transform. Write
that mapping from the product format specification, not from the reader's code, and say where it
comes from in `description`; otherwise the fixture just repeats the reader's bugs.

Requirements: Python 3.10+, numpy, tifffile, zarr (TIFF), h5py (HDF5).

Points: random (seeded) valid pixels plus the four corners and a right-edge pixel, where
orientation and edge-tile errors show first. Keep fixtures small (about 30 points per band). Set `"corners": false` when the corners are fill that a reader may represent differently (NISAR GSLC), and cover fill with explicit points instead.
