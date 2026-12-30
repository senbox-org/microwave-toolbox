# sar-op-calibration: adversarial review, round 2 (2026-12-30)

Scope: the uncommitted working tree after the fix round (§7–9 of `sar-op-calibration-2026-12-29.md`), the same six batches as round 1, one reviewer each. The reviews only read code. The findings in bold under §2 were checked against the code by me; the others are as the reviewers reported them.

## 1. Verdict

| Unit | Ready | Top reason |
|---|---|---|
| CalibrationOp | no | None of the new guards is tested; a linear band named `_dB` gives dB virtual bands |
| BaseCalibrator / Calibrator | no | Radarsat-2 and RCM (rstb) still write `-underFlowFloat` for dB; terrain correction never calls `calibrator.dispose()` (GIM leak) |
| CalibrationFactory / Registry | yes | Contract and guard hold and are tested |
| OriginalRaster | yes | Verified and tested |
| TiePointInterpolator | yes | Overflow fix tested; the biquadratic offset fix is unreachable (ASAR uses quadratic only) |
| CalibrationOpUI | yes* | Correct by reading; no tests in the UI module |
| Sigma0→Beta0/Gamma0 actions | yes | Correct for real Sigma0 bands; untested |
| S1CalibrationTPGAction | no | The rewritten resampling has no test |
| Sentinel1Calibrator | no | A merged deburst (IW1-3 → `i_VV`) passes the deburst guard; a calibrated complex input is calibrated twice |
| Sentinel1RemoveThermalNoiseOp | no | Help documents DN noise output, which throws; new guards untested |
| S1NoiseLutBuilder | no | Still tile-dependent at duplicate samples; duplicate fix untested |
| S1IpfVersion / NoiseSubtraction / S1NoiseRecalibration | yes | Correct and tested |
| RemoveGRDBorderNoiseOp | yes | Correct; the lazy-noise test is circular |
| RemoveAntennaPatternOp | no | The data test still exempts only the old messages, so it fails on the new refusals |
| RCMRemoveThermalNoiseOp | no | ScanSAR complex products with a reference vector, as in the repo's own fixture, pass the guard |
| SaocomRemoveThermalNoiseOp | no | Malformed LUTs pass silently; cropped subsets get the full-swath noise; LUT values unchecked |
| ASARCalibrator | no | **Regression:** the new RSL branch reads line times that are set only with antenna pattern correction |
| ERSCalibrator | no | Multilooked TC still lacks ADC and VMP pattern; multilooked SLC calibrated as PRI |
| TerraSAR-X / PAZ | no | The default noise path and the GIM path have no test |
| Kompsat-5 | no | GIM still read at the source band's buffer index; NPEs before the clear errors; RF = 99999 accepted |
| COSMO-SkyMed | yes | No new defect |
| ICEYE | yes | Fix holds and is tested |
| Capella | yes | Fix holds; TC consistent for every accepted input |
| Umbra | yes | Fixes correct; GEC-without-grid refusal untested and fails late |
| StriX | no | The dB/linear unit test cannot tell them apart (the header gives every factor the unit dB); SLC level unverified |
| Spacety | no | Calibrated input converted with band 0's quantity for every band; computeTile untested |
| NISAR | yes | β0 model consistent with code and fixture; latent A/B constant key |
| RISAT-1 | yes | Field name matches the record definition; refusals hold |
| SAOCOM | no | Parse errors still swallowed; a polarisation without a LUT is calibrated ×1 |
| ALOS | yes | Conversion correct; untested |
| BIOMASS | yes* | TC terrain term still open (TODO) |

## 2. Blockers and majors

### Regressions from the fix round
1. **ASAR RSL branch (`ASARCalibrator.java:955`, `computeSlantRangeForCurrentTile` :1267).** `firstLineUTC` and `lineTimeInterval` are set only under `if (applyAntennaPatternCorr)` (:187-191), and the new branch runs only when it is false. For ground-range input with more than one SRGR record, `getSRGRCoefficientsForARangeLine(0)` extrapolates and the slant range, and so the RSL factor, are wrong. This path is reached by calibrating a RemoveAntennaPattern output with "Product Auxiliary File". That combination should be refused anyway: the pattern removed is never re-applied.
2. **ASAR Calibration vs TC.** `applyCalibration` still skips RSL for Product Aux (:1500), while `computeTile` now applies it. The two differ by (R/800 km)³ or ⁴.
3. **RemoveAntennaPattern data test.** `TestRemoveAntennaPatternOp.exceptionExemptions` (:58-61) lists the old messages only, so `testProcessAllASAR` fails on APS, slant-range and calibrated products in the data tree.
4. **§7's claim "every calibrator uses `linearToDb`" is false** for Radarsat-2 (`Radarsat2Calibrator.java:293`) and RCM (`RCMCalibrator.java:573, 676`) in rstb. They now get `intensity_db` with no-data on (from BaseCalibrator), but still write `-underFlowFloat`, a valid ≈0 dB.

