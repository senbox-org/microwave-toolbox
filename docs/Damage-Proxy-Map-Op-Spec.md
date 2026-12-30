# Damage Proxy Map Operator — Spec

**Status:** implemented (`eu.esa.sar.fex.gpf.disaster.DamageProxyMapOp`)
**Owner:** sar-op-feature-extraction
**Companion to:** existing `CoherenceOp`/`CreateStackOp`/`MultiMasterInSAROp` in `sar-op-insar` (cross-module input dependency — this op reads their output bands by naming convention, same decoupled pattern `SBASInversionOp` uses; no Java compile-time dependency on `sar-op-insar` is required) and, within `sar-op-feature-extraction`, sits alongside `FloodDetectionOp`/`OilSpillDetectionOp` as another disaster/application-facing operator.

## 1. Motivation

When an earthquake, explosion, or similar sudden event damages buildings in
an urban area, coherence between a pre-event and co-event SAR pair drops
sharply over collapsed/shifted structures, while amplitude often changes
too (rubble has different backscatter than intact buildings). This is the
basis of the ARIA (JPL/Caltech) Damage Proxy Map (DPM) product, used
operationally for rapid disaster response (Haiti 2021, Beirut 2020, Gorkha
2015, etc.).

`sar-op-insar` already computes everything a DPM needs as an intermediate
product (`CoherenceOp`, calibrated amplitude via `CalibrationOp` upstream)
but has no operator that turns a pre/co-event pair into a damage
classification. This spec defines `DamageProxyMapOp`, which takes a
pre-event coherence baseline plus one co-event interferometric pair and
emits a continuous damage score and a thresholded damage mask.

**Module placement (settled):** this op consumes InSAR coherence as input
but its output is a disaster-response *application product*, not a
time-series correction — see `SAR-Application-Operators-Gap-Analysis.md`
§B.5 #9 for the scoping rationale. It lives in `sar-op-feature-extraction`
next to `FloodDetectionOp`/`OilSpillDetectionOp`, under menu category
`Radar/SAR Applications/Urban`, rather than in `sar-op-insar` among the
correction/inversion operators. It depends on `sar-op-insar`'s
`CoherenceOp` only as an upstream *graph* step (band-naming convention),
not as a compile-time Java dependency.

## 2. Algorithm

Following Yun, Hudnut, Owen et al. (2015) and the coherence-based damage
detection literature (Washaya, Balz & Mohamadi, 2018).

### 2.1 Pre-event coherence baseline

Given `K ≥ 1` pre-event coherence bands (`coh_<swath>_<POL>_<d1>_<d2>` per
the `MultiMasterInSAROp` naming convention already used by
`SBASInversionOp`), compute the per-pixel pre-event baseline mean:

```
gamma_pre_mean = (1/K) * sum_k gamma_pre_k                      (eq. 1)
```

`K = 1` is allowed (single pre-event pair). The standard deviation was planned but is not implemented.

### 2.2 Coherence-loss term

For the single co-event coherence band `gamma_co`:

```
dC      = gamma_pre_mean - gamma_co                             (eq. 2)
dC_norm = clamp(dC / max(gamma_pre_mean, epsilonCoh), 0, 1)      (eq. 3)
```

`epsilonCoh` (default 0.1) prevents blow-up where `gamma_pre_mean` is
already near zero (permanently decorrelated areas, e.g. vegetation or
water — these should not register as "damaged").

### 2.3 Amplitude-change term

Given calibrated pre-event and co-event amplitude (or sigma0) bands `A_pre`,
`A_co` (already coregistered as part of the same stack that produced the
interferogram):

```
dB_amp = 20 * log10( max(A_co, epsilonAmp) / max(A_pre, epsilonAmp) )  (eq. 4)
R_amp  = clamp( |dB_amp| / ampNormDb, 0, 1 )                      (eq. 5)
```

`ampNormDb` (default 6 dB) is the amplitude-change magnitude mapped to a
normalized score of 1.0; `epsilonAmp` avoids log(0).

### 2.4 Combined score and confidence

```
DPM = wCoh * dC_norm + wAmp * R_amp                               (eq. 6)
```

with `wCoh + wAmp = 1` (defaults `wCoh = 0.7`, `wAmp = 0.3` — coherence
loss is the stronger, better-validated signal per the ARIA literature).

Confidence band (flags low-reliability pixels rather than silently scoring
them):

```
confidence = 0  if gamma_pre_mean < minPreCoherence (baseline itself was
                 already decorrelated — can't detect further loss)
           = 0  if layoverShadowMask indicates layover/shadow at this pixel
                 (optional input, see §3)
           = 1  otherwise
```

### 2.5 Thresholding

