# Burned Area Mapping Operator — Spec

**Status:** implemented, not validated on real scenes
**Owner:** sar-op-feature-extraction
**Companion to:** `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` — this
op reuses that class directly (cross-package import, not a reimplemented
copy) for its seeded region-growing step (§2.4); it is already a pure,
general-purpose whole-scene two-threshold BFS grower with no
water-specific coupling in its public API. Placed in
`sar-op-feature-extraction` alongside the other thematic/application
operators, in the `eu.esa.sar.fex.gpf.fire` package;
the menu category is `Radar/SAR Applications/Land`.

## 1. Motivation

microwave-toolbox has no burned-area / fire-damage mapping capability —
confirmed by a repo-wide case-insensitive search for "burn"/"fire", which
returns no matches outside this new spec and the gap-analysis doc that
flagged it (`SAR-Application-Operators-Gap-Analysis.md` §B.4 #8). The
closest existing operator, `ChangeDetectionOp`, is a generic single-pair
log-ratio/difference tool — a loose conceptual analogy, not a reusable
base class, since it has no multi-acquisition compositing, no
polarization-specific index selection, and no seeded region growing.

ESA runs active wildfire-monitoring programs and the broader SAR
literature has an established classical (non-ML) methodology for this —
unlike several other domains surveyed in the gap-analysis doc, this one
has no dominant deep-learning alternative crowding out the classical
approach, so this spec carries higher confidence than, e.g.,
`Sea-Ice-Classification-Op-Spec.md`'s self-assessed low confidence.

**Scope boundary**: like `Wet-Snow-Mapping-Op-Spec.md`, this is a
*change-detection* method comparing a pre-fire and a post-fire
acquisition of the same area. It requires the same imaging-geometry and
co-registration preconditions as that spec (§2), for the same reason —
not re-derived here, see §9.

## 2. Algorithm

Following the Radar Burn Difference (RBD) / logarithmic Radar Burn Ratio
(LogRBR) change-detection methodology (Verhegghen et al. 2016; Zinke et
al. 2021's open Mediterranean workflow), with an optional dual-pol
ΔRVI corroborating diagnostic.

**Precondition** (shared with `Wet-Snow-Mapping-Op-Spec.md` §2, not
re-verified by this operator): pre- and post-fire acquisitions must
share consistent imaging geometry and already be collocated onto the
same pixel grid.

### 2.1 Pre/post compositing

```
preCrossPol_linear(x,y)  = mean over valid bands in preCrossPolBandNames of linear(b,x,y)    (eq. 1)
postCrossPol_linear(x,y) = mean over valid bands in postCrossPolBandNames of linear(b,x,y)
preCrossPol_dB, postCrossPol_dB = 10*log10(the two means above)
```

Averaged in **linear** units for the same reason
`Wet-Snow-Mapping-Op-Spec.md` §2.1 averages in linear units (an unbiased
estimate of mean power; averaging logs first would be a biased geometric
mean). Cross-pol (VH/HV) is the primary channel — the literature
consistently reports it as more discriminating for burned-area detection
than co-pol (loss of forest/shrub canopy structure collapses volume
scattering, which cross-pol is most sensitive to); co-pol is optional,
used only for the ΔRVI diagnostic (§2.3).

### 2.2 Burn indices

```
RBD    = preCrossPol_linear - postCrossPol_linear      (eq. 2; positive = backscatter dropped after the fire)
LogRBR = preCrossPol_dB - postCrossPol_dB               (eq. 3; same sign convention, dB domain)
```

These are deliberately two different transforms of the same pre/post
pair, not two independent measurements — RBD operates in linear
(power) units, LogRBR in log (dB) units, and the nonlinear dB
compression makes them sensitive to different parts of the backscatter
distribution. `burnIndex` (§4) selects which one drives classification;
both are always emitted as diagnostic bands (§5).

### 2.3 ΔRVI (optional, dual-pol only)

```
RVI_pre  = 4 * preCrossPol_linear  / (preCoPol_linear  + preCrossPol_linear)     (eq. 4, Trivedi/Charbonneau dual-pol RVI)
RVI_post = 4 * postCrossPol_linear / (postCoPol_linear + postCrossPol_linear)
deltaRVI = RVI_pre - RVI_post      (positive = vegetation structure/volume-scattering loss)
```

Active only when both `preCoPolBandNames` and `postCoPolBandNames` are
supplied; otherwise this band is omitted with a logged warning, the same
graceful-degradation pattern `Sea-Ice-Classification-Op-Spec.md` uses for
its optional texture features. **Diagnostic output only in v1** — it
does not gate or refine the classification in §2.5, consistent with the
gap-analysis doc's "optionally guided by" framing being about the
hotspot-seeding in §2.4, not about ΔRVI driving the primary decision.
Promoting it to a gating input is flagged as plausible future work (§9).

### 2.4 Statistical threshold + seeded region growing

The literature's burn-index threshold is not a universal constant the
way `Wet-Snow-Mapping-Op-Spec.md`'s −3 dB is (that spec's threshold has
decades of cross-sensor operational validation behind one fixed number;
burned-area thresholds are consistently described in the literature as
scene-adaptive instead — this is exactly what the gap-analysis doc meant
by "self-adapting local threshold"). This spec implements that
adaptiveness as a standard k-sigma-above-background statistical
threshold, not a guessed fixed constant:

```
background = all valid pixels outside the hotspot mask (the whole valid scene, if no mask is supplied)
backgroundMean, backgroundStdDev = mean/stddev of burnScore over background                    (eq. 5)
seedThreshold = backgroundMean + kSigmaSeed * backgroundStdDev        (default kSigmaSeed = 3.0)
growThreshold = backgroundMean + kSigmaGrow * backgroundStdDev        (default kSigmaGrow = 1.5)
```

excluding hotspot pixels from the background statistics so the fire
signal itself doesn't inflate the mean/stddev it's being measured
against. `thresholdMode = "manual"` (§4) bypasses eq. 5 entirely and uses
user-supplied `seedThreshold`/`growThreshold` directly in the burn
index's native units, for a site a user has already calibrated.

Every pixel flagged by `hotspotMaskBandName` (if supplied) is a seed, so a thermal-anomaly hotspot (MODIS/VIIRS-derived, supplied by
the caller; this operator does not ingest thermal data itself) always
seeds a region regardless of its own SAR burn-index value there, and the
hysteresis step then grows outward from it using the local burn index.

### 2.5 Classification

```
if every pre- or every post-cross-pol band is invalid at this pixel:
    class = NO_DATA
else if HysteresisRegionGrower.grow(...) is true at this pixel:
    class = BURNED
else:
    class = NOT_BURNED
```

### 2.6 Confidence

```
confidence = clamp( (burnScore - growThreshold) / confidenceNorm, 0, 1 )      (eq. 6)
```

A normalized-distance-above-`growThreshold` heuristic, not a calibrated
probability — the same framing used throughout this batch. `confidenceNorm`
is in the burn index's own units (dB for LogRBR, linear intensity for
RBD) — noted explicitly as a scene-scale-dependent heuristic when
`burnIndex = "RBD"`, since linear-unit magnitudes vary with absolute
backscatter level across scenes in a way dB-domain thresholds don't,
analogous to the dimensional-awareness caveat
`Sea-Ice-Classification-Op-Spec.md` §8a documents for its own mixed-unit
confidence heuristic.

