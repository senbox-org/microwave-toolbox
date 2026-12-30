# sar-op-calibration: adversarial review (2026-12-29)

Scope: everything under `sar-op-calibration` and `sar-op-calibration-ui` at commit 7c4e354c5. That is 18.6k lines of main code, split into six batches with one reviewer each:

1. the Calibration operator core, the calibrator framework and the UI/actions;
2. Sentinel-1 calibration and thermal noise removal (TNR);
3. GRD border noise, antenna pattern removal, and RCM/SAOCOM TNR;
4. ASAR and ERS;
5. the X-band calibrators;
6. ALOS, RISAT-1, SAOCOM, NISAR and BIOMASS.

The review only read code; nothing was run. Every finding marked **verified** was confirmed by reading the code. Findings that depend on a mission document or a real product are marked as such.

## 1. Verdict

| Unit | Ready | Top reason |
|---|---|---|
| CalibrationOp | no | GPT parameter combinations give silently wrong or empty output (complex+dB, complex+Gamma virtual band, complex+beta0, a polarisation filter that matches nothing) |
| BaseCalibrator (all calibrators) | no | dB bands carry the unit `intensity`; no-data in dB becomes 0 dB |
| Calibrator / CalibrationFactory | no | Sentinel-1 and Spacety `applyCalibration` return ellipsoid sigma0, against the contract the normalised virtual bands rely on |
| OriginalRaster | yes* | Sound for subsets; misses terrain correction at the native spacing (S1 GRDH 10 m) |
| QuadInterpolator | yes | Dead and wrong; delete it |
| CalibrationOpUI + help | no | Beta0/Gamma0 outputs are offered only for S1 and BIOMASS; stale aux file and polarisation params cannot be cleared |
| Sigma0toBeta0/Gamma0 actions | no | They convert every band of the product, and take dB bands as linear |
| S1CalibrationTPGAction | no | The noise grid is sheared |
| Sentinel1Calibrator | no | SLC pixels with i = 0 become no-data (regression); TOPSAR-Split azimuth weights; map-projected input accepted; dB ignored |
| Sentinel1RemoveThermalNoiseOp | no | Inherits the Split azimuth-weight error on calibrated input; synthetic tests are skipped without data |
| S1 support (S1NoiseLutBuilder etc.) | no | Duplicate pixel indices give zero noise, and the result depends on tiling |
| RemoveGRDBorderNoiseOp | no | Subsampled subsets are accepted, and their right/bottom borders are then never searched |
| RemoveAntennaPatternOp | no | Accepted inputs give all-zero output (APS/WSS, already removed, calibrated) or an NPE (ERS) |
| RCMRemoveThermalNoiseOp | no | A calibrated ScanSAR SLC is a silent no-op that is recorded as denoised |
| SaocomRemoveThermalNoiseOp | no | Subset offsets, beams and units are ignored; parse errors are swallowed |
| ASARCalibrator | no | PRODUCT_AUX skips RSL but flags it applied; silent fallback when the old XCA is missing; TC paths untested |
| ERSCalibrator | no | VMP SLC antenna pattern: Calibration and TC disagree; range subsets get the wrong geometry |
| TerraSARX / PAZ | no | `abs(DN² − NEBN)` noise subtraction; TC skips the noise; GIM vs ellipsoid Beta0 |
| Kompsat5 | no | TC drops RF²; GIM can come from another product; no tests |
| CosmoSkymed | no* | Algorithm is right; no data-free test of the first-generation formula |
| ICEYE | no | A missing `calibration_factor` silently becomes 99999 (+50 dB) |
| Capella | no | Recalibration applies sin θ twice |
| Umbra | no | GEC fallback writes β0 into Sigma0; GEC factor is guessed |
| StriX | no | GRD gets factor 99999 (+50 dB); a dB CEOS factor is used as linear |
| Spacety | no | computeTile swallows every exception into zero tiles; TC NPE; dB ignored |
| ALOS | no* | Formula and guard are right but untested |
| RISAT-1 | no | GeoTIFF products: NPE in every tile (no Leader) |
| SAOCOM | no | SLC calibration silently ×1; a scalar LUT throws an index error |
| NISAR | no | No calibration constant or LUT is ever read (K = 1 silently); dB ignored |
| BIOMASS | no | TC applies the LUT terrain term twice; dB ignored |

