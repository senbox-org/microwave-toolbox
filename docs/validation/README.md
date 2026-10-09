# Real-data validation for the application-operator batch

Every spec in the application-operator batch (`Water-Extent-Mapping-Op-Spec.md`,
`Damage-Proxy-Map-Op-Spec.md`, `Sea-Ice-Classification-Op-Spec.md`,
`SAR-Bathymetry-Op-Spec.md`) defines a §7 test-plan item that compares the
operator's output against a real external reference product, with an
explicit numeric target. None of these run in the JUnit suite — each
`Test*Op.java` says so directly (grep for "needs external data"). This
directory is where that validation actually gets done: real downloaded
scenes, real reference products, scored against the spec's own stated bar.

This is not a unit test replacement. It needs network access, (usually
free) account registration with the data provider, and manual judgment —
visually sanity-check intermediate products (e.g. the coastal mask, the
collocated reference) before trusting a quantitative score.

## Status

| Operator | Harness | Real run done? |
|---|---|---|
| SAR-Bathymetry | `sar-op-feature-extraction/.../validation/BathymetryValidationHarness.java` + `compare_against_reference.py` (this dir) | No — scaffolded only, not yet run against a real scene |
| Water-Extent-Mapping | not started | No |
| Damage-Proxy-Map | not started | No |
| Sea-Ice-Classification | not started | No |

## SAR-Bathymetry: what's here and how to run it

### 1. Get a Sentinel-1 scene

Register (free) at the [Copernicus Data Space Ecosystem](https://dataspace.copernicus.eu)
or [ASF DAAC](https://search.asf.alaska.edu). Per the spec's own §7 item 5,
a good first site is the **German Bight** (shallow, sandy, well-documented
swell-bathymetry validation site in the Co-ReSyF literature) — pick an IW
GRD scene with visible sea-surface swell texture (check the quicklook; a
calm/glassy sea has no wave signal to invert).

### 2. Get a reference bathymetry product

Either:
- A **nautical chart** depth grid for the same area (if you have one), or
- The **Copernicus Marine** global coastal bathymetry product (launched
  Nov 2025, per spec §7 item 6) via the
  [Copernicus Marine Toolbox](https://marine.copernicus.eu) (`copernicusmarine`
  Python package, also free registration) — this is the preferred
  reference since it's a standing, authoritative product for *any*
  coastal scene, not just a handful of sites with their own published
  validation papers.

Reproject/resample whichever reference you use onto the operator output's
grid (same CRS, extent, resolution) before comparing — e.g.:
```
gdalwarp -t_srs <op_output_srs> -te <xmin> <ymin> <xmax> <ymax> \
         -tr <xres> <yres> -r bilinear reference.tif reference_aligned.tif
```

### 3. Run the operator chain against the real scene

`BathymetryValidationHarness` (in
`sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/validation/`) runs
Calibration → Land-Sea-Mask → `coastal_mask` BandMaths → SAR-Bathymetry →
GeoTIFF write. It is **not** a JUnit test (no `@Test` method, so
`mvn test` never runs it) and deliberately lives outside `src/main` since
it's a one-off validation tool, not shipped functionality.

**Read the caveat in its class javadoc before trusting the output**: the
automatic coastal-mask derivation (used when you don't supply your own
mask band) was written against `CreateLandMaskOp`'s source but has not
been run against a real scene in this repo. Open the emitted
`coastal_mask` band in SNAP Desktop over a basemap and eyeball it — if it
looks wrong (e.g. the no-data sentinel comparison didn't actually
exclude land), build your own coastal mask band instead and pass it as
the third CLI argument.

Build the runtime classpath once (from the `microwave-toolbox` root):
```
mvn -q -pl sar-op-feature-extraction -am test-compile
mvn -q -pl sar-op-feature-extraction dependency:build-classpath -Dmdep.outputFile=../cp.txt
```

Then run (Windows `cmd`/PowerShell path separator is `;`, bash is `:` — adjust accordingly):
```
java -cp "sar-op-feature-extraction/target/test-classes;sar-op-feature-extraction/target/classes;sar-op-calibration/target/classes;$(cat cp.txt)" ^
     eu.esa.sar.fex.validation.BathymetryValidationHarness ^
     path\to\scene.SAFE\manifest.safe  path\to\bathymetry_output.tif
```
Optional 3rd/4th args: an explicit `coastalMaskBandName` (recommended,
per the caveat above) and a `sourceBandName` override.

### 4. Score it

```
pip install numpy rasterio
python compare_against_reference.py --self-test   # sanity-check the script itself first
python compare_against_reference.py --op-output bathymetry_output.tif --reference reference_aligned.tif
```

This reports bias/RMSE/correlation both overall and restricted to the
method's well-conditioned 10-40 m depth range (per
`SAR-Bathymetry-Op-Spec.md` §8a finding 5 — accuracy degrades sharply
approaching `depthMax=60`, so scoring against the full range would
understate real performance), and prints PASS/FAIL against the spec's
stated **< 3 m RMSE** target in that range.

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