### Incomplete fixes
5. **Sentinel-1 deburst guard.** `validate` uses `isTOPSARProduct()`, which looks at band names. A multi-swath deburst renames `i_IW1_VV` to `i_VV` and passes. TNR uses the acquisition mode and refuses it. Deburst does not rewrite the vectors' `line`, so the new line-based weight is wrong on it.
6. **Sentinel-1 calibrated complex input.** The i/q branch (`Sentinel1Calibrator.java:446-458`) does not apply the retro LUT, so re-calibrating a complex Sigma0 output divides by LUT² again.
7. **Kompsat-5 GIM index.** `getIncidenceAngle(x, y, gimBandData, srcIdx)` (:489, :669) reads the GIM with the source tile's index: the TSX bug fixed in TSX/PAZ but not here. `computeCellSize` (:237-241) and `getGIMParameters` are not null-safe and run before the clear errors. `rescalingFactor == NO_METADATA` is accepted (RF² = 1e10).
8. **StriX dB gate.** `AbstractMetadata.java:325` gives `calibration_factor` the unit "dB" in every header, so a linear factor is converted as dB as well.
9. **Spacety calibrated input** uses `getCalibrationType(sourceProduct.getBandAt(0))` (:119) for every band (fixed in Capella, BIOMASS and NISAR, not here).
10. **SAOCOM calibrator.** `parseFloatString` (:259-269) returns null on `NumberFormatException` and for one token, so a corrupt LUT is skipped without error. Once any polarisation has a LUT, one without falls back to `scalarCalibrationFactor` = 1 (:293-302). The LUT is looked for one level too high (`AddXMLMetadata` nests the XML root), so real LUTs are probably never found (data needed).
11. **SAOCOM TNR.** The same swallowing in `parseFloatString` (:209-222). A crop from x = 0 gets the full-swath vector stretched over it (needs the original width). LUT values are not checked (≤ 0 or non-finite, or dB).
12. **RCM TNR ScanSAR.** `complexCalibration && referenceNoiseLevel == null` (:274) does not fire for a noise file with both a reference and per-beam vectors, as in `src/test/resources/rcm/noiseLevels_HV_small.xml`. The fix: in `parse`, refuse `!perBeam.isEmpty() && bursts.isEmpty()`.
13. **ASAR AP subsets.** `productType.startsWith("ASA_AP")` (:649, :657) misses "Derived from (ASA_APP_1P)", so the second constant is 0 and band 2 is Infinity on the metadata path (as reported, not yet confirmed).
14. **ERS multilooked TC** applies the replica factor now, but not the ADC power loss or the VMP antenna pattern correction that `computeTile` applies. A multilooked SLC (DETECTED after Multilook) is calibrated as a PRI. VMP after RemoveAntennaPattern is never re-applied (ERS-2, ERS-1 after 1995-07-16).
15. **Terrain correction never disposes the calibrator** (`RangeDopplerGeocodingOp.dispose` :385, `SARSimTerrainCorrectionOp.dispose`). The TSX/PAZ/K5 GIM product leaks.
16. **CalibrationOp `_dB` names.** `createTargetBandNames` keeps the source suffix, so recalibrating `Sigma0_VV_dB` to linear gives a linear `Sigma0_VV_dB`, and `createVirtualBand` (:293) takes it for dB.

### Testing gaps (majors)
- Sentinel1Calibrator `computeTile`: no data-free test (i/q no-data, deburst guard, line weights, clamps, dB input).
- TSX/PAZ noise path (the default for most products), the GIM branch; Kompsat-5 entirely; Spacety `computeTile`.
- CalibrationOp guards (complex+dB, complex+Beta/Gamma, zero bands, aux file).
- S1 TNR guards; S1NoiseLutBuilder duplicates; S1CalibrationTPGAction resampling.
- ASAR/ERS: every fix is data-gated or untested.

## 3. Minor (selected)
- Help: ThermalNoiseRemoval.html says DN bands give NEP noise; the code throws. CalibrationOp.html still has "different calibrations for ASAR, ERS, ALOS and Radarsat-2".
- dB no-data is the source no-data (usually 0), so a true 0 dB pixel is masked (all calibrators).
- i-only no-data in NISAR, BIOMASS and SAOCOM TNR (the S1 fix was not carried over).
- RemoveGRDBorderNoise accepts `+Infinity` as threshold (the UI refuses it); the lazy-noise test compares the overload with itself.
- S1 TNR: `getPixelIndex` -1 not clamped (:932, :1041); `-PreIntroduceThermalNoise=true` alone now fails with "not both" without saying to switch removal off.
- NISAR frequency A and B constants share one key; `dataType` unused; per-pixel `toUpperCase`.
- TSX/StriX/K5: calibrated input undone at (x+0.5, y+0.5) and re-converted at (x, y).
- Umbra GEC-without-grid refused per tile, not at initialise.
- ASAR `findXCAFile` parses dates in the local zone (the ERS fix not carried over); ERS has no constant > 0 check.
- Performance (unchanged from round 1): per-pixel vector scans and TPG reads in S1 TC (≈10¹¹ comparisons for an IW GRDH), TSX noise arrays per target band, `noiseAt` scanning every record per TC pixel.

