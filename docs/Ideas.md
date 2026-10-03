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

| Spec | Module | Effort | Risk | One-line summary |
|---|---|---|---|---|
| [SAR-Bathymetry-Op-Spec.md](SAR-Bathymetry-Op-Spec.md) | sar-op-feature-extraction | L | High | Nearshore bathymetry from wave-dispersion inversion (tiled 2-D FFT spectral estimation + Newton-Raphson depth solve). Highest effort/risk of the batch — new iterative-solver + interpolation pipeline, needs a coastal AOI mask and either a deep-water reference region or external wave-period data. |

**Recommended implementation order:** SAR-Bathymetry is the last of the
four specs from this batch — explicitly the highest-effort, least-certain
one (own spec's §1).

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
| [Water-Extent-Mapping-Op-Spec.md](Water-Extent-Mapping-Op-Spec.md) | `eu.esa.sar.fex.gpf.water` (`WaterExtentMappingOp`, `FuzzyMembership`, `HysteresisRegionGrower`) | 2026-10-03 | Compiled and unit/integration-tested (18 tests, all passing) against the real snap-engine/microwave-toolbox build. Region growing was split out into a new whole-scene `HysteresisRegionGrower` rather than reusing the tile-bound, single-threshold `eu.esa.sar.fex.gpf.RegionGrower` (see spec §6 and the class javadoc for why). Slope is delegated to the existing core `Compute-Slope-Aspect` operator via `GPF.createProduct`, not reimplemented. See spec §8a for a real parameter interaction (VV/VH weighting vs. flooded-vegetation detection) found while writing the tests. Committed on branch `apps` at `a01527afc`. |
| [Damage-Proxy-Map-Op-Spec.md](Damage-Proxy-Map-Op-Spec.md) | `eu.esa.sar.fex.gpf.disaster` (`DamageProxyMapOp`, `DamageScore`, `CoherenceBaseline`) | 2026-10-03 | Compiled and unit/integration-tested (19 tests, all passing; full module regression suite also green at 122/122). Core per-pixel math (eq. 2-6, confidence gate, classification) factored into a pure, GPF-free `DamageScore` class; coherence-band discovery/date-pairing/co-event selection factored into `CoherenceBaseline` (re-implements, rather than imports, `SBASInversionOp`'s band-naming convention, per spec §6). See spec §8a for implementation additions beyond the original table: a `coPolarization` parameter, the "which date is pre-event amplitude when K>1" resolution, a dB-conversion generalization, and confirmation that classification is intentionally not confidence-gated. |
| [Sea-Ice-Classification-Op-Spec.md](Sea-Ice-Classification-Op-Spec.md) | `eu.esa.sar.fex.gpf.ice` (`SeaIceClassificationOp`, `IceClassificationRules`) | 2026-10-03 | Compiled and unit/integration-tested (21 tests, all passing; full module regression suite green at 143/143). **Found and fixed a real sign error in the spec's own eq. 1** (incidence-angle normalization) — the originally-drafted formula made backscatter MORE attenuated at theta > thetaRef instead of compensating for the falloff, caught by the spec's own test-plan item 1 failing against the literal formula. See spec §8a for that fix plus other additions: a `confidenceNormDb` parameter, the linear-unit input generalization, and the VV/VH-usage warning. |
