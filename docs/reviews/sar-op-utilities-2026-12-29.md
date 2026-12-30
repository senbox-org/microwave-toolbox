# sar-op-utilities: adversarial review and fixes (2026-12-29)

Scope: every operator in `sar-op-utilities`, their dialogs in `sar-op-utilities-ui` and their help pages:
BandSelect, BandMerge, SetNoDataValue, DataAnalysis, TileWriter, Undersample and Oversample.
Branch `sar-op-utilities-fixes`, taken from `review`. Nothing has been committed.

## 1. Verdict before the fixes

| Operator | Ready? | Top reason (verified by reading the code) |
|---|---|---|
| BandSelect | no | With no WV imagettes, `updateMetadata` removed every `Band_` element. Bands read by selected bands' expressions were missed when selected by pattern. An unknown band was ignored. |
| SetNoDataValue | no | Bands were copied after `copyProductNodes`, so masks and flag bands were lost or duplicated. A value an integer band cannot hold was accepted. |
| BandMerge | no | A renamed band left its expressions, valid-pixel expressions and masks pointing at the old name. The reference product's masks were lost. Flag codings clashed. |
| DataAnalysis | no | Statistics were gathered by unsynchronised parallel tiles (a race), max started at 0, and the output was only written in `dispose()`, which gpt never calls. |
| TileWriter | no | The "2 tiles" option crashed. Every piece rewrote its whole subset under one lock. |
| Undersample | no | In sub-sampling mode the geocoding was built from unset fields, so every grid sampled pixel (0,0). PIXEL_SPACING swapped the axes. The kernel step was (W−fw)/(Wt−1). No-data was ignored. |
| Oversample | no | The Doppler was indexed by range frequency bin, not range pixel. It was 0 for every product other than ERS and ENVISAT. Real bands were written as a magnitude. Tile geometry was rounded, so the output depended on the tiling. |

## 2. Fixes

### BandSelect
- The selected bands and the masks they read come first. Referenced bands are added after `copyProductNodes`, and keep their own geocoding.
- Masks are copied with the bands they read. An unknown mask or band is an error. A bad regular expression is an error that names the pattern.
- A band of two polarisations no longer breaks the polarisation filter (the `OperatorException` is caught).
- `Band_` metadata is filtered only when WV imagettes are selected.
- When the selected bands sit on their own grid with a geocoding different from the scene's, the scene takes that grid. `SARReader.describeBandGridAsScene` handles this, and the corners and tie-point grids follow.
- UI: listeners are added once. The band and mask lists restore from both the field and the alias names. The filter matches the operator's logic. The regex is validated.

### SetNoDataValue
- Added the `sourceBands` alias. The description now says the value is raw.
- Bands are copied before `copyProductNodes`.
- Without selected bands, every band without a sample coding is used.
- `checkRepresentable` rejects NaN, fractions and out-of-range values for integer bands.

### BandMerge
- `band::product` selection.
- Unique renames, with expressions rewritten in a single pass (`rename`).
- Renamed codings unless they are equal. Masks are kept for every product.
- Band geocoding is kept. The auto-grouping merge is fixed. `computeTile` throws.
- UI: restores the selection and removes the alias key.

### DataAnalysis
- Statistics are computed once in `doExecute`, sequentially, using Welford/Chan merging, with `isSampleValid` and geophysical values.
- CV is std/mean. ENL is computed only for intensity and amplitude data. Round 2: unitless bands also counted, and bands in metres got an ENL too; see §5.
- Results go to the target metadata element `Statistics`. They are also written to a report file, which the `writeToFile` parameter controls (UTF-8, Locale.ROOT, errors checked).

### TileWriter
- The grid is the most square factor pair. Splits are even. A product too small for the pieces is an error. Overlap is symmetric and clipped.
- Each piece is a `ProductSubsetBuilder` subset with all nodes, written with `GPF.writeProduct` and disposed. Pieces are written one after another, with cancellation honoured.
- UI: separate width and height fields, an overlap field, and real validation.

### Undersample
- **Sub-sampling** keeps the subset builder's geocoding and tie-point grids. Spacings, line interval and last line time are updated with `SARReader.updateSubSampledMetadata`. Sizes and real/imaginary pairs are validated.
- **Low pass** is an area-weighted box filter.
  - Step = W/Wt exactly. The window is max(filter, ⌈step⌉).
  - No-data and NaN are skipped. dB is averaged as linear values, phase by its circular mean. Class, flag and index bands take the centre pixel.
  - A complex pair becomes intensity.
- **PIXEL_SPACING**: width follows range and height follows azimuth. The source spacing must be known.
- **RATIO**: must be within (0, 1].
- **Metadata**:
  - Spacing and line time interval are the source's times the step.
  - First line time, near range and the SRGR origin move by (step−1)/2.
  - The last line time, the product start/end times and the corners are set.
