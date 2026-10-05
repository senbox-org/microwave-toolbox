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

(none — all four specs from the application-operator gap-analysis batch
are now implemented, tested, and had an adversarial-review fix pass. See
"Implemented" below.)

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
