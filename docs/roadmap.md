# Microwave Toolbox Roadmap: Parked Work

Date: 2026-11-13. Sections 1–7 collect every item parked during the JavaHelp overhaul and its Phase 8 code-defect pass. Ticked items are fixed; each has a dated note saying what changed. Unticked items that carry a "Checked … not changed" note were looked at and deliberately left alone, for the reason given in the note.

**2026-11-20 quick-fix pass** (branch `roadmap-quick-fixes`): PhaseToDisplacement no-data (§3), Basic CEOS mission (§4), InSARStackOverview comment (§5), AzimuthFilter SAOCOM TOPS guard (§7.1), Batch SNAPHU https and the stale PyRateExportUI registration (§7.4). A second pass the same day fixed the six S-sized items: Horizontal/Vertical Motion no-data (§7.3), RangeFilter tile padding (§7.1), the CPM crash (§7.1), Batch SNAPHU on Linux (§7.4), Goldstein coherence pairing (§7.3) and the Multi-Reference metadata sharing (§7.1). An adversarial review the same day found a MultiMaster memory regression from that pass, the WarpOp stack-wide fallback, and the SNAPHU install-file case; all three are fixed, and the remaining SNAPHU findings are in §10. The QPS-SAR frequency (§4) and the TOPSARSplit valueSet (§5) were checked and are not safe one-liners; see the notes on those items.

**2026-11-25 review round 3**: the Warp fallback decision (§1) is made and implemented, the Copernicus sea fill now uses EGM2008 in snap-engine and in five operators (§2), and Stack Averaging no longer breaks on undated bands (§7.3). Smaller findings that were fixed are noted on their items; the rest are in §11.

**2026-11-25 review round 4** (of the round-3 changes): three regressions or gaps fixed: the Warp fallback could still accept an exactly determined fit after the RMS rule removed GCPs (§1), Stack Averaging stopped averaging collocated and other unmarked stacks (§7.3), and a successful EGM2008 retry could mix geoids within one product (§2). The CDEM resampling bug found on the way is fixed too (§11), and Batch SNAPHU reports a missing install location before downloading (§7.4).

**2026-11-25 review round 5** (of the round-4 changes): the geoid, DEM, download, CDEM and SNAPHU changes hold (no major findings). Three items were fixed afterwards: the Warp fallback's 0.05-pixel floor was too strict (now 0.5 pixel, §1), and Stack Averaging failed on collocated products with tie-point grids and averaged unmarked band pairs such as `Sigma0_VV` + `Sigma0_VH` (§7.3). Minor findings are listed at the end of §11.

**2026-11-30 memory, speed and correctness pass** (all measured on AWS with snap-validation): the memory fixes in §8 (SNAP-4395, SNAP-4396 and the DEM block budget) are merged. New reference `15.0.0-20261129-ref`: every correctness value unchanged, run time 10–18% lower per feature, `grd_tc` minimum heap 2304 → 1792 MB. A triage of the reference's correctness failures (§9.0.2) found three SNAP defects: the Sentinel-1 bistatic azimuth term (§1; fixed on branch `fix-s1-bistatic`), raw GSLC interferograms and the BISINC_5 amplitude loss (§3). The rest are harness, limit or truth-data issues (§9.0.2). The faster ground-range solver is on branch `perf-srgr-groundrange` (§8).

Sections 8 and 9 (added 2026-11-17) are new workstreams, not parked items: **§8 Memory efficiency** and **§9 Validation framework**. Section 10 (added 2026-11-20) collects SNAPHU download and install issues, to be taken up with the other SNAPHU work. Section 11 (added 2026-11-25) lists the lower-priority findings of review round 3. Section 13 (added 2026-12-30) lists new features found in other open-source SAR toolboxes.

Sources: [`docs/reviews/javahelp-2026-11-12/phase8-parked-and-release-notes.md`](reviews/javahelp-2026-11-12/phase8-parked-and-release-notes.md) (the consolidated list, with the release notes for the fixes that *were* made) and the plan [`docs/plans/2026-11-12-javahelp-overhaul-plan.md`](plans/2026-11-12-javahelp-overhaul-plan.md). The evidence (file:line, reasoning) for each item is in the Phase 8 reports in the local SDD workspace (`.superpowers/sdd/2026-11-12-javahelp-overhaul-plan/phase8-*-report.md`, `final-review.md`).

**Tags**
- **[Decision]** a default or design choice for the maintainers, not a clear bug.
- **[Bug]** wrong output, crash or misleading behaviour.
- **[Hygiene]** labels, comments, dead code, test gaps.
- **[Cross-repo]** the change belongs in snap-engine or another repository.

---

## 1. Decisions needed

- [ ] **[Decision]** Terrain Flattening `externalDEMApplyEGM` defaults to false, while Terrain Correction and the other DEM operators default to true. Pick one default.
- [ ] **[Decision]** Terrain Flattening ACE2_5Min resolution handling: the code tests for 10000 m but uses 1000 m. Switching to 10000 m makes each tile about 100× slower; keeping 1000 m leaves holes in the output.
- [ ] **[Decision]** Warp default threshold 0.05 on detected stacks. It acts as a 0.05-pixel RMS cut, too tight for the half-pixel coarse GCPs. Consider a separate default for detected stacks (e.g. 0.5) and one consistent label: the dialog says "RMS Threshold (pixel accuracy)", the parameter says "Significance Level".
- [x] **[Decision]** Warp falls back silently to the legacy RMS rule for all Secondaries when the CPM w-test fit throws. Make it a clearer log message, a warning in the product metadata, or a failure. *Decided and fixed 2026-11-25: a Secondary whose CPM cannot be used (no redundant GCP, or any estimation failure such as the overall model test) falls back alone to the RMS-rule polynomial fit, and the other Secondaries keep their CPM. The fallback lowers the polynomial order until there are more GCPs than coefficients, because an exactly determined fit has zero residuals whatever the warp; with 3 GCPs or fewer the band is no-data (since the 2026-11-25 merge with master: the run fails, see below). Each band's `WarpData` metadata records `warpMethod` (CPM, Polynomial or None), `warpDegree` and `warpValid`, and the log names the Secondary. The same order rule applies on detected stacks. Tests in TestWarpOpTooFewGCPs (per-Secondary isolation, an estimation failure, the Q band, 4 and 6 GCPs). Help page updated. Review round 4 (2026-11-25): the RMS rule removes GCPs as it iterates and could stop at exactly as many as coefficients, a zero-residual fit marked valid (often keeping the outlier); the fit now needs more GCPs than coefficients after the removal, else the order is lowered. On a complex stack whose threshold is a significance level (0.001, 0.05 or 0.1) the fallback reads it as a cut of at least 0.05 pixel (0.001 px removed good GCPs until no fit was left); other values keep the user's pixel cut. A band borrows a sibling band's GCPs while it has 3 or fewer (was fewer than 3). Metadata also records `demRefined`; the fallback logs one line (the stack trace at FINE) and, when the CPM failed with an exception, says that it drops the DEM refinement (not when the CPM had too few GCPs); the residual file names the degree of each attempt. The dialog sent order 1 by default (the order combo was set with an Integer and matched none of its String items). New tests: noisy GCPs with an outlier over 20 seeds (fails on the round-3 code), a detected stack, and 3 GCPs. **Review round 5 (2026-11-25), fixed:** the 0.05-pixel floor was still too strict for the GCPs that reach the fallback (the CPM fails its overall model test at roughly 0.3-0.5 px noise): in the branch's own test 12 of 20 seeds give no warp, against 0 of 20 at 0.5 px; with 0.4 px noise and 12 GCPs about 74% of Secondaries become no-data at 0.05 px. Not a regression (master applied the raw 0.001/0.05 to every Secondary). The fallback cut is now at least 0.5 pixel (with a significance level, always 0.5). The redundancy test now requires a valid warp without the outlier for all 20 seeds, and a new test at 0.001 with 0.3 px noise does the same over 10 seeds; both fail with the 0.05 floor. Still open: "N GCPs are too few" is logged with the original count even when the RMS rule removed most of them; the residual file now lists only the Secondaries that fell back, so StatResiduals no longer shows the CPM Secondaries' residuals. **Merge with master (2026-11-25):** master (`6a42f2d90`) makes Warp fail the run, naming the bands and their GCP counts, when a Secondary has no valid warp; that replaces the no-data band of this branch (decision 2026-11-25). The no-data and 3-GCP tests now expect the failure.*
- [ ] **[Decision]** Phase Linking default SHP window is 21 az × 7 rg (about 290 m × 26 m on S1 IW). It may be transposed; the help advises 7 × 21.
- [ ] **[Decision]** Cross-Correlation: the Coherence Window, sliding-window and Powell (coherence) fine-registration path cannot be reached, and "Coherence Threshold" actually thresholds an amplitude NCC. Restore a reachable coherence mode, or rename and remove the dead parameters.
- [ ] **[Decision]** RangeFilterOp `fftLength` has no effect because it is overwritten by the tile width. Wire it in (Doris suggests 64) or hide it.
- [ ] **[Decision]** PolarimetricParameters `Coh_` and `Phase_` bands are computed per pixel, not over a window. Choose the windowing behaviour.
- [ ] **[Decision]** Sentinel-1 calibrator: the virtual Beta0/Gamma0 use sin θ, while Sigma0 comes from the LUT. Under radiometric normalisation the two are inconsistent. *Confirmed still open 2026-11-20 (SNAP-4377 did not touch this path). In Terrain Correction with radiometric normalisation, `Sentinel1Calibrator.applyCalibration` ignores the projected local incidence angle it is given (RangeDopplerGeocodingOp.java:1156-1158) and returns the ellipsoid σ0 from the LUT, while `CalibrationFactory.createBetaNoughtVirtualBand`/`createGammaNoughtVirtualBand` divide that by sin(θ_proj). Beta0 and Gamma0 are therefore off by sin θ_ell / sin θ_proj (0 on flat ground, about +1.1 dB on a 10° slope facing the radar at 39°), and Sigma0 is ellipsoid-based although other calibrators (e.g. ERS: sin θ_loc / sin θ_ref) normalise to the projected angle. Suggested fix: calibrate S1 to β0 with its own LUT and multiply by sin θ_proj, as the other calibrators effectively do. Plain Calibration is not affected: CalibrationOp skips the virtual bands for S1 and uses the β0/γ LUTs.*
- [x] **[Decision]** Bistatic reference range: the code uses `slant_range_to_first_pixel`; the S1 geocoding guide uses the central sub-swath mid-range. *Resolved 2026-11-30 as a **[Bug]** (SNAP-4397), fixed on branch `fix-s1-bistatic` (uncommitted, awaiting review). The residual Terrain Correction, GSLC, SARSim Terrain Correction and Terrain Flattening added, +(R − R_first)/c, had the wrong reference, the wrong sign and no per-sub-swath constant. The correct term, predicted data time = geometric time + rank·PRI − (τ + τ_mid)/2 with τ_mid the IW2 (EW3) mid-swath two-way time, is confirmed three ways: isce-framework s1-reader `bistatic_delay` (used by COMPASS/OPERA; Gisinger et al. 2021, eq. 21; ETAD ATBD), the ETAD annotation (`referenceTauMid`; the model matches `bistaticCorrectionAz` to under 1 ns) and the snap-validation corner reflectors. SNAP's own ETAD resampler (`TOPSCorrector.java:552`) already used the right convention; the GSLC javadoc's sign argument was wrong. The parameters are captured at read time into `Abstracted_Metadata/Bistatic_Correction` (new `S1BistaticCorrection` in sar-commons), because TOPSAR-Split drops the IW2 annotation; Split and Merge maintain the element. Older products are rebuilt from their annotations, with a warning when IW2 is missing; the old formula is never used. AWS (run `20261130T164528Z-15.0.0-20261129-bistatic` vs `15.0.0-20261129-ref`): azimuth ALE Rosamond SLC 4.73 → 0.50 m, Surat SLC 3.69 → 0.69 m, Rosamond GRD 6.05 → 1.38 m; the ETAD case is unchanged (residual suppressed after ETAD). Not changed: SARSimulationOp and UpdateGeoRefOp (see §3).*
- [ ] **[Decision]** PCAOp boolean parameters use `"1"` as their defaultValue.
- [ ] **[Decision]** Faraday Rotation: wire up the Ω output band, or drop it permanently.
- [ ] **[Decision]** MuLog is annotated as an operator but is not runnable or exposed. Expose it or remove the annotation.
- [ ] **[Decision]** Multilook "Output Intensity" default for complex input: coherent i/q averaging is the current default.
- [ ] **[Decision]** DpDecomposition/DpFactorization NESZ default −16 dB vs about −22 dB for S1 IW. Note that it is a C11 threshold.

## 2. Cross-repository

