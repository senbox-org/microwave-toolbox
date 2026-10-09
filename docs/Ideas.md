# Operator Ideas Backlog — microwave-toolbox

Date: 2026-10-03. Tracks operators that have a full spec (`*-Op-Spec.md`)
but no implementation yet. Update this file whenever a spec is added,
implemented (move it to "Implemented" with a date and PR/commit
reference, or delete the row — team's preference), or dropped.

This is the implementation-facing counterpart to the three survey docs
(`Polarimetric-Operators-Gap-Analysis.md`, `InSAR-Operators-Gap-Analysis.md`,
`SAR-Application-Operators-Gap-Analysis.md`), which list many more
candidate ideas that don't yet have a full spec. An idea only graduates to
this list once it has a spec doc.

## Conventions

- **Effort:** S = &lt;1 week. M = 1-3 weeks. L = larger investment (per the
  Tier 1/2/3 language in the gap-analysis docs).
- **Risk:** reflects implementation risk (new infra, iterative solvers,
  new dependencies), not value — a low-risk idea isn't necessarily
  higher-priority than a high-risk one, just cheaper to start.

## Not yet implemented

A fresh 2026-10-05 survey (see the addendum at the top of
`SAR-Application-Operators-Gap-Analysis.md`) found two of the original
nine candidates still open, plus one new candidate the original survey
missed entirely (#10, wet-snow mapping). Two of the three (wet-snow
mapping, burned-area mapping) are now implemented — see "Implemented"
below.

- **CWAVE-family significant wave height (Hs) retrieval** — not yet
  spec'd; see `SAR-Application-Operators-Gap-Analysis.md` §B.3 #5.
  Partial FFT-core reuse possible from `WindFieldEstimationOp`, but needs
  new cross-spectral feature extraction (azimuth-cutoff λ, CVAR) on top.

## Deferred (flagged in a gap-analysis doc, kept for later per request)

These were explicitly set aside when the application-operator gap analysis
was done — not forgotten, just not yet spec'd:

- **autoRIFT-style dense glacier/ice velocity tracking** — see
  `SAR-Application-Operators-Gap-Analysis.md` §B.2 #3.
- **Single/dual-pol Water Cloud Model for above-ground biomass** — see
  `SAR-Application-Operators-Gap-Analysis.md` §B.4 #7.

## Implemented

| Spec | Module | Date | Notes |
|---|---|---|---|
| [Water-Extent-Mapping-Op-Spec.md](Water-Extent-Mapping-Op-Spec.md) | `eu.esa.sar.fex.gpf.water` (`WaterExtentMappingOp`, `FuzzyMembership`, `HysteresisRegionGrower`) | 2026-10-03 | 29 tests passing. Region growing was split out into a new whole-scene `HysteresisRegionGrower` rather than reusing the tile-bound, single-threshold `eu.esa.sar.fex.gpf.RegionGrower`. Slope is delegated to the existing core `Compute-Slope-Aspect` operator via `GPF.createProduct`. See spec §8a for a real parameter interaction (VV/VH weighting vs. flooded-vegetation detection) found while writing the tests, and §8b for an adversarial-review fix pass (no-data handling, a resource leak on failed `initialize()`, NaN-safety, parameter validation). Commits: `a01527afc` (impl), `a2e92e83a` (fixes). |
| [Damage-Proxy-Map-Op-Spec.md](Damage-Proxy-Map-Op-Spec.md) | `eu.esa.sar.fex.gpf.disaster` (`DamageProxyMapOp`, `DamageScore`, `CoherenceBaseline`) | 2026-10-03 | 22 tests passing. Core per-pixel math factored into a pure, GPF-free `DamageScore` class; coherence-band discovery/date-pairing/co-event selection into `CoherenceBaseline` (re-implements, not imports, `SBASInversionOp`'s band-naming convention). See spec §8a for implementation additions (a `coPolarization` parameter, dB-conversion generalization, confirmation that classification is intentionally not confidence-gated) and §8b for an adversarial-review fix pass (no-data handling, a co-event auto-selection safety rule, a polarization-ambiguity rejection). Commits: `7f4cfd6fb` (impl), `4ea7bc50b` (fixes). |
| [Sea-Ice-Classification-Op-Spec.md](Sea-Ice-Classification-Op-Spec.md) | `eu.esa.sar.fex.gpf.ice` (`SeaIceClassificationOp`, `IceClassificationRules`) | 2026-10-03 | 27 tests passing. **Found and fixed a real sign error in the spec's own eq. 1** (incidence-angle normalization), caught by the spec's own test-plan item failing against the literal formula. See spec §8a for that fix plus other additions, and §8b for an adversarial-review fix pass (no-data handling, a terrain-correction incidence-angle Band fallback, a dimensional-inconsistency fix in the confidence heuristic). Commits: `d362dac1c` (impl), `fbb8d35d3` (fixes). |
| [SAR-Bathymetry-Op-Spec.md](SAR-Bathymetry-Op-Spec.md) | `eu.esa.sar.fex.gpf.oceantools` (`BathymetryRetrievalOp`, `SpectralEstimator`, `DispersionInversion`, `IDWInterpolator`) | 2026-10-03 (fixes 2026-10-05) | 26 tests passing (full module regression: 189/189). The batch's highest-effort/least-certain spec, as flagged throughout. Reused `WindFieldEstimationOp`'s proven tiled-2D-FFT/fftshift pattern (JTransforms, not commons-math3 as the spec originally assumed) rather than inventing a new one. See spec §8a for a real, directly-measured conditioning finding: depth-inversion accuracy degrades sharply as depth approaches the method's deep-water asymptote (confirmed by hand-tracing an initial test failure to this cause, not an implementation bug), which drove both a parameter addition (`sourceBandName`) and the final integration test's depth choices. See §8b for an adversarial-review fix pass (no per-pixel validity masking in spectral estimation, letting a minority-invalid coastal-boundary tile corrupt its own FFT input; azimuth-cutoff compensation's quality score computed on the same compensated power it amplifies, letting an amplified-noise peak inherit falsely high confidence; an untested Newton-Raphson divergence path). Commits: `fb93c2d13` (impl, includes some fixes already since it was built after the batch's first three reviews), fix-pass commit pending. |
| [Wet-Snow-Mapping-Op-Spec.md](Wet-Snow-Mapping-Op-Spec.md) | `eu.esa.sar.fex.gpf.snow` (`WetSnowMappingOp`, `WetSnowDetector`) | 2026-10-06 | 19 tests passing (full module regression: 233/233). First operator from the 2026-10-05 fresh-survey addendum. See spec §8a for an adversarial-review fix pass: an ambiguous auto-detected Source Band could silently resolve to a Reference Band in this operator's own core multi-date-stack use case (fixed by excluding already-resolved references from auto-detect candidacy); no rejection of a self-referencing Source Band or a duplicated Reference Bands entry; a raw NaN sample bypassing `isPixelValid()` and falling through to a silently-wrong `NOT_WET_SNOW` instead of `NO_DATA`. Also surfaced (not fixed here, see `docs/bugs-to-fix.md` #52) a batch-wide, pre-existing `AMPLITUDE_DB`/`INTENSITY_DB` scale-convention inconsistency against `ERSCalibrator`'s actual output, inherited from four already-shipped siblings. Commit: pending. |
| [Burned-Area-Mapping-Op-Spec.md](Burned-Area-Mapping-Op-Spec.md) | `eu.esa.sar.fex.gpf.fire` (`BurnedAreaMappingOp`, `BurnIndices`, `BurnThresholdEstimator`) | 2026-10-06 | 25 tests passing (full module regression: 233/233). Second operator from the 2026-10-05 fresh-survey addendum. Reuses `eu.esa.sar.fex.gpf.water.HysteresisRegionGrower` directly for hotspot-seeded region growing rather than new code. **Found and fixed a real float/double precision bug via its own failing test, before any review ran**: clamping a hotspot pixel's score to a raw `double` threshold and narrowing to `float` could round below that same value once re-widened for `HysteresisRegionGrower`'s comparison, silently defeating the forced seed. See spec §8a for that fix plus an adversarial-review fix pass (a `burned_confidence` band that was near-worthless under the default `RBD` burn index due to a fixed dB-scale confidence normalizer, fixed by auto-deriving it from the active seed/grow threshold gap; missing `k-Sigma` positivity validation; a now-logged background-contamination caveat for `autoKSigma` mode without a hotspot mask). Commit: pending. |
