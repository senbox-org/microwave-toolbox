# InSAR Operator Gap Analysis — microwave-toolbox/sar-op-insar

Date: 2026-10-03. Survey of `E:\ESA\microwave-toolbox\sar-op-insar` (plus `jlinda-*`, `sar-io`, `sar-op-sar-processing`, `sar-commons`) against ISCE2/ISCE3, sarpy, insar.dev (PyGMTSAR), Dolphin, MintPy, PyRate, RAiDER, and related open-source InSAR tools.

## A. What is already in sar-op-insar (recap)

- **Coregistration**: `CoarseRegistration`, `FineRegistration`, `DEMAssistedCoregistrationOp`, `CrossCorrelationOp`, `WarpOp`/`WarpData`, TOPS-specific `TOPSARDerampDemodOp` + **ESD** (Enhanced Spectral Diversity) coregistration graphs in `sar-op-sentinel1`
- **Stack management**: `CreateStackOp`, `StackSplitWriter`, `StackAveragingOp`, `Collocator`, `GCPManager`
- **Interferogram formation**: `InterferogramOp`, `IntegerInterferogramOp`, `CoherenceOp`, `Demodulate`/`RemodulateOp`
- **Filtering**: `GoldsteinFilterOp`
- **DS phase-linking** (full suite): `SHPSelector`, `ADSelector`, `KSSelector`, `TLogSelector`, `CovarianceMatrix`, `EVDEstimator`, `EMIEstimator`, `HermitianEigSolver`, `PhaseEstimator`, `TemporalCoherence`, `PhaseLinkingOp` — output is a drop-in SLC replacement
- **Network inversion**: `SBASInversionOp`, `Network`, `WeightedLSQ`, `ClosurePhase` (RMS closure aggregate feeding QA, *not* per-pixel integer-cycle correction — see B.4)
- **Products**: `PhaseToDisplacementOp`, `PhaseToElevationOp`, `HorizontalVerticalMotionOp`, `MultiMasterInSAROp`/`MultiMasterOp`, `InSAROverviewOp`/`InSARStackOverview`
- **Corrections**: `EmpiricalTropoCorrectionOp` (power-law/elevation-correlation model, not weather-model raytracing), `IonosphericCorrectionOp` (SENSAR 2021 approach — **not** range split-spectrum), `SolidEarthTide` (IERS 2010 step-1 body tides, currently wired into `GSLCGeocodingOp`, not exposed as a standalone time-series correction op)
- **Offset tracking**: `OffsetTrackingOp`, `PCAOp`
- **Unwrapping**: no native unwrapper; SNAPHU export/import wrappers (`jlinda-nest` `SnaphuExportOp`/`SnaphuImportOp`, `sar-io` `SNAPHUReader`) and a PyRate batch-unwrap export path (`BatchSnaphuUnwrapOp`)
- **Export**: `StampsExportOp`, PyRate tutorial graphs
- **Geocoding**: GSLC (burst-wise geocoded SLC, see `docs/GSLC-Geocoding-Explained.md`) — already closes the ISCE3 CSLC-equivalent gap
- **Format support**: readers for the major mission SLC formats; **no** NGA SICD/SIDD/CPHD/CRSD support

Strong on phase-linking, SBAS inversion, and SLC-level processing. Big gaps: **atmospheric/weather-model corrections**, **solid-earth/reference corrections for time series**, **unwrapping-error correction (not just detection)**, **DEM-error estimation**, and **NGA complex-format I/O**.

## B. Missing operators — ranked candidates

### B.1 Atmospheric/tropospheric correction