## 2. Blockers (all verified)

1. **dB output has the wrong unit.** `BaseCalibrator.java:289` sets `Unit.INTENSITY` on every target band, including `*_dB`. No calibrator in the module ever sets `INTENSITY_DB`. Multilook, speckle filters, LinearToFromdB, terrain correction and the Sigma0→Beta0 actions then take dB as linear.
2. **Sentinel-1 SLC no-data on i alone.** `Sentinel1Calibrator.java:394-398` tests `dn == noDataValue` on the i sample before the i/q branch, and the reader sets no-data 0 on i/q. Every pixel with i = 0 and q ≠ 0 is blanked, in both Sigma0 and complex output. This is a regression from SNAP-4160, introduced 2026-04-02.
3. **S1CalibrationTPGAction noise grid.** `S1CalibrationTPGAction.java:228` sets `gridWidth = pixels.length + 1`, but each row writes `noiseLUT.length` values. Every row shifts by one, so the grid is sheared.
4. **StriX GRD factor 99999.** `StriXCalibrator.java:119` reads `calibration_factor` raw, and the `strix/grd` reader never sets it. The result is DN × 99999 (+50 dB) without an error. Separately, the CEOS reader stores the factor in dB (`StriXProductDirectory.java:591-593`), and it is multiplied in linearly. That second point needs a sample product to confirm.
5. **Spacety swallows errors.** `SpacetyCalibrator.java:565-567` uses `catch (Throwable e) { e.printStackTrace(); }`, so failed tiles are written as zeros.
6. **Kompsat5 TC drops RF².** computeTile uses `calibrationFactor·DN·RF²` (:446-449). `applyCalibration` uses `calibrationFactor·sin` (:338), with no RF².
7. **RISAT-1 GeoTIFF.** `Risat1Calibrator.getCalibrationFactor` (:127-141) only fills the map from the CEOS `<pol>_Metadata/Leader`, so GeoTIFF products leave it empty. `calibrationFactor.get(pol)` (:202) then throws an NPE in every tile, even though the BAND_META has `Calibration_Constant_<pol>`.
8. **SAOCOM SLC.** The scalar fallback is 1.0 and the reader never sets `calibration_factor`. The LUT attribute names are guesses, and parse errors are only logged, so SLC calibration is silently ×1. A scalar `calibrationConstant` gives a 1-element LUT, and `getSigma0Value` then reads index 1 (:81-86), an index-out-of-bounds error on every pixel.
9. **NISAR.** The reader never fills band `calibration_factor` and no LUT cube is read, so `K = 1.0` is used silently (:394). If RSLC pixels are β⁰ (to be checked against the product spec), all outputs are high by 1/sin θ. dB output is ignored, and a missing incidence grid silently gives Beta0 = Sigma0.
10. **SaocomRemoveThermalNoiseOp.** `interpolateToImageWidth` (:208-221) stretches the NESZ vector over the current width, with no subset offset. No original-raster checks are made. Noise units and the input's calibration state are not checked.

## 3. Majors