## 4. Fixes (2026-12-30)

All uncommitted, on `sar-op-utilities-fixes`. Tests run: sar-io NISAR 94, sar-op-calibration 393, rstb-op-calibration 33, sar-op-sar-processing terrain correction 50. 0 failures. `check_javahelp` and `gen_params --check` both report 0 problems.

### Majors
1. **ASAR line times.** `getFirstLineTime` and `getLineTimeInterval` now run when either the antenna pattern or the RSL is applied.
2. **ASAR Calibration vs TC.** `applyCalibration` applies RSL under the same condition as `computeTile`. The Product Auxiliary File is refused for a product whose pattern was removed. Test: `asarWithoutItsPatternRefusesTheProductAuxFile`.
3. **RemoveAntennaPattern exemptions.** The current messages are added to the exemptions list.
4. **Radarsat-2 / RCM dB.** Both now use `linearToDb(sigma, targetBand.getNoDataValue())`, at 3 places.
5. **S1 deburst guard.** It also checks that `ACQUISITION_MODE` contains IW or EW and that the burst count is 0. Test: `aMergedDeburstOfAnIwSlcIsRefused`.
6. **S1 calibrated complex input.** Refused with "The complex product is calibrated already". Test: `aCalibratedComplexProductIsRefused`.
7. **Kompsat-5:**
   - the GIM is read with the GIM tile's own index;
   - `auxElement` gives a null-safe path with a clear error;
   - a rescaling factor of NO_METADATA or non-finite is refused;
   - a product with neither a GIM nor an incidence grid is refused;
   - the GIM product is disposed on failure.

   Tests: `kompsat5IsCalibratedWithTheRescalingFactorSquared` (Calibration = TC), `kompsat5WithoutRescalingFactorIsRefused`, `kompsat5WithoutAuxiliaryMetadataSaysWhat`.
8. **StriX.** The factor is always taken as dB. The header unit cannot tell the two apart, and the factor is dB in the StriX product format. The gate's unit test was removed.
9. **Spacety:**
   - the quantity is taken per band;
   - all LUTs are loaded for calibrated input;
   - vectors with fewer than 2 pixels or lines are refused;
   - TC with no calibration info for the band throws.
10. **SAOCOM calibrator:**
    - the LUT is also looked for under the file's XML root;
    - `parseFloatString` throws on an empty, non-number, ≤ 0 or infinite value, and takes 1 value;
    - a polarisation without its LUT is refused when other polarisations have one;
    - the subset check uses the delivered width (`OriginalRaster.checkSaocomFullSwath`), so a crop from x = 0 is refused.

    Tests: `saocomLutUnderTheFileRootIsRead`, `saocomUnreadableLutIsRefused`, `saocomPolarisationWithoutItsLutIsRefused`, `saocomCropFromTheFirstPixelIsRefused`.
11. **SAOCOM TNR:**
    - the same parse checks (negative values too);
    - the vector is searched recursively;
    - the full-swath check is shared with the calibrator, so a y-only offset is accepted;
    - an i/q pixel is no-data only when both parts are.

    Tests: `testUnreadableLutIsRefused`, `testNegativeLutIsRefused`, `testLutUnderTheFileRootIsRead`, `testCropFromTheFirstPixelIsRefused`, `testAnAzimuthOnlySubsetIsAccepted`.
12. **RCM ScanSAR.** `RCMNoiseModel.parse` refuses per-beam vectors without a burst map. A new reference-only stripmap fixture is used where the tests need no burst map. Test: `scanSarVectorsWithAReferenceButNoBurstMapAreRefused`.
13. **ASAR AP.** `startsWith("ASA_AP")` is now `contains`, in 2 places. `calibration_factor.2` is written for AP products.
14. **ERS:**
    - detected slant-range input (a multilooked SLC) is refused;
    - the VMP pattern removed by RemoveAntennaPattern is re-applied (`patternRemoved`);
    - the multilooked TC shortcut applies the antenna pattern;
    - the PGS TC index is clamped;
    - no-data pixels are skipped in removal;
    - the constant must be > 0 and finite;
    - `pvBefore68` compares numerically. Test: `ersProcessingVersionsCompareAsNumbers`.

    Still open: the ADC power loss in multilooked TC. It needs the per-pixel DN of the unmultilooked image, which TC does not have.