1. **Weather-model raytracing tropospheric delay (RAiDER-style)** — Time-series/pair — Computes zenith/slant wet+hydrostatic delay by raytracing through a 3-D numerical weather model (ERA5, HRRR, GMAO, MERRA-2) refractivity field along the actual LOS, rather than SNAP's current elevation-correlation power law. Delivers delay maps at acquisition times that are differenced into existing interferograms via a new `WeatherModelTropoCorrectionOp` sitting alongside `EmpiricalTropoCorrectionOp`. Reference implementation: Bekaert, Hooper & Wright, *JGR* 2015; software: `dbekaert/RAiDER` (Apache-2.0). Effort is mostly in ERA5/HRRR retrieval + a standard raytracing integral — the correction-application step is a straightforward per-pixel phase subtraction that reuses existing product/band plumbing.
2. **GACOS atmospheric grid import** — Pair — Reader for GACOS (Generic Atmospheric Correction Online Service for InSAR) pre-computed zenith total delay grids, resampled to the interferogram LOS geometry and subtracted. Much lower effort than #1 (no raytracing, just ingest + geometric resampling + incidence-angle projection). Yu, Li & Penna, *RSE* 2018.

### B.2 Solid-earth / reference corrections for time series

3. **Standalone Solid-Earth-Tide correction operator for displacement/velocity products** — Time-series — SNAP already has a correct IERS-2010 implementation (`SolidEarthTide` in `sar-commons`) but it's only invoked inside `GSLCGeocodingOp`. Expose it as a time-series-level op that corrects SBAS/phase-linking displacement stacks directly (useful when GSLC geocoding wasn't used, e.g. classic coregistered-stack pipelines). This is a thin wrapper around existing, already-validated code — very low effort.
4. **ITRF/NNR plate-motion-model correction** — Velocity field — Removes the long-wavelength LOS velocity ramp (mm/yr over 100s of km) induced by rigid tectonic plate motion, using a plate motion model (ITRF2014 PMM or MORVEL56) projected into LOS via the local incidence/heading geometry. Directly actionable on SNAP's existing velocity/displacement rasters. Stephenson, Liu, Yunjun et al., *GRL* 2022; implemented as `plate_motion.py` in MintPy (GPL-3.0 — re-implement from the paper's formulas rather than porting MintPy code to avoid license entanglement; math is a closed-form Euler-pole-to-LOS projection).
5. **Reference-point / linear & quadratic ramp removal utility** — Time-series — Generic de-ramping of displacement/velocity maps by fitting and removing a planar or bilinear-quadratic surface (optionally masked to a coherence/stable-area mask) and re-referencing to a user- or auto-selected stable pixel. Common MintPy (`reference_point.py`, `remove_ramp.py`) and GIAnT functionality with no SNAP equivalent; pure linear-algebra op, low effort.

### B.3 Time-series / network-inversion improvements