### Framework and Calibration operator
- **Sentinel-1 and Spacety TC normalisation.** `Sentinel1Calibrator.applyCalibration` (:497-536) and Spacety (:617-) return ellipsoid sigma0 and never use `localIncidenceAngle`. `CalibrationFactory` builds the normalised Gamma0/Beta0 and `_use_inci_angle_from_ellipsoid` bands on the assumption that the value is on the projected local angle. `TestCalibrationInTerrainCorrection:107,167` encodes the current behaviour. **Needs a decision:** fix the code to follow the contract (and change the test), or document the exception.
- **dB clamp.** In every calibrator, `sigma < 1e-30 ? -underFlowFloat`: a zero or no-data pixel becomes −1e-30 dB, which is 1.0 linear and passes the `!= 0` no-data check.
- **Recalibration of calibrated input.** The `inputSigma0` path takes Beta0/Gamma0 sources as sigma0 in TSX, PAZ, K5, ALOS, StriX, ASAR, ERS and SAOCOM. Capella and Umbra calibrate a second time. Only CSK, ICEYE, BIOMASS and RCM convert by quantity.
- **CalibrationOp, unguarded combinations.**
  - complex+dB writes garbage for negative i/q;
  - complex output ignores the beta0/gamma0 selection;
  - `createGamma/BetaVirtualBand` converts i/q bands;
  - a polarisation filter that matches nothing gives an empty target without an error.
- **CalibrationOpUI.**
  - The output-quantity checkboxes are shown only for S1 and BIOMASS, so most missions cannot get real Beta0 from the GUI.
  - A stale `externalAuxFile` cannot be cleared once the combo is disabled.
  - The polarisation list has no `emptySelectionClears`, so a stale S1 selection empties an HH product.
  - The detected-product default (PRODUCT_AUX) differs from the op and the help (LATEST_AUX).
- **Sigma0toBeta0/Gamma0 actions.** They call `createBeta/GammaVirtualBand(product)` on every band, and on TC products the expressions become invalid. The enable test `contains("intensity")` matches `intensity_db`.
- **S1CalibrationTPGAction.** Vectors are put on a uniform grid at irregular positions, subset offsets are ignored, and for IPF ≥ 2.9 the azimuth noise is missing.

### Sentinel-1
- **TOPSAR-Split azimuth weight** (needs a test with data to measure the size). `lineTimeInterval = (stop − start)/(numberOfLines − 1)` takes the ADS header times of the full swath but Split's reduced `numberOfLines` (`TOPSARSplitOp:509`). With the offset added, `muY` is extrapolated and unclamped. The same error is in the TNR calibrated path (:1179-1180). Fix: interpolate by `vec.line` and clamp μ.
- **Map-projected input.** Sentinel1Calibrator.validate never calls `checkIfMapProjected`, and OriginalRaster's spacing check passes TC at 10 m on GRDH.
- **dB.** `outputImageScaleInDb` is never applied by Sentinel1Calibrator, even though the bands are named `_dB`. Calibrated dB input does not remove the old LUT (about −47 dB). The no-data test runs on dB values.
- **IPF version.** `priorToIPFV234` parses with `Float.valueOf` of the last token rather than `S1IpfVersion`, so COG or repackaged products may throw.
- **S1NoiseLutBuilder duplicate indices.** A single `if` to advance, and `interpol` returns 0 when x1 == x2, so the result is zero noise and depends on the tiling. The legacy path was already fixed.

### Border noise, antenna pattern, RCM
- **RemoveGRDBorderNoiseOp** keeps its own spacing-only check (:302-327) and never calls `OriginalRaster.checkNotSubsampled`. A subsampled full scene then never searches its right and bottom edges, and the ESA path indexes the noise vectors with subsampled coordinates.
- **RemoveAntennaPatternOp.**
  - The guard `contains("ASA_IMS_1") && !contains("ASA_APS_1")` (:107) admits APS/WSS. `ASARCalibrator.removeFactorsForCurrentTile` then returns without writing (`!srgrFlag`), so the output is all zeros.
  - A product with `ant_elev_corr_flag=0` gets gain 0 (`targetTileOldAntPat` is unfilled), also all zeros.
  - Calibrated input is not refused.
  - ERS with the CEOS antenna-pattern flag 0 gives an NPE on `antennaPatternGain`.
- **RCMRemoveThermalNoiseOp** guards ScanSAR SLC on `isComplex` (:272) instead of `complexCalibration`. A calibrated ScanSAR SLC then gets noise 0 (unknown) everywhere but is flagged denoised.
- **SaocomRemoveThermalNoiseOp.**
  - Several LUT files of one polarisation overwrite each other.
  - Partial parses still flag every band as denoised.
  - Exceptions lose their cause.

