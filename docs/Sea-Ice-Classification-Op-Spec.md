# Sea Ice Classification Operator — Spec

**Status:** implemented (`eu.esa.sar.fex.gpf.ice.SeaIceClassificationOp`)
**Owner:** sar-op-feature-extraction
**Companion to:** `sar-op-insar`'s existing `OffsetTrackingOp` (filed
under `Radar/SAR Applications/Ice` — this op reuses that *menu category*
for discoverability even though it lives in a different module; SNAP's
GPF category grouping is independent of module/package) and the
snap-engine `GLCMOp` (`org.esa.snap.raster.gpf.texture`, alias `"GLCM"`),
which this op expects to have already run upstream for its texture-feature
inputs. Placed in `sar-op-feature-extraction` alongside the other
thematic/application operators (`FloodDetectionOp`, `OilSpillDetectionOp`,
the proposed `DamageProxyMapOp`) rather than in `sar-op-insar`, since it is
a classification product, not an interferometric or offset-tracking
operator.

## 1. Motivation

microwave-toolbox has no sea-ice *type* or open-water/ice discrimination
operator — confirmed by repo-wide search, the only ice-related operator is
`OffsetTrackingOp` (ice *motion*, not classification). This is a complete
capability gap vs. operational sea-ice services, which this spec addresses
with a deliberately classical (non-ML) rule-based classifier, consistent
with the ML-exclusion scoping used throughout
`SAR-Application-Operators-Gap-Analysis.md`.

**This is explicitly the lowest-confidence spec of the four written in
this batch.** The literature is clear that classical threshold methods
plateau around 3 coarse classes (open water / level ice / deformed ice)
with real, well-documented failure modes (low-wind open-water ambiguity,
regional/seasonal threshold drift) — the dominant modern literature for
finer-grained type discrimination (FYI vs. MYI, WMO ice stages) is
CNN/transformer-based and is out of scope per the ML-exclusion rule. This
spec encodes the known failure modes as explicit "ambiguous" output rather
than silently misclassifying, and exposes all thresholds as parameters
rather than presenting them as universal constants.

## 2. Algorithm

Following the classical dual-pol threshold approach pioneered by Kwok,
Rignot, Holt & Onstott (1992) and surveyed in Zakhvatkina, Smirnov &
Bychkova (2019).

### 2.1 Incidence-angle normalization

SAR backscatter is incidence-angle dependent; thresholds tuned at one
incidence angle don't transfer directly across a wide-swath scene. Given
a per-pixel local incidence angle band `theta` (a standard tie-point band
in most SNAP calibrated products):

```
sigma0_norm = sigma0_dB - n * 10*log10( cos(theta) / cos(theta_ref) )    (eq. 1)
```

**Corrected during implementation** (see §8a): an earlier draft of this
equation had the ratio inverted, which would have made the "corrected"
value *more* attenuated at `theta > theta_ref` instead of compensating for
backscatter's well-known falloff with increasing incidence angle. The
version above is the corrected one.

applied independently to HH and HV (or VV/VH) when
`incidenceAngleNormalization = true`. `n` (`normalizationExponent`,
default 1.0) and `theta_ref` (`referenceIncidenceAngle`, default 30°) are
exposed rather than fixed — the literature reports `n` in roughly the 1-2
range depending on ice type and is not a solved, universal constant.

### 2.2 Texture features (upstream dependency)

