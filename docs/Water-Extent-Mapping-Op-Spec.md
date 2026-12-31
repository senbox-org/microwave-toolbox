# Water Extent Mapping Operator (DSWx-style) — Spec

**Status:** implemented (`eu.esa.sar.fex.gpf.water.WaterExtentMappingOp`)
**Owner:** sar-op-feature-extraction
**Companion to:** existing `FloodDetectionOp` (this op is a more rigorous
alternative for the same problem, not a modification of it — see §1 for
why a new operator rather than extending the existing one).

## 1. Motivation

`FloodDetectionOp` (`eu.esa.sar.fex.gpf.flood`) currently does a fixed
amplitude/intensity threshold (-13 dB, or 0.05 linear) with optional
exclusion by a pre-existing `GlobCover`/`Terrain_Mask` band — no slope,
no drainage proximity, no region growing, no distinction between
permanent and flood water. This is a reasonable quick-look but is known
to both over-call (radar shadow, wind-roughened calm areas) and under-call
(flooded vegetation, which doesn't present the simple low-backscatter
signature of open water).

NASA/JPL's OPERA DSWx-S1 product addresses exactly this with a
multi-criteria fuzzy-logic scheme (adaptive backscatter threshold + slope +
height-above-nearest-drainage + reference water occurrence) followed by
region growing to recover the boundary between confident and ambiguous
water pixels. This spec defines `WaterExtentMappingOp`, a new, separate
operator implementing a *simplified, non-ML* version of that scheme,
suitable as the higher-rigor sibling to `FloodDetectionOp` rather than a
replacement (existing graphs referencing `Flood-Detection` keep working).

## 2. Algorithm

Following the OPERA DSWx-S1 ATBD (NASA/JPL, 2024) and the automated
region-growing flood-mapping approach of Twele et al. (2016).

### 2.1 Fuzzy membership functions

For a pixel with dual-pol backscatter `VV`, `VH` (dB), slope `S` (degrees,
from a DEM), and optionally height-above-nearest-drainage `H` (meters,
externally supplied — see §3), compute four membership scores in [0,1]
via a logistic (sigmoid) ramp:

```
mu(x; a, b) = 1 / (1 + exp((x - a) / b))                          (eq. 1)
```

`a` is the 50%-membership threshold, `b` controls ramp steepness (positive
`b` for "low x => high water likelihood" criteria).

```
mu_VV    = mu(VV, vvThreshold,    vvSteepness)     (low VV -> water)
mu_VH    = mu(VH, vhThreshold,    vhSteepness)     (low VH -> water)
mu_slope = mu(S,  slopeMax,       slopeSteepness)  (low slope -> water)
mu_hand  = mu(H,  handMax,        handSteepness)   (low HAND -> water), if H available
```

### 2.2 Fuzzy combination

```
FWS = mu_VV^wVV * mu_VH^wVH * mu_slope^wSlope * mu_hand^wHand      (eq. 2)
```

(weighted geometric mean / fuzzy-AND; weights normalized to sum to 1 over
whichever terms are active — `mu_hand` is dropped from the product,
weights renormalized, when no HAND band is supplied).

### 2.3 Seed thresholding and region growing

```
seed_mask = 1  where FWS >= fuzzyThreshold (default 0.5)
```

Region growing (`HysteresisRegionGrower`) expands from `seed_mask` into
8-connected neighbours with `FWS >= growThreshold` (default 0.3, must be
`< fuzzyThreshold`), iterating until no pixel is added or
`maxGrowIterations` (default 50) is reached. This recovers moderate-
confidence boundary pixels that a single fixed threshold would miss or that a pure
region-growing-from-everywhere approach would over-grow.

### 2.4 Classification

Three/four-class output, in priority order:

```
0 = no water          : not in grown mask
2 = permanent water   : in grown mask AND referenceWaterOccurrence >= permanentWaterMinPct
                         (referenceWaterOccurrence optional, e.g. JRC Global
                         Surface Water % band, externally supplied)
3 = flooded vegetation: not water AND VV >= floodedVegCoPolMinDb AND
                         (VV - VH) >= floodedVegDeltaDb AND slope <= slopeMax AND
                         HAND <= handMax (if supplied) AND connected to the grown
                         water mask through such pixels. The double bounce under a
                         flooded canopy raises VV much more than VH.
                         outputFloodedVegetation must be true.
1 = open/flood water  : in grown mask, everything else
```

## 3. Inputs

A single SNAP product with:

- Calibrated dual-pol backscatter bands in dB, `Unit.INTENSITY_DB` or
  `Unit.AMPLITUDE_DB` (operator converts internally if linear units are
  supplied). VV (or HH) is required; VH (or HV) is optional but strongly
  recommended — see §4 default-weight note.

Optional, each supplied as a pre-collocated band (via `Collocator`) on the
same grid — this operator does **not** compute any of them internally
(see §9):

- `slopeBandName` — degrees. If omitted, the operator computes slope
  on-the-fly from a DEM via the same `ElevationModel`/`DEMFactory` pattern
  `TerrainFlatteningOp` already uses (`demName` parameter), using a
  standard 3x3 Horn gradient.
- `handBandName` — Height Above Nearest Drainage, meters (e.g. from a
  MERIT Hydro HAND tile, resampled/collocated by the user upstream).
- `referenceWaterBandName` — permanent-water occurrence, percent 0-100
  (e.g. JRC Global Surface Water "occurrence" layer, Pekel et al. 2016),
  collocated.

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `vvThreshold` | double | -17.0 | dB, eq. 1 `a` for VV |
| `vvSteepness` | double | 2.0 | dB, eq. 1 `b` for VV |
| `vhThreshold` | double | -24.0 | dB, eq. 1 `a` for VH |
| `vhSteepness` | double | 2.0 | dB, eq. 1 `b` for VH |
| `slopeMax` | double | 5.0 | degrees, eq. 1 `a` for slope |
| `slopeSteepness` | double | 2.0 | degrees, eq. 1 `b` for slope |
| `handMax` | double | 15.0 | meters, eq. 1 `a` for HAND |
| `handSteepness` | double | 5.0 | meters, eq. 1 `b` for HAND |
| `wVV`, `wVH`, `wSlope`, `wHand` | double | 0.35, 0.35, 0.15, 0.15 | eq. 2 weights, renormalized if a term is absent |
| `fuzzyThreshold` | double | 0.5 | seed threshold |
| `growThreshold` | double | 0.3 | region-growing threshold, must be `< fuzzyThreshold` |
| `maxGrowIterations` | int | 50 | region-growing cap |
| `demName` | string | "SRTM 3Sec" | used only if `slopeBandName` not supplied |
| `demResamplingMethod` | string | bilinear | as `demName` |
| `slopeBandName` | string | null | optional pre-computed slope |
| `handBandName` | string | null | optional |
| `referenceWaterBandName` | string | null | optional |
| `permanentWaterMinPct` | double | 50.0 | threshold on `referenceWaterBandName` |
| `outputFloodedVegetation` | boolean | false | requires VH; adds class 3 |
| `floodedVegDeltaDb` | double | 8.0 | minimum VV - VH (dB), §2.4 |
| `floodedVegCoPolMinDb` | double | -10.0 | minimum VV (dB), §2.4 |
| `floodedVegMaxGap` | int | 3 | pixels allowed between water and flooded vegetation |

## 5. Outputs (target product bands)

- `fuzzy_water_score` (float, [0,1], `Unit.INDEX`) — eq. 2, pre-growing.
- `water_class` (byte, `Unit.CLASS`, {0,1,2,3}) — §2.4.
- `water_mask` (byte, {0,1}) — `water_class > 0`.
- `slope` (float, degrees) — diagnostic, when computed internally.

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/water/WaterExtentMappingOp.java`
  — main operator (`@OperatorMetadata` alias `"Water-Extent-Mapping"`,
  category `"Radar/SAR Applications/Land"`).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/water/FuzzyMembership.java`
  — eq. 1/2 helper, unit-testable in isolation.