6. **DEM-error (topographic residual) estimation in the SBAS/time-series inversion** — Time-series — Adds a per-pixel unknown proportional to the perpendicular-baseline history to the existing `WeightedLSQ` design matrix, separating uncorrected DEM error from the deformation signal (critical for stacks with large Bperp spread, e.g. non-Sentinel-1 missions or sparse networks). This is the single highest-value gap in `SBASInversionOp` — it reuses the existing network/LSQ infrastructure and just extends the unknown vector and design matrix by one column. Fattahi & Amelung, *IEEE TGRS* 51(7):4249-4259, 2013.
7. **Unwrapping-error correction (not just detection)** — Time-series — SNAP's `ClosurePhase.rms()` already computes the per-triplet closure RMS used as a QA statistic in `SBASInversionOp`, but there is no step that *acts* on individual bad unwraps. Add (a) a **phase-closure integer-cycle correction** pass that solves for and removes 2π offsets on the minority-wrong interferograms in each triplet (exploits the "majority rightness" property of a well-connected network — a natural extension of the existing `Network`/`ClosurePhase` classes), and (b) a **bridging** pass that connects decorrelated/disconnected unwrapped regions via a minimum-spanning-tree of manually or automatically placed bridge points. Yunjun, Fattahi & Amelung, *Computers & Geosciences* 133:104331, 2019 (methods implemented as `unwrap_error_phase_closure` / `unwrap_error_bridging` in MintPy, GPL-3.0 — same re-implement-from-paper note as #4).
8. **Seasonal/STL velocity decomposition with uncertainty** — Time-series — Decomposes a displacement time series into secular trend + seasonal (annual/semi-annual) + residual components (STL or harmonic least-squares), reporting velocity with a formal uncertainty (accounting for temporal autocorrelation, e.g. Fattahi & Amelung 2015 "InSAR bias and uncertainty" treatment). Builds directly on `SBASInversionOp`'s already-estimated time series; no new input data needed.
9. **Coherence-based network modification / redundant-interferogram pruning** — Time-series — Before inversion, drop interferograms whose temporal-coherence contribution is statistically inconsistent with the rest of the network (a QA companion to #7's phase-closure correction). MintPy's third unwrap-error strategy; lower priority than #6/#7 but cheap once `TemporalCoherence` output is already computed.

### B.4 Unwrapping & phase filtering

10. **Range split-spectrum ionospheric correction** — Pair — Splits the SLC range bandwidth into low/high sub-bands, forms sub-band interferograms, and solves the dispersive (∝1/f) vs. non-dispersive system to separate ionospheric phase from the deformation/topography signal — the dominant method in ISCE2's `topsApp`/`stripmapApp` and used operationally for L-band (ALOS-2, NISAR) correction. SNAP's existing `IonosphericCorrectionOp` uses a different (SENSAR 2021) approach; this would be a genuinely new, complementary algorithm rather than a replacement, likely best exposed as a new `SplitSpectrumIonosphericCorrectionOp` operating directly on coregistered SLC pairs upstream of `InterferogramOp`. Gomba, Parizzi, De Zan et al., *IEEE TGRS* 54(3):1446-1461, 2016 (practical smoothing-filter formulation); original split-spectrum concept from Rosen et al. 2010 / Brcic et al. 2010.
11. **Non-local / BM3D-style InSAR phase filtering** — Pair — Patch-based denoising of the wrapped interferogram phase as an alternative to `GoldsteinFilterOp`'s spectral approach; better preserves fringe discontinuities near deformation gradients. Lower priority than B.1-B.3 since Goldstein filtering is an adequate, widely-accepted baseline and this is an incremental quality improvement rather than a missing capability. (Cross-reference: `Polarimetric-Operators-Gap-Analysis.md` B.4 already flags the PolSAR-side NL-SAR/MuLoG family; this is the InSAR-phase analogue.)

### B.5 Format/reader support (sarpy-derived)

12. **SICD reader** — Format I/O — Reads NGA Sensor Independent Complex Data (SICD) — the standard complex-SAR exchange format increasingly used by commercial SAR providers (Capella, ICEYE, Umbra all support SICD export) and mandated for some government/defense pipelines. sarpy (`ngageoint/sarpy`, MIT license) is the reference implementation and its metadata schema can be mapped directly onto SNAP's existing `AbstractMetadata`/SLC product model; this is a reader-plugin-shaped task (`ProductReaderPlugIn` + `ProductReader`), not a new processing algorithm, but it unlocks every downstream InSAR operator for SICD-delivered stacks. No SNAP equivalent currently exists.
13. **CPHD reader** — Format I/O — NGA Compensated Phase History Data — pre-focusing phase history with motion compensation applied; relevant if SNAP ever wants a raw-to-SLC focusing bridge, but lower priority than #12 since it requires a focusing step SNAP doesn't otherwise have. Flagged for completeness only; **not** "relatively easy" — requires an actual SAR focuser.
14. **SIDD reader** — Format I/O — NGA Sensor Independent Derived Data (detected/ortho products). Lower priority than SICD since SNAP already ingests most missions' detected-product formats; value-add is narrower (mainly commercial-provider derived products). MIT-licensed sarpy reference implementation available.

### B.6 Candidates examined and found to be already covered or not a good fit

- **ESD (Enhanced Spectral Diversity) TOPS coregistration refinement** — already implemented (`sar-op-sentinel1` ESD graphs + `TOPSARDerampDemodOp`). Not a gap.
- **Burst-wise geocoded SLC (ISCE3 CSLC equivalent)** — already implemented as GSLC (`docs/GSLC-Geocoding-Explained.md`). Not a gap.
- **StaMPS/PyRate export, SNAPHU wrapping** — already implemented (`StampsExportOp`, Snaphu export/import, `BatchSnaphuUnwrapOp`). Not a gap.
- **Closure-phase-based network QA** — partially implemented (`ClosurePhase.rms`); the gap is specifically the *correction* step (B.4 #7), not detection.
- **insar.dev / PyGMTSAR** — this turned out to be a rebrand: PyGMTSAR (Alexey Pechnikov) now publishes under the short domain `insar.dev`, split into `insardev_toolkit` / `insardev_pygmtsar` / `insardev` packages (BSD-3-Clause-ish / Patreon-dual-licensed for "advanced" features — **verify license terms per-module before porting anything**, since the project has an explicit commercial-subscription tier per its own announcement posts). Its headline features are (a) burst-based processing directly in UTM coordinates rather than radar/Doppler coordinates, (b) a Zarr-based cloud-native intermediate format, and (c) GPU-accelerated unwrapping (reports a 12800×12800 SNAPHU-equivalent unwrap dropping from 5 min CPU to ~20 s on Apple-silicon GPU). None of these are a single missing *algorithm* so much as an architectural/performance choice (coordinate system + storage format + GPU backend) — not a good fit for "turn into one SNAP operator"; flagged as a strategic/large-investment item only if SNAP ever wants GPU-accelerated unwrapping.
- **Dolphin (CalTech/JPL) and its sequential phase-linking / shortest-path network design** — algorithmically close to what `PhaseLinkingOp`/`SBASInversionOp` already do; Dolphin's main differentiators are its sequential-estimator memory efficiency for very large stacks and its own DEM-error/unwrap-error steps (which mirror MintPy and are already captured as B.3 #6/#7). Not a distinct new gap beyond those.
- **ARIA-tools / OPERA GUNW ingestion** — product-ingestion tooling for a specific NASA data product line, not a generally-applicable algorithm; out of scope for a single operator.

## C. Recommended priorities

**Tier 1 — must-have, low effort (<1 week each)**
- Standalone Solid-Earth-Tide time-series op (#3) — thin wrapper around already-validated code
- Reference-point / ramp-removal utility (#5) — pure linear algebra on existing rasters
- GACOS grid import (#2) — ingest + geometric resampling, no raytracing
- ITRF plate-motion-model correction (#4) — closed-form Euler-pole projection

**Tier 2 — high impact, medium effort (1–3 weeks each)**
- DEM-error estimation in SBAS inversion (#6) — extends existing `WeightedLSQ`/`Network` design matrix; highest-value single item in this list
- Phase-closure integer-cycle correction + bridging (#7) — extends existing `ClosurePhase`/`Network` from QA-only to actual correction
- Seasonal/STL velocity decomposition with uncertainty (#8) — built on existing time-series output
- SICD reader (#12) — unlocks commercial-SAR-provider stacks for every existing InSAR operator

**Tier 3 — strategic, larger investment**
- Weather-model raytracing tropospheric correction (#1) — needs ERA5/HRRR retrieval infrastructure before the raytracing math pays off
- Range split-spectrum ionospheric correction (#10) — genuinely new algorithm, not a drop-in replacement for `IonosphericCorrectionOp`
- Non-local/BM3D InSAR phase filtering (#11) — incremental quality upgrade over Goldstein, not a missing capability
- GPU-accelerated unwrapping (inspired by insar.dev) — architectural, not operator-shaped
- CPHD reader (#13) — blocked on SNAP having no raw-SAR focusing capability

## D. Cross-cutting observations / caveats

1. **License hygiene**: MintPy, PyRate, and StaMPS are GPL-3.0/GPL-2.0 — microwave-toolbox is itself GPL-3.0, so direct code porting is *legally* fine, but the recommendation above is still to re-implement #4/#7/#8 from the published formulas rather than transliterate MintPy source, since the algorithms are simple closed-form/least-squares steps and a clean-room implementation avoids inheriting MintPy's specific data-structure assumptions. sarpy (#12-14) is MIT-licensed — no constraint there. insar.dev/PyGMTSAR has a dual Patreon-subscription model for some "advanced" modules per its own announcement posts — confirm per-module licensing before touching it at all, even for reference.
2. **Unverified SNAP internals**: I could not fully verify from outside the codebase whether `IonosphericCorrectionOp`'s SENSAR-2021 method is a dispersive/non-dispersive separation at all, or something else entirely (e.g., GPS-TEC-based) — I only confirmed from source that it does *not* reference split-spectrum/sub-band terminology. Treat B.4 #10 as additive rather than confirmed-non-overlapping until that method is read in full.
3. **`EmpiricalTropoCorrectionOp` naming**: confirmed from source (imports `ElevationModel`/`ElevationModelRegistry`) that it is an elevation-correlation/power-law style correction, consistent with the "empirical" name — B.1 #1/#2 are additive, not replacements.
4. **DEM-error vs. GSLC pipeline**: the existing GSLC geocoding path may already implicitly reduce DEM-error sensitivity for some use cases (better absolute geocoding accuracy than a classic range-Doppler stack) — #6 is still valuable because `SBASInversionOp` is usable independent of the GSLC pipeline and absolute-DEM accuracy doesn't remove the *perpendicular-baseline-correlated* residual that #6 specifically targets.
5. **Scope discipline**: deliberately excluded anything requiring a new SAR focuser (raw-to-SLC), a GPU compute backend, or an ML/DNN dependency, per the research brief — those are noted in Section B.6/Tier 3 as "exists but not easy," not omitted.

## E. Canonical references

| # | Paper / Project |
|---|-------|
| 1 | Bekaert, Hooper & Wright, *JGR* 2015; `dbekaert/RAiDER` (Apache-2.0) |
| 2 | Yu, Li & Penna, *Remote Sensing of Environment* 204:109-121, 2018 (GACOS) |
| 3 | IERS Technical Note 36 (2010), Ch. 7.1.1; Wahr 1981 — already implemented in `sar-commons/SolidEarthTide.java` |
| 4 | Stephenson, Liu, Yunjun, Simons et al., *GRL* 49, e2022GL099835, 2022; MintPy `plate_motion.py` (GPL-3.0, reference only) |
| 5 | Standard MintPy/GIAnT ramp-removal practice; no single canonical paper — see Fattahi & Amelung 2015 (below) for referencing/bias discussion |
| 6 | Fattahi & Amelung, *IEEE TGRS* 51(7):4249-4259, 2013 (DEM error) |
| 7 | Yunjun, Fattahi & Amelung, *Computers & Geosciences* 133:104331, 2019 (unwrap-error correction) |
| 8 | Fattahi & Amelung, *JGR Solid Earth* 120(12):8758-8773, 2015 (tropospheric bias/uncertainty, applicable to seasonal-fit uncertainty treatment) |
| 10 | Gomba, Parizzi, De Zan, Eineder & Bamler, *IEEE TGRS* 54(3):1446-1461, 2016 (split-spectrum); Rosen, Hensley & Chen 2010; Brcic, Parizzi et al. 2010 (original concept) |
| 12-14 | `ngageoint/sarpy` (MIT); NGA SICD/SIDD/CPHD/CRSD standards |
| — | insar.dev / `InSARdev/core` (PyGMTSAR rebrand) — architecture reference only, not an algorithm source |
| — | `isce-framework/isce2`, `isce-framework/isce3` — workflow/algorithm cross-check |
| — | Dolphin (`isce-framework`-adjacent, CalTech/JPL) — sequential phase-linking cross-check |
