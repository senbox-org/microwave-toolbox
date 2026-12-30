# Wet Snow Mapping Operator — Spec

**Status:** implemented, not validated on real scenes
**Owner:** sar-op-feature-extraction
**Companion to:** none existing — menu category
`Radar/SAR Applications/Land`. Placed in
`sar-op-feature-extraction` alongside the other thematic/application
operators (`WaterExtentMappingOp`, `SeaIceClassificationOp`,
`DamageProxyMapOp`, `BathymetryRetrievalOp`), not in `sar-op-insar`,
since it is a classification/change-detection product, not an
interferometric operator.

## 1. Motivation

microwave-toolbox has **zero** snow-related capability today — confirmed
by a repo-wide case-insensitive search for "snow" across `docs/` and the
source tree, which turns up nothing except a single *polarimetric*
decomposition-based candidate already flagged in
`Polarimetric-Operators-Gap-Analysis.md` §B.8 #36 (Cloude H/α + extinction
SWE retrieval — a distinct, higher-effort deliverable requiring
quad/compact-pol T3/C3 matrix generation, not revisited here).

This is also a confirmed, user-requested gap, not a hypothetical one: the
ESA SNAP STEP forum thread "Wet and dry snow"
(`forum.step.esa.int/t/wet-and-dry-snow/21284`) has a SNAP team member
stating directly: *"SNAP does not have such an algorithm where you can
automatically extract wet and dry snow. It is not an easy task."* — with
no workaround offered beyond manual band math. It isn't, in fact, a hard
task for the *wet-snow-specific* case this spec targets: the classical
change-detection method below is simple, decades-old, and still
operationally deployed today as the EEA's Copernicus Land HR-SI
Sentinel-1 "SAR Wet Snow" (SWS) product.

**Important scope boundary, stated up front so it isn't mistaken for a
limitation discovered later**: this operator detects **wet snow
specifically**, not snow-covered-area / snow extent in general. The
physical basis of the method (§2) is that dry snow is nearly transparent
to C-band radar — indistinguishable in backscatter from bare, snow-free
ground — while *wet* snow's liquid water strongly absorbs the signal,
producing a measurable backscatter drop. A pixel classified
`NOT_WET_SNOW` by this operator may be bare ground, dry snow, or
anything else the method cannot distinguish; it is not a snow/no-snow
map. This is the method's own well-documented nature in the literature
(Nagler & Rott 2000 and all its operational descendants), not an
implementation shortcoming.