- A CrsGeoCoding is scaled, not replaced.
- The kernel resources and the unreachable `filterType` code are gone; `filterType` was never a `@Parameter`.
- UI: null-safe initial values, guarded parsing, validation, selection restored.

### Oversample
- **Ratios** are exact fractions q/p (p ≤ 64) within [1, 16]. The size is ⌈W·q/p⌉. Every q-th sample is a source sample.
- **Blocks** are aligned to p, with a margin of 32 or more, mirrored at the edges, so the output is independent of the tiling. FFT plans are cached per thread.
- **Complex pairs** are oversampled in azimuth around the Doppler centroid, per range pixel.
  - The centroid comes from the abstracted `Doppler_Centroid_Coefficients`, using the estimate nearest in time and the slant range time from the TPG or the near range. Without coefficients it is taken as zero, with a warning.
  - Bin placement uses floorMod, so negative Doppler works.
  - TOPS SLC is refused.
- **Real bands** keep the real part, with the Nyquist bin split. dB bands are oversampled as linear values. Phase, class and flag bands use nearest neighbour.
- **No-data** comes from the nearest source sample.
- **Metadata**: spacings, line time interval (double) and range sampling rate follow the ratio. The last line time, corners, and tie-point positions are set exactly, with target sample 0 = source sample 0.
- The "datset" typo is fixed.
- UI: guarded parsing, validation, selection restored.

### Shared
- `sar-op-utilities` now depends on `sar-commons` at compile scope, for the `SARReader` helpers: `describeBandGridAsScene`, `updateSubSampledMetadata` and `isNearRangeOnLeftOf`.
- `BandSelectOpUITest` moved to `src/test/java`, so it now runs.
- Help pages: a dated "Behaviour (updated 2026-12-29)" section was added to the six pages. The parameter tables were regenerated (`gen_params.py --check`: 0 problems; `check_javahelp.py`: 0 errors).

## 3. Deliberately not done
- Undersample does not change `range_looks`/`azimuth_looks`: a box mean is not a multilook in the radiometric sense.
- Oversample does not handle Doppler that changes along azimuth within a block. Each block uses one estimate, the one nearest in time.
- Oversampling of detected data with an FFT can ring and give small negative values. This comes from the method. (Round 2 found that the help page did not say so; it does now.)
- In BandSelect, a failure to parse a band's expression is a warning, not an error: test fixtures and real products carry expressions that do not parse.
- DataAnalysis computed its statistics on one thread, pixel by pixel. Round 2 found this was not fast enough; see §5.

## 4. Tests (2026-12-29)
`mvn -o test -pl sar-commons,sar-op-utilities,sar-op-utilities-ui`: BUILD SUCCESS.
- sar-commons: 284 run, 0 failures, 3 skipped.
- sar-op-utilities: 85 run, 0 failures, 1 skipped. The skip is `testIMS`, whose data is not present.
  - BandSelect 26, BandMerge 12, DataAnalysis 6, Oversample 12, SetNoData 7, TileWriter 8, Undersample 14.
- sar-op-utilities-ui: BandSelectOpUITest, 3 run.

New tests cover the fixes above, among them:
- sub-sampling geocoding;
- PIXEL_SPACING axis order;
- step geometry when the sizes don't divide;
- dB, no-data and NaN;
- complex to intensity, and the circular phase mean;
- independence from the tiling (both resamplers);
- band-limited interpolation;
- Doppler beyond PRF/2;
- metadata;
- validation;
- the TOPS refusal;
- DIMAP pieces written and read back.

## 5. Round 2 (2026-12-29)

A second adversarial pass, with one reviewer per batch:
- Oversample;
- Undersample and the SARReader helpers;
- BandSelect, BandMerge and SetNoData;
- DataAnalysis and TileWriter.

Every finding was fixed or is listed in §5.3.

### 5.1 Findings

| Unit | Before round 2 | Top reasons |
|---|---|---|
| Oversample | not ready | The output changed with the tiling (FFT block = tile). A complex sample with i = 0 was no-data. Doppler t0 = 0 was not anchored at the first range sample. PolSAR/ifg pairs were shifted by the Doppler. Spotlight/ScanSAR were accepted. PRF tiles were unbounded. |
| Undersample | not ready | Flag and class bands became float, so `setSampleCoding` crashed. Bands kept the source geocoding. A strong reduction made huge source tiles. Map-projected products lost their TPGs. Masks and vectors were dropped. |
| BandSelect | not ready | Clearing a list in the dialog did not clear the parameter. Valid-pixel expressions pointed at dropped nodes. With the scene switched, referenced bands lost their geocoding. |
| BandMerge | not ready | Masks and valid-pixel expressions of unmerged bands were kept. Renames could hit a prefix. The help page said `sourceBands` had no effect. |
| SetNoData | ready, with doc gaps | The help page still said "every band" and gave NaN advice that fails on integer bands. |
| DataAnalysis | not ready | `isSampleValid` per pixel on one thread. No cancellation. ENL for any unit. Getters threw an NPE before execute. One report file shared across runs. |
| TileWriter | not ready | Multi-size products were cut wrongly. A huge pixel size overflowed and a tiny one made millions of pieces. The help page described the old code. The dialog lost the loaded format. |