15. **Calibrator disposal.** `RangeDopplerGeocodingOp`, `SARSimTerrainCorrectionOp` and `RemoveAntennaPatternOp` now call `calibrator.dispose()`. `CalibrationOp.dispose` runs it in a finally block.
16. **`_dB` names.** `createTargetBandNames` strips a trailing `_dB` from the source suffix. Test: `aDbSourceGivesSigma0Names`. The virtual-band changes:
    - **Incidence grid.** The grid is checked when the band is made, and a band on another grid uses its own `incident_angle_<tag>` (NISAR frequency B).
    - **dB no-data.** The no-data test of a dB band is applied only when no-data is used.

    Tests: `aProductWithoutAnIncidenceGridIsRefused`, `aBandOnItsOwnGridUsesItsOwnIncidenceAngle`, `aDbBandWithoutNoDataIsConvertedEverywhere`. The `CalibrationFactory` virtual bands now carry their source's no-data value, which was the default 0.

### Other fixes
- **TerraSAR-X / PAZ:**
  - calibrated input is taken as noise-corrected;
  - the ScanSAR refusal is skipped for map-projected products;
  - NaN DN stays NaN;
  - a null polarisation is safe;
  - a missing GIM.tif gives a warning.
- **Umbra:** calibrated input is refused. A GEC without an incidence grid is refused at initialise when sigma0 or gamma0 is selected. Test: `umbraWithoutScalesOrIncidenceGridRefusesSigma0AtOnce`.
- **NISAR:** different A/B constants for one polarisation are refused (test: `nisarFrequenciesWithDifferentConstantsAreRefused`), and the band polarisation is uppercased once per tile. NISAR and BIOMASS mark an i/q pixel as no-data only when both parts are.
- **COSMO-SkyMed:** a polarisation without a constant throws a clear error instead of an unboxing null pointer. A band without a polarisation takes the only constant when there is one.
- **ALOS:** the calibration factor is not required for calibrated input.
- **ASAR:** `findXCAFile` parses dates in UTC with an English locale. When the old XCA file cannot be found, it is a warning unless retro-calibration is required.
- **CalibrationOp guards tested:** `complexOutputInDbIsRefused`, `complexOutputWithBetaOrGammaIsRefused`, `aSelectionWithoutBandsIsRefused`, `anExternalFileIsPassedOnlyWithExternalAuxiliaryFile`.
- **dB no-data.** dB target bands now have NaN no-data (BaseCalibrator, Spacety, RCM), as in the border-noise and TNR operators. Before, a valid 0 dB pixel was masked. Sentinel-1 now writes the target no-data value, not the source's. Test: `aDbBandHasNaNNoData`.
- **S1 TNR:** the "not both" message says to switch removal off, the dB message is clearer, and `pixelIdx0` is clamped in 2 places. **S1NoiseLutBuilder:** `<=` in the index searches. Test: `aDuplicateRangeVectorGivesFiniteNoise`.
- **S1 calibrator:** `muX` is clamped to [0, 1], as `muY` is.
- **RemoveGRDBorderNoise:** an infinite or NaN trim threshold is refused (test: `aTrimThresholdThatIsNotAFiniteNumberIsRefused`), as is an empty noise vector, or one with a value count that differs from its pixel count.
- **UI:**
  - CalibrationOpUI sends neither Beta0 nor Gamma0 with complex output, and always sends sigma0;
  - the Sigma0→Beta0/Gamma0 actions say when the band exists already;
  - S1CalibrationTPGAction skips a swath or polarisation not in the product, which used to fall back to band 0.
- **Help:**
  - CalibrationOp.html: the intro text is updated, and the help now says that dB no-data is NaN;
  - ThermalNoiseRemoval.html: the DN/NEP sentence is replaced;
  - RCMThermalNoiseRemoval.html: the burst-map requirement is described.

### Not a bug
- **TSX/StriX/K5 "half-pixel mismatch".** `TiePointGrid.getPixelDouble(int, int)` samples at (x + 0.5, y + 0.5), so undoing and re-converting the values use the same point.

### Still open
- **Data-free tests still missing:**
  - the TSX/PAZ noise path and GIM branch;
  - Spacety `computeTile`;
  - S1 TNR guards;
  - S1CalibrationTPGAction resampling (it needs the rcp module).
- **ERS multilooked TC ADC** (see 14).
- **BIOMASS TC terrain term** (TODO in the code).
- **StriX:** the 32 dB question from round 1.
- **SAOCOM LUT element names:** not yet checked against a real product.
- **Performance items** in §3: unchanged.