This spec is, candidly, the lowest-effort item surveyed in
`SAR-Application-Operators-Gap-Analysis.md` (§B.2 #10, added 2026-10-05):
no FFT/iterative-solve pipeline (unlike CWAVE Hs or SAR-Bathymetry), no
multi-pair coherence bookkeeping (unlike Damage-Proxy-Map) — a reference
composite, a dB ratio, and a threshold.

## 2. Algorithm

Following Nagler & Rott (2000), the method behind the operational
Copernicus Land HR-SI SAR Wet Snow product; see also Koskinen et al. and
Malnes et al. for regional threshold variants.

**Precondition, not automatically verified by this operator (see §9)**:
the current scene and every reference acquisition must share the same
imaging geometry (same relative orbit / sub-swath / incidence angle per
pixel, standard repeat-pass practice) and must already be co-registered
onto the same pixel grid (e.g. via a prior SNAP `Collocation` or stack
step). A geometry mismatch would be read by this operator as a
backscatter change and misattributed to snow wetness — a real limitation
of the method itself, not something this spec's algorithm can detect or
correct.

### 2.1 Reference composite

```
referenceComposite_linear(x,y) = mean over valid reference bands b of linear(b, x, y)      (eq. 1)
referenceComposite_dB(x,y)     = 10 * log10( referenceComposite_linear(x,y) )
```

Averaged in **linear** intensity, not dB: the literature's own
methodology averages multiple snow-free/dry-snow acquisitions for
speckle reduction, and an arithmetic mean of linear power is the
standard, unbiased way to do that (averaging in dB first would compute a
geometric mean of the underlying power, systematically biased low by
Jensen's inequality for the concave `log` — a subtle, real bug if gotten
backwards, not a style choice). At least one reference band must be
valid at a pixel for a composite value to exist there; invalid reference
bands are excluded from the mean, not included as corrupting zeros.

A single reference acquisition is accepted (the mean of one value), just
with correspondingly higher residual speckle noise in the reference —
the literature explicitly recommends multiple acquisitions when
available, but v1 does not enforce a minimum count beyond 1.

### 2.2 Change-detection ratio

```
delta_dB(x,y) = sourceBand_dB(x,y) - referenceComposite_dB(x,y)      (eq. 2)
```

Negative `delta_dB` means the current scene's backscatter is lower than
the reference — the signature of wet-snow absorption.

### 2.3 Classification

Applied per pixel:

```
if source or every reference sample is invalid at this pixel:
    class = NO_DATA

else if unreliableMaskBandName is supplied and set at this pixel:
    class = UNRELIABLE

else if delta_dB <= wetSnowThresholdDb:
    class = WET_SNOW

else:
    class = NOT_WET_SNOW
```

`wetSnowThresholdDb` defaults to **−3.0 dB**, the Radarsat/ERS-validated
value from Nagler & Rott (2000); some sites in the literature use −2 dB,
so it is exposed as a parameter, not a fixed constant (§4).
`unreliableMaskBandName` is a generic optional input — the caller
supplies whatever mask is appropriate for their scene (forest canopy,
layover/shadow, a known non-terrestrial area, etc.); this operator does
not compute any such mask itself, the same deferral-to-upstream pattern
`Water-Extent-Mapping-Op-Spec.md` uses for slope/HAND.

### 2.4 Confidence

```
confidence = clamp( |delta_dB - wetSnowThresholdDb| / confidenceNormDb, 0, 1 )      (eq. 3)
```

A simple normalized-distance-from-threshold heuristic — not a calibrated
probability, documented as such in the output band description, the same
framing `Sea-Ice-Classification-Op-Spec.md` §2.5 and
`Damage-Proxy-Map-Op-Spec.md` use for their own confidence bands.

## 3. Inputs

A single SNAP product, already collocated (see §2's precondition), with:

- `sourceBandName` — the current scene's co-pol backscatter band
  (`Unit.INTENSITY`/`AMPLITUDE`/`INTENSITY_DB`/`AMPLITUDE_DB`). VV or HH;
  co-pol is strongly preferred over cross-pol per the literature (wet
  snow, like dry snow, does not depolarize the signal much, so VH/HV
  carries little discriminating signal for this specific method — unlike,
  e.g., `Sea-Ice-Classification-Op-Spec.md`'s dual-pol approach).
- `referenceBandNames` — one or more collocated co-pol bands of the same
  area acquired snow-free or during a confirmed dry-snow period, same
  unit family as `sourceBandName`.

Optional:
- `unreliableMaskBandName` — see §2.3.

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `sourceBandName` | string | auto-detect VV, else HH | current scene |
| `referenceBandNames` | string[] | required, no default | eq. 1 |
| `unreliableMaskBandName` | string | "" (none) | §2.3 |
| `wetSnowThresholdDb` | double | -3.0 | eq. 2 threshold; must be negative |
| `confidenceNormDb` | double | 3.0 | eq. 3 |
| `outputDeltaBand` | boolean | true | diagnostic `delta_db` band |
| `outputConfidence` | boolean | true | |

## 5. Outputs (target product bands)

- `wet_snow_class` (byte, `Unit.CLASS`, values `-1 = NO_DATA`,
  `0 = NOT_WET_SNOW`, `1 = WET_SNOW`, `2 = UNRELIABLE`).
- `delta_db` (float, dB, diagnostic, when `outputDeltaBand=true`): eq. 2's
  raw signal, NaN at `NO_DATA` pixels.
- `wet_snow_confidence` (float, [0,1], when `outputConfidence=true`): eq.
  3, NaN at `NO_DATA` pixels.

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/snow/WetSnowMappingOp.java`
  — main operator (`@OperatorMetadata` alias `"Wet-Snow-Mapping"`,
  category `"Radar/SAR Applications/Land"`).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/snow/WetSnowDetector.java`
  — §2.1-2.4 as a pure, GPF-free, independently unit-testable function
  (inputs: scalars/arrays; output: class + delta + confidence), the same
  split `IceClassificationRules`/`DamageScore` use in their respective
  operators.
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/snow/TestWetSnowDetector.java`
  and `.../snow/TestWetSnowMappingOp.java`.
- Add `eu.esa.sar.fex.gpf.snow.WetSnowMappingOp$Spi` to
  `sar-op-feature-extraction/src/main/resources/META-INF/services/org.esa.snap.core.gpf.OperatorSpi`.

## 7. Test plan

1. **Unit: reference compositing** — averaging is done in linear units,
   not dB (verify against a hand-computed case where the two differ,
   e.g. two reference samples of very different magnitude — a naive
   dB-space average would be measurably, not just numerically-noise,
   different from the correct linear-space average); a reference band
   invalid at a pixel is excluded from that pixel's mean, not treated as
   zero; a pixel invalid in every reference band produces no composite
   value (propagates to `NO_DATA`, not a divide-by-zero or NaN leak).
2. **Unit: classification cascade** — `WetSnowDetector` returns the
   expected class for synthetic `delta_dB` values placed deliberately on
   each side of `wetSnowThresholdDb`, including the exact boundary value;
   `NO_DATA` and `UNRELIABLE` take precedence over the threshold test in
   the order §2.3 specifies.
3. **Unit: confidence** — eq. 3's clamping and symmetry (equal confidence
   magnitude for `delta_dB` equidistant from the threshold on either
   side); a non-positive `confidenceNormDb` is rejected at `initialize()`
   (would divide by zero/produce NaN).
4. **Integration: synthetic scene** — three synthetic zones (bare
   ground/dry snow with `delta_dB ≈ 0`, wet snow with `delta_dB ≈ -6`,
   and a zone under a supplied `unreliableMaskBandName`) built from a
   synthetic current scene plus 3 synthetic reference acquisitions with
   independent speckle realizations; assert correct class assignment in
   each zone core, and that the reference compositing measurably reduces
   zone-core classification noise vs. using a single reference
   acquisition alone.
5. **Integration: real scene vs. an independent wet-snow reference** — a
   Sentinel-1 same-track repeat-pass pair (or more) over an alpine site
   with wet-snow conditions, compared against an independent reference
   (the Copernicus Land HR-SI SAR Wet Snow product for the same scene, or
   a cloud-free optical snow-line observation for the same date): target
   area agreement within **10%**, matching the Copernicus HR-SI SWS
   product's own published validation figure (`land.copernicus.eu`
   HR-SI SWS Quality Assessment Report: SAR-vs-optical snow-covered-area
   differences did not exceed 10% on average). Needs external data; not
   run in the unit test suite (same deferral as every other operator in
   this batch's real-data validation item — see `docs/validation/`).

## 8. Dependencies

- No new third-party libraries — this is arithmetic on already-calibrated
  backscatter bands, the same dependency profile as `ChangeDetectionOp`.
- No hard upstream operator dependency. Recommended upstream graph:
  `Calibration -> Collocation (current + reference scenes) -> Wet-Snow-Mapping`.

## 8a. Robustness fixes from an adversarial production-readiness review

A follow-up adversarial review (independent of the implementation pass)
found and these were then fixed:

1. **Ambiguous auto-detected Source Band could silently resolve to a
   Reference Band.** This operator's own core use case (§3) is a single
   collocated multi-date stack where the current scene AND every
   reference acquisition share the same polarization — so the original
   auto-detection (first calibrated VV/HH band found, same pattern
   `WaterExtentMappingOp`/`BathymetryRetrievalOp` use) had no way to
   distinguish "the current scene" from "a reference acquisition" among
   several equally-valid VV candidates. A silent wrong pick (source ==
   reference) would produce a uniform ~0 dB delta and silently fail to
   detect wet snow scene-wide with no error raised. Fixed:
   `initialize()` now resolves Reference Bands first and excludes them
   from Source Band candidacy; a genuine remaining ambiguity (two
   non-reference VV/HH bands) is now rejected explicitly, directing the
   user to set Source Band.
2. **No rejection of a Source Band also listed as a Reference Band, or a
   duplicated Reference Bands entry.** Both are now explicit
   `initialize()` errors rather than silent (self-reference producing a
   uniform non-detection, as above; a duplicate silently double-weighting
   that acquisition in eq. 1's mean).
3. **A raw NaN sample could bypass `isPixelValid()` and reach a
   confidently-wrong classification.** `isPixelValid()` only honours a
   band's declared no-data value/valid-pixel expression — a raw NaN
   sample that configuration doesn't happen to flag would pass as
   "valid," then survive `Math.max(NaN, EPSILON_LINEAR)` (which Java
   defines as `NaN`, not the epsilon floor) all the way to
   `WetSnowDetector.classify`, where `NaN <= wetSnowThresholdDb` is
   `false` in Java — silently returning `NOT_WET_SNOW` instead of
   `NO_DATA`. Fixed: every raw sample (source and each reference band) is
   now explicitly checked for NaN in addition to `isPixelValid()`.
4. *(Fixed on 2026-12-29, see §8c.)* **Cross-cutting, not fixed here**: this operator's dB-unit
   generalization treats `AMPLITUDE_DB` as numerically equal to
   `INTENSITY_DB` (the convention this batch's other operators already
   share), but `ERSCalibrator` actually produces `AMPLITUDE_DB` at half
   that scale. This is a pre-existing, batch-wide assumption inherited
   from four already-shipped siblings, not something introduced here —
   see `docs/bugs-to-fix.md` #52 for the full finding and why a
   single-operator fix was deliberately not applied in isolation.
5. **Test coverage gaps closed**: the auto-detect exclusion (both the
   normal multi-reference case succeeding and a genuine ambiguity still
   being rejected), self-reference rejection, duplicate-reference
   rejection, and a raw-NaN-without-no-data-configured sample correctly
   producing `NO_DATA` are now all tested.

## 8c. Changes from the 2026-12-29 branch review

1. `AMPLITUDE_DB` is `10*log10(amplitude)`, so intensity in dB is twice the value. All five backscatter
   operators convert through the shared `Backscatter` class. This resolves the open point in the notes above.
2. Bands that are not amplitude or intensity are rejected.
3. Samples that are infinite, or zero or negative in linear scale, are no-data. A zero fill used to be wet snow.
4. Reference bands of another polarization than the source band are rejected.

## 9. Out of scope

- Snow-covered-area / snow extent (dry snow vs. bare ground) — see the
  scope boundary called out in §1; this is a fundamental limitation of
  the change-detection method itself, not a deferred feature.
- Automatic verification that the source and reference acquisitions
  share consistent imaging geometry (same track/beam/incidence angle) —
  the user's responsibility; a geometry mismatch will silently read as a
  backscatter change (see §2's precondition).
- Image co-registration/collocation of the source and reference
  acquisitions — assumed done upstream via SNAP's existing `Collocation`/
  stack-creation tooling, the same assumption
  `Damage-Proxy-Map-Op-Spec.md` makes for its coherence-pair inputs.
- Forest-canopy or layover/shadow masking — the operator accepts a
  generic pre-computed mask (`unreliableMaskBandName`) rather than
  computing one itself.
- Automatic snow-free/dry-snow reference-image selection from a larger
  time series (e.g. picking the N best reference dates from an archive)
  — the caller supplies `referenceBandNames` directly; this is the same
  scope boundary `SAR-Bathymetry-Op-Spec.md` draws around its own
  `deepWaterRegionBandName` (user-supplied, not auto-discovered from a
  stack).
- The PolSAR-decomposition-based SWE retrieval variant already flagged
  in `Polarimetric-Operators-Gap-Analysis.md` §B.8 #36 — a distinct,
  higher-effort deliverable, not a superset/subset of this spec.
- Dual-pol corroboration (using VH/HV as a secondary signal) — per §3,
  the literature consensus is that cross-pol carries little
  discriminating signal for wet-snow detection specifically, so this is
  deliberately a single-channel (co-pol) method, not a simplification
  that dropped a channel for expediency.

## 10. References

- Nagler, T., & Rott, H. (2000). *Retrieval of wet snow by means of
  multitemporal SAR data.* IEEE Transactions on Geoscience and Remote
  Sensing, 38(2), 754-765.
- Koskinen, J. T., Pulliainen, J. T., & Hallikainen, M. T. (1997). *The
  use of ERS-1 SAR data in snow melt monitoring.* IEEE TGRS, 35(3).
- Malnes, E., & Guneriussen, T. (2002). *Mapping of snow covered area
  with Radarsat in Norway.* IGARSS 2002.
- Copernicus Land Monitoring Service, High Resolution Snow & Ice
  Monitoring (HR-SI), SAR Wet Snow (SWS) product Quality Assessment
  Report (`land.copernicus.eu/en/technical-library/hrsi-snow-qar-s1-s2`)
  — the operational descendant of this method, and the source of §7 item
  5's validation target.
- `SAR-Application-Operators-Gap-Analysis.md` §B.2 #10 (added
  2026-10-05) and the ESA SNAP STEP forum thread
  `forum.step.esa.int/t/wet-and-dry-snow/21284`, confirming the gap.