### ASAR and ERS
- **ASAR PRODUCT_AUX on IMS/APS.** RSL is skipped (`targetTileSlantRange` is null), yet `range_spread_comp_flag=1` is written. The per-line slant-range interpolation is dead work.
- **ASAR, missing old XCA** (:419-423). Retro-calibration is silently switched off (`// todo should warn the user`).
- **ASAR XCA download.** `getOldXCAFilePath` returns `<name>.zip` after downloading, while `isFileExisting` never tries the bare name, so the first run can take the silent fallback.
- **ASAR WSS TC performance.** A new `TiePointInterpolator` per pixel, which runs a Jama least-squares solve each time. Fix: reuse the field.
- **ERS VMP SLC** (unsettled, depends on reading Laur et al.). Calibration applies no antenna pattern for ERS-1 after 1995-07-16 and for ERS-2 (Appendix C returns 1.0), while `applyCalibration` divides by G². The two differ by about 1.1–1.5 dB at the swath edges.
- **ERS multilooked-PRI TC** drops the replica-power and ADC corrections that Calibration applies. The test encodes this.
- **ERS CEOS geometry.** It is built from the first range pixel of the leader with no `subset_offset_x` (none in the file), so range subsets shift the incidence angle, antenna pattern and RSL.
- **ERS ADC on SLC.** Each tile reads about 16× its area through a fresh JAI chain.

### X-band
- **TSX/PAZ noise subtraction.**
  - `Ks·abs(DN² − NEBN)` (:461) turns noise-dominated pixels positive, and DN = 0 is no longer no-data.
  - `applyCalibration` never subtracts noise.
  - With GIM, Beta0/Gamma0 divide by the ellipsoid grid.
  - The GIM is read beside the file with no size or subset check, and never disposed.
  - PAZ is a line-for-line copy of TSX.
- **Kompsat5.**
  - The reference slant range and angle are unused.
  - The constant is inverted when it is above 1 (a guess).
  - Any `*GIM*.TIF` in the parent folder is used, also for HDF5 products.
  - GEC_B/GTC_B handling is inconsistent with `applyCalibration`.
- **ICEYE.** No NO_METADATA guard on `calibration_factor`.
- **Umbra.** The GEC fallback without an incidence grid writes β0 into Sigma0 and Gamma0; the GEC factor key is guessed.
- **Spacety.**
  - RangeDoppler calls `setUserSelections` only for Sentinel1Calibrator, so the Spacety LUT map is empty, giving an NPE.
  - dB output is not implemented.
  - The retro factor is not squared.
  - `while ((float) calValue < 1e-5) dn *= 2` loops forever when `calibrationFactor` is 0.

### ALOS, RISAT-1, SAOCOM, NISAR, BIOMASS
- **SAOCOM LUT mapping.** It ignores subsets and TOPS swath widths, LUTs are keyed by polarisation only, and the mapping is off by one. computeTile and `applyCalibration` disagree for calibrated input.
- **BIOMASS TC.** It returns `β⁰·LUT_σ·sin(local)/sin(ell)`, but the LUTs carry terrain, so the terrain term is applied twice. dB output is ignored.
- **RISAT-1.** Missing or zero constants give K = 1 silently, or an NPE.
- **ALOS.** The NO_METADATA guard and the CF − 32 convention have no test.

## 4. Minor (selected)
- **Phase bands.** They are dropped by `BaseCalibrator.outputInIntensity`, so the "abs_phase passed through" branches in every calibrator are dead.
- **Half-pixel mismatch.** `sigma0ToTargetQuantity` samples at (x, y) + 0.5 and `calibratedToSigma0` at (x, y).
- **QuadInterpolator.** Unused and wrong; delete it.
- **TiePointInterpolator.** `(double)(x*x)` is an int multiply that overflows for x > 46340; the biquadratic ignores the grid offset.
- **ERS.**
  - `SimpleDateFormat` uses the default time zone and locale (under a non-English locale outside GPT, calibration fails).
  - `pvID.compareTo("6.8")` compares strings.
  - The PGS pattern index is unclamped.
