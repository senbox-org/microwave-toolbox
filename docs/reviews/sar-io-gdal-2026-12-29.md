# sar-io-gdal: adversarial review and fixes, 2026-12-29

Branch `sar-io-gdal-fixes` (from `review` at 9ac0f9095, after the merge of PR #195, the ICEYE validation fixes). Not committed.

## 1. Merge #195 checked first

be7a651a8 / 2f6b2a39b are sound:
- The amplitude mapping (`IceyeAmplitudeMapping`) is correct.
- `IceyeGRDProductReader.isBistaticCorrected` sets `bistatic_correction_applied` from the first-line corner times, which resolves the review's bistatic-flag major.
- The Open Data per-sample GDAL items and the spotlight centroid model are correct too.
- `AVG_SCENE_HEIGHT` was already required, so the merge adds no new failure path.

## 2. Blockers (all fixed)

| # | Reader | Defect | Fix | Test |
|---|---|---|---|---|
| B1 | ALOS-2 / ALOS-4 GeoTIFF | `calibration_factor` never set; `ALOSCalibrator` computed `pow(10, 9999.9)` = Infinity | `JaxaGeoTiff.calibrationFactorDb` reads the `LUT-<pol>` file beside each image: CF = -10·log10(mean LUT), in dB. Polarisations that disagree by more than 0.01 dB raise. `ALOSCalibrator` refuses NO_METADATA or a non-finite factor. | `TestAlos2GeoTiffProductReader.testCalibrationLookSidePassAndGeoCoding` (real data, -83 dB), `TestJaxaGeoTiff` |
| B2 | ALOS-4 GeoTIFF | Fabricated orbit state vector ("vz=0.1 to pass validation"), plus hard-coded PRF, frequency, looks, pass and look side | All removed. An empty orbit is reported as missing; it is not invented. | TestAlos4 (no data) |
| B3 | ICEYE AML/CPX | `getFromJSON` looped forever on a missing intermediate key | The walk stops at a missing key and returns null; required values raise | `TestIceyeAMLCPXOrientation` |

## 3. Majors (fixed)

**ICEYE**
- AML/CPX: `line_time_interval` = (last − first)/(lines − 1), with 1/PRF only as a fallback.
- AML/CPX: integer JSON literals (json-simple returns Long) are accepted as numbers. A cast to Double threw on them.
- AML/CPX: `parseUTC` shares the Open Data parser (Z optional, fraction cut to 6 digits).
- CPX: must have exactly two bands and a floating-point phase.
- XML parsing hardened against XXE (`support/SecureXml`) in the Open Data and legacy GRD readers.
- `SimpleDateFormat` statics removed (not thread-safe).
- Legacy GRD:
  - Log-and-continue catch blocks removed; metadata failures raise.
  - Bands read through `GDALTileImages`, with the size checked against the metadata.
  - `azimuth_bandwidth` in Hz.
  - SRGR polynomial of any degree.
  - Sub-sampled time grid uses the sub-sampling.
- COG plugin: SLC or GRD comes from the declared product type, not from "slc" in the file name (`TestIceyeOpenDataCOGReader.testRenamedCogsOpenAsWhatTheyAre`).

**ALOS-2 / ALOS-4 GeoTIFF** (`support/JaxaGeoTiff`)
- Look side and pass come from the product ID (4th character L/R, last character A/D).
- `SAMPLE_TYPE` DETECTED; polarisations in band order; all images must be the same size.
- Images are read tile by tile. The GDAL product reader wrote `.ovr` files beside inputs over 200 MP; the test checks they are untouched.
- Plugins: only the summary or an IMG tif qualifies; a zip is UNABLE.

**Sentinel-1 COG**
- SLC refused. Its i/q bands had no source image and read as zeros.
- Every annotated polarisation must have its measurement file; a missing one raises.
- Reads tile by tile; a zip entry is read in place through `/vsizip/`, falling back to extraction.
- Bands in name order (TreeMap). `close()` closes the images before deleting extracted files.
- `readBandRasterDataImpl` raises.
- Test: `TestSentinel1GDALTileReading` compares pixels with the main Sentinel-1 reader on a real IW GRDH, and checks the missing-VH case.

**COSMO-SkyMed GeoTIFF**
- Only the product's own `x.IMG.tif` is opened. Every tif in the folder used to become a band.
- A missing or empty image raises.
- First/last line times are IMG's zero-Doppler times after `Reference UTC`, not the scene sensing times. IMG's `Line Time Interval` is kept.
- `srgr_flag` is set; `slant_range_to_first_pixel` comes from `Zero Doppler Range First Time`.
- SRGR comes from `Ground to Slant Polynomial` + `Reference Slant Range`, as the HDF5 reader builds it.
- Tests: `TestCosmoSkymedGDALAttributes` (3 new).

**BIOMASS**
- L2 default no-data: 255 for uint8 masks. `type <= TYPE_INT32` was false for TYPE_UINT8 (20 > 12).
- `exists()`: "annotation" no longer matches "annotation_primary/".
- LUT axes:
  - Looked up in the variable's own group, then its parents. Previously only the root group was searched.
  - Matched by name plus an optional numeric suffix, not by prefix.
  - A LUT whose axes are unusable raises when the grid can otherwise be registered. Previously it was spread evenly over the image, seconds off.
- LUT values:
  - NaN and `_FillValue` / `missing_value` are masked.
  - `scale_factor` / `add_offset` are applied.
  - Bilinear interpolation skips NaN nodes.
  - Longitude unwrapping ignores NaN.
- A grid name repeated in two groups gets its group as a prefix. Previously `addTiePointGrid` threw.
- Tests: `TestBiomassReaderFixes`.

**EOS-04**
- Reads tile by tile; geocoding from the map grid, else from the GCPs (as the GDAL product reader did).
- SLC must have two bands; all images must be the same size; `readBandRasterDataImpl` raises.
- Plugin: only BAND_META.txt, the folder, or an imagery tif in `scene_*/`. Any file beside a BAND_META.txt was claimed.
- Test: `TestPluginQualification.eos04OnlyItsHeaderFolderOrImagery`.

**QPS-SAR**
- Same migration as EOS-04. GeoTIFF metadata items are copied to the original metadata.
- The no-op `extractGdalMetadata` is removed.
- The plugin no longer throws on a QPS-named file without an extension.
- Tests: `TestQPSSARProductReader` (synthetic GeoTIFFs with GCPs).

**Umbra SICD plugin**
- A renamed file without "_" no longer throws (`sicdSidecarOfARenamedFileIsAbsent`).

**GDALTileImages** (shared)
- GDAL is initialised before the first open. A first `GDAL.open` in a session runs `GDAL`'s static initialiser, which starts the loader, which uses `GDAL` before its class is set; GDAL then stays disabled for the session. The readers moved off the GDAL product reader no longer had a plugin to initialise it as a side effect.
- Reads are no longer serialised: a pool of up to min(4, cores) datasets. `close()` waits for reads in progress, and a read after close raises.
- Map geocoding:
  - Only for a north-up grid. `abs(transform[5])` mirrored a south-up one.
  - Not when the CRS comes without a geotransform; pixel coordinates were taken as metres.
- New: GCP geocoding, metadata items, GDAL virtual paths, and the Int32 / UInt32 / Float64 types.
- Tests: `onlyANorthUpMapGridIsGeocoded`, `parallelReadsMatchSerialReads`, `gcpGeoCodingFromGroundControlPoints`, `readsAZipEntryInPlace`.

## 4. Testing gaps closed

- Plugin tests whose every input was missing passed having checked nothing. `AbstractProductReaderPlugInGDALTest` now reports them as skipped, as does `TestPluginSelection` when no row is available.
- New real-data tests: ALOS-2 calibration and geocoding; Sentinel-1 pixel parity.
- New data-free tests: BIOMASS, COSMO, QPS, EOS-04, GDALTileImages.

Suite (`-Dtests.data.dir=E:/TestData/s1tbx/ -Denable.long.tests=true -Dtests.data.strict=false`): **278 tests, 0 failures, 77 skipped** for missing data. The baseline was 242 tests, 83 skipped.

## 5. Deferred

- **ICEYE AML Doppler reference time.** The AML JSON gives no reference range time for the Doppler polynomial. The legacy GRD's `DC_REFERENCE_PIXEL_TIME` (0.004464 s) is mid-swath, not the first pixel. The reference used is unchanged until ICEYE documents it.
- **QPS metadata.** There is no public format specification. Frequency, polarisation (VV) and look side stay as the reader's documented assumptions.
- **EOS-04 calibration.** BAND_META's calibration constant is not mapped; that needs the product format document.
- **BIOMASS and Umbra** still use the GDAL product reader. There is no data here to check a migration against.
- **sar-op-calibration tests** were not run: their test dependencies (`rstb-io`, `sar-op-sentinel1` tests) are not in the offline repository. The module compiles.
- Untested for want of data:
  - ALOS-4 GeoTIFF, BIOMASS, Sentinel-1 COG and Umbra products.
  - COSMO GeoTIFF: the `IMG` attribute names (`Zero Doppler Azimuth First Time`, `Line Time Interval`, `Zero Doppler Range First Time`) and the root attributes `Ground to Slant Polynomial` / `Reference Slant Range` follow the reader's existing naming (space-separated HDF5 names). They are optional: when absent, the previous behaviour is kept, with a warning for the times.

## 6. Review round 2 (2026-12-29): findings and fixes

A second adversarial pass ran over all the fixes, with four reviewers. I checked each finding below against the code before fixing it.

| Finding | Severity | Fix |
|---|---|---|
| COSMO GeoTIFF SRGR added the **Reference Slant Range** (the spreading-loss calibration reference) to c0. The HDF5 reader uses **Ground Projection Polynomial Reference Range**. Every DGM ground-to-slant conversion was offset, and my test encoded the same error. | blocker (introduced in round 1) | Corrected; the test now also checks that the calibration reference is ignored |
| COSMO: `ref_slant_range`, `ref_slant_range_exp` and `ref_inc_angle` never set | major (pre-existing) | Set from the root attributes when present, as the HDF5 reader sets them |
| ICEYE AML/CPX: the new required / throw guards sat inside log-and-continue catch blocks (orbit, incidence and slant-range grids, Doppler, the spotlight Doppler helpers, AML SRGR). Missing coefficients became `double[0]`, so the product opened and failed later in TC | major | The catch blocks rethrow; a missing coefficient array raises |
| ICEYE legacy GRD: the PR #195 bistatic heuristic now runs outside a catch-all, so an orbit it cannot interpolate (e.g. a repeated time) failed the open | major (interaction) | A failure inside the heuristic means "undetermined" (null) |
| BIOMASS: the round-1 "unusable axes" throw applied to every 2-D variable in the LUT file, not only (time, range) LUTs | major (introduced in round 1) | Throws only for variables on `relativeAzimuthTime*` × `slantRangeTime*`; others warn as before |
| BIOMASS: the axis lookup in groups had no test against a grouped file | major (test gap) | In-memory netCDF-4 file with two groups (`axesAreFoundInTheLutsOwnGroup`) |
| BIOMASS: a renamed duplicate grid got the wrong unit and overwrote `avg_scene_height` | minor | Unit taken before the rename; first height grid only |
| QPS: an `.xml` without its own tif opened any other QPS tif in the folder | major | The fallback is removed |
| EOS-04: SatID test accepted anything without "RISAT" | major | `EOS` or `RISAT-1A` only (`onlyEos04SatIds`) |
| EOS-04: no reader test | major (test gap) | `TestEOS4CogProductReader` on synthetic products: pixels, GCP geocoding, SLC band check, size check |
| ALOS GeoTIFF: an unreadable LUT, or polarisations whose LUTs disagree, failed the open, also for viewing | minor | The calibration factor is left unset: the product opens and ALOSCalibrator refuses it |
| GDALTileImages: `close()` stopped at the first dataset that failed to close, leaving the count wrong (a second close hung) | minor | Closes every dataset and aggregates the errors |
| GDALTileImages: GCPs taken as lon/lat whatever their CRS | minor | Projected GCPs are refused (`isGeographic`) |
| GDALTileImages: GCPs added to the product before the fit could fail | minor | Added after it succeeds |
| ICEYE AML/CPX: TIFF stream held for the product's life (Windows file lock); `attributes.item(0)` assumed attribute order; empty `readBandRasterDataImpl` | minor | Stream closed after the open; attribute looked up by name; the raster read raises |
| COSMO: `close()` not aggregated; empty `readBandRasterDataImpl`; a one-band SCS read as amplitude | minor | Fixed |

One reviewer claim was rejected: that the QPS XML sidecar is parsed insecurely. `XMLSupport.LoadXML` already refuses external entities, DTDs and schemas.

New tests: `TestIceyeAMLCPXMetadata` (missing nested key, Long values, line time interval), `TestEOS4CogProductReader`, `TestJaxaGeoTiff.unusableLutsLeaveTheFactorUnset` and `gcpsMustBeGeographic`, and `TestBiomassReaderFixes` (grouped netCDF-4, LUT-axis filter).

Suite: **288 tests, 0 failures, 77 skipped** for missing data.

Still open (minor, or needing data or a specification):
- ALOS-4:
  - The PALSAR-3 LUT convention is unverified (no data). A dB-valued LUT now leaves the product uncalibratable instead of failing the open.
  - Look side and pass are not taken from the product ID.
  - The plugin requires "ALOS4" in the summary name.
- ICEYE COG:
  - `readGdalMetadata` does not dispose its TIFF reader on its early returns (the stream is closed).
  - A COG without `ICEYE_PROPERTIES` goes to the legacy reader, so the STAC fallback cannot be reached.
  - Case-sensitive `.tif` lookup.
- ICEYE Open Data `parseUTC` does not accept `+00:00` offsets.
- Sentinel-1 COG: no test asserts that a zip entry is read in place rather than extracted.
- COSMO GeoTIFF:
  - The new guards have no reader-level test (no GeoTIFF data).
  - ~~CosmoSkymedCalibrator refuses these products~~ Wrong (corrected in round 3): second-generation (CSG) GeoTIFFs calibrate through `HDF5Attributes/_ROOT_`. Only first-generation GeoTIFFs are refused (no reference slant range or incidence angle in that path).
- GDALTileImages:
  - ~~One direct buffer per tile.~~ Fixed in round 3.
  - No pyramid for large images without overviews.
  - No complex or Int8 sample types.
- ALOSCalibrator: no test of the NO_METADATA rejection (the module's tests cannot run offline here).

## 7. Review round 3 (2026-12-29): findings and fixes

Round 3 reviewed HEAD `ff6abf8af` (rounds 1–2 committed as `6e8e72448`). Five reviewers, one per reader family. Every blocker and major below was checked against the code before it was fixed. Two of them were regressions from round 2 (marked R2).

| Finding | Severity | Fix |
|---|---|---|
| ICEYE AML/CPX spotlight: `dopplerRateSpotlight` held the rate polynomial's coefficients and `dopplerCentroidSpotlight` one value per estimate. DemodulateOp reads one of each per range sample, so it indexed past the end, or gave a wrong result when the lengths matched. `AzimuthTimeZdOffset` had its sign flipped. | blocker | The model is fitted through the centroid estimates, as in the sar-io and Open Data readers. One centroid and one rate are written per range sample, with offset = first line − mid-aperture. The code is shared with Open Data (`fitCentroid`, `writeSpotlightCentroidModel`). Only complex spotlight products get it. |
| EOS-04: the plug-in claims `scene_*/imagery*.tif`, but the reader looked for BAND_META.txt beside the image, so the open failed. | major | Looked for in the product folder above `scene_*`. Test: an imagery file is INTENDED and opens. |
| EOS-04 plug-in claimed SatIDs containing `RISAT1A` (R2), which the RISAT-1 plug-in also claims. It claimed `EOS` too, so EOS-01 (X-band) would have been stamped C-band. | major | Only `EOS04` (normalised) without `RISAT`. |
| Risat1Calibrator listed EOS-04 as supported, then `getMission` refused it. EOS-04 GeoTIFFs have no CEOS leader calibration constant. | major (pre-existing) | EOS-04 removed from `SUPPORTED_MISSIONS`, and its test updated. The test cannot run offline here. |
| BIOMASS L1 / L2 / BioPAL and Umbra GEC / SIDD used the GDAL product reader. For an image over 200 Mpx without overviews, that reader builds overviews next to the user's data. If the build fails (read-only media, `/vsizip/`), it reads the product again, and again, until `StackOverflowError`. | major | All moved to `GDALTileImages`. Each image's map geocoding is set on its band (`getImage(i, geoCoding)`). The Umbra SIDD's NITF header items are kept as `Original_Product_Metadata/NITF`. |
| BIOMASS L1: a missing ABS/PHASE source, a band-count mismatch or a missing measurement file was logged and skipped, so a product with fewer bands, or none, opened. A `/vsizip/` failure was dropped without a word. | major | All of these raise, with a size check against the annotation. The `/vsizip/` fallback logs a warning. A missing navigation folder or lat/lon LUT logs a warning; it does not raise, because the layouts are unverified without data. |
| ICEYE AML/CPX: Doppler estimates were required for detected products too, though terrain correction does not need them; checked only against invented fixtures. Missing first/last line times were only logged. | major | Doppler is required for complex products only (AML: warning). Line times are required. A plain-string `polarization` is accepted. Look side is matched case-insensitively. |
| ICEYE Open Data: orbit errors were logged, malformed state vectors skipped, a non-number read as 0.0, and a missing `proj:transform` gave a product without geocoding. The TIFF stream stayed open for the product's lifetime (a Windows file lock). The raster read returned zeros. | major | All of these raise. The stream is closed and the TIFF reader disposed once the header is read. `readBandRasterDataImpl` throws. A missing polarization gives the band name `Amplitude`, not `Amplitude_null`. `testMissingKeyDoesNotThrow` now expects the refusal. |
| COSMO GeoTIFF: IMG and its `Rescaling Factor` were required, which refuses every first-generation product (rescaling factor at the root, image attributes on S01). | major | Image attributes are read from IMG, else S01's SBI/MBI. The rescaling factor is read from the image, else the root. |
| COSMO: `assertLineTimeIntervalFromSceneHeight` would fail on GEC products, whose rows are map rows. | major (test) | For map-projected products, only a positive radar interval is asserted. |
| Umbra: `UmbraGeoCoding.fromGdal` caught `Throwable` and returned null, so the reader fell back to the GDAL reader's geocoding, which drops the grid's rotation (kilometres off). | major | It raises. It also calls `GDALLoader.ensureGDALInitialised()`: with the GDAL product reader gone, it could have been the first GDAL call. |
| Umbra plug-in: the METADATA.json of a SICD-only delivery was INTENDED, and the open then failed. | major | INTENDED only when a GEC/MM/CSI GeoTIFF of the collect is beside it; otherwise SUITABLE, as for a zip. |
| QPS: look side hard-coded "right"; mode and level matched as substrings ("SL" in SLC → spotlight, "GR" in GRD → level 1.2). | major | Matched on the name's tokens. Look side is read from the XML sidecar (an element named like look side / direction), else left unset with a warning. |
| ALOS-2/4: `map_projection` never set. ALOS-4 wrote a `line_time_interval` for map-projected images. | major / minor | `map_projection` is set from the scene CRS. The line time interval is written only in radar geometry. |
| GDALTileImages: strip files (ALOS-2 L1.5, one row a strip) got 512×512 tiles, each reading 512 full rows. One direct buffer per tile, freed only by GC. No way to tell "no no-data" from 0. | major (perf) | Strip files get tiles of whole rows (width ≤ 65536, 16–512 rows). Each thread reuses one direct buffer. `hasNoDataValue` added, used by BIOMASS L2 and BioPAL. |
| Smaller fixes | minor | The BIOMASS L2 date format is a pattern, not a shared `DateFormat`. The FNF mask uses its `_FillValue`. The LUT lookup is null-safe. A netCDF without groups has its root LUTs read. BioPAL no longer claims any name with "height", and closes failed opens. A duplicate BIOMASS measurement closes the replaced image. COSMO: a missing SRGR on a ground range product warns, a missing `Reference UTC` raises, and an `X.attribs.xml` product is no longer named `X.attribs`. |

**Rejected claims:**
- Leaks on a failed open (Sentinel-1, COSMO, BIOMASS, Umbra, QPS, EOS-04, ALOS). All of these readers extend SARReader, and `readProductNodes` → `openOrClose` closes the reader on any failure.

**Deliberately not done:**
- The Doppler reference range time in ICEYE AML/CPX and Open Data. It stays 0, so Demodulate's stripmap path still refuses these products. Neither the JSON nor the STAC metadata states the polynomial's reference: the sar-io reader writes 0 too, and only the legacy XML has `dc_reference_pixel_time`. A guess would turn a loud refusal into a silently wrong deramp.
- QPS line times, orbit, incidence and slant range. There is no QPS sample or format description to read them from.
- BIOMASS STA primary/coregistered sourcing. It cannot be checked without an STA product.

**Tests added:**
- ICEYE: the spotlight model on the CPX fixture, no model on AML, the centroid fit, polarization.
- EOS-04: an imagery file opens; SatID matching.
- Umbra: a SICD-only delivery is SUITABLE.
- QPS: name tokens; the sidecar look side.
- COSMO: first-generation image attributes.
- GDALTileImages: strip tile sizes; buffer reuse.

Full sar-io-gdal suite: 299 tests, 0 failures, 0 errors, 77 skipped (no data). The ALOS-2, legacy ICEYE GRD, Sentinel-1 tile-reading and Open Data tests ran on real data.

**Still open:**
- No real data for ICEYE AML/CPX, EOS-04, QPS, BIOMASS, Sentinel-1 COG, COSMO GeoTIFF, ALOS-4 or Umbra, so BIOMASS and Umbra now read through GDALTileImages without having been run on a product.
- The edge tiles of decimated levels are stretched by up to step − 1 pixels.
- Samples are copied twice per tile.
- `TestPluginSelection` and `TestReaderFileRelease` rarely run.