- `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` — §2.3.
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/water/TestWaterExtentMappingOp.java`.
- Add `eu.esa.sar.fex.gpf.water.WaterExtentMappingOp$Spi` to the GPF SPI
  service file.

## 7. Test plan

1. **Unit: membership monotonicity** — `mu(x,a,b)` is monotonically
   decreasing in `x` for `b > 0`, equals 0.5 at `x = a`, and is bounded in
   (0,1).
2. **Unit: weight renormalization** — with `handBandName = null`, verify
   `wVV + wVH + wSlope` renormalize to 1.0 and `mu_hand` does not
   contribute.
3. **Unit: region growing** — synthetic checkerboard with a high-confidence
   seed blob and a ring of `growThreshold <= FWS < fuzzyThreshold` pixels
   around it; assert the ring is absorbed and pixels just outside
   (`FWS < growThreshold`) are not.
4. **Integration: synthetic flood scene** — flat terrain (slope=0), low
   VV/VH region (open water), a "flooded vegetation" sub-region next to it with
   bright VV and a high VV/VH ratio (double-bounce), and dry land elsewhere; assert classes 1-3
   are assigned correctly when `outputFloodedVegetation=true`.
5. **Integration: real flood event** — a Sentinel-1 pre/post pair over a
   documented flood (e.g. 2019 Cyclone Idai, Mozambique) compared against
   the published OPERA DSWx-S1 product or a JRC surface-water-change
   reference for the same scene: target IoU ≥ 0.75 for the open-water
   class.

## 8. Dependencies

- No new third-party libraries. DEM access reuses
  `org.esa.snap.dem.dataio.DEMFactory`/`ElevationModel` already used by
  `TerrainFlatteningOp`.

## 8a. Flooded vegetation is a separate rule

Flooded vegetation is brighter than open water in both polarizations, so the
fuzzy open-water score excludes it. An earlier version looked for it inside the
grown water mask with `VH - VV >= 3 dB`. That could not work: VH is normally
6-12 dB below VV, and double bounce increases the difference. The rule in §2.4
therefore works on pixels outside the water mask and requires a connection to
detected water, because dry bare soil can have the same VV/VH ratio. Flooded
vegetation without open water nearby is missed. The thresholds (8 dB ratio,
-10 dB VV) are starting values and have not been tuned on real data.

## 8b. Robustness fixes from an adversarial production-readiness review

A follow-up adversarial review (independent of the implementation pass)
found and these were then fixed:

1. **No-data handling was entirely absent.** A no-data (or otherwise
   invalid/masked) pixel in VV, VH, slope, HAND, or reference-water would
   flow straight through the dB conversion and fuzzy-membership math — a
   `0` linear VV sample (the standard SAR border/invalid-region fill
   value) floors to ≈-100dB, which reads as *maximal* water membership
   under the default threshold, silently painting scene borders as
   high-confidence water. Fixed: `doExecute` now builds a per-pixel
   validity mask via `RasterDataNode.isPixelValid()` across every band
   actually contributing to that pixel's score, and any invalid input
   voids the whole pixel to a new `CLASS_NO_DATA = -1` (distinct from
   `CLASS_NO_WATER = 0`), propagated to `water_mask` (-1) and
   `fuzzy_water_score`/`slope` (NaN, both already no-data-enabled bands).
2. **Resource leak on a failed `initialize()` after slope resolution.**
   `resolveSlopeBand()` can create a real `Compute-Slope-Aspect`
   sub-product (with its own DEM resources) via `GPF.createProduct`; if a
   *later* step in `initialize()` then throws (e.g. a bad `handBandName`),
   the SNAP framework does not call `dispose()` on a failed `initialize()`,
   so that sub-product was permanently orphaned. Fixed by disposing it
   explicitly in a catch block around the remaining initialization steps.
3. **NaN silently poisoned results instead of raising.** `FuzzyMembership.weightedGeometricMean`
   now rejects a NaN membership with `IllegalArgumentException` — callers
   (i.e. this operator) are expected to exclude invalid pixels *before*
   calling it (per fix 1), not rely on it to silently absorb them.
   `HysteresisRegionGrower.grow` now also rejects a NaN `seedThreshold`/
   `growThreshold` (a configuration error) explicitly, rather than relying
   on "all NaN comparisons are false" to silently produce an all-false
   mask. A NaN *score* at a given pixel (the no-data signal from fix 1)
   remains a legitimate, intentional "exclude this pixel" input — these
   are two different things rejecting different levels of the system.
4. **Parameter validation gaps**: `initialize()` now rejects a non-positive
   steepness (`vvSteepness`/`vhSteepness`/`slopeSteepness`/`handSteepness`
   — a steepness of 0 divides by zero in the sigmoid) and a negative fuzzy
   weight, both previously silently accepted.
5. **Test coverage gaps closed**: exact-threshold boundary behavior
   (`>=`, previously only exercised with values strictly off the
   threshold), true 8-connectivity isolated to a pure-diagonal hop
   (previously every fixture was also reachable 4-connected), and the
   whole-scene `doExecute`/`computeTileStack` split exercised across a
   real multi-tile product (previously every test product was smaller
   than one JAI tile, so `srcIdx` alignment at a non-origin tile offset
   was never actually tested).

## 8c. Changes from the 2026-12-29 branch review

1. Flooded vegetation was redefined, see §8a.
2. The scene is processed in tiles and only one state byte per pixel is kept. Region growing works on that map.
3. Pixels with NaN or infinite input are no-data even if the band declares no no-data value.
4. `AMPLITUDE_DB` is `10*log10(amplitude)`, so intensity in dB is twice the value. All five backscatter
   operators convert through the shared `Backscatter` class.
5. Flooded vegetation may be separated from water by `floodedVegMaxGap` pixels, because the backscatter passes through
   land-like values at the border. Its growth is not limited by `maxGrowIterations`.
6. Where the internal DEM has no height, as over the sea, the slope counts as 0. These pixels were no-data before.
7. `floodedVegDeltaDb` changed its meaning (VV - VH instead of VH - VV). Saved graphs that set it must be updated.
8. If several bands fit, sigma0 is preferred to gamma0, beta0 and uncalibrated bands; equal candidates (such as two
   dates) are an error. Interferogram bands are left out, and the cross-pol band must have the date of the co-pol band. This applies to all operators that select bands (`BandSelector`).
9. Pixels with zero or negative samples in all polarizations are no-data. A pixel without cross-pol signal is never
   flooded vegetation. Missing HAND values are left out of the score, and missing reference water is not permanent.
10. `water_class` and `water_mask` are -1 where there is no data.

## 9. Out of scope

- Computing HAND from scratch (flow accumulation / D8 or D-infinity
  routing over a DEM is a substantial separate algorithm — this op treats
  HAND strictly as an optional externally-supplied, pre-collocated input).
- Ingesting/ reprojecting the JRC Global Surface Water layer automatically
  (user collocates it upstream, e.g. via a reader + `Collocator` graph
  step).
- Layover/shadow-aware masking beyond what an optionally-supplied mask
  band provides (no new geometric masking logic in this op).
- Multi-temporal flood extent change products (single-pair classification
  only; change-over-time is a `ChangeDetectionOp` composition exercise).
- Tuning membership thresholds automatically per-scene (Otsu or similar
  adaptive thresholding is noted as a future enhancement, not v1 scope).

## 10. References

- OPERA DSWx-S1 Algorithm Theoretical Basis Document, NASA/JPL, 2024;
  reference implementation `opera-adt/DSWX-SAR` (Apache-2.0).
- Twele, A., Cao, W., Plank, S., & Martinis, S. (2016). *Sentinel-1-based
  flood mapping: a fully automated processing chain.* International
  Journal of Remote Sensing, 37(13), 2990-3004.
- Pekel, J.-F., Cottam, A., Gorelick, N., & Belward, A.S. (2016).
  *High-resolution mapping of global surface water and its long-term
  changes.* Nature, 540, 418-422 (JRC Global Surface Water).
- `SAR-Application-Operators-Gap-Analysis.md` §B.1 #1, #2.