- [x] **[Cross-repo]** **Copernicus DEM vertical datum.** `snap-engine CopernicusElevationTile:57` converts with EGM96, but GLO-30 heights are EGM2008. *Fixed 2026-11-20 on snap-engine branch `copernicus-egm2008` (715c7b14ad, 845eca5bf8): new `EarthGravitationalModel2008` (5' grid derived from NGA's 2.5' grid; 5 mm RMS, 29 cm worst case against it), used by both `CopernicusElevationTile` and `CopernicusDirectElevationTile`. EGM2008 − EGM96 is 0.72 m RMS, 3 m at the 99th percentile, up to 12 m (eastern Himalaya). The grid `egm2008_5min_cm.zip` (13.2 MB, sha256 4cec72d2…, regenerate with `snap-dem/tools/make_egm2008_5min.py`) is hosted at https://step.esa.int/auxdata/dem/egm2008/ since 2026-11-20. Verified end to end: SNAP downloads it, and on Issyk-Kul (raw GLO-30 lake level 1606.500 m at four points) the Copernicus 30m DEM returns exactly raw + EGM2008 (old code: 1.65-1.73 m higher). If the grid cannot be loaded (any failure, including a download without Content-Length, which used to throw an IllegalArgumentException out of every tile), the tiles fall back to EGM96 with a one-time warning and the load is not retried in that session; a damaged local copy is fetched again once. Help page `concepts/height_references.html` updated. Follow-up: `DEMFactory` fills DEM no-data at sea with the EGM96 geoid for every DEM, including Copernicus. Review round 3 (2026-11-25, same branch): the sea fill now uses the DEM's own geoid through the new `DEMFactory.getGeoidModel(dem)` (EGM2008 for Copernicus, EGM96 otherwise), in `DEMFactory` and in RangeDopplerGeocoding, TerrainFlattening, BackGeocoding, DEMAssistedCoregistration and ProjectedDEM, which had their own EGM96 fill; a failed EGM2008 load is retried after 10 minutes instead of lasting the session, and the warning is logged as severe; `DownloadableContentImpl` downloads with timeouts (30 s connect, 60 s read) into a temporary file that is moved into place, and rejects a download shorter than its Content-Length; `EarthGravitationalModel96.instance()` loads once under concurrent first calls; `DEM.egm2008_HTTP` is listed in `snap.auxdata.properties`. CopernicusGeoidTest checks the Copernicus tiles, the sea fill and the geoid choice against a synthetic EGM2008 grid, so a revert to EGM96 fails without network access. The microwave-toolbox operators need the snap-engine branch to build. Review round 4 (2026-11-25): with the retry, a run could convert some tiles with EGM96 and later ones with EGM2008 (the direct tile looked the geoid up per row and keeps its rows; the reprojected tile kept the geoid of its creation), leaving steps of up to several metres inside one product and at the coast. Each Copernicus elevation model now chooses its geoid once (`CopernicusElevationModel.getGeoidModel()`), and its tiles and `DEMFactory.getGeoidModel(dem)` use that choice; a retry applies to DEMs created afterwards. The reprojected tile loads the geoid only when the conversion is enabled. The retry interval uses `System.nanoTime()`; the EGM96 fallback no longer retries its download on every tile when it fails (same 10-minute interval); the download creates its progress monitor inside the cleanup block and logs when it keeps an existing file. The operators reuse one geoid workspace per tile instead of allocating one per sea pixel; ProjectedDEM no longer loads a geoid it never used. New tests: the geoid is chosen once per model, `getLocalDEM` (the fill the operators use) and the reprojected tile use EGM2008.*
- [x] **[Cross-repo] [Bug]** **DEM tile disposal race.** *Fixed 2026-11-29, merged in snap-engine #661. The DEM tile cache could dispose a tile while another thread was reading it; `DEMFactory.fillElevation` caught the exception and filled the whole DEM tile with no-data, so Terrain Correction wrote no-data pixels without an error. It needed more DEM tiles in use than the cache bound (60 by default), so it showed only with a lowered bound or a very large footprint. `getTile()` could also return null for an existing tile. Tiles now mark themselves disposed before teardown, `BaseElevationModel` re-reads a sample whose tile was disposed during the read (bounded, then a clear error), and `ElevationFile.getTile` reloads under one lock. Test `BaseElevationModelDisposalRaceTest`. Still open: `DEMFactory.fillElevation` turns any DEM read failure into silent no-data; it should fail or warn.*
- [x] **[Cross-repo]** **Copernicus DEM memory budget.** *Done 2026-11-29, merged in snap-engine #661. `CopernicusBlockBudget` bounds the row blocks of all tiles of one Copernicus DEM model in bytes (default 1/8 of the heap, 128 MB to 1 GB; `snap.dem.copernicus.maxCacheMB`), evicting least recently used blocks. Before, a tile kept every block it loaded and only the tile count (60) bounded it: 480 MB of DEM blocks in `grd_tc` at a 2 GB heap. `grd_tc` minimum heap 2304 → 1792 MB, no time cost on the TOPS chains.*
- [ ] **[Cross-repo]** **ProductSubsetBuilder** shifts `ground_range_origin` incorrectly for flipped RS2/RCM descending subsets (snap-engine).
- [ ] **[Cross-repo]** `guides-docs-tutorials/microwave-toolbox/gslc/GSLC-Tutorial.md` (and its .docx/.pdf builds): update it for the Phase 8 GSLC/Interferogram changes.
    - L87: "True only for amplitude/PolSAR single-date use". Interferogram now accepts a fully flattened stack (it skips the second flat-Earth subtraction) and refuses a mixed one.
    - L90, L223, L616: "turn on Solid Earth Tide / Tropospheric for displacement-grade InSAR". In the default (unflattened) mode these change only the `flatteningPhase` band (plus the tide's sub-pixel sampling shift) and do not correct the interferogram. Only with phase-flattened output are they removed from the pixels.
    - L149-152, L286-289: "ETAD + GSLC troposphere double-counts". This is true only in flattened mode; in the default mode the GSLC term never reaches the interferogram.
    - L169, L615: a reference/secondary `outputFlattened` mismatch now raises an Interferogram error rather than producing noise.
    - L159/L223: Create Stack now forwards the Reference's DEM, tide and troposphere settings to the Secondaries it geocodes. Bias is measured with Back-Geocoding + ESD for TOPS and a polynomial offset field for stripmap, and is applied only above 0.05 pixel.
    - The solid-Earth tide is up to about 30 cm vertical; it is not 10 cm.
    - Rebuild the .docx/.pdf with tools/build.py, and run check_params.py.
- [ ] **[Cross-repo]** **Help keyword index.** Every microwave helpset now ships an `index.xml` with an Index view (556 entries, generated by `tools/javahelp/gen_index.py`). SNAP shows the Index tab only once the master helpset in snap-help-system (1.0.3, `masterHelpSet.xml`) re-enables its commented-out Index view (name `Index`, `javax.help.SortMerge`). Until then the module index views are ignored. A local probe with the view enabled merged all entries.
- [ ] **[Cross-repo]** Is `cimr-reader` meant to ship? It is not in the `microwavetbx-kit` pom.

## 3. Correctness bugs

- [ ] **[Bug] [Cross-repo]** `ProductIO.writeProduct` (snap-engine `ProductIO.java:535-543`) submits each tile write to an executor and never checks the futures: an IOException, RuntimeException or Error while writing a tile is dropped, and the product is written with missing tiles as if it had succeeded. Found 2026-11-20 while testing MultiMaster. Affects every operator and writer path that uses `ProductIO.writeProduct`. Fix: keep the futures and rethrow the first failure after shutdown.

### Geometry, DEM and radiometry
- [x] **[Bug]** GeolocationGrid geocoding uses 2R/c where Range-Doppler/SARSim use R/c. Because the operator reads time from the product's own tie-point grid, the right offset may be 0. Settle it with a real ASAR or ERS product. *Re-checked 2026-11-30 (SNAP-4397 work): `GeolocationGridGeocodingOp:384` adds 2R/c for every mission except CSK, TSX and RS2, ignoring `bistatic_correction_applied`; for Sentinel-1 that is about 2.7 lines. Left for its own ticket; no other operator adds an unconditional R/c now.* *Fixed 2026-11-30 in SNAP-4397 (branch `fix-s1-bistatic`). Measured: every provider geolocation grid that could be checked (S1 IW/SM GRD and SLC, ASAR IMS/WSM/IMM, RS2, TSX) sits within about a line of zero-Doppler, so none carries 2R/c; GG now adds the Terrain Correction rule (flag 0 → R/c, Sentinel-1 → residual, other flag-1 missions → nothing) and the mission-string list is gone (it also missed CSK, whose reader writes "CSK", not "CSKS"). Rosamond GRD corner reflectors along-track: about −46 m → −3.1 m (sd 0.5, 15 of 15). `TestGeolocationGridOp` expected values updated (ASAR now R/c, not 2R/c); new `TestGeolocationGridBistaticRule`. Changed without measurement (rule applied by analogy): ERS, ALOS-1, JERS, RS1, Seasat (2R/c → R/c) and ALOS-2, Capella, ICEYE, Gaofen-3, Spacety, BIOMASS, RCM (2R/c → 0); ERS/ALOS/Capella/TSX staring-spotlight subsets could not be measured (orbit/time metadata). Separate findings: CSK/CSG geolocation grids disagree with the range-Doppler model by 3–20 lines (reader time tagging?); the TOPSAR-Deburst tie-point grid of an S1 IW SLC is 0.55 lines off, so GG on a debursted IW SLC keeps about 7 m along-track error.*
- [ ] **[Bug]** Five operators always add EGM96 to an external DEM with no opt-out. SubtRefDemOp's `applyEGM` call is commented out, and SARSim Terrain Correction ignores the SARSim EGM switch.
- [ ] **[Bug]** **External DEM with *Apply EGM* off still loads the geoid** (added 2026-12-23, review of branch `dem-fixes`). `new FileElevationModel(file, resampling, noData)` loads EGM96 in the constructor, before the operator switches it off with `applyEarthGravitionalModel(false)`, so an external DEM that needs no geoid can still fail offline. Fix: pass the flag to the 4-argument constructor (`applyEGM`) that snap-engine branch `dem-fixes` adds. Only possible once that branch is merged. S.
- [ ] **[Bug]** UpdateGeoRefOp and SARSimulationOp use the DEM no-data value as a height when they estimate the tile overlap (`UpdateGeoRefOp.java:364`, `SARSimulationOp.java:513`) (added 2026-12-23, review of branch `dem-fixes`). With -32768 m the search area of coastal tiles is larger than needed; heights and positions are not affected. Skip the point when the height is NaN or the DEM no-data value. XS.
- [ ] **[Bug]** jLinda `ThetaTile.java:133` compares the height only with the DEM no-data value, not with NaN, as TopoPhase did before (added 2026-12-23, review of branch `dem-fixes`). Used only through `SimAmpTile`. XS.
- [ ] **[Bug]** GSLC `layoverShadowMask` flags layover only for local incidence < 5° and shadow at 85°, and codes them 1/2/4 where Terrain Correction uses 0/1/2/3.
- [ ] **[Bug]** Terrain Flattening does not check for dB input.
- [ ] **[Bug]** GSLC: a flattened stack with topographic-phase subtraction switched on still loads a DEM it never uses. This costs time and can fail offline.
- [ ] **[Bug]** **BISINC_5 loses about 7% amplitude** (added 2026-11-30, found by snap-validation `gslc_venezuela_vs_compass`). `BiSincInterpolationResampling` uses a Hann window of `0.5(1+cos(2π·x/(N−1)))` with taps limited to |x| ≤ 2 (`snap-engine .../resamp/BiSincInterpolationResampling.java:33-34, 121-123`), so BISINC_5 is effectively a 4-tap kernel; being DC-normalised, it drops band-edge power. GSLC with the default BISINC_5 gives an amplitude ratio of 0.928 against COMPASS, uniform over the scene; BISINC_21 gives 1.013. Fix: make BISINC_11/21 the default for complex data (`GSLCGeocodingOp.java:138-148`), or widen the window to N instead of N−1 **[Cross-repo]**. Check the other operators that default to BISINC_5. *Added 2026-12-30: Back-Geocoding is one of them (`BackGeocodingOp.java:93-96`), where the kernel also costs coherence. Estimated coherence left after interpolation alone (1-D kernel responses, flat spectrum, approximate IW1 bandwidths; not yet measured on data): BISINC_5 0.973, bicubic 0.981, BISINC_11 0.998, BISINC_21 1.000. Before changing the default, compare the three BISINC kernels on a real S1 IW pair (coherence and run time). The extra cost can be offset by §8.8.*
- [x] **[Bug]** **SARSimulationOp and UpdateGeoRefOp always add the full bistatic term R/c** (`SARSimulationOp.java:504`, `UpdateGeoRefOp.java:348, 656`), whatever `bistatic_correction_applied` says. So SARSimulation disagrees with SARSim Terrain Correction for S1 (and TSX/CSK). *Fixed 2026-11-30 in SNAP-4397 (branch `fix-s1-bistatic`). Both now apply Terrain Correction's rule, kept in one place (`S1BistaticCorrection.azimuthTimeOffsetDays`): flag 0 → full R/c; flag 1 and Sentinel-1 → the S1 residual; flag 1 and other missions → nothing. Behaviour change: TerraSAR-X, COSMO-SkyMed, RADARSAT-2, RCM, Capella, ALOS-2, Gaofen-3, Spacety, BIOMASS (and ICEYE when flagged) were double-corrected by these two operators and no longer are. SARSimulation's per-pixel simulation (via `SARPosition`, not jlinda) applied no bistatic term at all, about 1.3 lines off SARSim Terrain Correction for a flag-0 product; `SARPosition.setBistaticCorrection` now applies the rule there and in Terrain Correction's layover/shadow mask pass (DEM-Assisted Coregistration keeps pure zero-Doppler). `TestSARSimulationOp` expected values updated (ASAR, flag 0, now includes R/c); new `TestBistaticRuleSimulationAndGeoRef`.*
- [ ] **[Bug]** **GSLC geocoding: about 2 m north–south scatter of corner-reflector positions** (added 2026-11-30). In snap-validation `gslc_cr_etad` the ETAD-corrected GSLC has a per-reflector north error spread of 2.05 m that radar geometry on the same array does not show (0.66 m); it persists without ETAD and is uncorrelated between products. Either GSLC-TC resampling or a map-grid peak-measurement artefact. Settle it with a longer kernel or finer grid, plotting the error against each reflector's sub-line position.
- [ ] **[Decision]** **Atmospheric path delay is off by default** (added 2026-11-30). Terrain Correction's `applyAPDCorrection` (dry Saastamoinen only, `SARGeocoding.java:1098-1129`) defaults to false and no shipped graph enables it. Uncorrected troposphere is about 3–3.7 m in slant range for S1, the largest remaining geolocation error after the bistatic fix. Decide the default, and whether to add a wet term.

### InSAR and time series
- [ ] **[Bug]** EmpiricalTropoCorrection: coherence-band pairing fails, and it corrects wrapped phase.
- [ ] **[Bug]** **Raw GSLC interferograms keep the carrier-model difference** (re-confirmed 2026-11-30 by snap-validation `gslc_venezuela_ifg`: circular std 2.55 rad against ISCE3, limit 0.30). In `InterferogramOp`, `setupGSLCReferencePhase()` runs only when `subtractFlatEarthPhase || subtractTopographicPhase` (`InterferogramOp.java:934-938`), and `discoverGslcCarrierModelBands()` is called only from inside it (`:1727`). So for a raw interferogram `addGslcCarrierModelDiff` (`:1456`, `:1633`) is never applied, and carrier-free legs leave exp(+j(m_ref − m_sec)) in the product ("Defect B"). Applying it brings the case to 0.121 rad (measured earlier). Fix: discover the carrier bands whenever the stack has them. Also "Defect A": no check of the `gslc_azimuth_carrier` stamp in `discoverGslcCarrierModelBands` (`:1087-1147`).
- [ ] **[Bug]** SnaphuImport output depends on the input order.
- [ ] **[Bug]** SBAS: check coherence before starting, and key pairs beyond two dates.
- [ ] **[Bug]** ESD on a single burst silently applies no azimuth shift.
- [ ] **[Bug]** Oversample assumes zero Doppler for sensors other than ERS/ENVISAT.
- [x] **[Bug]** PhaseToDisplacement sets no no-data value. *Fixed 2026-11-20: NaN no-data; source no-data and NaN pixels map to NaN.*
- [ ] **[Bug]** RangeFilterOp with several Secondaries: the filtered Reference matches only the last pair, only one Secondary per polarisation reaches the output, and dual-pol stacks never filter the Reference. Interim fix: refuse more than one Secondary per Reference; full support needs a redesign (see §7.1).
- [ ] **[Bug]** RangeFilterOp has no TOPS guard; AzimuthFilter now has one.
- [ ] **[Bug]** TLogSelector uses critical value 2.326 at α = 0.025, and the normal instead of the t distribution.
- [ ] **[Bug]** StackAveraging has no median. (No-data inclusion is fixed; see §7.3.)
- [ ] **[Bug]** Coherence pairs are ordered by orbit string.
- [ ] **[Bug]** **Coherence writes a product without bands for stacks with the former `mst`/`slv` band names** (added 2026-12-23, review of branch `dem-fixes`). `CoherenceOp.constructSourceMetadata` (`CoherenceOp.java:295-296`) only looks for `ref`/`sec`; InterferogramOp also accepts the legacy tags (`InterferogramOp.java:531-532`). There is no error. Reproduce with `TestData.inputStackS1`. Fix: accept the legacy tags as InterferogramOp does, and fail when no pair is found. S.
- [ ] **[Bug]** DEM-Assisted Coregistration with several Secondaries: when one Secondary has no valid positions or no source area for a tile, `computeTileStack` returns (`DEMAssistedCoregistrationOp.java:443-456`) and the Secondaries after it stay empty in that tile (added 2026-12-23, review of branch `dem-fixes`). Use `continue`. XS, plus a test with two Secondaries.
- [ ] **[Bug]** MultiMasterOp metadata issues (see the Phase 2 ledger notes).
- [ ] **[Bug]** BIOMASS Precise (MAAP) orbit option is unreachable, and it throws on non-BIOMASS products.
- [ ] **[Bug]** SliceAssembly declares stripmap (SM) support, but crashes on stripmap SLC slices. `getSwathFromBandName` takes `substring(2, 5)` of TOPS band names (`i_IW1_VV`); a stripmap `i_VV` throws StringIndexOutOfBoundsException in `determineSliceBurstDimension`. Found by snap-validation `orbit_nigeria_sm_assembled` (2026-11-25), present on master.
- [ ] **[Bug]** The shipped TOPS coregistration/interferogram graphs lack ESD, the Deformation/DEM-generation graphs lack Multilook, and the graphs hard-code Sentinel precise orbits.
- [ ] **[Bug]** WarpOp LUT: table rows are built at f = i/127 but JAI reads them at i/128, up to 1/128 pixel off.
- [ ] **[Decision]** Cross-Correlation on temporally decorrelated SLC pairs (added 2026-11-25). The fine-step amplitude NCC is often 0.1–0.3 (RS2 Manitoba cropland, 24 and 96 days), so the default Coherence Threshold of 0.6 rejects almost every GCP. Warp now stops with "not enough valid GCPs" instead of writing zero Secondaries, and `applyFineRegistration=false` is now honoured for SLCs. Open: an automatic fallback to the coarse GCPs, or a threshold derived from the NCC distribution. Regression data: `SAR/RS2/Manitoba/subsets` (`TestCoregistrationDecorrelatedPair`).

### Polarimetry and soil moisture
- [ ] **[Bug]** Polarimetric Calibration does not estimate cross-pol imbalance. The co-pol imbalance estimate assumes equal HH/VV power, and arg f is ambiguous by π. A design note is in the P8-rstb report.
- [ ] **[Bug]** Cameron decomposition has no guard for FULL (quad-pol) input.
- [ ] **[Bug]** The PolarimetricDecomposition dialog has no OAC (orientation-angle correction) checkbox.
- [ ] **[Bug]** The soil-moisture graphs save the ellipsoid incidence angle, not the local one.
- [ ] **[Bug]** SAOCOM thermal noise removal: the noise LUT may be power while the data are amplitude (per the CONAE spec). Fix this in the reader's intensity labelling once confirmed.
- [ ] **[Decision]** Polarimetric Box Car treats image edges differently by input type (added 2026-11-25). Quad-pol input averages over the window clipped to the image (`getMeanCoherencyMatrix`); C3/T3/C4/T4 input replicates the edge pixels (`BoxCar.getNeighborValues`). In the 2-pixel border the results differ (35 % at the corner pixel of the QuadPolStack fixture). Pick one convention; `TestPolarimetricSpeckleFilterOp` excludes the border until then.
- [ ] **[Decision]** The polarimetric tools reject Create-Stack-only stacks (added 2026-11-25). `PolBandUtils.getSourceBands` groups bands by date only when `coregistered_stack=1` (set by Warp); a Create Stack product without Warp has `collocated_stack=1`, so all dates are treated as one acquisition and the operators fail with "A full polarization product is expected as input".

### Change detection and feature extraction
- [ ] **[Bug]** LogRatio change detection zeroes dB input and applies ±2 thresholds to every output.
- [ ] **[Bug]** The REACTIV saturation is tuned for amplitude.
- [ ] **[Bug]** The RPCA mask flags only brightening, and its threshold is in input units.
- [ ] **[Bug]** AdaptiveThresholding can pick a dB band instead of a linear one, and OilSpillDetection accepts a dB band.
- [ ] **[Bug]** Object-Discrimination counts a target that crosses a tile edge twice.

### Utilities
- [ ] **[Bug]** TileWriter throws an NPE with `numberOfTiles=2`, and its overlap is not clipped at the image edges.
- [ ] **[Bug]** BandMerge ignores `sourceBands`.

## 4. Readers

- [ ] **[Bug]** **COSMO-SkyMed / CSG geolocation grids disagree with the orbit geometry by 3–20 lines** (added 2026-11-30, found during SNAP-4397). With the product's own orbit and the zero-Doppler model, the grid is off by −3.1 lines (CSK SCS), −19.5 lines / ~−43 ms (CSK DGM), −2.7 (CSG SCS) and −4.8 (CSG DGM); S1, ASAR, RS2 and TSX grids agree within about a line. Likely reader time tagging or grid construction (first-line time reference, zero-Doppler vs raw time, DGM line ordering or ground-range handling). Affects Ellipsoid-Correction-GG and anything using the scene geocoding; the range-Doppler operators use the orbit and are not affected. Measurement: `GeolocationGridConsistencyMeasurement` (branch `fix-s1-bistatic`).
- [ ] **[Bug]** GenericReader: multi-band reads return band 1 for every band.
- [ ] **[Bug]** ALOS-2 GeoTIFF reader: amplitude only, hard-coded radar frequency and PRF, no orbit vectors or calibration factor, broken ZIP handling.
- [ ] **[Bug]** ALOS-4 GeoTIFF reader writes one made-up orbit vector and fixes frequency, PRF and pass direction.
- [ ] **[Bug]** COSMO-SkyMed Second Generation GeoTIFF has no import menu action.
- [ ] **[Bug]** Gaofen-3: no calibrator, and Level 2 products are not recognised.
- [ ] **[Bug]** QPS-SAR reader hard-codes 9650 MHz and VV. *Checked 2026-11-20, not changed: the frequency is unsettled. iQPS publishes 9.6 GHz, and WMO OSCAR lists both 9.38 GHz (instrument page) and 9.65 GHz (satellite page). Take it from a real product's metadata.*
- [ ] **[Bug]** The EOS-04 and RISAT-1 readers both claim any zip containing `BAND_META.txt`. There is no EOS-04 CEOS reader.
- [ ] **[Bug]** UAVSAR reader accepts `.dat` files and reads them as garbage float32.
- [x] **[Bug]** Basic CEOS reader records every product's mission as `RS1`. *Fixed 2026-11-20: read from the scene record's "Sensor platform mission identifier", falling back to `CEOS`. No calibrator dispatches on `RS1`. Side effect: a product whose field reads e.g. `ERS1` or `ALOS` now takes that mission's calibrator, orbit and deskew paths (ERSCalibrator, ApplyOrbitFileOp, ALOSDeskewingOp) instead of being treated as unsupported, and values are not normalised to the `Missions` names. OilSpillDetectionOp (`mission.equals("RS1")`) no longer takes its RS1 branch for generic CEOS products. Not yet run on a real CEOS product; no unit test yet (feasible with the synthetic records in `records/BaseRecordTest`).*
- [ ] **[Bug]** SNAPHU reader creates `q_band` as float32 even for float64 data.
- [ ] **[Bug]** ETAD reader geocoding is a simple lat/lon box.
- [ ] **[Bug]** CIMR reader has no fallback for an unknown `format_version`.
- [ ] **[Bug]** No reader for ESA's reprocessed ERS-1/2 and Envisat ASAR heritage products, if they are distributed in a new format.
- [ ] **[Bug]** NISAR GCOV reader cannot feed the polarimetric tools (added 2026-11-24, [SNAP-4384](https://senbox.atlassian.net/browse/SNAP-4384)). Spec: [`superpowers/specs/2026-11-24-nisar-gcov-reader-design.md`](superpowers/specs/2026-11-24-nisar-gcov-reader-design.md).
  - Off-diagonal covariance terms (`HHHV`, `HHVV`, `HVVV`, …) are complex but read as one `INTENSITY` band holding the real part only.
  - Compact-pol terms `RHRH`/`RHRV`/`RVRV` are not read at all.
  - GCOV is not exposed as C3/C2 (no `C11`… bands, no `polsar_data`/`compact_mode`), so decompositions, H/A/α, speckle filters and Wishart refuse it.
  - `mask`, `numberOfLooks` and the RTC γ⁰→σ⁰ factor are not exposed. No-data is 0 but GCOV fill is NaN.
  - Latent: `PolBandUtils.getSourceProductType` would misdetect `RHRH` as raw `RCHCP` (substring match on `RH`).
  - Phases P1–P4 in the spec. Tested on real dual-pol (DHDH) and quad-pol (QPDH) products and on synthetic fixtures for every term layout; no real compact-pol GCOV yet (spec §9 Q2).
  - **Status 2026-11-24:** P1–P4 done on branch `SNAP-4384-nisar-gcov` (not yet merged). The branch also fixes three L2 bugs found on current ASF products: the wrong L2 geocoding (taken from the 500 m metadata cube; up to ~2.7 km error), the unset `radar_frequency` (every SAR operator rejected L2 products), and dual-frequency GSLCs failing to open. P4 added the `gcov_valid` mask (`mask > 0 && mask < 255`, not applied as the bands' valid-pixel expression because mask-0 samples hold data, ~20% of the footprint) and the GCOV section of the NISAR reader help.
  - **Status 2026-11-25:** ready for review. Committed on branch `SNAP-4384-nisar-gcov` (`e7d708789`, with master merged in); the PR is not yet opened or merged.
    - Two adversarial review rounds, all findings fixed (see the frequency B item below). The GCOV fixtures now also cover VV/VH dual-pol (conjugate `VHVV`), left-circular compact-pol, quad-pol with VH only, and quad-pol without `HVVH` (no matrix).
    - Regression: sar-commons, sar-io, sar-op-calibration, sar-op-utilities, rstb-op-polarimetric-tools and rstb-op-classification with the real test data, 981 tests, 0 failures. The new tests carry `@STTM("SNAP-4384")`.
    - Changes for users, noted on the help page: GSLC `PhaseHH` is now `Phase_HH` (as RSLC; kept, no alias); GCOV off-diagonal terms are `<term>_real`/`_imag`; the GUNW `wrappedInterferogram` is a virtual phase band over new `i_`/`q_` bands; RIFG/RUNW coherence no-data is NaN.
    - Depends on [SNAP-4385](https://senbox.atlassian.net/browse/SNAP-4385) in snap-engine for subsets that leave out the `_S` tie-point grids; until it is merged the help page tells users to keep them.
  - Open: compact-pol chirality (spec Q2) is inferred from the term name only. Verify it on a real compact-pol GCOV once one is distributed (none on ASF as of 2026-11-24).
- [ ] **[Feature]** NISAR frequency B (the narrow second band, `_S` bands) support and testing (added 2026-11-24). Many current products carry it (modes 2005/4005, e.g. DHDH, QPDH, SHSH); some carry only B (e.g. the NASV RSLC).
  - [x] Geocoding (done 2026-11-24 on branch `SNAP-4384-nisar-gcov`).
    - Before the fix, the `_S` bands had no geocoding of their own and fell back to frequency A's. They were off by hundreds of metres on L2 products (4× coarser grid) and by about 16 km on L1 products (4× coarser range).
    - L2 `_S` bands and masks now get a CrsGeoCoding from B's own `xCoordinates`/`yCoordinates`.
    - L1 `_S` bands get a tie-point geocoding placed on B's own range axis. Its grids (`latitude_S`, `longitude_S`) are in the product under their own names, so the geocoding survives Subset and BEAM-DIMAP. A first version shared A's grid names and SNAP rebound B to A's grids on copy, 65–135 km off.
    - Generalised (2026-11-25): every band whose own axes differ from the scene's gets its own geocoding, found from the `xCoordinates`/`yCoordinates` or `slantRange`/`zeroDopplerTime` nearest its variable. This also fixed two pre-existing bugs: the GUNW 20 m `wrappedInterferogram` was on the 80 m scene geocoding (200–700 km off), and the RIFG/RUNW `pixelOffsets` were about 35 km off. The GUNW wrapped interferogram now reads both parts (`i_`/`q_` plus a virtual phase band), and RIFG/RUNW gain their `digitalElevationModel` band.
    - Tests: `TestNisarGCOVRealProducts`, `TestNisarL1Geolocation` (with subset and DIMAP round trip), `TestNisarBandGeocoding`, and the Rosamond corner-reflector test on GSLC `HH_S`. That test found 17 reflectors, with a mean offset of 1.7 m W / 0.7 m S (limit 4 m). Single reflectors fall within about 20 m along range, given B's ~50 m ground-range resolution.
    - Open, SNAP limitation: BEAM-DIMAP does not persist a tie-point grid's own geocoding. A multi-size subset of a re-opened DIMAP therefore cuts `latitude_S` with A's region and misplaces B. A fix belongs in snap-engine (`DimapHeaderWriter` writes per-band geocodings for bands only).
    - Second review round (2026-11-25), fixed:
      - Subsampled or strip-crossing complex reads left lines zero-filled (`readComplexBandTile`, older bug; also RSLC/GSLC).
      - Frequency B calibration used A's incidence angle (0.6 dB at far range). Each own grid now has `incident_angle` + its tag (`incident_angle_S`), L1 and L2, and `NisarCalibrator` picks the band's grid.
      - Band Select of B-only bands kept A's scene geocoding (`BandSelectOp`).
      - Silent km-scale fallbacks are now logged; time units with a `T` separator are matched.
      - Quad-pol GCOV without HVVH no longer becomes C2.
      - The `_imag` display statistics are fixed, and the GUNW 20 m coherence and the RIFG/RUNW pixel-offset DEM are exposed.
    - SNAP fix pending merge: SubsetOp crashed (NPE in `SceneFactory.transferGeoCodingBandwise`) when the `_S` tie-point grids were deselected. Fixed under [SNAP-4385](https://senbox.atlassian.net/browse/SNAP-4385) in snap-engine branch `fix/subset-band-tpg-region` (worktree `E:\ESA\snap-engine-wt\subset-band-tpg`), with a test; committed, not yet merged.
  - [x] Found on the way, fixed for both frequencies (same branch): the L1 geolocation grid was misplaced in two ways.
    - It was stretched over the image, although it covers more than the image (2.5 km more range on current RSLCs).
    - It was read at its −500 m height layer.
    - Together these put the current RSLC about 3.5 km off and the simulated RSLC about 260 m off.
    - The grid is now placed by its `zeroDopplerTime`/`slantRange` axes and read at its 0 m layer.
  - GCOV polarimetry: the C3/C2 matrix is built for frequency A only (spec Q4), because `PolBandUtils` finds matrix bands by name and two sets would be ambiguous. Options: a reader option to pick the frequency, or `_S` matrix bands plus suffix-aware `PolBandUtils`.
  - Operators on multi-size products: decide whether the readers should offer per-frequency products (as the S1 reader does per swath) so operators that reject multi-size input work without Resample or Band Select first.
  - Metadata: `radar_frequency`, range spacing and bandwidth in the abstracted metadata describe frequency A. Expose B's own parameters, so that Calibration and Terrain Correction work on a B-only subset. On the Rosamond GSLC, B differs from A in:
    - centre frequency: 1293.5 MHz vs 1239 MHz;
    - bandwidth: 5 MHz vs 40 MHz;
    - slant-range spacing: 25 m vs 3.1 m.
  - Testing still to do: run RSLC frequency B through Calibration and Terrain Correction; this needs the metadata item first.
  - Test products in `E:\TestData\s1tbx\SAR\NISAR\`: the DHDH/QPDH GCOV, the Rosamond GSLC, and the dual-frequency RSLC `..._RSLC_036_083_D_080_2005_SHSH_...` (A+B).
- [ ] **[Bug] [Cross-repo]** Subset of NISAR products with frequencies A and B gives wrong positions or fails (added 2026-12-25). The cause is in snap-engine (`ProductSubsetBuilder`, `SubsetOp`): the tie-point grids and pixels of one frequency are used for the other. Measured with snap-engine master `7f1937b069`:
  - RSLC, any subset, also without a region: the geocoding of the scene comes from the frequency B grids. The far corner of the complete scene is about 660 km off. The bands themselves are correct.
  - RSLC, geographic region with no tie-point grids selected: the frequency A bands are 128 km off as well.
  - RSLC, polygon without a reference band: the `_S` bands are cut with the pixels of frequency A.
  - GCOV, polygon or pixel region without a reference band: fails with an `ArrayIndexOutOfBoundsException`.
  - Until it is fixed: select a reference band and keep all tie-point grids. The bands are then correct; the scene geocoding of an RSLC is not.
  - A tested fix exists in the local snap-engine branch `graph-builder-fixes` (`a1ffb009d0`, SNAP-4409; not pushed). That branch also changes `Read`, `Write` and polygons. Propose only the NISAR part, as a small PR of its own with `testLocationOfASubsetWithSeveralTiePointGeoCodings`, `testTiePointGridsOfAnotherRaster` and `testSceneOfACompleteSwathProduct`, and compare TOPSAR-Split on a real S1 IW SLC before and after.
  - Test products in `E:\TestData\s1tbx\SAR\NISAR\`: `..._RSLC_036_083_D_080_2005_SHSH_...` and `..._GCOV_036_066_A_004_2005_DHDH_...`. Check the scene geocoding at the far corner, not only the bands.
- [ ] **[Bug]** NISAR L1 RIFG/RUNW/ROFF have no geocoding for polar products (added 2026-11-24). The tie-point path in `NisarSubReader` converts with `UTM2LatLon` only, so EPSG 3413 (north polar stereographic) and 3031 (south) get none. Fix: transform any EPSG with GeoTools. Test products in `E:\TestData\s1tbx\SAR\NISAR\` (`..._RIFG_035_056_...`, `..._RUNW_035_056_...`, `..._ROFF_033_044_...`); `TestNisarCurrentProducts` marks them as known issues.
- [ ] **[Bug]** NISAR SME2 reader fails on current products (added 2026-11-24): NPE, no raster variables. The operational (provisional) SME2 layout changed completely: layers are now under `grids/algorithmCandidates/{DSG,PMI,TSR}/` (`soilMoisture`, `soilMoistureUncertainty`, `retrievalQualityFlag`, …), while the reader expects the pre-launch `Waterbody_fraction`/`Landcover`. Needs a redesign of `NisarSMEProductReader`. Test product: `NISAR_L3_PR_SME2_033_137_D_116_...h5`.
- [ ] **[Bug]** NISAR readers log about 50 "Error reading metadata Unknown type. Cannot create product data instance" warnings per current product (added 2026-11-24). Some HDF5 attribute or dataset types are not mapped to `ProductData`, so those metadata items are dropped. Find which types and map them.

- [ ] **[Bug]** RCM burst-mode (ScanSAR) SLC products are not supported (added 2026-11-25). They deliver one image per burst (`imagery/<id>_<pol>_<burst>.tif`); the reader assumes one per polarisation. It now refuses them with a clear message instead of failing on a duplicate band name (`TestEODMSRCMProductReaderLongTest.testScanSAR_CX_SLCZipIsRefusedClearly`; test product `RCM/EODMS/SLC/RCM1_OK1683816_..._SC30MCPB_..._CH_CV_SLC.zip`).
- [ ] **[Bug]** **[Cross-repo]** Subsetting the ALOS test products fails (added 2026-11-25): `ArrayIndexOutOfBoundsException: Index 9 out of bounds for length 9` from `ProductSubsetBuilder` via snap-engine `TestProcessor.createSubsetProduct`, so all 9 `testProcessAllALOS` tests in sar-op-sar-processing error. Not investigated; possibly the tie-point-grid subset (compare the ApplyOrbit→Subset stale-TPG bug found in snap-gpt-tests).
- [ ] **[Bug]** There is no RADARSAT-1 calibrator (added 2026-11-25): Calibration refuses mission RS1. `TestCalibrationOpenAll.testProcessAllRadarsat1` is ignored until one exists. (The RS1 ScanSAR Wide read failure it also hit is fixed.)

- [ ] **Sentinel-1 SLC download by burst** (new feature, added 2026-12-30; idea from [eo_tools](https://github.com/odhondt/eo_tools), MIT, `eo_tools/S1/download.py`). Fetch only the bursts that intersect an AOI instead of the whole SLC product.
  - **Today.** `TOPSARSplitOp` selects bursts by WKT, but only from a product already on disk. `DataSpaces` (sar-cloud) downloads whole products.
  - **How eo_tools does it.** It downloads the annotation files from the Copernicus Data Space (CDSE) S3 store, finds the bursts that intersect the AOI, then reads only those lines of each measurement TIFF. The bursts taken are consecutive within each sub-swath.
  - **Do not copy its output format.** Its `.partial.SAFE` keeps full-swath annotations next to a shorter TIFF. `Sentinel1Level1Directory` sizes the bands from the annotations, so it would probably reject or misread these products (not tested). Write a SAFE with consistent, trimmed annotations, or a split product directly.
  - **Open points.** CDSE S3 needs its own access keys, separate from the CDSE login that `DataSpaces` uses. Where it belongs: an operator, the Product Library, or both **[Cross-repo]**. ETAD auto-download does not match burst subsets, so the ETAD path needs checking.

## 5. Hygiene: labels, comments and tests

- [ ] **[Hygiene]** TOPSARSplit `subswath` has no valueSet; only its description was fixed. *Checked 2026-11-20, not changed: Six graph files carry 12 empty `<subswath/>` elements: four shipped (sar-op-insar-ui TOPSAR Coreg Interferogram and TOPSAR Slices Coreg Interferogram; sar-op-sentinel1-ui Sentinel1-TOPS-Coregistration and Sentinel1-TOPS-ESD-Coregistration) and two benchmark test graphs. A valueSet rejects `""` (it lets only `null` through), so first confirm that graph parsing turns the empty element into `null`.*
- [ ] **[Hygiene]** S1 ETAD Correction: the dialog labels (`S1ETADCorrectionOp.java:76-82`) differ from the GPF `@Parameter` labels.
- [ ] **[Hygiene]** HaAlphaDescriptor has a stale TODO.
- [x] **[Hygiene]** `InSARStackOverview.java:51-53`: the comment claims the C-band model constants match Sentinel-1 IW; they are ERS-era values. *Fixed 2026-11-20.*
- [ ] **[Hygiene]** TestWarpOp has only smoke tests; add tests for the CPM outlier path and the CC4P kernel through WarpOp.
- [ ] **[Hygiene]** PolarimetricDecomposition van Zyl golden values are regenerated but only run with `../testData`; check them on the test-data machine.
- [ ] **[Hygiene]** GSLC: write explicit stamps for tide and troposphere instead of relying on the Processing_Graph record that Create Stack reads (prerequisite for §7.2 items B and C).
- [ ] **[Hygiene]** Create Stack bias estimation still uses a hard-coded Copernicus DEM (see §7.2 D).
- [ ] **[Hygiene]** Back-Geocoding (added 2026-12-23, review of branch `dem-fixes`): `dem`, `isElevationModelAvailable`, `demNoDataValue` and `burstOffsetComputed` are read outside the lock but are not volatile (Terrain Flattening and UpdateGeoRef declare the first two so); a failure to load the geoid is not a `DemReadException`, so Create Stack would take it for a failed bias estimation and use zero bias; "cannot be properly interpreted" drops its cause.
- [ ] **[Hygiene]** Gaofen-3 reader: `Gaofen3ProductDirectory.java:1072` does not check for `NonValidZeroDopplerTime` and would compute a pixel position from it (added 2026-12-23, review of branch `dem-fixes`).
- [ ] **[Hygiene]** DEM failure tests (added 2026-12-23, review of branch `dem-fixes`): Back-Geocoding is tested only for loading the DEM and for the burst offset, not through a tile or the ETAD path; UpdateGeoRef has no test for the re-grid method or a partly covered tile. The checks for a failed `DEMFactory.getLocalDEM` in `TestDemReadFailure` and `TestDemFailures` are skipped with a snap-engine older than `dem-fixes`: make them unconditional once it is merged.
- [ ] **[Hygiene]** HorizontalVerticalMotion uses (0, 0) as the default reference pixel (see §7.3: a no-data reference is accepted). *2026-11-20: a no-data reference is now refused (§7.3), so the default fails loudly instead of silently.*
- [ ] **[Hygiene]** Soil moisture: `TestIEMMultiPolInverOp` still has its value check commented out (since SNAP-3562). Rebuild it like `TestIEMHybridInverOp` / `TestIEMMultiAngleInverOp` (added 2026-11-25): inputs copied from shipped-LUT rows, N=1 must return that row, plus an N=5 reference. Note the javaml KDTree keeps only the first of duplicate keys.
- [ ] **[Hygiene]** jLinda: 15 test classes and 5 RangeFilterTest methods are ignored because they need Doris `.res` files and Doris-produced binaries from the original developer's `/d2/…` tree, which cannot be regenerated without Doris (added 2026-11-25): BaselineTest, OrbitTest, SLCImageTest, AzimuthFilterTest, PhaseFilterTest, RangeFilterTest, DInSARTest, Slant2HeightTest, DemTileTest, TopoPhaseTest, FlatBinaryDoubleTest, SnaphuConfigFileTest, SarUtilsTest, TriangleInterpolatorTest, GeoUtilsTest. Rewrite them on synthetic data or SNAP-produced fixtures (raw ASAR Bam and ERS Etna scenes are in the test data), or delete them.
- [ ] **[Hygiene]** jLinda `SpectralUtils.fft2D_inplace(DoubleMatrix)` calls `realForwardFull` on a rows×cols buffer (it needs 2×rows×cols) and has no callers: fix or remove (added 2026-11-25).
- [ ] **[Hygiene]** rstb data-dependent tests check every fixture file in a class-level `@Before`, so one missing file skips the whole class, including tests that need no data (added 2026-11-25). Move the `assumeTrue` calls into the tests that use each file.
- [ ] **[Hygiene]** Tests added in the 2026-11-25 rstb/jLinda test review have no `@STTM` ticket tag (the work was on master without a ticket).

## 6. Verification still to do before release

- [ ] Open the Multi-Reference ("Split stack into multiple references") dialog in SNAP Desktop. The custom dialog is bound for the first time, after the layer.xml fix.
- [ ] Run Batch SNAPHU → SBAS Inversion end to end. The route follows from the code but has not been run on data.
- [ ] Run the PyRate Export menu graph (Batch SNAPHU → Terrain Correction → Write) on a real stack.
- [ ] Run a full reactor build and test before committing the Phase 8 changes. 24 of 25 modules passed at the final review, and the one failure is fixed.
- [ ] Refresh the help screenshots on the most-used pages (Terrain Correction, Calibration, Coregistration, Interferogram). This needs a SNAP 15 build; the candidates are listed in the Task 6 inventory.
- [ ] Release notes: carry over section 7 of `docs/reviews/javahelp-2026-11-12/phase8-parked-and-release-notes.md` (changed outputs, new refusals, label/default changes, new menu entries).

## 7. Findings from the adversarial production-readiness review (2026-11-13)

An independent review of the Phase 8 code fixes found further defects. Most predate those fixes. The three critical ones (Polarimetric Calibration co-pol imbalance, the Multi-Reference output folder, SAOCOM amplitude units) are being fixed directly and are not listed here.

Each item gives the effort (XS one line, S one method, M a few methods, L multi-file) and, where needed, the decision with a recommendation in brackets. Everything here can be tested on synthetic data unless marked **needs real data**.

The full evidence (file:line, approach, regression risk) is in the "Fixability" sections of the review reports `.superpowers/sdd/2026-11-12-javahelp-overhaul-plan/adv-review-*.md` (local workspace).

### 7.1 Coregistration and filters (jLinda, sar-op-insar-ui)
- [x] **[Bug]** CPM crashes WarpOp with IndexOutOfBounds when there are fewer GCPs than polynomial unknowns, or when the Reference and Secondary offsets are identical. Three causes: `numObservations` is kept while the lists are empty, the identity test sums `|dx+dy|` instead of `|dx|+|dy|`, and `rms` is not filled when estimation is skipped. S. *Fixed 2026-11-20: |dx|+|dy|; `numObservations` = 0 when the lists stay empty; the identity path records the offsets as residuals so `rms` is filled. Tests in CPMTest. Review round 1 (same day): CPM is invalid unless there is at least one redundant GCP (`n > u`; the outlier tests divide by `n - u`), outlier removal stops at `n = u + 1`, and WarpOp skips an invalid CPM per Secondary instead of letting it throw, which had dropped the CPM fit for every Secondary. Review round 2: that skip wrote zeros (and at exactly n = u lost the exact fit the old stack-wide fallback gave), so an invalid CPM now falls back to the plain WarpData fit for that band only; a band with no valid warp is written as no-data and `WarpData/warpValid` = 0 in its metadata. Tests in TestWarpOpTooFewGCPs. Review round 3 (2026-11-25): see the Warp fallback decision in §1; any CPM failure now falls back per Secondary, to a polynomial order the GCPs over-determine.*
- [x] **[Bug]** RangeFilterOp leaves the top and bottom (nlMean-1)/2 lines of every tile unfiltered, because `TILE_OVERLAP_Y` is never set. Pad the tile rectangle and crop. S. *Fixed 2026-11-20: the source rectangle is padded by (nlMean-1)/2 lines above and below and cropped on output. Test: output is independent of tile height for high-SNR data. Caveat: a line below the SNR threshold reuses the last good shift, and that state restarts at 0 in every tile, so low-SNR areas (water, forest) can still show tile seams. This predates the fix; a longer warm-up padding would remove it.*
- [x] **[Bug]** RangeFilterOp crashes (IllegalArgumentException) when the last tile row has fewer lines than nlMean. Fixed by the same padding. XS. *Fixed 2026-11-20 by the same padding (test: 10-line tile with nlMean 15).*
- [ ] **[Bug]** AzimuthFilterOp: the last matching band wins regardless of polarisation, so dual-pol stacks silently lose one polarisation. Loop per polarisation, as RangeFilterOp does. M.
- [x] **[Bug]** AzimuthFilterOp refuses only Sentinel-1 TOPS; SAOCOM TOPSARNarrow/Wide still pass. Also refuse modes starting with "TOPS". XS. *Fixed 2026-11-20, with a test; the decision below is still open.* Decision: other ScanSAR modes? Move the TOPS detection into a shared helper in snap-engine?
- [ ] **[Bug]** Azimuth/Range Filter maps are keyed by ABS_ORBIT. Missions without an orbit number all get 99999, so Secondaries collide and are dropped. Key by acquisition date and polarisation. S.

- [x] **[Bug]** Split stack into multiple references (MultiMasterStackGenerator): the pair products share the source product's metadata elements instead of copying them, so edits to one pair's metadata affect the others. S. *Fixed 2026-11-20 in `MultiMasterOp`: deep clones of Original_Product_Metadata and both date elements. `addElement` takes ownership, so the old code also re-parented the source's own elements into the pairs. Review round 1: each pair is now built inside its worker (under a lock on the source) and released after writing; building all pairs up front kept N metadata copies alive until the end. Pairs are not disposed, because their bands share the source's images. Review round 2: an Error in a worker (e.g. OutOfMemoryError) was not recorded by ThreadRunnable and the missing pair was reported as success; it is now wrapped and reported, and the written-pair count is checked. Review round 3 (2026-11-25): new test for a failure in a pair other than the last, which `ThreadExecutor.complete()` does not report.*

### 7.2 GSLC, Create Stack and Interferogram
- [ ] **[Bug] A.** Interferogram removes the TOPS carrier-model difference (and sets up the seam steps) only when flat-Earth or topographic subtraction is ticked. With both off, the per-burst carrier surface stays in the interferogram. Move carrier-band discovery out of `setupGSLCReferencePhase`. XS-S. Decision: this also changes natural-phase output with both flags off [yes, with a system-property escape hatch].
- [ ] **[Bug] B.** Flattened GSLC legs made with different tide, troposphere or DEM settings are not refused, and a troposphere mismatch alone leaves hundreds of radians. Stamp `gslc_solid_earth_tide`/`gslc_tropospheric_correction` in GSLCGeocodingOp and compare them in Interferogram. M. Decision: [refuse on tide/troposphere, warn on DEM, warn when stamps are missing on old products].
- [ ] **[Bug] C.** Create Stack stacks a same-grid Secondary as-is without comparing DEM, tide or troposphere with the Reference. Add a model-match check and fall through to the existing re-geocode path, which already forwards the Reference's settings. S-M, after B. Decision: re-geocode or refuse? **Needs real data** for end-to-end testing.
- [ ] **[Bug] D.** Create Stack TOPS bias estimation hard-codes the Copernicus 30m DEM. Pass the Reference's DEM settings through to Back-Geocoding, keeping Copernicus as the fallback; warn when the Reference used EGM off. S. **Needs real data** for end-to-end ESD.
- [ ] **[Bug] E.** Create Stack bias estimation and rebuild failures silently become zero bias, with nothing recorded on the product. Distinguish failure from zero, write a per-Secondary `gslc_bias_status`, and add a `failOnBiasEstimationError` option. M. Decision: [record and warn by default; fail-on-error option for gpt; Interferogram warns on FAILED].
- [ ] **[Bug] F.** Create Stack bias estimation after a failure or a cancellation (added 2026-12-23, review of branch `dem-fixes`). Since `dem-fixes`, DEM failures and cancellation stop the run instead of becoming zero bias (part of E). Still open: when `doExecute` is not called by the framework, every further tile repeats the whole estimation, including Secondaries already finished, and the second corrected GSLC is never connected or freed (remember the failure, or drop finished jobs); the non-TOPS estimators catch a cancellation and go on with the next estimator; a user cancel is thrown as an OperatorException instead of a CancellationException. S.
- [ ] **[Hygiene]** GSLC dialog drift: some labels differ from `@Parameter` labels; there are no tide/troposphere controls; the SQUARE_FINEST preview shows slant range while the operator uses ground range.

### 7.3 InSAR displacement, time series and filtering
- [x] **[Bug]** Horizontal/Vertical Motion does not propagate no-data. Where only one pass has data, the 0-filled phase/incidence still gives a finite, wrong value. Return NaN when any input is no-data or the 2x2 system is near-singular. S. *Fixed 2026-11-20: NaN where any input is NaN or its band's no-data, or where |det| < 1e-3 (asc/desc geometry gives |det| ~ 1).*
- [x] **[Bug]** Horizontal/Vertical Motion accepts a no-data (0-filled) reference pixel, so neither interferogram is referenced. This is typical at the default (0,0) corner of terrain-corrected products. Reject no-data references. XS. Decision: [keep the (0,0) default but fail loudly when it is no-data]. *Fixed 2026-11-20: a reference pixel equal to the band's no-data value is refused; the (0,0) default is kept.*
- [ ] **[Bug]** Phase to Elevation: one NaN seed makes the whole product NaN with no error, and 0-filled seeds bias the fit. Drop no-data seeds and throw on a non-finite reference height. S. Decision (optional): a robust 3·MAD seed fit (M).
- [ ] **[Bug]** SBAS: an epoch with no usable pair, or a group cut off from the reference, gets Tikhonov damping and `ok=true`. It is then written as 0 mm or an arbitrary offset and feeds the velocity fit. Use union-find on the active pairs and write NaN for disconnected epochs. M. Decision: [per-epoch NaN; optional flag band].
- [ ] **[Bug]** SBAS does not scale: two SVDs per pixel (about 10^7 flops/pixel at 100 dates) and about 600 MiB of source tiles per tile at 300 pairs. Replace with one Cholesky solve in a reused workspace (about 30-100x faster), and size tiles from the pair count. M. Keep the SVD solver as a fallback and test oracle.
- [x] **[Bug]** Stack Averaging counts per-date no-data (0) as real samples. Make the expressions validity-aware, honouring each band's own no-data value. S-M. Decision: minimum number of valid dates. *Fixed 2026-11-20: every statistic counts only dates that are not NaN and not their band's own no-data value, and divides by the per-pixel count of valid dates. New parameter `minValidDates` (default 1; Standard Deviation and Coefficient of Variation need at least 2); fewer valid dates give no-data. Tests in TestStackAveragingStatistics. Review round 2: scaled integer bands compare against the float-rounded geophysical no-data, an infinite no-data value no longer breaks the expression, and the help page documents `minValidDates` (generated parameter block refreshed). Review round 3 (2026-11-25): a band without a date in its name (e.g. `elevation`) became a virtual band referring to itself, which hung the operator, and dispose() then removed the real band from the source product; such bands are now copied unchanged, the statistic is evaluated under a temporary name, and dispose() removes only the bands the operator added. Groups are matched by name, not prefix (`Sigma0_VV` took in the `Sigma0_VV_db` dates). The output no-data value is NaN, so a standard deviation of 0 is no longer masked. Review round 4 (2026-11-25): that round only averaged bands with a `_ref`/`_sec`/`_mst`/`_slv` marker or a `_01Jan2020` date, so collocated stacks (`_M`, `_S0`), `_20200101` dates and other unmarked stacks were copied through unaveraged with no error. Grouping is again by the name without its last suffix; only a band without any suffix, or a lone band whose name does not end like a stack band (`incident_angle`), is copied unchanged, and a product in which every group is such a lone band is an error. A failed initialize removes the bands it had added to the source. New tests: collocated and numeric-date stacks, an auxiliary band, no stack bands, a failed initialize, and the virtual intensity rebuild. **Review round 5 (2026-11-25), fixed:** (1) Collocate output whose secondary had tie-point grids fails: the secondary grids become bands such as `latitude_S0`, a one-band group with a stack suffix, and renaming its statistic to `latitude` clashes with the reference tie-point grid in the target, so the whole run fails (master failed too; round 3 copied them). A group whose output name is already a node of the source or target (tie-point grid, mask, band) is now copied unchanged, with a warning naming it. (2) Two or more unmarked bands that share the part before the last underscore are still averaged together: `Sigma0_VV` + `Sigma0_VH` into `Sigma0`, `T12_real` + `T12_imag` into `T12` (as master), while a single unmarked band is an error. A group now needs at least one member whose name ends in a date or a stack suffix; others are copied unchanged. Help page updated. New tests: unmarked pairs, collocated tie-point grid bands (both fail on the round-4 code); the failed-initialize test now fails on a refused second band, since the name clash it used is no longer an error.*
- [ ] **[Bug]** Stack Averaging on i/q stacks computes SD/CV per component, which is meaningless. XS (refuse) or M (compute on intensity). Decision: [refuse non-mean statistics on i/q].
- [x] **[Bug]** Goldstein uses the first coherence band for adaptive alpha (on by default) and for the coherence mask of every interferogram pair in a multi-pair product. Match `coh<tag>` to each `i_<tag>` pair. S. Single-pair graphs are unchanged. *Fixed 2026-11-20: each `i_<productTag><tag>` pair uses `coh<tag>`; a lone coherence band is still used whatever its name; with several bands and no match, the mask fails and adaptive alpha falls back to the fixed alpha for that pair.*

### 7.4 SAR processing (Batch SNAPHU, compositing)
- [ ] **[Bug]** Batch SNAPHU: operators that copy the band image at their own initialize (MergeOp, BandSelectOp) still read zeros, because the band image is swapped in doExecute. Keep the operator image and copy the SNAPHU data in `computeTile` from the ENVI reader; reads stay lazy. M. This has been verified with a scratch probe.
- [x] **[Bug]** Batch SNAPHU on Linux: the unzipped binary is not executable, so it is rejected, re-downloaded every run, and then fails with a NullPointerException. Match the exact name `snaphu`, `setExecutable(true)` after unzip, and throw a clear IOException. S. The help page's "downloaded once and reused" is false on Linux until this is fixed. *Fixed 2026-11-20: exact name match (the archive also holds src/snaphu.c, man/snaphu.1, config/snaphu.conf.*), execute bit granted after unzip and on reuse, clear IOException when no binary is found. The grant path is only exercised on Unix (test skipped on Windows). Review round 1: an install location that is a file is never used as a download folder; a non-executable `snaphu` file is made executable, anything else gets a clear error. Review round 2: an executable selected directly may have any name again (e.g. `snaphu-2.0.6`; `.exe` on Windows), as before the exact-name change; the exact name is required only when searching a folder. Help page updated. Remaining SNAPHU findings: §10. Review round 3 (2026-11-25): a config file without a snaphu command on line 7 is an error (it used to skip SNAPHU and read an earlier run's output); SNAPHU is stopped if the run fails or is cancelled; a read-only install folder that holds snaphu is accepted (only a download needs a writable folder); the failure message names the log; the binary used is logged; progress no longer goes backwards above 100 pairs; the parameter description says the location can be the executable. New tests run a stand-in script for the exit-code and logging paths. Review round 4 (2026-11-25): a missing install location is reported before any download (it failed afterwards with a bare FileNotFoundException, or offline with a network error); tests for that and for a read-only folder without SNAPHU.*
- [x] **[Bug]** Batch SNAPHU downloads an executable over plain http with no checksum. Switch to https (the files are byte-identical; verified). XS. *Fixed 2026-11-20 (byte-identity re-checked by SHA-256 for all three archives).* Decision: pin SHA-256 hashes? [no, unless ESA publishes them].
- [x] **[Hygiene]** `sar-op-sar-processing-ui` layer.xml:431-434 registers `PyRateExportUI`, a class that no longer exists, so SNAP logs SEVERE at every start. Delete the entry. XS. *Fixed 2026-11-20.* (The help index still lists "PyrateExport (GPT operator)", but no such operator exists.)
- [ ] **[Hygiene]** Multitemporal Compositing refuses two Secondaries on the same day, and its output bands have no unit or no-data value.

### 7.5 Feature extraction, calibration and readers
- [ ] **[Bug]** Wind Field Estimation inverts the wind speed from one unaveraged, speckled pixel per 20 km frame, which gives errors of several m/s. Use the mean linear sigma0 over the frame's valid pixels, at the frame-centre incidence. S. Decision: confirm the estimator; lift the 20 m/s cap? snap-gpt-tests expected results may need regenerating.
- [ ] **[Bug]** SAOCOM noise removal is a silent no-op when no noise LUT is found or it fails to parse: an unchanged `_tnr` product is reported as success. None of the 35 local SAOCOM products has noise LUTs. XS-S. Decision: [hard-fail as RCM does], or document pass-through.
- [ ] **[Bug]** SAOCOM noise removal stretches the LUT over the current raster width, with no guard for subsets or multilooked/resampled input. Interim fix: refuse such input as RCM does (M); correct LUT sample positions **needs real data**.
- [ ] **[Bug]** SAOCOM TOPSAR: noise LUTs are keyed by polarisation only, so per-swath LUTs overwrite each other. Interim fix: refuse duplicate-polarisation LUTs and TOPSAR modes (S); per-swath keying **needs real data**.
- [ ] **[Bug]** RCM reader file filter is looser than decode: it accepts any `manifest.safe` (including S1) and lowercase `rcm*.zip`. The help says "select the product folder", but the import dialog only picks files. Tighten `accept()`; optionally allow folder selection. S. Decision: [allow folder selection].

**Found by snap-validation (ICEYE, added 2026-12-28).** Measured on SNAP 15 with ICEYE open data (COG + JSON) and four older HDF5 deliveries.
- [x] **[Bug]** ICEYE COG SLC phase: i and q are the cosine and sine of the raw 16-bit phase count; the file's phase SCALE (9.59e-5) and OFFSET (-pi) are ignored (`IceyeOpenDataSLCReader.java:49-66`; the reader applies the items to the amplitude band only). Every complex result from a product with integer phase is wrong (SM, SLH and SLED scenes tested). The phase band's no-data value 99999 also wraps to 34463, a valid phase. Case `iceye_calibration_formula`. S. *Fixed 2026-12-28: the reader applies SCALE and OFFSET to each band, and integer phase has no no-data value.*
- [x] **[Bug]** ICEYE COG SLC: i and q are virtual bands. DEM-Assisted-Coregistration skips virtual bands and resamples amplitude and wrapped phase instead, so Interferogram stops with "no reference band pair found". Offer real i and q bands in the reader, or handle this in the operator. Case `iceye_insar_tenerife_sm`. S-M. *Fixed 2026-12-28 in DEM-Assisted-Coregistration: it resamples virtual i and q and writes them as real bands.*
- [x] **[Bug]** ICEYE COG amplitude: `amplitude_mapping` in the JSON is never read. Products stored as amplitude to the power 0.25 come out too dark: -42 dB (SLF) and -35 dB (SLEDF). Case `iceye_slc_vs_grd`. S. *Fixed 2026-12-28.*
- [x] **[Bug]** ICEYE COG timing: the line time interval is derived from `proj:shape[0]` (`IceyeOpenDataMetadata.java:221`), but the order of `proj:shape` varies between products. Two SLCs get 6.5 times the true interval, GRDs up to 1.4 times. Take it from the raster size. Case `iceye_geometry_vs_isce3`. S. *Fixed 2026-12-28: taken from the raster size.*
- [x] **[Bug]** ICEYE HDF5 spotlight: the Doppler centroid is fixed at 0 (TODO, `IceyeSLCProductReader.java:479`) although the file holds it (-1500 to +2490 Hz over a Rotterdam scene). Case `iceye_insar_rotterdam_spot`. S. *Fixed 2026-12-28: fitted to the estimates in the file; `TestIceyeSpotlightDoppler`. Files from 2019 hold no estimates; their image is centred on half the line rate. ICEYE Open Data spotlights get the model too, except those of the `ICEYE_I` processors (see below).*
- [x] **[Bug]** DEM-Assisted-Coregistration leaves the second image empty over high ground, without a warning: on an ICEYE stripmap pair over Teide it fills 100 % of the pixels at 250-500 m, 13 % at 750-1000 m and none above 1500 m (3 % of the image). It takes DEM points only around each tile's place in the product's own geocoding, plus "Tile Extension" (default 50 %, `DEMAssistedCoregistrationOp.java:95`); at 0.9 m range spacing a tile is about 1 km wide and relief moves the true position by more than that. Size the extension from the DEM's height range, and warn when a tile stays empty. Found with the two SLC reader defects corrected in the graph. M. *Fixed 2026-12-28: the DEM area of a tile now covers the tile at the lowest and the highest terrain height, also for a projected DEM and across the 180 degree meridian, and a tile without any DEM point is reported in the log.*
- [x] **[Bug]** The shipped spotlight coregistration graph (`SpotlightCoregistration.xml`) misaligns an ICEYE spotlight pair by -33 to +30 lines and up to 3 samples, varying over the image, although one constant shift (11 samples, 18 lines) aligns it. The warp fit fails its own test in azimuth (85172 against a limit of 10), but SNAP only logs a warning and carries on. Refuse or fall back to a constant shift when the test fails; match on complex data where the pair is coherent. Case `iceye_insar_rotterdam_spot`. M. *Fixed 2026-12-28. Cause: the two images differ 3 % in line interval, so the offset runs to 409 lines at the image ends and a 128-line search finds only false matches; six of them then fitted the six-coefficient polynomial exactly. Cross-Correlation now starts from the position the orbits give, and Warp refuses a fit that a few leftover matches make by chance. Stacks that are cut after CreateStack, or already warped, keep the old start position.*
- [x] **[Hygiene]** The ICEYE HDF5 reader given a .tif fails with a bare NullPointerException. XS. *Already fixed: it reports that no HDF5 file was found.*
- [x] **[Bug]** The ICEYE HDF5 reader and the older GeoTIFF GRD reader did not mark the line times as bistatic-corrected, so Terrain Correction corrected them again: 2.2 ms, 15 m along track, on every such product. The corner coordinates in the files fit their own line times. *Fixed 2026-12-28. GRDs of processor 1.11 are not corrected, so the GRD reader decides from each file's first line and corners.*
- [x] **[Bug]** CreateStack set the secondary to zero wherever the reference's i was 0, although q was not (since `8208df07e`, 2026-05-21): 2-3 % holes in a stack of 16-bit SLCs whose image sizes differ. *Fixed 2026-12-28: a complex sample is empty only when i and q are both 0.*
- [x] **[Bug]** Interferogram, Coherence and Topographic Phase Removal put an external DEM file half a cell too far north-west: `TopoPhase.getDEMTile` took the position of a cell's corner for that of its sample. Built-in DEMs are not affected. Over Teide (30 m DEM, perpendicular baseline 170 m, X-band) this alone gave 0.65 rad of phase that follows the terrain. *Fixed 2026-12-28: `TestTopoPhaseExternalDem`.*
- [ ] **[Bug]** `SARPosition.getPosition` rejects points just outside the first and last line and the first sample, so DEM-Assisted-Coregistration leaves a strip of up to one DEM cell empty at the image edge: about 120 lines for a 30 m DEM and 0.25 m lines. S.
- [ ] **[Decision]** The slant-range polynomial in ICEYE GRD metadata does not fit the GRD image: SNAP's terrain-corrected GRD lies up to 926 m (stripmap) or 145 m (spotlight) from the terrain-corrected SLC, growing with range. This is an error in ICEYE's metadata; SNAP could derive the slant range from the RPCs instead. Case `iceye_slc_vs_grd`.
- [ ] **[Decision]** ICEYE documents SLC as beta0 and GRD as sigma0, but in six of seven scenes the raw powers are equal, so SNAP's sigma0 differs by sin(incidence), 3 to 7 dB, between the two. Ask ICEYE which one is right.
- [ ] **[Bug]** Interferogram, Coherence and Topographic Phase Removal (`TopoPhase`) read a projected external DEM as if it were a latitude and longitude grid: heights 100-250 m off their place in UTM. Read from the source, not measured. M.
- [ ] **[Bug]** ICEYE Open Data spotlights from the `ICEYE_I` processors: the centroid polynomials in the metadata do not fit the image (TGTYJD: no ramp, 5168 Hz/s stated; D59J8T: about 1 kHz, -29 kHz stated). The reader leaves the model out, so Demodulate stops with a clear error. Ask ICEYE. S.
- [ ] **[Bug]** The older ICEYE GeoTIFF SLC readers (CPX, AML) write a spotlight Doppler model of the wrong length and sign and ignore the bands' scale and offset. The `function` item of `amplitude_mapping` is ignored too. S-M.
- [ ] **[Hygiene]** CreateStack: a no-data value other than 0 is not considered in the test for empty complex samples, and `VALIDITY_PROBE_CACHE` is never released. XS.

### 7.6 Polarimetry
- [ ] **[Bug]** Polarimetric Parameters: the C2 channel pair falls back to HH/VV unless the metadata lists exactly two polarisations. BandSelect keeps all four tags, so an RS2 quad cut to HH+HV reads HV as VV, without warning. Have Polarimetric Matrices write a `polsar_channels` attribute from its source bands and use it first. M (L if BandSelect's metadata tags are also fixed). Decision: [raise when the pair is ambiguous]; add a `c2ChannelPair` override for old products?
- [ ] **[Bug]** Polarimetric Calibration (Ainsworth) has no convergence or divergence check. At co-pol coherence 0.95-0.98 the cross-talk error grows with iterations and can corrupt HV/HH by 5 dB. Track the residual per pass, keep the best iterate, stop when it grows, and warn on low conditioning (kappa). S-M. Decision: kappa threshold; warn or raise.
- [ ] **[Hygiene]** Polarimetric Calibration: add optional parameters for an externally measured (corner-reflector) co-pol imbalance f.
- [ ] **[Hygiene]** `docs/reviews/javahelp-2026-11-12/polcal_port.py` still ports the old estimator; update it or mark it historical.

**Found by snap-validation (speckle and polarimetry, added 2026-12-28).** Measured on SNAP 15 (2026-12-27) unless marked as read from the source.
- [x] **[Bug]** Shipped graphs failed at start with `Unknown element 'outputDNBand'`: that Calibration parameter was withdrawn in 2016, but nine graph files still set it, four of them in the Radar menu (H-a Alpha Classification, Calibrate, Sentinel1SLCtoGRD, UrbanDetection). *Fixed 2026-12-28: removed from the graphs; `TestShippedGraphs` checks every shipped graph.*
- [x] **[Bug]** GPF refused 40-odd nodes in other shipped graphs: withdrawn parameters, `initialOffsetMethod` ORBIT, the Speckle-Filter name Mean, band lists in an old nested form, fixed band names, the Copernicus DEM in Terrain-Mask. *Fixed 2026-12-29: `TestShippedGraphs` (sar-test-stacks) puts every node of every shipped graph through GPF's own converter.*
- [ ] **[Hygiene]** Five shipped graphs use operators that no longer exist, and nothing refers to them: StitchTileGraph, UnwrapTileGraph, MultiInputStackAveragingGraph, UrbanDetectionArchiveWriter, unwrapped_phase_dem. Delete them, and `internal/ReadWriteGraph.xml`, whose Write node has no source. XS.
- [ ] **[Bug]** Terrain-Mask (snap-engine, `TerrainMaskOp`) does not offer the Copernicus DEMs. The graphs use SRTM 1Sec HGT until it does. XS.
- [x] **[Bug]** Generalized Freeman-Durden always called the stronger mechanism surface, so surface and double bounce were swapped where double bounce dominates. *Fixed 2026-12-28: the surface is the mechanism with alpha below 45 degrees.*
- [x] **[Bug]** General Wishart passed C3 to Generalized Freeman-Durden, which expects T3, so its starting categories were wrong for that choice. *Fixed 2026-12-28; `TestGeneralWishartDecomposition`.*
- [x] **[Bug]** Compact-pol M-Alpha wrote the square roots of the powers that its help, Javadoc and band unit (intensity) describe. *Fixed 2026-12-28: it writes the powers, so its values differ from earlier releases.* M-Chi and M-Delta still write amplitudes, as documented, but their band unit says intensity.
- [ ] **[Bug]** With `estimateENL` on (the default), the Lee and Gamma Map speckle filters estimate the looks per processing tile. A strong target or edge in the tile turns the whole tile into a plain mean, and the result depends on the tile layout. On the Rosamond GRD both equal Boxcar exactly and lose 9 dB on the corner reflectors. M.
- [ ] **[Bug]** The polarimetric Improved Lee Sigma filter biases the matrix by 27 % of the span on a uniform scene. IDAN: 12 % polarimetric, and -1.9 dB single-channel, both at 1 look. M.
- [ ] **[Bug]** Decomposition output bands declare 0 as no-data, so a valid 0, or 0 dB, reads as missing (`PolarimetricDecompositionOp.java:393`). S.
- [ ] **[Bug]** Freeman-Durden volume power is not limited to the span where volume exceeds HH or VV: up to 3.2 times the span on a RADARSAT-2 scene (2.5 % of pixels). PolSARpro resets it to the span. S.
- [x] **[Bug]** Low impact, ideal targets only: compact-pol M-Chi and M-Delta (volume band) and H-Alpha entropy were NaN for fully polarised pixels; Cameron tau was 45 or 90 degrees instead of 0 for dihedrals at 22.5 or 45 degrees. *Fixed 2026-12-28 in `StokesParameters`, `HAlphaC2`, `CP_HAlpha` and `Cameron`.*
- [x] **[Bug]** Supervised Wishart on quad-pol data: T13 of the training centres overwrote T23's place and was lost, and only the upper half of each centre was filled, so determinant and inverse were wrong. It also crashed at the right and bottom edge for bands held in memory. *Fixed 2026-12-29, so quad-pol class maps differ from earlier releases; `TestSupervisedWishartClassificationOp`.*
- [x] **[Bug]** Freeman-Durden and General Wishart failed with `Index -1` when no pixel was dominated by one of the mechanisms (open water has no double bounce) or when pixels were NaN. *Fixed 2026-12-29; `TestWishartMissingCategory`.*
- [ ] **[Bug]** Read from the source, not measured: General Wishart's index coding has entries for classes 1-30 only, its Cloude choice swaps volume and double bounce, and with C4 or T4 input its averaged matrix stays zero. S-M.
- [ ] **[Bug]** Read from the source, not measured: MF3CC ignores `compactMode`; Cameron compares whole band names, so its bands stay empty on a stack; the circularity in `StokesParameters` is 0 for pixels without power. S.
- [ ] **[Hygiene]** Several angle bands (MF3CF/MF4CF/MF3CC theta and tau, RVOG alphaS in radians) carry the unit "intensity". S.
- [ ] **[Decision]** Cloude-Pottier zone numbers follow SNAP's "PolSARPro definition" by default, not the 1997 numbering. State it in the help.

---

## 8. Memory efficiency (workstream)

**Spec:** [`superpowers/specs/2026-11-17-memory-efficiency-design.md`](superpowers/specs/2026-11-17-memory-efficiency-design.md) covers the metric definitions, the workflow suite W1–W7, the measurement architecture, the suspect table with fixes and tests, the phases P0–P4 and the guard rails.

**Update 2026-11-20.**
- The release-time minimum-heap and wall-time measurement (the "heap sweep") is now built in **`snap-validation`**, not snap-gpt-tests. The initial pass covers S1 only, for the four scorecard features (W1 GRD→TC, W2 TOPS InSAR, GSLC).
- W3 (S1 stack) and W5 (SBAS) can be added later as efficiency-only rows. W4 and W6 (non-S1) wait until those missions join. W7 (Desktop) stays here.
- The P2 local fixes come after the T1 contract scaffold exists, because they use its tile-size invariance check.
- See §9.0 for the overall order.

**Update 2026-11-30 (measured on AWS, m6id.2xlarge, against reference `15.0.0-20261129-ref`).**
- **Merged:** SNAP-4396 (microwave-toolbox #176: the S1 GRD measurement band no longer cached whole in heap when the SAFE zip stores it deflated; allocation-free Terrain Correction `getSamples`; bounded `OrbitStateVectors` cache; per-thread SRGR coefficient scratch) and SNAP-4395 + DEM budget (snap-engine #661: allocation-free resampling, `getElevation` and `getEGM`; unboxed `DEMFactory`; `FileLandCoverTile` eviction; the DEM disposal race and `CopernicusBlockBudget`, §2).
- **Result vs the 20261127b installer:** all correctness values identical; run time −13% calibration, −14% grd_tc, −16% tops_insar, −18% tops_insar_no_esd, −16% tops_insar_etad, −10% gslc; `grd_tc` minimum heap 2304 → 1792 MB, others unchanged.
- **Reference now records a noise band** (`heap_boundary_repeats: 2` in snap-validation's `cloud.yaml`): ETAD's minimum heap varies 1280–1536 MB and gslc's 1024–1280 MB between runs, so compare bands, not single numbers.
- **What sets `grd_tc`'s heap now** (OOM dump at 2048 MB): JAI tile cache ~360 MB (its 25% share), the DIMAP write cache ~370 MB (see the open item below), image rasters ~170 MB; the DEM blocks are now budgeted. A test with `-XX:G1HeapRegionSize=8m` (to stop 1–2 MB tiles being humongous) did not lower `grd_tc` and raised the TOPS chains by 256–768 MB; not pursued.
- [ ] **Faster SRGR ground-range solver** (SNAP-4398, branch `perf-srgr-groundrange`, uncommitted). `SARGeocoding.computeGroundRange` did a binary search with ~20 polynomial evaluations per output pixel, about 25% of GRD Terrain Correction CPU (JFR). Replaced by a safeguarded Newton solver converging to the exact root (~4 evaluations). The old search returned the first midpoint within 0.1 m slant range, so it carried up to 0.1 m / sin θ of ground-range error (0.021 px at 10 m); the new result is more accurate by exactly that. AWS: `grd_tc` 151/145 → 131/131 s (−11%), heap and other features unchanged. On merge, update `TestRangeDopplerOutputDigest`'s expected digests (new values in the branch notes; Sigma0 moves 0.009 dB mean, 0.26 dB max, 16 swath-edge pixels become no-data).
- [ ] **[Decision] [Cross-repo]** **Bound the DIMAP write cache.** `VariableCache` holds 128-line full-width blocks per band until every tile across the image has filled them (17.6 MB each for `grd_tc`'s 34k-wide output; 11 pending per band at OOM). With `snap.dataio.writer.dimap.useCache=false`, `grd_tc` drops 1792 → 1024 MB (with the DEM budget) at the same run time on local NVMe, outputs identical. The cache was added for write speed (SNAP-1324), so a bounded cache (cap the pending bytes, write the rest directly) is preferable to switching it off. Parked by decision 2026-11-30.

**Problem.** Users report that SNAP needs too much memory, and that this hurts performance: GC thrash, swapping, OOM on 16 GB laptops. Today nothing measures it. `microwavetbx-benchmark` records only time. `snap-gpt-tests` records process `memory_max`, but under a fixed `-Xmx` the RSS reflects the heap setting, not what the workflow needs.

**Metric.** The number that matches the complaint is the **minimum heap a standard workflow completes in**, plus the wall time at 4, 8 and 16 GB. Track both per release, and treat any increase as a regression.

### 8.1 Measure first
- [ ] Define the **memory budget suite**: about six workflows that cover what users actually run.
  1. S1 GRD → Calibrate → Speckle → Terrain Correction.
  2. S1 IW SLC pair → TOPS coregistration → Interferogram → Deburst → Terrain Correction.
  3. A 10-date S1 SLC stack (GSLC and classical).
  4. An RS2/RCM quad-pol → Decomposition → Wishart classification.
  5. SBAS on 100 dates.
  6. Open a large product in SNAP Desktop, then view and pan it.
- [ ] Add a **heap sweep** runner: run each workflow at `-Xmx` 2/3/4/6/8/12/16 GB and record pass/fail, wall time and GC time (from `-Xlog:gc`). Then find the minimum heap by bisection. M. **Now built in `snap-validation`** (plan Tasks 6, 7 and 11): a 256 MB ladder from 1 GB, starting at the baseline's value, with an output-equality check per rung.
- [ ] Add peak heap-after-GC, allocation rate and GC-pause share to `microwavetbx-benchmark` (`Benchmark.java` currently writes runtimes only). Use the `GarbageCollectorMXBean` and `MemoryPoolMXBean` peak usage. S.
- [ ] Profile every suite workflow once with **JFR** (allocation profiling, old-object sample) and take a heap dump at peak. Rank the retainers by class and owner (operator, reader, cache, metadata). This ranking replaces guesswork. M.

### 8.2 Known suspects (found by code scan; confirm with 8.1 before fixing)
- [ ] **[Bug]** **ESD sets tops_insar's minimum heap (measured 2026-11-25 with heap dumps and JFR on AWS, SNAP 15.0.0-20261124).** At 8448 MB Xmx, 5.4 of 5.9 GB live is 20 × 268 MB `ComplexDoubleMatrix` buffers. In the OOM dump at 7424 MB it is 26 of them, 7.0 GB. Tiles are only about 0.23 GB. They come from range-offset estimation (`SpectralDiversityOp.crossCorrelatePair`), which runs one task per burst on a pool of 2×cores threads. Each task goes through `CoregistrationUtils.crossCorrelateFFT:349` → `SarUtils.oversample`, which oversamples a 32×32 chip 128× to 4096² complex. `SpectralUtils.fft2D_inplace` and `invfft2D_inplace` then make transposed copies, so each task peaks at about 0.9 GB. Peak heap therefore grows with burst count × core count, not with image size. Fixes in priority order:
  - (a) Upsample only around the peak with a matrix-multiply DFT (Guizar-Sicairos), or oversample a small chip. This saves about 5–7 GB, and because it is in jlinda, `CrossCorrelationOp`, `RangeShiftOp` and `OffsetTrackingOp` benefit too.
  - (b) Drop the transposes, since jblas is column-major and `DoubleFFT_2D(columns, rows)` works on its data directly. Take the argmax without the `getReal()` copy.
  - (c) Cap the concurrency in `crossCorrelatePair`.
  - (d) **Correctness:** the 7424 MB run's OOMs were lost and the step reported "done". The cause is that snap-engine's `ThreadExecutor.complete()` only checks the last submitted task, and only for an `Exception` (see 8.4). Errors must fail the operator.
  - **Status 2026-11-25 (branch mem-efficiency):** (a), (b) and (d) are implemented.
    - (a) is `SarUtils.oversampledPeak`, used by both `CoregistrationUtils` cross-correlation paths. It searches ±1.5 samples around the chip maximum, and tests check it finds the same peak as the full `oversample` grid.
    - (b) removes the transposed copies from `SpectralUtils.fft2D_inplace` and `invfft2D_inplace`. This also fixes the forward FFT for non-square matrices, which was wrong before (its tests were `@Ignore`d and now pass). That changes PhaseFilter output only where a block is non-square.
    - (d) is `SpectralDiversityOp.WorkerFailures`.
    - **Confirmed on AWS (memory only):**
      - ESD now completes at 7424 MB, where it ran out of heap before; peak 5849 MB post-GC (`20261125T141329Z-diag-esdfix-tops_insar-7424`).
      - It also completes at 5120 MB, with a peak of 4740 MB (`20261125T141403Z-diag-esdfix-tops_insar-5120`).
      - In the 5120 MB dump, `double[]` is down from 5.49 GB to 0.16 GB, and live heap from 5.87 GB to 2.29 GB. What remains is mostly tile data (float and short), with a tile cache of about 1.3 GB.
      - Still to do: a full `sv cloud launch` with the overlay, to get the new minimum heap and check correctness.
  - (e) In the write phase (`performRangeAzimuthShift`), reuse flat buffers in place of five `double[h][w]` per tile, and cache the FFT plan or pad h to a power of 2. This step is mostly churn and may become the binding step after (a) and (b). Get a dump of this phase to confirm.

  Evidence: `sv cloud diagnose` batches `20261125T043557Z-diag-tops_insar-8448` and `20261125T043620Z-diag-tops_insar-7424`. S–M.
- [ ] **[Bug]** Whole-scene arrays in operators that should be tiled:
  - `GeneralWishart` and `FreemanDurdenWishart` hold `int[H][W]` + `double[H][W]` (about 1.2 GB for a 10k×10k scene). Train the clusters on a sample, then classify per tile. L.
  - `ForestAreaClassificationOp` holds a full-scene `byte[H][W]` mask.
  - `RangeDopplerGeocodingOp:1192` holds a full-scene `layoverShadowMask` (about 425 MB for an S1 GRD). Compute it per tile with an overlap margin.
- [ ] **[Bug]** `EmpiricalTropoCorrectionOp:308-309` fetches the whole phase and coherence image with `getSourceTile(0,0,W,H)` just to subsample it with a stride. The comment there says it reads stride rows, but it does not. Read the stride rows (or a decimated image). S.
- [ ] **[Bug]** `ETADUtils:436` and `TerraSarXProductDirectory:703` call `readRasterDataFully` on bands. Check the sizes; if they are large, read them lazily or by region.
- [ ] **[Bug]** SBAS: about 600 MiB of source tiles per tile at 300 pairs (already in §7.3). Size tiles from the pair count.
- [ ] **[Decision]** **Metadata duplication.** 118 operator classes copy the full metadata tree. For S1 SLC (annotation, calibration and noise vectors) that tree is tens of MB, and every node in a graph holds its own copy. Measure the share of the heap. If it matters, the options are copy-on-write or shared read-only `Original_Product_Metadata` in snap-engine **[Cross-repo]**, or slimming what S1/RCM readers load eagerly.
- [ ] **[Decision]** **Competing caches.** The JAI tile cache, the snap-engine `ProductCache` (heap-scaled budget since its accounting fix), DEM tile caches (per operator instance?) and orbit caches each size themselves on their own. Consider one memory governor that splits the heap: a cache budget plus working-set headroom. **[Cross-repo]** for JAI and ProductCache.
- [ ] **[Bug]** Lifecycle leaks: an operator chain is not disposed after a graph or a Desktop action, so DEM caches and metadata copies stay reachable. The `sar-test-stacks` OOM showed this class of leak. Audit the Desktop "Run" path and the batch-processing path for `dispose()` of intermediate products. M.
- [ ] **[Hygiene]** Check data types: bands or intermediates kept as float64 where float32 is enough; i/q stored as two float32 where int16 would do in reader-backed products; tile sizes that span the full width on S1 (a 25k-wide row of tiles × bands × threads).
- [ ] **[Decision]** Defaults that ship to users: the `-Xmx` fraction in snap.conf and gpt.vmoptions, the JAI cache size and the tile size. Review them against the 8.1 results and publish a short "how much memory do I need" table per workflow.

### 8.3 Guard rails
- [ ] **Bounded-heap tests**: run each suite workflow on a cropped fixture at a fixed small `-Xmx` (e.g. 1.5 GB) under `LongTestRunner`. If a change needs more memory, the test fails. M.
- [ ] Add an **ArchUnit or grep check** in CI that flags `getSourceTile(..., new Rectangle(0, 0, width, height))` and `new X[height][width]` for scene dimensions in operator code. Allow listed exceptions. S.
- [ ] Add the minimum-heap and wall-time results to the release notes per release, so users can see the trend.

### 8.4 snap-engine core **[Cross-repo]** (code survey 2026-11-24; confirm with 8.1 before fixing)
- [x] **[Bug]** `ThreadExecutor.complete()` checks only the last submitted `ThreadRunnable` for an error, and `ThreadRunnable.run` catches only `Exception`. So failures in other tasks, and any `Error` (including OutOfMemoryError), are dropped silently, and callers carry on with partial results. Found through ESD (8.2), but every caller is affected. Fix: record failures from all tasks, catch `Throwable`, and rethrow from `complete()`. S. *Fixed on snap-engine master (perf-engine-fixes, #660): `ThreadRunnable` catches `Throwable` and `complete()` collects the failures of all tasks.*

Read-only survey of snap-engine `master` (2e1c979ce5): data model, GPF runtime and I/O. Items marked *verified* were checked against the code; the rest are survey findings not yet checked. Paths are relative to snap-engine.

**Quick, safe fixes**
- [x] **[Bug]** *Verified.* The external-DEM line cache never evicts. `FileElevationTile.updateCache` calls `linesCache.setObject(i, null)` with `i` = the list position (always `maxLines`), not the line number. Also, `CachingObjectArray.setObject` writes only into an empty slot. So eviction does nothing, and a user's external DEM ends up on the heap line by line. `FileElevationModel.getElevation` is also `synchronized`. S. *Fixed on snap-engine master (SNAP-4391, #660): `FileElevationTile` evicts by line number with `CachingObjectArray.removeObject`; the same fix for `FileLandCoverTile` in SNAP-4395 (#661).*
- [x] **[Bug]** *Verified.* `GraphProcessor.executeGraph(Graph, pm)` calls `graphContext.dispose()` outside the `finally`. A failed graph keeps its operators, products and cached tiles until finalization. S. *Fixed on snap-engine master (#660): disposed in `finally`.*
- [x] **[Bug]** *Verified.* `TiePointGrid.getRasterData()` caches a float array interpolated to full scene size (about 1.7 GB at 25k×17k). Neither `TiePointGrid.dispose()` nor `RasterDataNode.dispose()` releases it, and there is no `unloadRasterData` override. Also check which mtbx operators and readers call `getRasterData()` on tie-point grids. S. *Fixed on snap-engine master (#660): `TiePointGrid` overrides `unloadRasterData()` and `dispose()` releases the grid and its cos/sin grids. The mtbx caller audit is still to do.*
- [ ] **[Decision]** *Verified.* gpt's tile cache defaults to a fixed 512 MB (`CommandLineArgs.getDefaultTileCacheSize`), overriding the 25%-of-heap default in `SystemUtils`. One row of 512 px tiles for one float band at S1 width is about 51 MB, so long chains evict tiles and recompute them. Scale it from `maxMemory` (0.4–0.5 for headless gpt) and warn when it is too small for parallelism × bands × tile size. Note: snap-validation runs gpt with a fixed `-c 4096M` (`tile_cache_mb` in its machine config) at every heap rung. Its low-rung MinHeap numbers are therefore partly a cache effect (for example, grd_tc 6144 MB includes up to 4 GB of cache), not the working set. Decide whether the cache scales with the rung or stays pinned. S.
- [ ] **[Bug]** WriteOp's `OperatorImage` gets a destination tile that is never filled and is put in the tile cache. `WriteOp.removeFromCache` removes only the upstream tile, so junk output tiles push out useful ones. `getSourceTile` also copies. Give the output node no tile cache. S.
- [ ] **[Bug]** `GeoCodingFactory` (pixel geocoding) keeps 2–3 full-scene copies of lat/lon: `loadRasterData()` without unloading, plus `getGeophysicalImage().getData()`, plus the `double[]`. Read straight into the `double[]` and unload, as `RasterUtils.loadGeoData` already does. S.
- [ ] **[Bug]** *Verified.* `PixelGeoIndexInverse.clone()` copies the whole TreeMap index at every geocoding transfer. The index is read-only after initialization, so share it. Building it also boxes a `Long` per pixel. S.
- [ ] **[Bug]** `Band.readRasterData` fallback allocates the full scene twice (`getData(rect)`, then a copy). Use `copyData` into a raster that wraps the target array. S.
- [ ] **[Bug]** Lifecycle leftovers: `ProductNodeList.removedNodes` keeps removed bands and metadata until the product is saved, which in GPF is a leak. `resetValidMask()` drops the mask image without disposing its tiles. `dispose()` does not clear `stx`. `ProductCache`/`CacheManager` accounting double-subtracts and is unsynchronized (only the netCDF reader uses it). S–M.

**Structural (design note first)**
- [ ] **[Decision]** *Verified.* **Metadata deep copy per node.** `ProductUtils.copyMetadata` calls `createDeepClone()` on the whole tree, about 100 B per attribute plus about 500 B per empty element (two `ProductNodeGroup`s, synchronized lists). There is no way to share it, because every node has a single owner. This is the engine side of §8.2/spec §7.1: shared read-only `ProductData`, a lazy copy-on-write `MetadataElement`, and cheaper empty groups. M–L.
- [ ] **[Decision]** *Verified.* **A DEM model per operator.** `DEMFactory.createElevationModel` makes a new model on every call. Each one has its own LRU of up to 60 tiles (Copernicus is about 49 MiB per tile, so up to about 3 GB worst case). Use a shared, reference-counted model per (DEM, resampling) with a byte budget, folded into the cache governor in §8.2. Tiles are also filled row by row through the synchronized GeoTIFF reader. M. *Partly done 2026-11-29: each Copernicus model now has a byte budget over its blocks (`CopernicusBlockBudget`, §2); the model is still created per operator, and other DEM types still bound only by tile count.*
- [ ] **[Decision]** **Tile scheduling and recompute.** When one band's tile is evicted, tile-stack operators recompute every band. The `OperatorExecutor` default `SCHEDULE_ROW_BAND_COLUMN` makes this worse (WriteOp already uses `ROW_COLUMN_BAND`). Make `ROW_COLUMN_BAND` the default. Remove finished rows of intermediate images during a run, instead of relying only on LRU. M.
- [ ] **[Decision]** **Avoid copies on the tile path.** `getSourceTile`, `VirtualBandOpImage` and `ProductIO.writeRasterDataFully` call `getData(rect)`, which always copies, even for exactly one cached tile. Use `getTile` wrapped read-only, behind a flag, because a misbehaving operator could otherwise corrupt the cache. M.
- [ ] **[Decision]** **I/O throughput:**
  - The GeoTIFF reader is synchronized per file and decodes every band to return one. int16 reads go through `double[]`.
  - The BigGeoTIFF writer writes the whole product on the first call while holding the WriteOp writer lock, so the graph runs on one thread. It uses LZW without a predictor by default.
  - The GDAL COG path uses the `MEM` driver, so the whole product sits in native memory, and it calls `allocateDirect` per tile.
  - The DIMAP write cache copies into 128-line full-width blocks, with no-data filled per pixel. *Measured 2026-11-30: worth 768 MB of `grd_tc` minimum heap; see "Bound the DIMAP write cache" in the §8 update.*
  - The DIMAP reader reopens the stream on every tile.
  - Each needs a benchmark before and after. M each.
- [ ] **[Hygiene]** Per-pixel slow paths:
  - The `ProductSubsetBuilder` polygon test allocates JTS objects per pixel.
  - jexp is interpreted per pixel and the term is cloned per tile.
  - `AbstractBand.getPixels` calls a virtual method per element.
  - Name lookups are linear.
  - Zero-code mitigation: `-XX:+UseStringDeduplication` for duplicated metadata names.

### 8.5 CPU: `FastMath` → `Math` **[Cross-repo]** (measured 2026-12-03)
- [ ] **Switch commons-math3 `FastMath` back to `java.lang.Math`, except `hypot`.**
  - **Why.** On JDK 21, `Math` is faster than `FastMath` for every function SAR code uses, because HotSpot now compiles most of them as intrinsics. `FastMath` was faster only on old JDKs. This was found while profiling Inverse-PFA (Umbra, SNAP-4345), where `cosh` and `exp` in the sinc kernel were about 75% of the CPU time.
  - **Measured** with snap-engine `snap-core/src/test/java/org/esa/snap/core/util/math/FastMathTest.java` on JDK 21.0.5. The figure is FastMath time / Math time; 1 means equal speed. The previous version of that test was invalid: it discarded its results, so the JIT removed the calls; it used arguments up to 8e7, which hit NaN, overflow and saturation paths; and it had no warm-up.

    | FastMath / Math | Functions |
    |---|---|
    | ~1.7–2.6× | sin, cos, tan, atan, atan2, log, exp, cosh, tanh |
    | ~4× | log10 |
    | ~6–7× | asin, acos, pow(x, y), floor |
    | ~30× | `pow(x, 2)` (`Math.pow` special-cases it) |
    | 1.0 (same) | sqrt |
    | 0.8–1.25 (a tie) | hypot |

    Both libraries are within 1 ulp of `StrictMath` everywhere. The test's `accuracy` check runs on every build. To get the timings, run with `-Denable.long.tests=true`.
  - **Scope.** In microwave-toolbox, non-test code uses `FastMath` in 108 files. The most used calls are pow (200, 53 of them `pow(x, 2)`), sin (160), cos (112), acos (35), exp, sqrt, tan, asin and atan2. snap-engine uses it in 11 files, mostly cos, sin, pow and atan. hypot appears in 2 microwave-toolbox files; leave those on `FastMath`, since keeping or switching makes no difference.
  - **Risk.** `Math` is allowed to differ from the exact result by up to 1 ulp, and its intrinsics can give different last bits on different CPUs. `FastMath` is pure Java, so it gives the same bits everywhere. Expected-output digests (for example `TestRangeDopplerOutputDigest`) will move once and need rebasing. A cross-platform regression comparison then needs a tolerance, not bitwise equality. Use `StrictMath` anywhere bitwise reproducibility matters.
  - **Plan.**
    1. Replace the calls one module at a time, starting with the hot geometry paths: `SARGeocoding`, Terrain Correction, the orbit interpolation and the DEM code.
    2. Before and after each step, measure with snap-validation's run times on `grd_tc` and `tops_insar` (§8.1).
    3. Write `pow(x, 2)` as `x * x`.
  - **Size.** S–M, mostly mechanical.

### 8.6 CPU: Cross-Correlation coarse registration without JAI (profiled 2026-12-06)
- [ ] **Replace the JAI image chain in Cross-Correlation's coarse GCP search with plain array FFTs.**
  - **Why.** A JFR profile of a stripmap CreateStack → Cross-Correlation (2000 GCPs) → Warp chain (S1 SM pair, 4096², 108 s) put 51% of the time in Cross-Correlation's coarse step. Most of that is JAI overhead, not arithmetic: the JAI DFT (`com.sun.media.jai.opimage.FFT.transform`) is 18% self time, and building and reading the intermediate images (`RandomIterFallback.<init>` 18%, `setPixels` 13%) is another ~31%. Fine registration, which already uses JTransforms (`CoregistrationUtils.crossCorrelateFFT`), is only 3%. Details: `E:\ESA\gpu-profiling\REPORT.md` (profiled on the 2026-11-19 install).
  - **Where.** `sar-op-insar/.../coregistration/CrossCorrelationOp.java`: `computeCrossCorrelatedImage` wraps each imagette in a `BufferedImage`, then chains `JAIFunctions.dft` → `conjugate` → `multiplyComplex` → `upsampling` (zero padding the spectrum) → `idft` → `magnitude`, and `getSlaveGCPShift` reads the result back with `getData()` to find the peak.
  - **Plan.**
    1. Pin the current behaviour first: a test with known sub-pixel shifts (and the upsampling factors 2/4/8/16) that checks `getSlaveGCPShift`'s output, plus GCP positions on a small real SM pair.
    2. Rewrite the chain on `double[]` with JTransforms `DoubleFFT_2D` (already a dependency): forward FFT of both imagettes, multiply by the conjugate, zero-pad the spectrum to the upsampled size (keep JAI's quadrant layout), inverse FFT, take the magnitude and search for the peak in one pass. Reuse the FFT plans and buffers per thread, since the window size is fixed for the run.
    3. Check that the GCPs match the JAI version (same peaks; shifts within rounding), then re-time the chain.
  - **Expected.** Most of the ~49% JAI share should go, so the whole chain could be roughly 1.5–1.8× faster. If the batched FFTs are still significant afterwards, they become a GPU candidate (many small FFTs per tile).
  - **Size.** S–M.

### 8.7 CPU: Warp and Cross InSAR Resampling without JAI (done 2026-12-06, branch `warp-java-cpu-path`)
- [x] **WarpOp and CrossResamplingOp compute their look-up-table warps (CC4P, CC6P, TS6P, TS8P, TS16P) in plain Java instead of JAI.**
  - **Why.** The GPU Warp work found JAI's warp costs ~6 µs per pixel for a 6×6 table kernel. Three things contribute: a new JAI warp op per tile (built in a `synchronized` method), whole JAI tiles computed for each target rectangle, and generic per-pixel code. The arithmetic itself is cheap. Warp was 38% of the profiled Stripmap coregistration chain.
  - **What.** `org.jlinda.core.coregistration.warp` (jlinda-core) has three parts:
    - `WarpTablePlanner` takes per-pixel source positions from JAI's own `Warp.warpRect`, split at the JAI image's tile columns.
    - `WarpTableMath` mirrors `WarpGeneralOpImage` + `InterpolationTable` in the same float order.
    - `WarpTile` holds the data.

    Output is **bit-identical** to JAI for all five LUTs, warp orders 1–3, tile seams, and int16 sources (`TestWarpTablePlanner`, `TestWarpJavaPath`, `TestCrossResamplingJavaPath`). Bilinear, bicubic and sinc, demod-phase bands, and INT8/UINT32/FLOAT64 sources stay on JAI. `-Dsar.warp.useJai=true` switches back.
  - **Measured** (`WarpJavaPathTimingLongTest`: WarpOp, 2 × 2048² complex, CC6P, 512-px tiles, 12-core desktop): 41.3 s → 0.63 s single-threaded (65×), 12.3 s → 0.23 s on 12 cores (54×).
  - **Also.** CrossResamplingOp no longer prints three lines to stdout per tile. A target tile entirely outside JAI's output bounds now comes out as background instead of failing the operator, where JAI's `getData` throws. With an exact warp this only happens for shifts of more than a tile.
  - **CrossResampling geometry fix (same ticket).**
    - **Problem.** The warp was fitted in the wrong direction (source → target, where JAI needs target → source). jLinda's `[1, line, pixel]` coefficient order was also passed to JAI as `[1, x, y]`, with the azimuth model in JAI's x slot. So target x read source x·ratioPRF and target y read source y·ratioRSR: wrong axis and wrong direction. For ASAR→ERS that is ~0.37% per axis, about 18 px in range and 100 lines in azimuth over a frame. It also made about 1 in 5 full frames crash, because whole target tiles fell outside JAI's bounds.
    - **Fix.** The warp is now the exact affine scaling: target line k = source line k / ratioPRF and target sample k = source sample k / ratioRSR, so first-line and first-sample times are kept (`TestCrossResamplingJavaPath.warpMapsTargetToSourceByTheSamplingRatios`).
    - **Parameter.** `warpPolynomialOrder` is kept for graph compatibility but no longer used. It is removed from the UI, and the help is updated.
  - **Next.** Re-time the SM coregistration chain (with §8.6). The GPU branch rebases onto this and wraps `WarpTile` in its `TileRequest`.

### 8.8 CPU: Back-Geocoding sinc weights (added 2026-12-30)
- [ ] **Compute the interpolation weights once per pixel, from a look-up table.** Goes with the BISINC_5 default (§3): it should offset the cost of a larger kernel.
  - **Why.** `BackGeocodingOp.performInterpolation` calls `resample` three times per pixel at the same position (deramp phase, I, Q). Each call recomputes all the weights with `Math.sin` and `Math.cos` (snap-engine `BiSincInterpolationResampling.resample`). Not profiled yet, so the gain is unknown.
  - **Plan.**
    1. Profile Back-Geocoding with BISINC_5, 11 and 21 to see how much time the weights take.
    2. Compute the weights once per pixel and share them across the three rasters. The output should stay bit-identical.
    3. Then take the weights from a table of fractional positions with linear interpolation (eo_tools uses 4096 intervals for its 12-tap kernels). This changes the output slightly: set a tolerance and test it.
  - **Where.** Either in `BackGeocodingOp`, or in snap-engine's resampling classes so other operators benefit **[Cross-repo]**.

---

## 9. Validation framework (workstream)

**Spec:** [`superpowers/specs/2026-11-17-validation-framework-design.md`](superpowers/specs/2026-11-17-validation-framework-design.md) covers the tier model and placement, the contract checks C1–C9 and R1–R8, the fixture registry, the T2 tolerance model, the T3 repository layout and case schema, the register schema and the phases V0–V4.

### 9.0 Status and order of work (updated 2026-11-20)

**T3 and the release efficiency measurement are now a new Python repo, `snap-validation`.** It is on GitHub, cloned to `E:\ESA\snap-validation`.
- **Design (approved):** [`superpowers/specs/2026-11-20-snap-validation-design.md`](superpowers/specs/2026-11-20-snap-validation-design.md).
  - It replaces §6 of the 2026-11-17 validation spec.
  - It also takes over the release heap sweep from §5.2 of the memory spec, which had placed it in snap-gpt-tests.
- **Report mockup:** [`superpowers/specs/2026-11-20-snap-validation-report-mockup.html`](superpowers/specs/2026-11-20-snap-validation-report-mockup.html).
- **Implementation plan:** [`superpowers/plans/2026-11-20-snap-validation-plan.md`](superpowers/plans/2026-11-20-snap-validation-plan.md). It has 20 tasks in phases A–E and is executed subagent-driven.

**Decisions taken 2026-11-20**
- **Repo and runtime:**
  - `snap-validation` is written in Python. It tests the installed SNAP through `gpt`; the peer tools run in Docker.
  - Microwave Toolbox comes first; optical may join later.
  - It runs on the user's Windows workstation before each release, started manually. It is built to run on AWS, but that path is not implemented.
- **Initial pass:** Sentinel-1 only, for both correctness and memory. Four scorecard features:
  - S1 Calibration;
  - S1 GRD → Terrain Correction;
  - S1 TOPS InSAR (the classical chain);
  - GSLC.
- **Report:**
  - The front page is a scorecard table with pass/fail, accuracy, peer agreement, and speed and minimum heap compared with the last release. Each row links to a detail page per feature.
  - It uses the SNAP house palette with modern cards and charts.
  - Toolbox test results are not included.
- **Test data:** the S3 copy is `s3://skywatch-image-processing-test/SNAPTestData/`, holding only what the first-wave cases need. The data is *not* in `skywatch-image-processing`; only `E:\TestData\s1tbx\SAR` syncs to OVH `snap-s3`.
- **Corner reflectors:** the user-facing corner reflector and point-target tools will live in microwave-toolbox. They are deferred and out of scope for `snap-validation`.
- **`sar-test-stacks`:** the CR tests move to `snap-validation`, and are deleted only after the Python port reproduces them within 0.1 px. The stack tests stay.
- **`microwavetbx-benchmark`:** stays as a developer profiling tool. It is switched on by `-Dbenchmark.enable`, and gains `MemoryProbe`.

**Order of work**
1. **`snap-validation`**: the plan above. The initial S1 pass was built by 2026-11-24 and is waiting for the user's review and commit. The next work is the expansion projects in §9.0.1.
2. **T1 contract tier (`sar-contract-tests`, §9.2)**, *after snap-validation*.
   - It gets its own brainstorm, then its own plan. Review §9.2 and the 2026-11-17 spec's T1 sections first: they were written before the user confirmed anything.
   - Open question: does it run in the default build from day one, or stay opt-in until the known-failures list is short?
   - Move `MemoryProbe` somewhere both can use (e.g. `sar-commons` test-jar), so check C8 (bounded allocation) can reuse it.
   - Expect a long first-run failure list that maps onto §3–§7. Triaging it is the main work of V1.
3. **§8 memory fixes (P2)**, *after T1 V0 exists*. The Wishart and ForestArea fixes use T1's tile-size invariance check as their test. P0 measurement for S1 comes from `snap-validation`'s efficiency pass.
4. **T2 additions in snap-gpt-tests (§9.3)**, independent. The heap-sweep item there is superseded.

### 9.0.1 snap-validation expansion projects (added 2026-11-24)

**Intent (user, 2026-11-24).** Extend `snap-validation` past Sentinel-1, as was done for S1. For each sensor and topic, the report must show two things:
- the standard processing is **correct** against an independent reference;
- **performance and memory** improvements are real.

"SNAP opens the product" is not a report row: T1 and T2 already cover it, and a processing case fails anyway if the reader fails.

**Survey finding.** No microwave-toolbox test checks a value against an independent source. Their golden values are earlier SNAP output. The exceptions are a few closed-form synthetic tests: `TestDecompositionFormulas`, `TestPolarimetricParametersOp`, the `SpeckleFilterOperatorTest` ramps, the ICEYE calibration identities and the RCM noise model. So every project below needs a reference from outside SNAP:
- the provider's own higher-level product of the same acquisition;
- a peer tool;
- a synthetic input with a known answer;
- corner reflectors.

**How each project runs.** One project per sensor or topic. Each gets its own brainstorm, then its own design and plan. The order is not decided yet.

**Data.** Many inputs are only in `E:\EO`. Today's manifest roots are `testdata` and `scenes`, and `E:\EO` is neither. It also does not sync to OVH. Each project must either copy its inputs into `E:\TestData` or add a manifest root, and must upload them to the S3 `SNAPTestData/` copy for cloud runs.

- [x] **P0 Improvement detection (cross-cutting; do this before the sensor projects' efficiency rows).** *Done 2026-11-30 for heap: `heap_boundary_repeats` (snap-validation `harness-robustness`, merged) repeats the runs at the minimum-heap boundary and records a band (`min_heap_low_mb`..`min_heap_mb`, with a per-rung pass tally); grading flags a heap change only when the bands do not overlap. The reference `15.0.0-20261129-ref` uses `heap_boundary_repeats: 2`. Wall time repeats within ~2% between batches, so a 5% change is real. The report's sensor dimension is still open.*
  - Today's grading flags only regressions. The report must also confirm a real, significant improvement.
  - Repeat wall and heap measurements enough to put a noise band on each feature. The S1 tops_insar minimum heap ranges 7680–8448 MB over 4 runs.
  - Mark an improvement only outside that band.
  - Record heap as a range for noisy features (already deferred from the S1 work).
  - Decide how the report adds a sensor dimension next to the topic pages (Calibration, Terrain Correction, InSAR).
- [ ] **Apply-Orbit (added 2026-11-24; used by most chains).**
  - **Status 2026-11-25:** designed and built as feature `orbit_accuracy` in snap-validation (design `docs/2026-11-24-orbit-accuracy-design.md` there). It measures the error SNAP adds in three steps (Apply-Orbit's 1 s vectors, `OrbitStateVectors`, jlinda `Orbit`) against ISCE3, with a 1 cm bar. User decisions: measure only, no file-choice check, no RESORB, reference bound 5 mm. The first run on installed SNAP 15 (modules 2026-11-19) found that Apply-Orbit followed by any operator saved the annotation orbit (fixed on master in 6751fc23b), plus the SliceAssembly stripmap bug (§7). Sentinel-1 numbers wait on a run of a build with the fix.
  - Reference 1, interpolation: the precise orbit files themselves. ESA POD accuracy is about 5 cm.
    - Withhold state vectors from a POEORB file and compare SNAP's interpolated position and velocity at those epochs.
    - Compare the orbit SNAP writes into the product against an independent interpolator (ISCE3/s1-reader) at the same epochs.
  - Reference 2, geolocation: corner-reflector position error at Rosamond and Surat with the annotated orbit, RESORB and POEORB. That shows the orbit's effect on the final product.
  - Reference 3, file choice: the right orbit file is picked, and RESORB is used when POEORB is missing. The rival-rule check from the S1 orbit staging work can be reused.
  - Other missions with orbit files in SNAP: BIOMASS POD (the MAAP option is unreachable today, see §7), ENVISAT DORIS and ERS.
  - Data: `E:\TestData\orbits` (S1A, S1B and S1C POEORB) and `SAR/Orbits` (2014 POEORB/RESORB).
  - Efficiency: seconds per product, so not a row of its own. It is timed inside the chains that use it.
  - Known defect to cover: ApplyOrbit → Subset keeps a stale tie-point grid (found in the snap-gpt-tests run).
- [ ] **Coregistration (added 2026-11-24; used by InSAR, multi-temporal speckle, polarimetric stacks and change detection).**
  - S1 TOPS (Back-Geocoding + ESD):
    - residual offset after coregistration, by sub-pixel cross-correlation of the coregistered pair, against the 0.001 px azimuth requirement for TOPS interferometry;
    - the ESD residual (already in the tops_insar case);
    - agreement with COMPASS coregistered CSLCs (the Docker peer exists).
  - Stripmap and other sensors (CreateStack + Cross-Correlation + Warp, and DEM-Assisted Coregistration):
    - recover a known synthetic shift or warp applied to a real SLC (analytic truth);
    - compare with NISAR's ISCE3 offset products (ROFF/GOFF from the simulated 2008 set and the S-band set);
    - compare with the ESA-coregistered BIOMASS L1C STA stack;
    - check the residual offset after coregistration.
  - Data:
    - Venezuela S1 pair;
    - ETAD SM stack (`E:\EO\S1\ETAD\SM`);
    - RCM BC Border 3 dates;
    - BIOMASS simulated INT set;
    - NISAR simulated RSLC pair with ROFF;
    - RS2 Manitoba 5-date quad stack;
    - the ICEYE Turkey/Syria SM dates (check that the geometry repeats).
  - Efficiency: Back-Geocoding on a stack; the memory spec's W3 (10-date S1 stack) and W5 (100-date SBAS); CreateStack + CC + Warp on a stripmap stack.
  - Known defect to cover: Warp silently falls back to the legacy RMS rule when the CPM fit throws (§2 decision item).
- [ ] **ETAD (S1).**
  - Data: ESA's ETAD InSAR test set, `E:\EO\S1\ETAD\snap_test_data`. It has differential interferograms made with and without ETAD, and the correction phase screens `int_<id>_geco_phase.tiff`. The SM stack's primary SLC (20200920) and the 20201002 and 20201014 SLCs are on disk with their ETAD products, in `E:\EO\S1\ETAD\SM`. Of the IW stack only 20201014 is on disk.
  - Case 1: SNAP's phase-correction mode against ESA's phase screen and corrected interferogram. This closes the README's phase-correction coverage gap.
  - Case 2: classical TOPS geometric ETAD on Surat. Compare corner-reflector position error with and without ETAD, using the IW SLC and ETAD product already in the manifest.
  - Efficiency: ETAD on an IW SLC pair.
  - The ESA corner-reflector sites (Côte d'Azur, Metsähovi, Wettzell, Yarragadee) have ETAD products only. Their SLCs would have to be downloaded.
- [x] **Speckle filtering.** Implemented 2026-12-28 in snap-validation (feature `speckle`); limits to be approved. SNAP findings: §7.6.
  - Reference: a synthetic speckle field with known reflectivity and a known number of looks (gamma-distributed multiplicative noise). Measure ENL gain, mean bias and edge and point preservation per filter (Lee, Lee Sigma, Refined Lee, Frost, Gamma Map, IDAN, Boxcar, Median).
  - Also measure the peak loss of the Rosamond and Surat corner reflectors after filtering.
  - Efficiency: each filter on a full S1 GRD.
  - No ENL test exists in the Java tests today.
- [ ] **Polarimetry.** First part implemented 2026-12-28 in snap-validation (features `polsar_decomposition`, `polsar_classification`: synthetic targets, and PolSARpro on one RADARSAT-2 scene). Not covered yet: the other scenes below, compact-pol on real data and NISAR. SNAP findings: §7.6.
  - References:
    - closed-form synthetic matrices (van Zyl, Cameron, Krogager, H/A/α, Span/RVI);
    - PolSARpro in Docker as the peer tool, already named in the design (C3/T3, decompositions, polarimetric speckle filters, Wishart);
    - CP Stokes closed forms for compact-pol.
  - Data: RS2 FQ14 quad (`SAR/RS2`), the RS2 Manitoba 5-date FQ10W stack, RCM QP (`SAR/RCM/QP`, `OpenData/Quebec City`, `EODMS/SLC` QP8), RCM CP (Winnipeg 3MCP24, BC Border 3MCP30), CSG quad (`SAR/Cosmo/QUAD POL`).
  - Efficiency: memory-spec W4 (quad-pol → T3 → decomposition → Wishart).
  - NISAR polarimetry: SNAP-4384 exposes GCOV as C3/C2 (branch `SNAP-4384-nisar-gcov`, not yet merged). `TestNisarGCOVPolarimetry` already runs the polarimetric operators on GCOV fixtures; a comparison with a peer tool on a real GCOV is still to do.
- [ ] **NISAR.**
  - References: NISAR's own processor (built on ISCE3) made the RIFG/RUNW, GCOV and GSLC products. Compare SNAP's interferogram from the RSLC pair, SNAP's RTC and SNAP's geocoding against them.
  - The simulated 2008 L-band set (`SAR/NISAR`, track 005 frame 219, lat 34.24–35.36, lon −118.48 to −117.47) covers the Rosamond corner-reflector site. Check whether reflectors are visible in that 2008 data.
  - Data: a real 12-day pair, RSLC + GSLC 20260108/20260120, track 162 frame 24, Ontario, in `E:\EO\NISAR\NISAR`. Also a real RUNW and a real GCOV in `E:\EO\NISAR\Real`, and the S-band simulated set with a 2026 "New" RSLC/RIFG/GSLC.
  - Efficiency: RSLC → calibration → terrain correction, and pair InSAR on full-size products.
  - Gaps: SNAP-4384 adds numeric geolocation checks (L1 grid references, the Rosamond corner reflectors on a GSLC, frequency A and B) and a frequency B calibration test (`TestCalibrationNisarFrequencyB`, incidence angle only). There is still no calibrated-value check against NISAR's own products, and no RTC or interferogram comparison.
- [ ] **BIOMASS.**
  - References: ESA's documented gamma0 processor (`E:\ESA\biomass_gamma0_allpol.txt`, PFD v1.6.1 §4.3.2) for calibration. The ESA-coregistered L1C STA stacks for coregistration (real, F308/F158 on 6 and 9 June 2025, in `E:\EO\BIOMASS\Real`; the F308 6 June stack is in `SAR/BIOMASS`).
  - Data:
    - real June 2025 DGM/SCS in `E:\EO\BIOMASS\Real`, with repeat passes F308 and F158 on 6 and 9 June (the 2017 simulated sets were removed 2026-12-09);
    - real L2A (FD/FH/GN) in `E:\EO\BIOMASS\L2`.
  - Efficiency: DGM → calibration → terrain correction; SCS pair InSAR.
- [ ] **RCM.**
  - References: RCM's own GRD/GRC/GCD of the same acquisition, against SNAP's SLC → multilook → terrain correction. Analytic thermal-noise model (already in T1).
  - Data:
    - `SAR/RCM/QP` and `CP`, simulated 2011, each at SLC/GRD/GRC;
    - Winnipeg 3MCP24 at SLC/GRC/GCC/GCD;
    - EODMS GRD/GCD/SLC.
  - Polarimetric cases join the Polarimetry project.
- [ ] **ICEYE.**
  - References: ICEYE's GRD of the same acquisition. The published calibration σ⁰ = cf·amp².
  - Data: SLC+GRD pairs in `SAR/Iceye` and `E:\EO\Iceye` (Brawley, Copeland, Corpus Christi, London, Escondida, Houston Dwell and others); the 15.8 GB Open Data SLC.
  - No corner reflectors, so geometric truth needs a reflector-site acquisition.
  - Efficiency: memory-spec W6 (large SLC → calibrate → multilook → terrain correction) and the large-product reader.
- [ ] **COSMO-SkyMed / CSG.**
  - References: the provider's DGM, for SNAP's detection and multilook. The provider's GEC, for SNAP's terrain-correction geolocation.
  - Data: CSG SCS/DGM/GEC of the same acquisitions (`SAR/Cosmo/NG`, `STRIPMAP`, `SCANSAR-1`, CSK level1B); the 2026 two-frame DGM larger than 2^31 pixels (`E:\EO\Cosmo`).
  - Efficiency: W6 and the large-product read path.
  - No corner reflectors on disk.

### 9.0.2 Correctness triage of the S1 reference (2026-11-30)

The reference `15.0.0-20261129-ref` fails calibration, grd_tc and gslc on 22 correctness metrics, all deterministic (identical for weeks). Each was traced to its cause, with per-reflector evidence and peer reprocessing. Three are SNAP defects (bistatic §1, raw GSLC interferogram and BISINC_5 §3). The rest belong to the harness:

- [ ] **Align the COMPASS bistatic convention** (`gslc_venezuela_vs_compass`). COMPASS runs with `correction_luts: {enabled: false}` (`make_runconfig.py:300-303`), so it applies no bistatic correction, while SNAP does. Before the bistatic fix the gap was SNAP's old residual (circular std 0.78 rad); after it, SNAP applies the full term and the case reads 3.10 rad. Give COMPASS its bistatic LUT (s1-reader `bistatic_delay`, the same model), or remove the term analytically in `peer_slc_case.py`. Until then this case says nothing about SNAP's GSLC. Then reassess the amplitude (BISINC_5, §3) and the phase limits.
- [ ] **Unachievable per-pixel phase limit.** `rms_difference` ≤ 0.15 rad (`gslc_venezuela_vs_compass.yml:103`) needs coherence above ~0.997 between two different interpolators; the measured floor is ~0.26–0.42 rad at 0.97–0.99 coherence. Drop it or derive it from the measured coherence; keep the multilooked circular std as the gate.
- [ ] **Corner-reflector range error is atmosphere.** After the bistatic fix, range is the largest ALE component: 3.4–3.7 m slant, matching uncorrected troposphere + ionosphere + tides (ETAD's measured values at Surat). Either enable `applyAPDCorrection` in the CR graphs (`cr_radar_projection.xml`, `cr_grd_orbit_tc_heights.xml`) and keep a ~1.5 m limit, or keep the graphs uncorrected and set the limit from the expected delay (~4.5 m slant, ~7–8 m ground range for GRD). Expected 2-D ALE with both fixes: ~0.75 m Rosamond, ~1.2 m Surat. Depends on the §3 APD decision.
- [ ] **Report radar-axis components for map-geometry CR cases.** GRD and GSLC cases report the column error as "range" and the row error as "azimuth" (`cr_case.py:544-550`), i.e. east and +south, so they are not comparable with the SLC radar axes; rotated by the heading they agree with the SLC cases. Report along-track and ground range (or rename to east/south). `gslc_cr_etad.yml:31, 69` calls +south "north".
- [ ] **ETAD ALE limit.** 0.2 m (Gisinger et al. 2022) is radar-geometry point-target analysis with every correction; it does not apply to an intensity peak on a 2.5×5 m geocoded grid. Re-source (~1 m). The case's open 2 m north scatter is in §3.
- [ ] **RCS: keep informational, test what SNAP does.** Rosamond `rcs_bias_db` −6.1 dB is not a formula factor (per reflector −2.7 to −9.9 dB; the harness model and integration are correct): the perforated L-band reflectors do not behave ideally at C-band. Keep both RCS metrics non-gating; add an exact check of SNAP's Beta0 against |DN|²/A²_β from the SAFE's own LUT at the reflectors; for absolute RCS, use reflectors with a published C-band RCS (e.g. GA Surat sizes, Garthwaite 2017). Surat has no RCS metric because the GA list has placeholder RCS values.
- [ ] **Smaller ISCE3 peer cache.** Promoted ISCE3 peer folders include `scratch/` (5.2 GB per tops_insar folder); exclude it from the instance upload so cache downloads are faster.

Evidence: snap-validation runs `20261130T000819Z`/`002147Z-15.0.0-20261129-ref`, `20261130T164528Z-15.0.0-20261129-bistatic`; triage scripts and per-reflector tables are in the session scratchpad (not kept); s1-reader `s1_burst_slc.py` `bistatic_delay`.

**Goal.** Show for every feature (reader, operator, shipped graph) that it (a) runs correctly, (b) is comparable to or better than other tools, and (c) is scientifically correct. Publish the evidence per release.

### 9.1 Three tiers, three homes

T3 design (repo layout, cases, per-release scorecard): see `docs/superpowers/specs/2026-11-20-snap-validation-design.md`.

These are three different questions. Each needs different data and a different runtime, so each lives where its runtime already is.

| Tier | Question | Data | Runs | Lives in |
|---|---|---|---|---|
| **T1 Contract** | Does it behave correctly on known input? | Synthetic plus tiny committed fixtures | Every commit (CI) | **microwave-toolbox** (unit tests plus long-gated integration tests, as now) |
| **T2 Regression** | Does the shipped build give the same answer on real data, through gpt and graphs? | Real products, GB scale, on the test-data server | Nightly / per RC | **snap-gpt-tests** (already ESA's gpt runner; already has `s1tbx/` tests, expected outputs and a performance DB) |
| **T3 Scientific** | Is it right against ground truth, and how does it compare with peer tools? | Reference sites, truth data, peer-tool outputs | Per release / quarterly | **New repo `snap-validation`** (renamed from `microwave-validation`, 2026-11-20; see §9.0): move `microwave-toolbox/validation/` there, plus the corner-reflector tests from `sar-test-stacks` |

Why a separate repo for T3: it is Python and Docker (ISCE3, Dolphin, MintPy, PolSARpro), needs multi-GB truth data, runs on a release cadence rather than per commit, and has a different audience (ESA reviewers, users). It tests the **installed** build, not the source tree, so pinning a SNAP build version in each report is enough. The single-commit argument in `validation/README.md` no longer holds once reports record the SNAP version and git hash. Keep T1 and T2 out of it; a validation repo that also does regression testing becomes a second gpt-tests.

Readers fit the same split. T1 is a generic contract test per reader plug-in, in a new test-only module `sar-contract-tests`. T2 uses **snap-reader-tests**, which runs the `<PlugIn>-data.json` descriptors kept in each reader module's test resources. 23 descriptors cover 22 of the 39 readers today; add the missing 17 and SAR metadata expectations. T3 for readers is geolocation and radiometry against corner reflectors.

### 9.2 T1: generic contract tests (microwave-toolbox)
These parametrised tests run over **every** registered plug-in, so new readers and operators get them automatically. Each check below matches a class of defect found in 2026.
- [ ] **Reader contract** (`ReaderContractTest`, parametrised over all SAR `ProductReaderPlugIn`s with a fixture):
  - `getDecodeQualification` is INTENDED only for its own product and SUITABLE/UNABLE for the others. This catches the EOS-04/RISAT-1 and RCM-accepts-S1 claims.
  - Required abstracted metadata is present and plausible: radar frequency, PRF, pass, orbit vectors, slant range to first pixel. This catches hard-coded frequency/PRF and the single made-up orbit vector.
  - A region read equals the same crop of a full read.
  - Multi-band reads differ per band (GenericReader).
  - Geocoding round-trips (pixel → geo → pixel within 0.5 px).
  - Closing the reader releases its file handles.
  - The data type matches the source (SNAPHU float64).
- [ ] **Operator contract** (`OperatorContractTest`, parametrised over all `OperatorSpi`s with a minimal synthetic input):
  - **Tile-size invariance**: the output at tile sizes 64, 256 and 513 is identical (or within float tolerance). This catches the RangeFilter overlap, the Goldstein no-data strip and Object-Discrimination edge double counts.
  - **Thread determinism**: 1 thread versus N threads gives an identical result. This catches the CPM/GCP order, EnvisatOrbitReader singleton and ProductCache races.
  - **No-data propagation**: a no-data input region gives no-data output and never a finite value (Horizontal/Vertical Motion, PhaseToDisplacement, StackAveraging).
  - **Unit guard**: dB input is either refused or handled (Terrain Flattening, LogRatio, AdaptiveThresholding).
  - **Default parameters** initialise without exceptions, and every `@Parameter` label matches the UI.
  - **Bounded memory**: computing one tile allocates at most k × tile size (ties to §8.3).
- [ ] **Algorithm oracles**: per operator, a closed-form synthetic case. Examples: a point target through Terrain Correction lands at a known lat/lon; a known phase ramp through Interferogram gives a known fringe rate; an analytic covariance matrix gives known H/A/α. Many exist already (GSLC test pyramid, PhaseLinking). The register in 9.5 shows the gaps.

### 9.3 T2: regression on real data (snap-gpt-tests)
- [ ] Add a gpt test for **every shipped graph**: 97 graph XMLs under the `*-ui` modules' `graphs/` resources, against about 35 tests in `tests/s1tbx` today; the §3 bug "shipped TOPS graphs lack ESD" shows that the graphs themselves are untested.
- [ ] Add per-mission reader-to-Calibration-to-Terrain-Correction tests for each supported mission (S1, RS2, RCM, CSK/CSG, TSX/PAZ, ICEYE, Capella, SAOCOM, ALOS-2, NISAR, BIOMASS, ERS/ASAR). Today `missions/` holds only Sentinel1.
- [ ] Compare with tolerances, not MD5. Use per-band statistics plus sampled pixels with an explicit tolerance per test, so a legitimate change can be accepted deliberately (regenerate with a reason recorded).
- [x] ~~Wire the §8 heap sweep into the existing performance database (it already has `memory_max`; add `min_heap_mb` and `gc_time`).~~ Superseded 2026-11-20: the release heap sweep runs in `snap-validation` (§9.0).

### 9.4 T3: scientific validation (`snap-validation` repo; tracked by its plan, see §9.0)

T3 design (repo layout, cases, per-release scorecard): see `docs/superpowers/specs/2026-11-20-snap-validation-design.md`.
Each feature gets a **reference** (ground truth or peer tool), a **metric** and an **acceptance threshold** taken from mission requirements or the literature. Examples:

| Area | Reference | Metric / threshold |
|---|---|---|
| Radiometric calibration | Corner reflectors (Rosamond, Surat; add DLR, Australian CR array) | Absolute σ0 bias within ±0.5 dB; stability |
| Geolocation (TC, GSLC) | CR surveyed positions | ALE below 1 resolution cell; with ETAD below 0.2 m |
| Terrain Flattening / γ0 RTC | ISCE3 RTC, OPERA RTC-S1 | Bias and RMSE in dB per land-cover class |
| Coregistration | ISCE3/COMPASS CSLC | Residual offset in px; ESD residual |
| Interferogram / coherence | ISCE3, Dolphin | Circular std of the phase difference; coherence bias |
| Phase linking / SBAS | Dolphin, MintPy; P-SBAS Campi Flegrei; GNSS | Velocity RMSE in mm/yr against GNSS |
| Polarimetry | PolSARpro | H/A/α, Freeman/Yamaguchi powers: relative difference |
| Noise removal | S1 NESZ annotations; RCM noise | Residual noise floor; scalloping |
| Ocean (wind, ships) | ECMWF/ASCAT wind; AIS | Wind RMSE in m/s; detection probability / false-alarm rate |

- [x] (done 2026-11-21: moved to snap-validation; see 2026-11-20 design) Move `microwave-toolbox/validation/` into `snap-validation`, keeping the engines/compare/cases layout. Add `truth/` adapters (CR, GNSS, AIS). This is plan Task 1. The first wave needs only the CR and OPERA adapters; GNSS and AIS come later.
- [x] (done 2026-11-21: moved to snap-validation; see 2026-11-20 design) Move the corner-reflector tests (`sar-test-stacks` `CRValidation*`) into it as T3 cases. The Java CR tests, their resources and the `-Pcorner-reflectors` profile were deleted.
- [ ] Generate a **per-release validation report** (HTML/PDF): a pass/fail scorecard per feature, plots, the SNAP build and the peer-tool versions. This is the artifact for ESA and users.

### 9.5 Validation register
- [ ] Create `docs/validation/register.yaml` in microwave-toolbox, with static definitions next to the code and a drift check in `sar-contract-tests`. Results stay with the T2 and T3 runs and are joined at report time. It has one row per reader, operator and shipped graph, with:
  - T1, T2 and T3 status
  - reference
  - metric
  - threshold
  - last result and date
  - owner

  Seed it automatically from the `OperatorSpi`, `ProductReaderPlugIn` and graph lists so nothing is missing. The register is how "each feature" becomes trackable; the release gate is "no feature regressed a tier".
- [ ] Define the order of work: the most-used workflows first (S1 GRD → TC, S1 TOPS InSAR, Calibration, Speckle, PolSAR decomposition). The long tail of readers (§4) gets T1 contracts first, because those catch most of the known reader bugs cheaply.

---

## 10. SNAPHU (group with the upcoming SNAPHU work)

Found by the adversarial review of 2026-11-20 (branch `roadmap-quick-fixes`). None is a regression from that branch, but the Linux download path, which now works, reaches several of them for the first time. Related items elsewhere: SnaphuImport input order (§3), SNAPHU reader `q_band` data type (§4), Batch SNAPHU → SBAS and PyRate end-to-end runs (§6), MergeOp/BandSelectOp reading zeros (§7.4).

- [ ] **[Bug] [Cross-repo]** Download under headless gpt. `FileDownloader` (snap-engine) drives a `javax.swing.ProgressMonitor`; a download longer than about 2 s may try to open a dialog and throw `HeadlessException`. It is a RuntimeException, so `downloadFile` does not delete the partial zip. **Not confirmed**: run Batch SNAPHU with gpt on a headless Linux box with an empty install folder. Fix: a non-Swing download path for operators.
- [ ] **[Bug]** An interrupted unzip leaves a truncated binary that is reused on the next run: `ZipUtils.unzip` skips entries that already exist, and the reuse path now makes the file executable and runs it. Unzip into a temporary folder and move it into place, or check the binary's size.
- [ ] **[Bug]** The install folder is searched recursively, twice. Pointing it at a large folder (a home directory) is slow, an unreadable subfolder can throw an `UncheckedIOException` that is not caught, and any stray file named `snaphu` would be made executable and run. Search only the archive layout (`<folder>/snaphu-v*/bin/`).
- [ ] **[Bug]** `setExecutable(true)` sets the owner bit only. On a shared install owned by another user it returns false, and the binary is downloaded again into the same folder.
- [ ] **[Hygiene]** The downloaded zip is never deleted, and the download ignores operator cancellation.
- [x] **[Hygiene]** A missing install folder is reported as "not writeable"; say that it does not exist (or create it). *Fixed 2026-11-25: reported as not existing, before any download; it is not created.*
- [ ] **[Hygiene] [Cross-repo]** `ZipUtils.unzip` does not check entry paths (zip slip). Only https protects the SNAPHU download today.
- [ ] **[Hygiene]** Test gaps: the execute-bit tests are skipped on Windows, so they run only on Linux CI (check that CI runs them), and the download, unzip and "no binary found" path has no test because the downloader cannot be injected.

## 11. Review round 3 leftovers (2026-11-25)

Lower-priority findings of the third adversarial review of branch `roadmap-quick-fixes` and snap-engine `copernicus-egm2008`, not fixed in that round.

- [x] **[Bug]** snap-engine `CopernicusElevationTile.getSamples` swaps its indices: it calls `getSample(x[i], y[j])` with `i` over `y.length`. Pre-existing. *Fixed 2026-11-25 on snap-engine branch `copernicus-egm2008`. The Copernicus copy is never called (the model resamples through `BaseElevationModel.getSamples`, which is correct), but `CDEMElevationTile.getSamples` had the same loop and is used by `CDEMElevationModel`: CDEM heights with bilinear or bicubic resampling were interpolated from a transposed neighbourhood (nearest neighbour was unaffected). Both now read `getSample(x[j], y[i])`. Test: ElevationTileGetSamplesTest (fails on the old code).*
- [x] **[Bug]** snap-engine `CopernicusElevationTile` loads the geoid in its constructor even when `snap.useDEMGravitationalModel` is false (a 13 MB download, or an exception if neither geoid is available). *Fixed 2026-11-25: loaded when the first row is converted.*
- [ ] **[Hygiene] [Cross-repo]** External DEM files always get EGM96 when *Apply Earth Gravitational Model* is set; a Copernicus mosaic loaded as an external DEM keeps the EGM2008 − EGM96 difference. Offer the geoid as a choice.
- [ ] **[Hygiene]** The EGM2008 grid is checked for size and zip structure but not against its SHA-256.
- [ ] **[Bug]** WarpOp: `GCPManager.instance().removeAllGcpGroups()` clears a JVM-wide singleton, which affects other Warp or Cross-Correlation runs in the same gpt JVM. An auxiliary band in a complex stack that is neither i nor q has no warp entry and gives a NullPointerException in `computeTile`. A band whose source does not use no-data is filled with 0 when it has no warp.
- [ ] **[Hygiene]** CPM: `Qe_hat` is an n × n matrix rebuilt on every outlier iteration though only its diagonal is used (32 MB per iteration at 2000 GCPs); its log messages print literal `{}` placeholders; the identity path reports residuals but the applied warp is the JAI refit.
- [ ] **[Bug]** MultiMaster: two Secondaries on the same day overwrite each other's metadata and give a self-pair; a stack without Secondary_Metadata gives a NullPointerException and a single-date stack a division by zero; the UI falls back to the home folder, bypassing the blank-folder check; a failed run leaves the pairs already written; up to 2 × cores pairs (each with a metadata copy) are in memory at once.
- [ ] **[Hygiene]** Stack Averaging: with hundreds of dates the expressions are long (about 2100 terms for CV at 300 dates) and min/max nest one level per date, which can overflow the parser stack above roughly 400-500 dates; band names are not quoted in the expressions; `minValidDates` larger than the number of dates gives an all-no-data band without a warning. `MultiInputStackAveragingGraph.xml` refers to an operator that does not exist.
- [ ] **[Bug]** Batch SNAPHU (with §10): the unwrapped bands have no no-data value, so masked or zero-filled areas reach SBAS as valid; the "at least two phase bands" check also counts `abs_phase` bands; outputs in the folder that match no placeholder are added as bands after initialize; Linux aarch64 gets the x86_64 build; cancellation is checked only when SNAPHU prints a line; the generic dialog's file button cannot select a folder.

Review round 4 (2026-11-25), not fixed:

- [ ] **[Hygiene]** WarpOp: no test for borrowing a sibling band's GCPs (it needs Secondary metadata); StatResiduals and the GCP layer ignore `warpMethod`, `warpDegree` and `demRefined`, and show rmsMean 0 for a band with no warp.
- [ ] **[Hygiene] [Cross-repo]** snap-engine downloads: partial `.part` files from a killed JVM are never cleaned up; there is no plain-move fallback where atomic rename is not supported; the connection is not disconnected. `ElevationFile.downloadFile` (SRTM, ACE, CDEM and GETASSE tiles) writes straight to the final name, has no length check and disables SSL certificate checks.
- [ ] **[Hygiene]** EGM2008: an Error (e.g. OutOfMemoryError) while loading is not recorded, so the load is tried again on the next call; the EGM96 failure caching has no test (its loader cannot be pointed at a test folder).
- [ ] **[Bug]** With `snap.useDEMGravitationalModel=false` the Copernicus tiles stay orthometric, but the sea fill still adds the geoid height, a step of N at the coast. Pre-existing.
- [ ] **[Hygiene]** Batch SNAPHU stops only the process it started; a user-supplied wrapper script would leave the real snaphu running (`ProcessHandle.descendants()`).
- [ ] **[Hygiene]** Stack Averaging groups real linear and dB bands of the same date together (`Sigma0_VV_ref_<d>` and `Sigma0_VV_ref_<d>_dB`). Pre-existing.

Review round 5 (2026-11-25), minor, not fixed:

- [ ] **[Hygiene]** WarpOp: when no sibling band has more GCPs, `getGCPGroup` ends on the last sibling it looked at, which may have fewer GCPs than the band's own group; `e.getMessage()` can be null in the fallback warning; the help says GCPs "above" the threshold are removed, the code removes those at or above it.
- [ ] **[Hygiene]** Stack Averaging: clean-up after a failed initialize can itself fail (removing a band re-parses every virtual band, e.g. after a parser stack overflow on hundreds of dates) and hide the original error; re-initialization (`Operator.update()`) keeps the first run's temporary bands; `hasStackSuffix` accepts `_refined`/`_second...` and any 8-digit number; the virtual-group path uses only the first member's type (as master); help says "no other band with the same name" where it means the same name before the last underscore.
- [ ] **[Hygiene]** Batch SNAPHU: on macOS a missing install location gets "No SNAPHU build can be downloaded" instead of "does not exist", and the two new tests assert the latter (add an Assume on the download URL).
- [ ] **[Hygiene] [Cross-repo]** snap-engine: the descriptor-only `DEMFactory.getGeoidModel(ElevationModelDescriptor)` ignores a model's fixed geoid (no production caller; document or deprecate); the per-model geoid keeps each product consistent, but two operators in one graph with their own models can differ if the EGM2008 retry succeeds between them; the EGM96 failure cache now also delays the non-Copernicus DEMs (ACE, ASTER, CDEM, SRTM, external files) for up to 10 minutes because their tiles load EGM96 in the constructor even when the conversion is off (load lazily, as the Copernicus tile now does); a corrupt EGM96 zip throws a NullPointerException and is never fetched again; `getLocalDEM` swallows exceptions without logging, so a missing DEM or geoid gives empty tiles silently.
- [ ] **[Hygiene]** Tests: `testLocalDEMSeaFillUsesEGM2008ForCopernicus` and `testReprojectedTileAddsEGM2008` use a fake model, so they do not exercise the per-model choice (only the direct tile is tested with a real Copernicus model); `ElevationTileGetSamplesTest` skips the Copernicus case when EGM96 is unavailable, which it no longer needs.
- [ ] **[Bug]** `ProjectedDEM.computeTile` builds a buffer for the whole band and calls `elevationBand.setData` on every tile, each time with only that tile filled. Pre-existing. It also writes missing heights as 0 while the band declares the no-data value of the DEM (added 2026-12-23, review of branch `dem-fixes`).

---

## 12. Graph Builder features (snap-desktop `snap-graph-builder`)

From the review of the Graph Builder (2026-12-24, `snap-desktop/docs/GraphBuilder-Review.md`). To start once the fixes of the `graph-builder-fixes` branches are merged. In order of value for users; suggested first: undo, operator search and node status.

- [ ] **[Cross-repo]** Undo/redo for nodes, connections and parameters, with an unsaved-changes marker in the title (the question before unsaved changes are lost is already part of the fixes).
- [ ] **[Cross-repo]** Quick operator search: type to filter and add an operator instead of browsing the nested Add menu (SNAP-832).
- [ ] **[Cross-repo]** Canvas: automatic layout (SNAP-824), zoom (SNAP-830), multi-selection (SNAP-831), copy and paste of nodes with their parameters (SNAP-829).
- [ ] **[Cross-repo]** Node status: colour for valid, warning, error, running and done, with the operator's message on hover, instead of one status line for the whole graph.
- [ ] **[Cross-repo]** Summary before a run: inputs, targets, bands and size of each output, estimated disk space, existing targets.
- [ ] **[Cross-repo]** Batch results table: status, duration, target and error per product, with *Re-run failed* and a choice whether results are opened.
- [ ] **[Cross-repo]** Graph variables: ask for the values of `$variables` at Run, and *Copy as gpt command* with the matching `-P` options.
- [ ] **[Cross-repo]** Run to this node: process and open the result of an intermediate node as a preview, optionally on a subset (SNAP-806).
- [ ] **[Cross-repo]** Smaller ones: per-band resampling methods of a graph loaded into the Resample table; Band Maths table for several bands and variables; tie-point grids and *full swath* in Subset; *Name from source* option in Write; import and export of Quantization intervals; virtual bands (SNAP-506) and an RGB operator (SNAP-488).

---

## 13. New features from other open-source SAR toolboxes (added 2026-12-30)

From a survey of about 15 active GitHub projects, based on their documentation and module lists; none of the tools was run. The main gap is after phase unwrapping. Items 13.1 to 13.7 are in suggested order; 13.8 and 13.9 are longer-term. None was seen as a deliverable in the SNAP-MD2 iteration plan (v0.1), except where noted. Background: [`InSAR-Operators-Gap-Analysis.md`](InSAR-Operators-Gap-Analysis.md) and [`SAR-Application-Operators-Gap-Analysis.md`](SAR-Application-Operators-Gap-Analysis.md). Effort: S under 1 week, M 1–3 weeks, L more; first guesses.

### 13.1 InSAR time-series corrections (M, in small steps)
Reference: [MintPy](https://github.com/insarlab/MintPy) (GPL-3.0). `SBASInversionOp` has none of these. Fix the open SBAS bugs first (§3, §7.3), because these steps build on its network solve.
- [ ] **Unwrapping-error correction**, by phase closure and by bridging between regions (Yunjun et al. 2019). `ClosurePhase` wraps each closure before the RMS, so it cannot see whole-cycle errors; the correction needs the unwrapped closure.
- [ ] **DEM-error estimation** from the perpendicular-baseline history (Fattahi & Amelung 2013).
- [ ] **Reference point and ramp removal.** Displacement is now relative to the reference epoch only, not to a stable point.
- [ ] **Plate-motion correction** of the velocity (Stephenson et al. 2022).

### 13.2 Phase unwrapping without SNAPHU (M as an external engine, L in Java)
- [ ] **Offer a second unwrapping engine.** Today unwrapping needs the external SNAPHU program (§10).
  - **Candidate.** [whirlwind](https://github.com/scottstanie/whirlwind-insar) (BSD-3-Clause or Apache-2.0): minimum-cost flow, binaries for Windows, macOS and Linux, reads and writes SNAPHU-style files. Its authors report 10–100 times the speed of single-tile SNAPHU; not checked by us. It is young (repository created 2026-05, v0.10.0).
  - **Plan.** Compare it with SNAPHU on our own interferograms (unwrapping errors, time, memory). If it holds up, add it to Batch SNAPHU's workflow as an option. Consider a Java port only after that.
  - **Also.** [tophu](https://github.com/isce-framework/tophu) (multi-scale tiles for large scenes) and [spurt](https://github.com/isce-framework/spurt) (unwrapping in space and time), both BSD-3-Clause or Apache-2.0.

### 13.3 Weather-based tropospheric correction (S for GACOS, L for ERA5)
`EmpiricalTropoCorrectionOp` only fits phase against elevation, so it cannot correct turbulent or laterally varying delay.
- [ ] **GACOS grids:** read the zenith delay maps, project them to the line of sight and subtract the difference between dates.
- [ ] **ERA5 or another weather model:** compute the delay ourselves, as [RAiDER](https://github.com/dbekaert/RAiDER) (Apache-2.0) does. Needs model download and credentials. Align with the [timing corrections design](superpowers/specs/2026-12-04-geometric-timing-corrections-design.md), so that delay is not corrected twice.

### 13.4 Persistent scatterers (L)
- [ ] **Native persistent-scatterer (PS) processing:** candidate selection, a sparse network, and DEM error, velocity and atmosphere per point. Today `PhaseLinkingOp` handles distributed scatterers only, and PS work goes through `StampsExportOp`. References: [SARvey](https://github.com/luhipi/sarvey) (GPL-3.0, for engineering structures), [dolphin](https://github.com/isce-framework/dolphin) (BSD-3-Clause or Apache-2.0, combines PS and DS), StaMPS (GPL-3.0). The planned pyStaMPS tutorial (SNAP-FE-M-9) covers part of the need. A first step could be PS selection by amplitude dispersion, combined with phase linking.

### 13.5 Phase linking for long stacks (M)
- [ ] **Sequential (ministack) mode in `PhaseLinkingOp`.** The operator is meant for up to about 50 dates, under two years of Sentinel-1 at a 12-day repeat. Already foreseen as v2 in [`Phase-Linking-Op-Spec.md`](Phase-Linking-Op-Spec.md). Reference: dolphin. Related: the incremental stack update in the iteration plan (SNAP-FE-M-8).

### 13.6 Dense glacier and ice velocity (M)
- [ ] **autoRIFT-style feature tracking** ([autoRIFT](https://github.com/nasa-jpl/autoRIFT), Apache-2.0). `OffsetTrackingOp` correlates on a GCP grid, rejects outliers by maximum velocity only, and interpolates between the points. Missing: dense matching, the normalized displacement coherence filter, and a search guided by a prior velocity. Deferred earlier in [`Ideas.md`](Ideas.md).

### 13.7 Sub-aperture decomposition (S–M)
- [ ] **Split an SLC into azimuth sub-looks**, for moving targets and for scattering that changes with look angle. SNAP has no operator for this. Reference: [sarpyx](https://github.com/ESA-PhiLab/sarpyx) (Apache-2.0, ESA Φ-lab), which already works on SNAP products. Sentinel-1 TOPS data must be deramped first. `BandPassFilterOp` may offer code to reuse (not checked).

### 13.8 SAR tomography (L, longer-term)
- [ ] **Vertical structure from multi-baseline stacks**, mainly forest profiles from BIOMASS; layover separation in cities is a second use.
  - **Status.** The survey found only a [tutorial](https://github.com/EO-College/tomography_tutorial) (GPL-3.0), no mature open toolbox, so little code to build on.
  - **Plan.** Start with beamforming and Capon on a coregistered, phase-calibrated stack. The vertical wavenumber (Kz) operator (SNAP-FE-M-6) is a prerequisite. Agree the scope with the BIOMASS experimental work (SNAP-FE-M-21: ground cancellation, PolInSAR forest height).
  - **Open point.** The output is a 3-D cube; decide how to store it (one band per height is the simplest).

### 13.9 Soil moisture from InSAR (L, longer-term, research)
- [ ] **Soil moisture from interferometric phase, coherence and closure phase**, next to the backscatter-based operators in rstb.
  - **Reference.** [INSAR4SM](https://github.com/moistx-labs/INSAR4SM) (GPL-3.0): Sentinel-1 and NISAR, arid regions only. It needs ERA5-Land weather data and soil texture maps. Its one-year case study reports 1.7% RMSE at a single station in California.
  - **Plan.** Repeat the published case study first. Go on only if it also works at other sites. The weather download could be shared with 13.3.