- **Sentinel-1.** WV imagettes share one calibration data set; a debursted detected TOPS SLC is accepted.
- **UIs.**
  - The Sentinel-1 TNR UI does not restore the saved polarisations.
  - The RemoveAntennaPattern UI does not restore `sourceBands`.
  - The CalibrationOpUI browse dialog throws an NPE on cancel.
- **CalibrationOp help.** It omits Capella, Umbra, SAOCOM, StriX, Spacety, NISAR and BIOMASS.
- **Error messages.** They are double-wrapped (`new OperatorException(e)`).

## 5. Testing gaps
- No data-free radiometry test for: S1 Beta0/Gamma0/DN, Kompsat5 (no test of any kind), Spacety computeTile, TSX/PAZ noise, the first-generation CSK formula, ALOS absolute values, RISAT-1, SAOCOM LUT, NISAR absolute values, ASAR/ERS `applyCalibration`, and `removeFactorsForCurrentTile`.
- `TestNormalisationMatchesCalibration` leaves out S1, Spacety, CSK, K5 and ASAR, and feeds StriX a linear factor.
- No test for:
  - dB output (values and unit);
  - complex+dB;
  - an empty target after the polarisation filter;
  - recalibrating a Beta0 source;
  - the all-zero incidence guard;
  - the `toProjectedLocalAngle` throw;
  - Split followed by Calibration (and then TNR);
  - map-projected S1 input;
  - subsampled border-noise input;
  - APS/WSS in RemoveAntennaPattern;
  - calibrated ScanSAR SLC in RCM TNR;
  - SAOCOM subsets.
- Data-gated setUp hides synthetic tests: `TestCalibrationOp` needs seven files, `TestRemoveThermalNoiseOp` the GRD+SM data, and `TestRemoveAntennaPatternOp` three files.
- No tests for the UIs, the Sigma0→Beta0/Gamma0 actions or the TPG action.

## 6. Performance and memory
- `TiePointGrid.getPixelDouble` is called per pixel in `sigma0ToTargetQuantity` and `calibratedToSigma0`, and in most calibrators. Use one `getPixels` per tile row; S1 IW GRD alone needs about 425 M interpolations per band.
- `getQuantity(sourceBandName)` string compares per pixel in TC `applyCalibration`; cache them per band.
- **TSX/PAZ:** a `double[h][w]` noise array per tile per target band, recomputed for Sigma0, Beta0 and Gamma0.
- **ASAR:**
  - convert the 201-entry patterns from dB once;
  - compute elevation and gain per column per tile;
  - reuse the interpolator in the TC paths.
- **ERS:**
  - compute ADC once per scene;
  - loop y-outer;
  - precompute the per-column factors.
- **Border noise:** `noisePower` scans every vector per strip pixel (about 167 M evaluations for IW GRDH); bracket once per line.
- **S1 TNR:** with `outputNoise` the noise block is built twice per tile.

## 7. Fixes (2026-12-30)

All uncommitted, on branch `sar-op-utilities-fixes`. Tests: sar-op-calibration and sar-op-calibration-ui, 362 run, 0 failures, 43 skipped (data-gated). The sar-op-sar-processing terrain-correction tests also pass (TestRangeDopplerOp, TestTerrainCorrectionNormalisedBands and others). The dependent modules compile; three test-only modules cannot resolve their dependencies offline.

**Decision on the open question.** Terrain correction gets sigma0 on the projected local angle, `sigma0_ell · sin(local) / sin(θ_ell)`, from every calibrator. That includes Sentinel-1 and Spacety, which returned ellipsoid sigma0. `TestCalibrationInTerrainCorrection` now has an incidence grid in its products, and a new test checks a local angle that differs from the ellipsoid angle.

