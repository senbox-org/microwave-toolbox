# Real-data validation for the application-operator batch

Every spec in the application-operator batch (`Water-Extent-Mapping-Op-Spec.md`,
`Damage-Proxy-Map-Op-Spec.md`, `Sea-Ice-Classification-Op-Spec.md`,
`SAR-Bathymetry-Op-Spec.md`) defines a §7 test-plan item that compares the
operator's output against a real external reference product, with an
explicit numeric target. None of these run in the JUnit suite — each
test class of these operators says so. This
directory is where that validation actually gets done: real downloaded
scenes, real reference products, scored against the spec's own stated bar.

This is not a unit test replacement. It needs network access, (usually
free) account registration with the data provider, and manual judgment —
visually sanity-check intermediate products (e.g. the coastal mask, the
collocated reference) before trusting a quantitative score.

## Status

| Operator | Harness | Real run done? |
|---|---|---|
| SAR-Bathymetry | `sar-op-feature-extraction/.../validation/BathymetryValidationHarness.java` + `compare_against_reference.py` (this dir) | Yes: eight scenes with a separate driver, one of them also with this harness. RMSE of 2 to 8 m at 8-40 m depth. See §7 of `SAR-Bathymetry-Op-Spec.md` |
| Water-Extent-Mapping | not started | No |
| Damage-Proxy-Map | not started | No |
| Sea-Ice-Classification | not started | No |

## SAR-Bathymetry: what's here and how to run it

### 1. Get a Sentinel-1 scene

Register (free) at the [Copernicus Data Space Ecosystem](https://dataspace.copernicus.eu) or
[ASF DAAC](https://search.asf.alaska.edu). Take an IW GRD scene in which the swell is clearly visible at full
resolution, of a coast with a narrow shelf, so that there is deep water in the same scene. The US west coast and
Portugal were tested. The German Bight has no deep water.

Do not take the scene from the Microsoft Planetary Computer. Its images are compressed with ZSTD, which the
`SENTINEL-1` reader that the harness uses does not support ("Unsupported compression type").

### 2. Get reference depths

One GeoTIFF in WGS84 degrees with the **elevation** of the sea floor in meters, negative below the sea, that covers the
part of the scene you use. For example:

- US: the NOAA NCEI DEM mosaic,
  `https://gis.ngdc.noaa.gov/arcgis/rest/services/DEM_mosaics/DEM_all/ImageServer/exportImage?bbox=-123.75,37.3,-122.4,38.15&bboxSR=4326&imageSR=4326&size=2700,1700&format=tiff&pixelType=F32&interpolation=RSP_BilinearInterpolation&f=image`
- Europe: EMODnet,
  `https://ows.emodnet-bathymetry.eu/wcs?service=WCS&version=2.0.1&request=GetCoverage&coverageId=emodnet__mean&subset=Lat(39.6,41.4)&subset=Long(-10.6,-8.4)&format=image/tiff`

The operator gives the depth below the water surface at the time of the image. References count from a chart datum or
from mean sea level, which can differ from it by the tide. Neither is corrected.

### 3. Run the operator

`BathymetryValidationHarness` (in `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/validation/`) cuts out the part
of the scene, calibrates it, reads the reference as an external elevation model, makes both masks from it (deeper than 2 m,
and deeper than 300 m) and runs SAR-Bathymetry. The output stays in the geometry of the image and also holds the
reference, so nothing has to be reprojected. It is not a unit test.

The commands are for Git Bash on Windows, in the `microwave-toolbox` folder. On Linux, use `:` instead of `;`.

```bash
mvn -q -pl sar-op-feature-extraction,sar-io,sar-op-calibration -am test-compile
mvn -q -pl sar-op-feature-extraction dependency:build-classpath -Dmdep.outputFile=$PWD/cp1.txt
mvn -q -pl sar-io dependency:build-classpath -Dmdep.outputFile=$PWD/cp2.txt

M="sar-op-feature-extraction/target/test-classes;sar-op-feature-extraction/target/classes"
M="$M;sar-commons/target/classes;sar-io/target/classes;sar-op-calibration/target/classes"
echo "-cp \"$M;$(cat cp1.txt);$(cat cp2.txt)\"" | sed 's/\\/\\\\/g' > args.txt      # too long for a command line

java -Xmx8g @args.txt eu.esa.sar.fex.validation.BathymetryValidationHarness \
     scene.SAFE/manifest.safe  reference_elevation.tif  bathymetry.tif  6997,974,9056,6794
```

Delete `cp1.txt`, `cp2.txt` and `args.txt` afterwards.

The last argument is the part of the scene as x, y, width, height in pixels. Without it, the whole scene is used. The
example takes about two minutes. Warnings about readers that "could not be instantiated" have no effect.

### 4. Score it

```bash
pip install numpy rasterio
python docs/validation/compare_against_reference.py --self-test
python docs/validation/compare_against_reference.py --op-output bathymetry.tif
```

This prints bias, RMSE and correlation of all pixels, the same for reference depths of 10 to 40 m, and PASS or FAIL against
the original target of the specification, an RMSE below 3 m in that range. No scene has met it per pixel so far. Look at
the depths in SNAP as well: one figure does not show where they are wrong.

## Extending this to the other three operators

The same shape applies to each: a small harness that runs the real
preprocessing chain the spec's §3 "Inputs" section implies (Calibration,
and for Damage-Proxy-Map a coherence-estimation step; for
Sea-Ice-Classification optionally GLCM texture) plus the operator itself,
writing a GeoTIFF; then a comparison script scoring against that
operator's own §7 item 5 reference and metric:

- **Water-Extent-Mapping**: IoU ≥ 0.75 against OPERA DSWx-S1 or JRC
  surface-water-change, for a documented flood event.
- **Damage-Proxy-Map**: F1 ≥ 0.6 against an independently known damage
  footprint, for a documented disaster event.
- **Sea-Ice-Classification**: ≥ 70% agreement against a same-day
  Canadian Ice Service / National Ice Center chart (reduced to the
  operator's 3-class scheme).

None of these three are scaffolded yet.