### 5.2 Fixes

- **Shared:** new `Samples.read(tile, band, checkNoData)` reads a tile once. It returns geophysical values, the valid mask and the no-data flags. It reads the valid-pixel expression mask once per tile instead of per pixel. Undersample, Oversample and DataAnalysis use it. Complex validity follows the both-parts rule.
- **Oversample:**
  - FFT blocks are fixed on the output grid (about 256 samples, a margin of 64), so tiles are only windows on them. The tiling test uses real GPF tile-size hints and compares exactly.
  - A complex sample is no-data only when both parts are.
  - Doppler t0 = 0 means the first range sample.
  - Pairs with polsarData or ifg are base band.
  - TOPS, spotlight and ScanSAR are refused only when oversampled in azimuth.
  - PRF tiles have at most about 8M pixels.
  - Near range on the right is handled.
  - Without geocoding, the TPGs are resampled.
  - Pairing goes by name, including `_real`/`_imag`. Unknown names are errors.
  - Integer bands without a unit, and CLASS bands, take the nearest sample in their own type.
  - The FFT cache is per operator.
- **Undersample:**
  - Coded, CLASS and BIT bands keep their type and coding.
  - All bands take the target geocoding.
  - A tile reads at most about 2048² source pixels.
  - TPGs are always resampled, also for CRS products.
  - Masks and vectors are copied.
  - Multi-size products are refused.
  - IMAGE_SIZE must not enlarge.
  - SRGR with near range on the right is handled in sub-sampling.
- **BandSelect:**
  - In the UI, an empty selection clears the parameter, and the band filter is applied on open.
  - A valid-pixel expression that cannot be resolved is dropped, with a warning.
  - Referenced bands get the geocoding when the scene is switched.
- **BandMerge:**
  - A selection brings the bands its expressions read.
  - Masks of other products are kept only when they read merged bands.
  - The reference's flag bands are kept only when selected or read.
  - Equal codings are shared.
  - Renames match the longest name first.
  - A failed band geocoding copy raises.
- **SetNoData:** the `sourceBands` description was updated, the help page was rewritten (value must fit every band, use `sourceBands`), and unsigned and scaled tests were added.
- **DataAnalysis:**
  - `Samples.read` per tile.
  - The tiles of a row run in parallel, merged in order.
  - Cancellation is checked per row of tiles.
  - ±Inf is excluded.
  - ENL is computed for intensity, amplitude or no unit.
  - Getters compute lazily.
  - Stats are reset in initialize.
  - `valid_pixels` is a long attribute.
  - The report file name is unique, recorded as `Statistics/report_file`.
- **TileWriter:**
  - Multi-size products are refused.
  - Long arithmetic is used, with at most 10000 pieces.
  - The overlap must be smaller than the image.
  - Only a product-format extension is stripped from the name.
  - Overwriting existing pieces logs a warning.
  - A failure names the pieces already written.
  - `formatName` is notNull.
  - UI: the format and the name (without extension) are restored from the graph, and an empty name is an error.
  - The help page was rewritten to match the code.
- **Help pages:** UnderSample, OverSample, BandSelect, BandMerge, SetNoDataValue and TileWriter were corrected, and the parameter tables regenerated (`gen_params --check` 0 problems, `check_javahelp` 0 errors).

### 5.3 Not done (round 2)

- **Batch Processing and TileWriter:** `BatchGraphDialog` (snap-desktop) sets target files only for nodes named Write, so each product's pieces replace the previous one's. This needs a snap-desktop change; it is documented on the help page.
- **Undersample, compact-pol i/q:** these are box-filtered separately, and amplitude is averaged as amplitude. Both are documented, not changed.
- **Undersample UI:** the thousands separator and an unknown filterSize are left as they are.
- **BandMerge:** a selection of `band::product` only works for products of that name. Documented.
- **BandSelect:** with several WV imagettes, the abstracted metadata is that of the last one. Documented.
- **BandSelect masks:** an empty `sourceMasks` list means no masks beyond the referenced ones (SNAP-3984, test `testEmptyMaskSelection`). This was kept deliberately and is documented.
- **DataAnalysis:** it still reads the source before the target is written, so upstream tiles are computed twice unless they are cached. This is inherent to statistics that must be complete first.

### 5.4 Tests (round 2)

`mvn -o test -pl sar-commons,sar-op-utilities,sar-op-utilities-ui`: BUILD SUCCESS.
- sar-commons 284 (3 skipped).
- sar-op-utilities 110 (1 skipped, testIMS):
  - BandSelect 27, BandMerge 17, DataAnalysis 8;
  - Oversample 21, SetNoData 8, TileWriter 11, Undersample 18.
- ui 3.