### Framework and Calibration operator
- **dB output** has the unit `intensity_db` and uses no-data. `BaseCalibrator.linearToDb` writes the target no-data where there is no power, instead of `-underFlowFloat`. Every calibrator uses it, including Spacety, NISAR and BIOMASS, which had ignored dB.
- **CalibrationOp** refuses:
  - complex output with dB, or with Beta0/Gamma0 (real or virtual);
  - a target with no calibrated band.
  The external aux file is passed only with "External Auxiliary File". For Sentinel-1, the virtual Beta0/Gamma0 selections give real bands.
- **Virtual bands.**
  - They are made from real Sigma0 bands only, and named after the Sigma0 band's suffix.
  - dB is handled (pow/log10, with no-data), and unit, no-data and geocoding are copied.
  - The Sigma0→Beta0/Gamma0 actions act on the selected band only and are enabled only for a real Sigma0 band on the ellipsoid grid.
- **`Calibrator.dispose`** is a new default method, called by `CalibrationOp.dispose`. TerraSAR-X, PAZ and Kompsat-5 close their GIM product with it.
- **TiePointInterpolator.** The fit is in double (`x * x` overflowed past 46340 pixels), the biquadratic takes the grid offset, and a negative row is clamped. `QuadInterpolator` was deleted (`git rm`, staged).
- **CalibrationOpUI:**
  - the aux file is enabled only for ENVISAT;
  - the output checkboxes are shown for all missions, and polarisations for all missions;
  - stale `externalAuxFile` and polarisations are cleared;
  - a cancelled browse dialog is handled.
- **S1CalibrationTPGAction.** The grids are resampled on a regular grid with the subset offset. The noise grid has no shear and uses range vectors only (documented).

### Sentinel-1, TNR
- **Sentinel1Calibrator:**
  - no-data is tested on i and q together;
  - map-projected input and debursted TOPS SLCs are refused;
  - the azimuth weight is line-based and clamped (TOPSAR-Split);
  - the pixel index is clamped;
  - dB input removes the retro LUT;
  - the IPF version comes from `S1IpfVersion`.
- **Sentinel1RemoveThermalNoiseOp:**
  - line-based weights;
  - a clear error for a missing `thermalNoiseCorrectionPerformed`, for both flags set, for DN noise names, and for a GRD without azimuth vectors.
  - `S1NoiseLutBuilder` handles duplicate indices.

### Border noise, antenna pattern, RCM, SAOCOM TNR
- **RemoveGRDBorderNoiseOp:**
  - uses `OriginalRaster.checkSentinel1`, which covers subsampling and the subset offset, and refuses map-projected input;
  - the trim threshold must be ≥ 0;
  - the noise is computed lazily, only up to the cut (`BorderCutDetector.esaCut(double[], IntToDoubleFunction, double)`), and the vector lines are found by bisection.
- **RemoveAntennaPatternOp** refuses:
  - ASAR IMS/APS/WSS and every slant-range ENVISAT product;
  - calibrated products;
  - products whose pattern was removed already;
  - detected products with `ant_elev_corr_flag = 0`.
  Target bands keep their no-data. The ERS antenna gain is computed lazily, so there is no NPE without ADC.
- **RCM TNR.** The ScanSAR guard uses `complexCalibration`, so detected SLCs and GRC are covered. `RCMNoiseModel.parse` refuses per-beam vectors without a burst map.
- **SAOCOM TNR:**
  - refuses dB bands, subsets with an offset, a band without a LUT among bands with one, and two LUTs of one polarisation;
  - parse errors raise, the cause is kept, and a width of 1 is handled;
  - a map-projected product gets a warning.
  - **Correction to §2.10:** calibrated input is *not* refused. The reader marks DI/GEC/GTC as σ0 (`SaocomProductDirectory:196-198`), which is what the noise vectors are in.

### ASAR and ERS
- **ASAR:**
  - the range spreading loss is applied with Product Auxiliary File, where it was skipped but flagged as applied;
  - a missing old XCA logs a warning;
  - the old XCA path after a download is the bare name;
  - the remote path has a default;
  - each calibration constant in use must be > 0;
  - terrain correction reuses the field interpolator;
  - calibrated Beta0/Gamma0 input is converted.