This op does not compute GLCM texture itself. It expects `GLCMOp` to have
already run upstream (standard SNAP graph composition) producing bands
named `<sourceBand>_Contrast`, `<sourceBand>_Homogeneity`, etc. (per
`GLCMOp`'s existing naming convention). `useTextureFeatures = true`
(default) looks for `<textureBandPrefix>_Contrast` (default prefix is the
HH or co-pol band name) and uses it in §2.3's deformed-ice rule; if not
found, the operator proceeds texture-free with a console warning rather
than failing.

### 2.3 Rule cascade

Applied per pixel, in order (first match wins), using (optionally
normalized) `HH`/`co-pol` and `HV`/`cross-pol` backscatter in dB and
(optionally) `Contrast`:

```
if HV <= hvOpenWaterMax AND HH <= hhOpenWaterMax
   AND (Contrast unavailable OR Contrast <= contrastOpenWaterMax):
      class = OPEN_WATER

else if HV >= hvDeformedMin
   OR (Contrast available AND Contrast >= contrastDeformedMin):
      class = DEFORMED_ICE

else:
      class = LEVEL_ICE
```

Defaults (dual-pol, co-/cross-pol generic — recalibrate per sensor/season,
see §4 and the caveat in §1): `hvOpenWaterMax = -24` dB,
`hhOpenWaterMax = -16` dB, `hvDeformedMin = -16` dB,
`contrastOpenWaterMax`/`contrastDeformedMin` are left as `null` (texture
rule inactive) until a user calibrates them for their scene, since
absolute GLCM contrast values are scene/quantization dependent.

### 2.4 Low-wind ambiguity flag

Open water at low wind speed can be nearly as smooth (low backscatter) as
level ice, a well-documented confound in the operational sea-ice
literature. If `windSpeedBandName` is supplied (e.g. collocated from
`WindFieldEstimationOp` output) and wind speed `< lowWindThreshold`
(default 3 m/s) at a pixel classified `OPEN_WATER` or `LEVEL_ICE`, the
pixel is instead emitted as `AMBIGUOUS_LOW_WIND` rather than silently kept
in its rule-based class.

### 2.5 Confidence band

```
confidence = normalized distance from the pixel's (HV, HH) to the nearest
             active threshold boundary, clamped to [0,1]
```

(simple min-distance-to-threshold heuristic, not a calibrated probability
— documented as such in the band description).

## 3. Inputs

A single SNAP product with:

- Calibrated dual-pol backscatter, `Unit.INTENSITY_DB` or
  `Unit.AMPLITUDE_DB` (HH+HV preferred per the operational sea-ice
  literature; VV+VH accepted with a logged caveat — Sentinel-1 IW's
  default VV+VH combination is known to be suboptimal for ice-type
  discrimination compared to HH+HV sensors like RCM/RADARSAT-2 ScanSAR).
- Local incidence angle band (optional but recommended;
  `incidenceAngleNormalization` auto-disables with a warning if absent).

Optional:
- GLCM texture bands from an upstream `GLCMOp` run (see §2.2).
- `windSpeedBandName` — collocated wind-speed band, m/s (see §2.4).

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `coPolBandName` | string | auto-detect HH, else VV | |
| `crossPolBandName` | string | auto-detect HV, else VH | |
| `incidenceAngleBandName` | string | auto-detect tie-point | |
| `incidenceAngleNormalization` | boolean | true | eq. 1 |
| `normalizationExponent` | double | 1.0 | `n` in eq. 1 |
| `referenceIncidenceAngle` | double | 30.0 | degrees, `theta_ref` |
| `hvOpenWaterMax` | double | -24.0 | dB |
| `hhOpenWaterMax` | double | -16.0 | dB |
| `hvDeformedMin` | double | -16.0 | dB |
| `useTextureFeatures` | boolean | true | §2.2 |
| `textureBandPrefix` | string | co-pol band name | locates `<prefix>_Contrast` etc. |
| `contrastOpenWaterMax` | Double | null | inactive until user-calibrated |
| `contrastDeformedMin` | Double | null | inactive until user-calibrated |
| `windSpeedBandName` | string | null | optional, §2.4 |
| `lowWindThreshold` | double | 3.0 | m/s |
| `confidenceNormDb` | double | 5.0 | §2.5 |
| `confidenceNormContrast` | double | see §8b | §2.5 |
| `outputConfidence` | boolean | true | §2.5 |

## 5. Outputs (target product bands)

- `ice_class` (byte, `Unit.CLASS`, values `-1 = NO_DATA`, `0 = OPEN_WATER`,
  `1 = LEVEL_ICE`, `2 = DEFORMED_ICE`, `3 = AMBIGUOUS_LOW_WIND`).
- `ice_class_confidence` (float, [0,1], when `outputConfidence=true`).
- `co_pol_normalized`, `cross_pol_normalized` (float, dB, diagnostic, when
  `incidenceAngleNormalization=true`).

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/ice/SeaIceClassificationOp.java`
  — main operator (`@OperatorMetadata` alias `"Sea-Ice-Classification"`,
  category `"Radar/SAR Applications/Ice"` — same menu category
  `OffsetTrackingOp` uses, different module).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/ice/IceClassificationRules.java`
  — §2.3/2.4 rule cascade as a pure, independently unit-testable function
  (inputs: scalars; output: class + confidence).
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/TestSeaIceClassificationOp.java`.
- Add `eu.esa.sar.fex.gpf.ice.SeaIceClassificationOp$Spi` to the GPF SPI
  service file.
- Reference graph: a new entry in `sar-op-feature-extraction-ui` chaining
  `Calibration -> GLCM -> Sea-Ice-Classification`, documented as the
  recommended usage pattern since GLCM is a required upstream step for
  full functionality (not enforced at the API level, since
  `useTextureFeatures=false` is a valid degraded mode).

## 7. Test plan

1. **Unit: incidence-angle normalization** — eq. 1 at `theta = theta_ref`
   is a no-op; verify sign/direction of the correction matches the known
   backscatter-vs-incidence-angle falloff.
2. **Unit: rule cascade** — `IceClassificationRules` returns the expected
   class for synthetic (HH, HV, Contrast) triples placed deliberately in
   each decision region, including boundary pixels exactly at a threshold.
3. **Unit: low-wind gating** — a pixel that would rule-classify as
   `OPEN_WATER` is reassigned to `AMBIGUOUS_LOW_WIND` when the collocated
   wind speed is below `lowWindThreshold`, and unaffected when above it or
   when `windSpeedBandName` is not supplied.
4. **Integration: synthetic scene** — three synthetic zones (calm open
   water, level first-year ice, ridged/deformed ice) with literature-typical
   HH/HV/texture statistics; assert correct class assignment in each zone
   core (not necessarily at zone boundaries).
5. **Integration: real scene vs. ice chart** — a Sentinel-1 EW HH+HV (or
   RCM ScanSAR) scene with a same-day Canadian Ice Service or National Ice
   Center chart, reduced to the operator's 3-class scheme for comparison;
   target overall agreement ≥ 70% (stated explicitly as a non-ML-method
   bar, not benchmarked against CNN-based literature results).

## 8. Dependencies

- No new third-party libraries.
- Hard upstream dependency (for full functionality, not strictly required
  at the API level): snap-engine's `GLCMOp` for texture features.

## 8a. Implementation notes (additions/corrections beyond the table above)

1. **Eq. 1 sign error, corrected** — see the note under §2.1 above. Caught
   by test-plan item 1 itself (`testIncidenceAngleNormalizationDirection`)
   failing against the originally-drafted formula, not by inspection; fixed
   rather than weakening the test to match broken math.
2. **`confidenceNormDb` parameter added** (default 5.0) — §2.5 describes the
   confidence heuristic only as "normalized distance... clamped to [0,1]"
   without specifying the dB scale that maps to 1.0; this parameter supplies
   it, analogous to `Damage-Proxy-Map-Op-Spec.md`'s `ampNormDb`. Contrast has its own
   normalizer since §8b.
3. **Input units generalized**: §3 names only `Unit.INTENSITY_DB`/
   `Unit.AMPLITUDE_DB` as accepted co-/cross-pol units. The implementation
   also accepts linear `Unit.INTENSITY`/`Unit.AMPLITUDE` and converts
   internally, the same generalization already applied in
   `WaterExtentMappingOp`/`DamageProxyMapOp`.
4. **VV/VH usage logs a warning, not an error** — per §3's caveat that
   Sentinel-1 IW's default VV/VH is suboptimal for ice-type discrimination;
   the operator still runs, it just tells the user why results may be
   weaker than with an HH/HV sensor.

## 8b. Robustness fixes from an adversarial production-readiness review

1. **No-data handling was entirely absent.** A raw `0` co-/cross-pol
   sample (the standard SAR no-data/border fill value) floors to exactly
   -100dB via `toDb()`, which sits below both default open-water
   thresholds (`hhOpenWaterMax=-16`, `hvOpenWaterMax=-24`) — confirmed by
   hand-tracing the actual math — and also far from every threshold,
   so the old confidence heuristic returned 1.0 (maximum confidence) for
   it too. A geocoded scene's padding ring would render as
   maximally-confident open water. Fixed: `computeTileStack` now checks
   `isPixelValid()` on co-pol, cross-pol, and (when normalization is
   active) the incidence-angle source before computing anything, voiding
   an invalid pixel to a new `CLASS_NO_DATA = -1` and NaN on the
   confidence/normalized-band outputs. Contrast and wind-speed, being
   optional *contributing* inputs rather than always-required ones,
   degrade per-pixel to "unavailable" on invalidity instead of voiding the
   whole classification (GLCM in particular commonly has invalid pixels at
   its own window's borders).
2. **Incidence-angle auto-detection missed the common terrain-corrected
   case.** `OperatorUtils.getIncidenceAngle` only checks the
   `"incident_angle"` tie-point grid; a geocoded/terrain-corrected product
   (an extremely common "ready to classify" input, produced by
   `RangeDopplerGeocodingOp`) instead carries incidence angle as a
   full-resolution Band named `"incidenceAngleFromEllipsoid"`,
   `"localIncidenceAngle"`, or `"projectedLocalIncidenceAngle"` — none of
   which the old auto-detection ever looked for, silently disabling
   normalization (a core part of the algorithm's stated purpose) for that
   input type with only a log-level warning. Fixed: auto-detection now
   falls back to those three band names, in that order, before giving up.
3. **Confidence heuristic's dimensional inconsistency was worse than
   this doc's own self-assessment admitted.** Mixing dB-unit backscatter
   distances and contrast-unit texture distances under one
   `confidenceNormDb` meant any texture-driven pixel whose contrast
   distance was even moderately large (tens-to-hundreds, typical for GLCM)
   saturated to confidence=1.0 regardless of how close it actually was to
   the threshold on that scene's real contrast scale — actively misleading
   (false certainty), not just "approximate," in exactly the
   texture-calibrated scenario §2.2's recommended
   `Calibration -> GLCM -> Sea-Ice-Classification` graph exists to enable.
   Fixed: added a separate `confidenceNormContrast` parameter (default
   20.0); `IceClassificationRules.confidence` now computes independent
   [0,1] sub-confidences for the dB-unit and contrast-unit distances and
   takes their minimum, rather than normalizing a mixed-unit raw distance
   by one scale.
4. **Dead-weight texture I/O when both contrast thresholds are null** (the
   documented default) — `classify()`/`confidence()` already short-circuit
   the texture sub-condition to "inactive" in that case, so a genuine
   upstream Contrast band was being fully read per-pixel for a value that
   provably could never affect any output. Fixed: `resolveTextureBand()`
   now skips resolving/reading the band entirely when both thresholds are
   null.
5. **Parameter validation gaps**: `initialize()` now rejects a
   non-positive `confidenceNormDb`/`confidenceNormContrast` (previously
   either being `<= 0` could produce `0/0 = NaN` in the confidence
   calculation) and a negative `lowWindThreshold`.
6. **Added info-level logging** of the resolved co-/cross-pol bands,
   incidence-angle source (and whether normalization ended up active),
   texture band, and wind-speed band.
7. **Test coverage gaps closed**: an exact-magnitude assertion for eq. 1
   (the prior direction-only check wouldn't have caught a scale error), a
   tied-threshold determinism case, a no-data pixel, the
   terrain-correction incidence-angle Band fallback, and the fixed
   confidence normalizer (both in isolation and as the binding term when
   it's lower than the dB sub-confidence) are now all tested.

## 8c. Changes from the 2026-12-29 branch review

1. Pixels with NaN backscatter or incidence angle are no-data. They used to be classified as level ice. A missing contrast or wind value only switches off the rule that uses it.
2. `AMPLITUDE_DB` is `10*log10(amplitude)`, so intensity in dB is twice the value. All five backscatter
   operators convert through the shared `Backscatter` class.
3. Pixels with an incidence angle outside [0, 90) degrees are no-data, and invalid thresholds are rejected.
4. The cross-pol band is the one that belongs to the co-pol band (same name except for the polarization).

## 9. Out of scope

- Fine-grained WMO ice-stage classification (nilas, grey ice, grey-white
  ice, first-year thin/medium/thick, multi-year — 10+ classes); this op
  targets the 3-class (+ ambiguous) scheme the non-ML literature
  consistently supports.
- FYI vs. MYI discrimination (requires multi-temporal statistics or ML
  per the literature; explicitly excluded).
- Ice concentration (fractional cover) retrieval — a distinct product from
  ice *type*, not covered here.
- Ice motion/drift (already covered by the existing `OffsetTrackingOp`).
- Automatic per-region/per-season threshold calibration (thresholds are
  static `@Parameter`s the user tunes; an auto-calibration mode against a
  reference ice chart is flagged as plausible future work, not v1 scope).

## 10. References

- Kwok, R., Rignot, E., Holt, B., & Onstott, R. (1992). *Identification of
  sea ice types in spaceborne SAR data.* Journal of Geophysical Research,
  97(C2), 2391-2402.
- Zakhvatkina, N., Smirnov, V., & Bychkova, I. (2019). *Satellite SAR
  Data-based Sea Ice Classification: An Overview.* Geosciences, 9(4), 152.
- `SAR-Application-Operators-Gap-Analysis.md` §B.2 #4 (including the
  explicit low-confidence flag carried over from that survey).