```
damage_mask = 1  if DPM >= damageThreshold (default 0.5) AND confidence == 1
            = 0  otherwise
```

Three-level classification is also exposed (`outputClassified = true`):
`0 = no damage` (`DPM < lowThreshold`, default 0.3), `1 = possible damage`
(`lowThreshold <= DPM < damageThreshold`), `2 = likely damage`
(`DPM >= damageThreshold`).

### 2.6 Optional urban masking

If an optional built-up/urban mask band is supplied (user-collocated,
e.g. from a land-cover product), pixels outside it are forced to
`confidence = 0` — DPM is only meaningful over built structures; natural
terrain coherence loss has many other causes (vegetation, snow, soil
moisture) already handled by `ClosurePhase`/`SBASInversionOp` QA, not by
this operator.

## 3. Inputs

A single SNAP product (built via `CreateStackOp` + `CoherenceOp` as
upstream graph steps) containing:

- One or more pre-event coherence bands, `Unit.COHERENCE`, naming
  `coh_<swath>_<POL>_<referenceDate>_<secondaryDate>` (reusing the
  `MultiMasterInSAROp`/`CoherenceOp` convention already documented in
  `SBAS-Inversion-Op-Spec.md` §3).
- Exactly one co-event coherence band, same naming/unit, with its reference
  date before the user-supplied `eventDate` and its secondary date on or after
  it. Pairs that start on or after the event are ignored.
- Pre-event and co-event calibrated amplitude or intensity bands
  (`Unit.AMPLITUDE`/`Unit.INTENSITY`, dB or linear — operator detects via
  `Unit.DB` suffix), coregistered to the same grid as the coherence bands.