- **ERS:**
  - the CEOS geometry adds `subset_offset_x`;
  - multilooked terrain correction applies the replica factor, as computeTile does;
  - the date formats use `Locale.ENGLISH` and UTC;
  - the processing version is compared numerically ("10.1" was before "6.8");
  - the PGS table index and the TC column are clamped;
  - the ADC flags are volatile;
  - dB output gives no-data instead of -Infinity;
  - calibrated input is converted.

### X-band
- **TerraSAR-X / PAZ:**
  - the noise is `DN² − NEBN`, clipped to 0, and DN = 0 stays 0 (`abs` turned no-data into the noise power);
  - terrain correction subtracts the noise;
  - with a GIM, Beta0/Gamma0 are on the GIM angle, and the GIM tile is indexed by its own buffer;
  - a GIM that is not of the product's raster, or of a subset, is not used;
  - map-projected products skip the noise with a warning;
  - the metadata lookups are null-safe, and a missing constant is a clear error;
  - calibrated input is converted.
- **Kompsat-5:**
  - terrain correction includes RF²;
  - the GIM is used only when it is the only one beside a GeoTIFF product and of its size, and not for subsets;
  - the calibration constant must exist and be > 0;
  - calibrated input is converted;
  - Beta0/Gamma0 use the GIM angle.
- **ICEYE.** A `NO_METADATA` or non-positive factor is refused (when not calibrated).
- **Capella.** Calibrated input is converted from each band's own quantity.
- **Umbra.** Calibrated (Sigma0/Beta0/Gamma0) bands are refused. Without scale grids and without an incidence grid, only Beta0 can be made.
- **StriX:**
  - a missing factor is refused;
  - a factor with unit dB is converted, `10^(CF/10)`;
  - calibrated input is converted.
- **Spacety:**
  - errors raise;
  - no selected polarisation means all of them;
  - terrain correction uses the sigma0 LUT, on the projected local angle;
  - dB output;
  - the retro LUT is squared and applied to dB input too;
  - the floor loop is bounded;
  - the vector index after the last vector and the pixel index are clamped, with μ clamped.

### ALOS, RISAT-1, SAOCOM, NISAR, BIOMASS
- **ALOS.** Calibrated input is converted.
- **RISAT-1.** The constants are read from BAND_META (`Calibration_Constant_<pol>`) when there is no Leader. A missing or 0 dB constant is refused. The `RisatCeosProductDirectory` field name is `Calibration_constant`, as in the risat record definition (sar-io).
- **SAOCOM:**
  - a scalar LUT is used as such;
  - a LUT is mapped first-to-last pixel (it was off by one);
  - parse errors raise, and two LUTs of one polarisation are refused;
  - a product with neither a LUT nor a factor is refused (when not calibrated);
  - LUT calibration of a subset with an offset is refused.
- **NISAR:**
  - a product with no constant and no LUT is refused, and a band without its constant raises;
  - Beta0/Gamma0 without an incidence grid raise;
  - the source quantity is taken per band;
  - dB output;
  - terrain correction always normalises sigma0.
- **BIOMASS.** dB output, and a null unit is skipped.

### Tests added
- **TestCalibrationGuards** (new): StriX dB factor and missing factor, ICEYE/NISAR/RISAT-1 missing constants, Umbra calibrated input, Capella Gamma0 input, SAOCOM scalar LUT / no LUT / subset, and the RISAT-1 BAND_META constant against the Leader one.
- **TestRemoveAntennaPatternOpGuards** (new, data-free): slant range, no pattern, calibrated.
- **TestSaocomRemoveThermalNoiseOp:** dB, subset, a band without a LUT, two LUTs.
- **TestCalibrationInTerrainCorrection:** projected local angle for S1 and Spacety; the SLC fixtures now have bursts.
- Smaller tests:
  - `TestRCMNoiseModel`: per-beam vectors without a burst map;
  - `TestBorderCutDetector`: the lazy noise gives the same cut;
  - `TestTiePointInterpolator`: beyond 46340 pixels;
  - `TestBaseCalibrator`: `linearToDb`.