## 3. Inputs

A single SNAP product, already collocated (see §2's precondition), with:

- `preCrossPolBandNames` / `postCrossPolBandNames` — one or more
  collocated cross-pol (VH/HV) bands each, pre- and post-fire
  respectively (`Unit.INTENSITY`/`AMPLITUDE`/`INTENSITY_DB`/`AMPLITUDE_DB`).

Optional:
- `preCoPolBandNames` / `postCoPolBandNames` — co-pol (VV/HH), for ΔRVI
  (§2.3) only.
- `hotspotMaskBandName` — a precomputed thermal-anomaly hotspot mask
  (e.g. derived from MODIS/VIIRS active-fire products), §2.4.

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `preCrossPolBandNames` | string[] | required, no default | eq. 1 |
| `postCrossPolBandNames` | string[] | required, no default | eq. 1 |
| `preCoPolBandNames` | string[] | [] (none) | §2.3, optional |
| `postCoPolBandNames` | string[] | [] (none) | §2.3, optional |
| `hotspotMaskBandName` | string | "" (none) | §2.4 |
| `burnIndex` | string, valueSet `{"RBD","LogRBR"}` | `"RBD"` | §2.2; RBD-on-VH is the specific comparative result found in this spec's research pass — see §10 |
| `thresholdMode` | string, valueSet `{"autoKSigma","manual"}` | `"autoKSigma"` | eq. 5 |
| `kSigmaSeed` | double | 3.0 | eq. 5, autoKSigma mode only |
| `kSigmaGrow` | double | 1.5 | eq. 5; must be `< kSigmaSeed` |
| `seedThreshold` | double | — | manual mode only, required then |
| `growThreshold` | double | — | manual mode only, required then; must be `< seedThreshold` |
| `maxGrowIterations` | int | 50 | passed through to `HysteresisRegionGrower.grow()` |
| `confidenceNorm` | double | null: `seedThreshold - growThreshold` | eq. 6 |
| `outputConfidence` | boolean | true | |

## 5. Outputs (target product bands)

- `burned_class` (byte, `Unit.CLASS`, values `-1 = NO_DATA`,
  `0 = NOT_BURNED`, `1 = BURNED`).
- `rbd` (float, diagnostic, always emitted): eq. 2, linear units, NaN at
  `NO_DATA` pixels.
- `log_rbr` (float, dB, diagnostic, always emitted): eq. 3, NaN at
  `NO_DATA` pixels.
- `delta_rvi` (float, diagnostic, only when both co-pol band lists are
  supplied): eq. 4, NaN at `NO_DATA` pixels.
- `burned_confidence` (float, [0,1], when `outputConfidence=true`): eq. 6.

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/fire/BurnedAreaMappingOp.java`
  — main operator (`@OperatorMetadata` alias `"Burned-Area-Mapping"`,
  category `"Radar/SAR Applications/Land"`). Two-phase `doExecute`
  (precompute the whole-scene burn-index/threshold/grown-mask arrays,
  then a plain `computeTileStack` copy-out) — the same split
  `BathymetryRetrievalOp`/`WaterExtentMappingOp` already use, since
  region growing and background statistics both need the whole scene
  before any per-pixel output can be finalized.
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/fire/BurnIndices.java`
  — §2.1-2.3 as a pure, GPF-free, independently unit-testable function
  (inputs: arrays/scalars; output: RBD/LogRBR/ΔRVI).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/fire/BurnThresholdEstimator.java`
  — §2.4's eq. 5 background-statistics-to-threshold computation, pure
  and independently testable.
- Reuses `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` directly
  (cross-package import) — no new region-growing code.
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/fire/Test{BurnIndices,BurnThresholdEstimator,BurnedAreaMappingOp}.java`.
- Add `eu.esa.sar.fex.gpf.fire.BurnedAreaMappingOp$Spi` to
  `sar-op-feature-extraction/src/main/resources/META-INF/services/org.esa.snap.core.gpf.OperatorSpi`.

## 7. Test plan

1. **Unit: pre/post compositing** — linear-not-dB averaging (same style
   of test as `Wet-Snow-Mapping-Op-Spec.md` §7 item 1); invalid bands
   excluded from the mean, not zero-filled.
2. **Unit: burn indices** — `BurnIndices` returns the expected RBD/LogRBR
   sign (positive for a synthetic backscatter drop) and magnitude for
   hand-computed pre/post pairs; ΔRVI matches the Trivedi/Charbonneau
   formula exactly for a hand-computed dual-pol case and is reported as
   unavailable when either co-pol list is empty.
3. **Unit: threshold estimation** — `BurnThresholdEstimator` computes
   `backgroundMean`/`backgroundStdDev` excluding hotspot-flagged pixels
   from a synthetic background+hotspot mixture, and derives
   `seedThreshold > growThreshold` per eq. 5; a non-positive `kSigmaSeed`/
   `kSigmaGrow` or `kSigmaGrow >= kSigmaSeed` is rejected at
   `initialize()`.
4. **Unit: hotspot-forced seeding** — a pixel below `seedThreshold` on
   its own burn-index value but flagged by `hotspotMaskBandName` is
   still a seed (clamped up before `HysteresisRegionGrower.grow()` is
   called), and the resulting grown region still only expands through
   neighbours at or above `growThreshold`, exactly as that class's
   existing contract specifies.
5. **Integration: synthetic scene** — a synthetic pre/post pair with a
   burned patch (cross-pol backscatter dropped well past `seedThreshold`)
   and an unburned background with realistic speckle variance; assert
   correct `burned_class` in each zone core, and that a sub-threshold
   "smouldering edge" patch is still captured end-to-end when a
   `hotspotMaskBandName` seed is placed inside it but not otherwise.
6. **Integration: real fire event vs. an independent reference** — a
   Sentinel-1 pre/post pair over a documented wildfire with an
   independently known burn perimeter (e.g. a national fire-service
   perimeter or MODIS/VIIRS burned-area product for the same event);
   target **F1 ≥ 0.70** (consistent with the classical-method range
   reported in the literature, 0.75-0.88 F1 / 81-94% overall accuracy
   for optimized non-ML SAR settings — stated explicitly as a non-ML
   bar, not benchmarked against the SVM/CNN literature, the same framing
   `Sea-Ice-Classification-Op-Spec.md` uses). Needs external data; not
   run in the unit test suite.

## 8. Dependencies

- No new third-party libraries.
- Reuses `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` (§2.4) — an
  intra-module dependency on another thematic operator's helper class,
  not a new external one.

## 8a. Robustness fixes from an adversarial production-readiness review

A follow-up adversarial review (independent of the implementation pass)
found and these were then fixed. One real bug was also found and fixed
by the implementer's own tests, before the adversarial review ran — see
item 1.

1. **Float/double precision mismatch defeated hotspot-forced seeding.**
   `HysteresisRegionGrower.grow()` takes a `float[]` but compares each
   element (widened to `double`) against a `double` threshold. Clamping
   a hotspot pixel's score up to the raw `double` seed threshold and
   then narrowing to `float` could round *down* just below that same
   double value once re-widened — silently defeating the forced seed.
   Fixed: the threshold is rounded to `float` once and that exact value
   used on both sides of the comparison (the clamp target and the
   threshold passed to `grow()`), guaranteeing bit-for-bit equality.
   Caught by `testHotspotForcesSeedingBelowSelfSeedThreshold` failing
   during implementation, before any review ran.
2. **`burned_confidence` was near-worthless under the operator's own
   defaults.** eq. 6's `confidenceNorm` had one fixed default (3.0)
   regardless of `burnIndex`, but `RBD` (the *default* burn index)
   produces linear-intensity-scale values (~1e-4-1e-2), while 3.0 is
   sized for `LogRBR`'s dB scale. Hand-computed against the synthetic
   test scene: the single most unambiguously burned pixel reported
   ~0.17% confidence despite being correctly classified `BURNED` — out
   of the box, the band read ≈0 almost everywhere, with zero test
   coverage to catch it. Fixed: `confidenceNorm` now defaults to
   `null`, auto-deriving `(Seed Threshold - Grow Threshold)` when unset
   — a value that is, by construction, always on the active burn
   index's own scale regardless of `burnIndex`/`thresholdMode` — rather
   than guessing a fixed number. An explicit override remains possible.
3. **`k-Sigma Grow`/`k-Sigma Seed` non-positivity was never validated**,
   contradicting this spec's own §7 item 3. `kSigmaSeed=0, kSigmaGrow=-1`
   was silently accepted, collapsing the seed threshold to the
   background mean and seeding roughly half a scene from noise alone.
   Fixed: `k-Sigma Grow` must now be `> 0` (combined with the existing
   `< k-Sigma Seed` check, this also forces `k-Sigma Seed > 0`).
4. **No diagnostic for autoKSigma's background-contamination
   self-weakening effect.** Without a hotspot mask, genuinely burned
   pixels still contribute to the background mean/stddev the thresholds
   are computed from (this matches §2.4's own text, not a code bug) —
   but quantified against the synthetic test scene, just 6.25% burned
   area inflated the seed threshold ~12x over the true (contamination-free)
   value, with zero warning to the user that omitting a hotspot mask
   degrades auto-thresholding as burned fraction grows. Fixed: a logged
   warning now fires whenever `thresholdMode=autoKSigma` runs without a
   Hotspot Mask Band.
5. **Minor consistency gaps closed**: an explicit guard now checks
   `growThresholdF < seedThresholdF` after independent float rounding
   (raising a clear `OperatorException` instead of letting
   `HysteresisRegionGrower` throw a confusing generic one, in the
   unreachable-by-default-but-possible case of two very closely-spaced
   manual/k-sigma thresholds colliding under rounding); the confidence
   formula now uses the same float-rounded grow threshold the
   classification itself uses, instead of a separately-rounded double;
   `computeDeltaRvi` no longer redundantly recomputes the cross-pol
   composites already computed earlier in `doExecute` for RBD/LogRBR
   (confirmed bit-for-bit identical before the dedupe, so this is a
   performance cleanup, not a correctness fix); manual-mode thresholds
   now get the same observed-burn-score-range diagnostic logging
   autoKSigma mode already had.
6. **Test coverage gaps closed**: a non-positive `k-Sigma Grow` rejection,
   and `burned_confidence` reporting a meaningfully high value for a
   clearly-burned pixel under the auto-scaled norm (guarding against a
   regression back to the near-zero default) are now both tested.

## 8c. Changes from the 2026-12-29 branch review

1. The scene is processed in tiles: one pass for the statistics, one for the pixel states. One state byte per pixel is kept. The seed state replaces the float clamping of §8a item 1.
2. Bands that are not amplitude or intensity are rejected.
3. `AMPLITUDE_DB` is `10*log10(amplitude)`, so intensity in dB is twice the value. All five backscatter
   operators convert through the shared `Backscatter` class.
4. LogRBR is no-data where an average is zero or negative. A floor of 1e-10 gave ratios of up to 80 dB there, which
   made the automatic thresholds useless.
5. In autoKSigma mode the source is read twice before the output is computed, once for the statistics and once for the
   states.
6. The bands before and after the fire must have the same polarization, and no band may be listed twice.
7. The whole-scene arrays described in §6 were replaced by the state map of item 1.

## 9. Out of scope

- Snow-covered-area-style change-detection preconditions (consistent
  imaging geometry, co-registration) — the user's responsibility, same
  as `Wet-Snow-Mapping-Op-Spec.md` §9.
- **DPSVI** (the other vegetation index named alongside ΔRVI in
  `SAR-Application-Operators-Gap-Analysis.md` §B.4 #8): deferred. This
  research pass could not independently verify Periasamy (2018)'s exact
  published formula with confidence (secondary sources describe only
  one component, "the vertical dual depolarization index", not the
  complete equation) — shipping an unverified guessed formula would
  violate this spec's own standard of citing exact, checked math. ΔRVI
  alone already provides a dual-pol vegetation-change corroborating
  signal; DPSVI can be added later once its formula is confirmed against
  the original paper directly.
- MODIS/VIIRS active-fire data ingestion — the caller supplies
  `hotspotMaskBandName` as a precomputed band; this operator does not
  fetch or process thermal data itself.
- Burn *severity* grading (vs. binary burned/not-burned) — a distinct,
  harder product the literature treats separately; v1 is binary +
  continuous diagnostic bands (§5) a user can threshold further
  themselves.
- Promoting ΔRVI from a diagnostic to a classification-gating input
  (§2.3) — flagged as plausible future work, not v1 scope.
- Multi-temporal (3+ epoch) burn progression tracking — this is a single
  pre/post pair comparison, not a time series.

## 10. References

- Verhegghen, A., Eva, H., Ceccherini, G., Achard, F., Gond, V., Gourlet-Fleury,
  S., & Cerutti, P. O. (2016). *The Potential of Sentinel Satellites for
  Burnt Area Mapping and Monitoring in the Congo Basin Forests.* Remote
  Sensing, 8(12), 986. doi:10.3390/rs8120986
- Zinke, R., et al. (2021). Open Mediterranean-ecosystem SAR burned-area
  workflow. *GIScience & Remote Sensing.* (Incomplete: title and DOI not verified, not cited in the help.)
- Trivedi, M. K., & Charbonneau, F. (dual-pol Radar Vegetation Index,
  `RVI = 4*VH/(VV+VH)`) — eq. 4's source formula, cross-checked against
  multiple independent secondary sources during this research pass.
- A single-cross-pol log-ratio Sentinel-1 burned-area study reporting
  88.8% overall accuracy / 0.76 Kappa (outperforming a Sentinel-2 RBR
  comparison at 81.8%/0.64 in that same study), and a separate study
  reporting F1 0.75-0.88 / 81-94% OA for optimized non-ML SAR settings —
  both informing §7 item 6's validation target. RBD outperforming other
  radar burn/vegetation indices specifically on VH, per a direct
  comparative study — the basis for `burnIndex`'s default (§4).
- `SAR-Application-Operators-Gap-Analysis.md` §B.4 #8 (original
  candidate entry).
- `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` and
  `Water-Extent-Mapping-Op-Spec.md` §2.3 — the reused region-growing
  primitive (§2.4).