Optional:
- `layoverShadowMaskBandName` — a binary mask band (e.g. from
  `SARSimTerrainCorrectionOp`'s layover/shadow output), collocated.
- `urbanMaskBandName` — a binary built-up-area mask band, collocated.
- `eventDate` ("YYYY-MM-DD") — used only to auto-select which bands count
  as "pre" vs. "co" event when more than 2 dates are present in the stack;
  if omitted, the operator requires exactly two pairs that end on
  different dates; the later one is the co-event pair.

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `eventDate` | string ("YYYY-MM-DD") | null | optional; see §3 |
| `coPolarization` | string | from the co-event coherence band | selects coherence and amplitude |
| `wCoh` | double | 0.7 | coherence-loss weight, `wAmp = 1 - wCoh` |
| `epsilonCoh` | double | 0.1 | floor on `gamma_pre_mean` in eq. 3 |
| `epsilonAmp` | double | 1e-4 | floor on amplitude in eq. 4/5 (linear units) |
| `ampNormDb` | double | 6.0 | dB change mapped to normalized score 1.0 |
| `minPreCoherence` | double | 0.3 | below this, pixel confidence forced to 0 |
| `damageThreshold` | double | 0.5 | binary mask / "likely damage" cutoff |
| `lowThreshold` | double | 0.3 | "possible damage" cutoff (3-class output) |
| `layoverShadowMaskBandName` | string | null | optional |
| `urbanMaskBandName` | string | null | optional |
| `outputClassified` | boolean | true | emit 3-class band (§2.5) |
| `outputConfidence` | boolean | true | emit confidence band (§2.4) |

## 5. Outputs (target product bands)

- `DPM_score` (float, [0,1], `Unit.INDEX`) — eq. 6.
- `DPM_mask` (byte, {-1 no data,0,1}) — eq. "damage_mask".
- `DPM_class` (byte, `Unit.CLASS`, {-1 no data,0,1,2}, when `outputClassified=true`).
- `DPM_confidence` (byte, {-1 no data,0,1}, when `outputConfidence=true`).
- `coherence_loss` (float, [0,1]) — `dC_norm`, diagnostic.
- `amplitude_change_db` (float) — `dB_amp`, diagnostic.

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/disaster/DamageProxyMapOp.java`
  — main operator (`@OperatorMetadata` alias `"Damage-Proxy-Map"`, category
  `"Radar/SAR Applications/Urban"`).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/disaster/CoherenceBaseline.java`
  — helper for eq. 1 (mean/std across K pre-event bands); re-implement the
  band-name date-token parsing rather than importing `sar-op-insar`'s
  `Network` class, to avoid a new cross-module compile dependency — the
  parsing logic is a handful of lines (see `Network`'s date-token regex
  for the convention to match).
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/TestDamageProxyMapOp.java`
  — unit + synthetic integration tests.
- Add `eu.esa.sar.fex.gpf.disaster.DamageProxyMapOp$Spi` to the GPF SPI
  service file.

Compute model: fully per-pixel, embarrassingly parallel; implement via
`computeTileStack` reading all input bands for one tile and writing all
output bands in one pass, same pattern as `SBASInversionOp`.

## 7. Test plan

1. **Unit: coherence-loss clamp** — synthetic `gamma_pre_mean` near zero
   confirms `dC_norm` is clamped to [0,1] without division blow-up.
2. **Unit: amplitude term** — synthetic 6 dB and 12 dB changes map to
   `R_amp = 1.0` and `2.0→clamped 1.0` respectively; 0 dB change maps to 0.
3. **Unit: confidence gating** — pixel with `gamma_pre_mean < minPreCoherence`
   is forced to `confidence = 0` regardless of `DPM` value; same for
   layover/shadow-flagged pixels.
4. **Integration: synthetic urban scene** — inject a rectangular
   "collapsed block" region with coherence dropped from 0.8→0.2 and
   amplitude +8 dB (rubble brighter than intact buildings); assert
   `DPM_class == 2` inside the region and `0` outside, with no false
   positives over an unperturbed "vegetation" region seeded at
   `gamma_pre_mean = 0.25` (below `minPreCoherence`).
5. **Integration: real disaster pair** — a published Sentinel-1 pre/co-event
   pair with an independently known damage footprint (e.g. 2023 Turkey-Syria
   earthquake, checked into `sar-test-stacks` if licensing permits), compare
   `DPM_mask` against the reference footprint: target F1 ≥ 0.6 (rapid-response
   products are evaluated on recall-leaning F1 in the literature, not pixel-
   perfect accuracy).

## 8. Dependencies

- No new third-party libraries — reuses existing band I/O, `ProductUtils`,
  and the date-token parsing already present in `Network`.

## 8a. Implementation notes (additions/clarifications beyond the table above)

1. **`coPolarization` parameter added** (string, default `""` = auto-detect
   from the co-event coherence band name). The spec's §4 table didn't
   enumerate one, but amplitude-band lookup needs it to disambiguate
   dual/quad-pol stacks — without it, `findAmplitudeBand` could match the
   wrong polarization's band when more than one is present on the same
   date.
2. **Which date is "pre-event amplitude" when K &gt; 1 pre-event baseline
   pairs exist**: the spec's eq. 1 averages coherence across all K baseline
   pairs, but amplitude is inherently single-date. The implementation uses
   the co-event pair's own *reference* date (the last pre-event acquisition,
   immediately before the event) rather than, say, averaging amplitude
   across all K pre-event dates — simpler, well-defined for any K, and the
   most physically meaningful single "before" snapshot. This wasn't pinned
   down in the original spec text; documented here and in the operator's
   class javadoc rather than left implicit in code.
3. **dB conversion generalized**: eq. 4 is written for linear amplitude
   (`20*log10` ratio). Since `20*log10(A) = 10*log10(A^2) = 10*log10(I)`,
   the implementation converts each of the pre/co amplitude-or-intensity
   bands to dB using its *own* unit-appropriate scale (10 for intensity, 20
   for amplitude, pass-through if already dB) and then differences them —
   giving the same physical backscatter-power-ratio dB regardless of which
   unit convention the two input bands happen to use, rather than assuming
   both are linear amplitude as eq. 4's literal notation does.
4. **Classification is not confidence-gated**: per a literal reading of
   §2.4/§2.5, `DPM_class` depends only on the DPM score thresholds;
   `confidence` only gates the binary `DPM_mask`. A pixel can be classified
   "likely damage" while `DPM_confidence=0` if its score happens to be high
   despite an unreliable baseline — this is intentional (matches the spec
   text as written) and confirmed by the test suite, not an oversight.

## 8b. Robustness fixes from an adversarial production-readiness review

1. **No-data handling was entirely absent.** An asymmetric no-data pattern
   between the pre-event and co-event coherence bands (realistic at scene
   edges, since each pair has its own per-pair decorrelation-estimation
   window) — e.g. a valid 0.8 pre-event baseline against a no-data (often
   `0`) co-event value — read as a full-scale coherence drop and surfaced
   as a false `DPM_class=2` ("likely damage"), not just a diagnostic
   artifact. Fixed: `computeTileStack` now checks `isPixelValid()` on
   every coherence/amplitude band contributing to a pixel before computing
   anything, and voids the whole pixel to a new `CLASS_NO_DATA = -1` /
   `DPM_mask=-1` / `DPM_confidence=-1` / NaN (score and diagnostic bands)
   on any invalid input, all now properly declared as each band's no-data
   value.
2. **Co-event auto-selection (no `eventDate`) had no structural
   validation.** "Pick the pair with the latest secondary date" is only
   unambiguous for the minimal 2-pair case; with 3+ coherence pairs
   (plausible if a user feeds a multi-temporal monitoring stack rather than
   a curated pair), auto-selection could silently guess wrong with no
   error. A stricter date-interval-nesting validation was tried and
   rejected — it falsely flagged the legitimate "star" network topology
   (several pairs sharing one reference date) that
   `TestCoherenceBaseline` already exercises, since that shape is
   geometrically indistinguishable from a genuinely ambiguous network using
   date intervals alone. Fixed instead with a simple, safe rule:
   `selectCoEvent` now requires an explicit `eventDate` whenever more than
   2 coherence pairs are present.
3. **Polarization auto-detection could silently pair the wrong
   polarization's amplitude band.** `OperatorUtils.getBandPolarization`
   returns `""` (not `null`) when a band name carries no polarization
   token and product metadata fallback is also empty; `findAmplitudeBand`
   previously treated an empty `pol` as "don't filter," silently matching
   the first date-matching band by iteration order — in a dual/quad-pol
   stack this could pair, say, a VH amplitude band with VV coherence.
   Fixed: with `pol` blank, more than one date-matching calibrated
   candidate is now rejected explicitly as ambiguous, directing the user
   to set `coPolarization`.
4. **Parameter validation gaps**: `initialize()` now rejects non-positive
   `epsilonCoh`, `epsilonAmp`, and `ampNormDb` (previously any of these
   being `<= 0` could silently produce a `0/0 = NaN` or distorted score).
5. **`DPM_class`'s band description now states explicitly** that it is
   NOT gated by `DPM_confidence` (point 7 above was previously only
   documented in this markdown file, not visible to a user reading band
   descriptions in SNAP Desktop's Product Explorer).
6. **Added info-level logging** of the resolved co-event/pre-event pairs,
   detected polarization, and resolved amplitude bands — previously there
   was no diagnostic trail for any of the silent-heuristic decisions above.
7. **Test coverage gaps closed**: a no-data co-event pixel, the >2-pairs
   rejection, and the ambiguous-polarization rejection (plus its
   resolution via an explicit `coPolarization`) are now all tested.

## 8c. Changes from the 2026-12-29 branch review

1. The co-event pair must span the event. Before, every pair that ended after the event counted, so a time series that continued after the event was rejected as ambiguous, and a pair entirely after the event could be selected.
2. `coPolarization` also selects the coherence bands.
3. Pixels with NaN input are no-data. They used to get the class "no damage".
4. `AMPLITUDE_DB` is `10*log10(amplitude)`, so intensity in dB is twice the value. All five backscatter
   operators convert through the shared `Backscatter` class.
5. The virtual `Intensity_ifg` bands of the interferogram operators are no longer taken for amplitude bands.
6. The baseline must have the polarization of the co-event pair, and without a date the two pairs must end on different
   dates. Invalid dates such as 2023-02-30 are rejected.
7. Both amplitude bands must be the same quantity (such as sigma0). Bands without a polarization in the name are
   accepted if there is no other choice to make.

## 9. Out of scope

- Automatic urban/built-up mask derivation (user supplies one, or omits it
  and accepts lower specificity over non-urban terrain).
- Building-footprint vectorization or polygon-level damage aggregation
  (raster score/mask only; vectorization is a downstream GIS step).
- Multi-pair temporal stacking / monitoring damage evolution over multiple
  co-event acquisitions (v1 is single pre-baseline vs. single co-event pair).
- Automatic event-date-driven product search/download (the op operates on
  a stack the user has already assembled).
- Polarimetric (multi-pol) fusion of the damage score (v1 is single-pol;
  parameterizing `wCoh`/`wAmp` per-polarization and combining is future work).

## 10. References

- Yun, S.-H., Hudnut, K., Owen, S. et al. (2015). *Rapid Damage Mapping
  for the 2015 Mw 7.8 Gorkha Earthquake Using Synthetic Aperture Radar
  Data from COSMO-SkyMed and ALOS-2 Satellites.* Seismological Research
  Letters, 86(6), 1549-1556.
- Washaya, P., Balz, T., & Mohamadi, B. (2018). *Coherence Change-Detection
  with Sentinel-1 for Natural and Anthropogenic Disaster Monitoring in
  Urban Areas.* Remote Sensing, 10(7), 1026.
- Jung, J., & Yun, S.-H. (2020). *Evaluation of Coherent and Incoherent
  Landslide Detection Methods Based on Synthetic Aperture Radar for Rapid
  Response: A Case Study for the 2018 Hokkaido Landslides.* Remote Sensing,
  12(2), 265.
- `SAR-Application-Operators-Gap-Analysis.md` §B.5 #9 (scoping rationale).