- `TestCalibrationVirtualBands` expects the new, parenthesised expression.

## 8. Not done, or needing data (2026-12-30)
- **NISAR.** Done later the same day, see §9.
- **BIOMASS TC.** Left as it was. If the `sigmaNought` LUT is computed on the DEM, TC applies the terrain term twice and should return `β0 · sin(local)`. The tests encode the current, ellipsoid-LUT contract. A TODO is in the code.
- **StriX.** `10^(CF/10)` follows the other CEOS missions. Whether a 32 dB SLC offset applies, as for ALOS, is not documented. A sample product with a known σ0 is needed.
- **ERS VMP SLC.** Calibration and TC still differ for the antenna pattern. The Laur et al. reference is needed to decide which is right.
- **K5.** The formula itself, and GEC_B / GTC_B (no incidence term), are unverified against the KOMPSAT-5 calibration note.
- **SAOCOM:**
  - the LUT attribute names are still guesses;
  - TOPS swath widths (one LUT per swath) are refused, not mapped;
  - a subset cropped from the right with offset 0 is not detected;
  - `TestNormalisationMatchesCalibration.saocom` puts its LUT under a `values` attribute that the parser does not read, so it tests the scalar factor, not the LUT.
- **ALOS L1.0.** Not refused explicitly (the reader does not open it).
- **Performance (§6).**
  - Done: only the border-noise bracket.
  - Not done: the per-pixel TPG reads, the TSX noise array per target band, and ASAR/ERS precomputation.
- **Testing gaps not closed:**
  - TSX/PAZ noise and K5 (both need full mission metadata);
  - Spacety computeTile;
  - ERS/ASAR `applyCalibration`;
  - the UIs.
- **Phase bands.** They are still dropped by the intensity outputs, without a note.

## 9. NISAR RSLC calibration metadata (2026-12-30)

The fix round made the calibration refuse every real NISAR RSLC product: the reader filled no constant. Now:
- **The reader** (`NisarRSLCProductReader.addBandCalibration`) writes a `Band_<pol>[_S]` element for each i/q pair, with the polarisation, the band names, `COMPLEX` and `calibration_factor = 1`.
- **The constant is 1, because RSLC pixels are β⁰** (|s|² = β⁰). The evidence:
  - the RSLC product specification;
  - the real GCOV product the fixtures were cloned from records its RSLC input as `inputBackscatterNormalizationConvention = beta0`;
  - its `calibrationInformation/frequencyX/<pol>/scaleFactor` is described as "applied to … complex amplitude".
  The `radiometricCalibrationConstant` that the calibrator's javadoc named does not exist in that layout.
- **The calibrator** takes the constant as β⁰ per |s|²:
  - σ⁰ = K·|s|²·sin θ;
  - β⁰ = K·|s|²;
  - γ⁰ = K·|s|²·tan θ;
  - θ is the ellipsoid incidence angle of the band's own grid.
  Before, it had taken K as a σ⁰ constant, so Sigma0 would have been β⁰. Sigma0 and Gamma0 now need the incidence grid. A constant ≤ 0 or non-finite is refused.
- **Tests:**
  - `TestNisarRSLCCalibrationMetadata` (sar-io, synthetic);
  - `TestCalibrationGuards.nisarRslcPixelsAreBeta0` checks the absolute σ⁰, β⁰ and γ⁰;
  - `TestNisarCurrentProducts` checks the band metadata of the two real RSLCs (data-gated);
  - the data-gated `TestCalibrationNisarFrequencyB` checks σ⁰/β⁰ = sin θ, which still holds.
- **Not verified on a real product here** (no NISAR data on this machine). Run `TestNisarCurrentProducts` and `TestCalibrationNisarFrequencyB` with the test data. A corner-reflector check against `cr/2025-05-22_0000_Rosamond-corner-reflectors_with_plate_motion.csv` would confirm the absolute level.
