# SAR Bathymetry Retrieval Operator — Spec

**Status:** implemented (`eu.esa.sar.fex.gpf.oceantools.BathymetryRetrievalOp`). The method was replaced on 2026-12-29
and corrected on 2026-12-30, see §8.
**Owner:** sar-op-feature-extraction

## 1. Motivation

Swell gets shorter where the water is shallow enough for the waves to feel the bottom, and the linear dispersion relation
connects the wavelength with the depth. This is an established way to map shelf depths (about 10-60 m) from SAR images,
used by DLR (Wiehle et al.) and the ESA-funded Co-ReSyF project. See `SAR-Application-Operators-Gap-Analysis.md` §B.3.

## 2. Algorithm

The swell is a broad spectrum, and all of it shifts to shorter waves in shallow water. So the operator does not look for
the wavelength of single tiles. It takes the spectrum of deep water in the same scene, transforms it to each depth, and
takes the depth whose spectrum fits the local one best.

### 2.1 Tile spectra

Tiles of `tileSize` (2560 m) with `tileOverlap` (0.75), so one tile every 640 m. A tile is used if the mask covers at
least 99 % of it. Samples are converted to linear intensity. Pixels finer than a tenth of `minWavelength` are averaged
first. A tile is not used if more than 5 % of its samples are 0 or less, which is a fill value. Per tile: clip at 5 times the
mean of the sea (ships), subtract the least-squares plane, Hann window, pad to a power of two,
2-D FFT (JTransforms), and scale the power to a sum of 1 between `minWavelength` and `maxWavelength`.

### 2.2 Deep-water reference

The mean spectrum of all tiles in `deepWaterRegionBandName`. Its peak gives the swell direction. If no peak stands out from
the speckle, the operator stops. The mean power on rings of the wavenumber `k` gives

- the background `B(k)`: more than 60 degrees from the swell direction,
- the swell `A(k)`: within 45 degrees of it, minus `B(k)`.

A tile cannot show waves of which it holds less than three (853 m), but §2.4 needs them: in shallow water, long swell has
the wavenumbers of still longer waves in deep water. Below the third ring, `A` continues with the low-frequency side of the
JONSWAP spectrum, `exp(-1.25 * ((kp / k)^2 - 1))` for the peak `kp`. Measured rings longer than the peak are limited to the
same shape plus 0.25 of the peak power, for the energy that the window spreads to them. What is stronger is not swell but,
for example, wind streaks. The third ring is at least that shape,
because the background may hide the swell there. The 0.25 was chosen on the first six scenes of §7.

If the power still rises at `maxWavelength`, the operator looks for a separate peak at shorter waves: one from which every
way to a stronger bin leads through at least 30 % less power (more in a small region). This is the swell, and the longer
pattern is taken for wind streaks. Without such a peak, the strongest ring is used, and a warning says not to trust the depths.

The period of the peak is written to the metadata (`wave_period`) and compared with `wavePeriodCheck` if that is given.
It is a check of the region and has no influence on the depths.

### 2.3 Local spectrum

The mean power `P(k)` in the 45 degree sector, averaged over the surrounding tiles with a Gaussian (sigma of half a tile,
cut at 2.5 sigma). The tile does not take part if the tiles in the coastal mask hold less than 30 % of the weight.

### 2.4 Matching

A wave keeps its period, `omega^2 = g * k0 = g * k * tanh(k * d)`, so the deep-water wavenumber `k0` becomes `k`.
The predicted swell at depth `d` is

```
T(k, d) = A(k0) * (k0 / k) * dk0/dk * (k / k0)^2 * cg(k0) / cg(k, d) = A(k0) / tanh(k * d),     k0 = k * tanh(k * d)
```

`(k0 / k) * dk0/dk` is the change of area in the wavenumber plane. `(k / k0)^2` is there because SAR images the slope of
the waves, and `cg(k0) / cg(k, d)` (group velocities) because the energy flux is constant while the waves shoal.

`a * T(k, d) + B(k)` is fitted to `P(k)` over the depth (3 to 1000 m) and the contrast `a` (0.25 to 4) with the likelihood
of exponentially distributed power. The total power is left free. There is no depth if

- the fit is not better than `B(k)` alone, without swell, by a log-likelihood of 10 (speckle alone gains about 1),
- the best depth is 3 m, where the water may have any smaller depth, or more than `depthMax`,
- `s` (below) is above 0.7. In the six scenes this lowered the error at the price of up to 25 % of the area.

The weights count independent bins of one tile. They leave out the window and the averaging of §2.3, so the likelihood is
conservative, and the thresholds are only valid together with these weights.

`bathymetry_quality` is `exp(-s)`, where `s` is the likelihood-weighted standard deviation of `ln(d)`. It is a weak
indicator: its correlation with the error was between -0.44 and +0.38 in the eight scenes of §7. The misfit of the best
model was no better (-0.2 to 0.4), so there is no goodness-of-fit band.

**Check of the region:** the tiles inside the deep-water region must come out without a depth. Their share with one is
written to the metadata (`deep_region_with_depth_percent`); above 5 % there is a warning. This finds a region that is
partly shallow. It cannot find one that is evenly shallow: 15 m of water taken for deep gave 24.5 m for a true 12 m.
`wavePeriodCheck` (warning above 10 %) finds that only if the region is much too shallow. In a simulation with 16 s swell, a
region 60 to 100 m deep changed the period by less than 10 or 12 %, and the depths came out 10 to 35 % too large. Check the
depth of the region on a chart. If the region is too narrow for the averaging of §2.3, it is not checked, and a warning says so.

The region must also be large. `deep_region_independent_tiles` counts its tiles without their overlap, and below 8 there is
a warning. A region of four by four tiles (10.2 km with the defaults) has 9 to 16, depending on its position and the overlap. In the first six scenes of §7, most regions with about 10 gave an RMSE within 3 m of that
of the full region, the worst 7 m more, while single tiles often gave the period of another swell and an RMSE of 10 to 28 m.

### 2.5 Interpolation

`interpolationMethod` (IDW with power 2, or nearest) up to half a tile from the tile centers. With an overlap below 1/3 the
radius is up to 0.75 tiles, so that no gaps are left, and may then cross a narrow strip of land. Pixels nearest to a tile
without a depth stay NaN.

## 3. Inputs

One product in ground range or map projection (the pixel spacing may change by at most 10 % within the scene) and

- an amplitude or intensity band (linear or dB), VV or HH preferred, with visible swell,
- `coastalMaskBandName` (required): the water to map,
- `deepWaterRegionBandName` (required): water deeper than half the wavelength in the same scene (200 m for a 16 s swell).

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `sourceBandName` | string | auto: VV, HH, any other | |
| `coastalMaskBandName` | string | — | required |
| `deepWaterRegionBandName` | string | — | required |
| `tileSize` | double | 2560.0 | meters, at least 3 x `maxWavelength` |
| `tileOverlap` | double | 0.75 | fraction, 0 to 0.9 |
| `minWavelength` | double | 60.0 | meters, at least two pixels; the range must hold 8 rings of width `2 pi / tileSize` |
| `maxWavelength` | double | 700.0 | meters |
| `depthMax` | double | 60.0 | meters, at most 100 |
| `wavePeriodCheck` | double | null | seconds, only compared |
| `interpolationMethod` | "IDW"/"nearest" | "IDW" | §2.5 |
| `outputQuality` | boolean | true | |

For a swell shorter than about 12 s, smaller tiles with a smaller `maxWavelength` give more detail. This has only been
tested in simulations (10 s, 1280 m tiles, `maxWavelength` 400 m).

## 5. Outputs

- `bathymetry` (float, meters) and `bathymetry_quality` (float, 0.5 to 1, see §2.4), NaN where there is no result.
- Metadata: `wave_period`, `wave_period_check`, `wave_period_difference_percent`, `deep_region_with_depth_percent`,
  `deep_region_independent_tiles`, and `coastal_tiles_with_depth_percent`, `coastal_tiles_too_deep_percent` and
  `coastal_tiles_unclear_percent` for the coastal mask. The last three are also logged, as a warning if more tiles are unclear
  than have a depth. `wave_period` is missing if there is no peak below `maxWavelength`. They are known only after processing,
  so an operator that follows in the same graph does not pass them on.

## 6. Classes

- `BathymetryRetrievalOp`: tiles, masks, averaging and output. `doExecute` computes the tile depths, `computeTileStack`
  interpolates them, so no scene-sized raster is held.
- `bathymetry/SpectralEstimator`: §2.1 and the peak of §2.2.
- `bathymetry/SpectrumMatcher`: §2.2 to §2.4. Independent of GPF.
- `bathymetry/SampleIndex`: §2.5.

## 7. Tests

**Unit tests** use swell simulated wave by wave with speckle (`SimulatedSwell`), narrow or with a JONSWAP spectrum, and exact
spectra without noise. `TestSpectrumMatcher` also compares `T(k, d)` with a numerical energy balance.

**Real scenes** (not in the repository): Sentinel-1A IW GRDH, VV, radar geometry, 9056 x 6794 pixels each, squared digital
numbers. References: NOAA NCEI DEM mosaic for the US, EMODnet for Portugal (vertical datums not harmonized, about 1 m). The
masks (deeper than 2 m and deeper than 300 m) come from the same reference, which is a better mask than a user will have. For
the longest swell (20.1 s) half the wavelength is 315 m, so its region is slightly too shallow. The first three scenes were
used to choose the settings of 2026-12-29, the first six for those of 2026-12-30. The two of Portugal were chosen by date
and wave height, and processed once after everything was fixed.

Output of the operator with default parameters, for reference depths of 8 to 40 m. "Tiles" is the depth at the tile centers
against the mean depth of the tile, "pixels" is all pixels:

| Scene | RMSE tiles | Correlation | Constant guess | Filled | RMSE pixels | Filled | Period |
|---|---|---|---|---|---|---|---|
| San Francisco 2025-02-17 | 7.7 m | 0.78 | 8.5 m | 56 % | 7.7 m | 50 % | 16.3 s |
| San Francisco 2023-12-25 | 6.0 m | 0.90 | 8.4 m | 78 % | 6.1 m | 67 % | 18.8 s |
| San Francisco 2024-12-19 | 2.0 m | 0.97 | 8.1 m | 74 % | 4.0 m | 65 % | 17.4 s |
| San Francisco 2025-03-01 | 2.9 m | 0.97 | 9.7 m | 33 % | 4.8 m | 30 % | 20.1 s |
| Washington 2023-11-14 | 3.3 m | 0.96 | 7.6 m | 100 % | 3.4 m | 100 % | 14.6 s |
| Washington 2023-11-26 | 2.6 m | 0.94 | 6.5 m | 50 % | 3.5 m | 54 % | 16.2 s |
| **unseen:** Portugal 2023-11-08 | 2.7 m | 0.93 | 7.2 m | 79 % | 4.0 m | 81 % | 11.6 s |
| **unseen:** Portugal 2023-11-14 | 4.0 m | 0.97 | 8.0 m | 100 % | 5.8 m | 97 % | 14.5 s |

"Constant guess" is the best possible single depth for the same tiles. The peak period of WAVEWATCH III (PacIOOS, `Tper`) is
16.1, 18.2, 17.9 and 20.0 s for San Francisco and 10.9 and 13.9 s for Portugal, so the periods agree within 7 %.

RMSE by depth, and the share of deeper water that wrongly gets a depth (at most `depthMax`), tile centers:

| Scene | 8-15 m | 15-25 m | 25-40 m | 40-60 m | false, 60-300 m | false, > 300 m |
|---|---|---|---|---|---|---|
| San Francisco 2025-02-17 | 1.2 m | 4.8 m | 9.1 m | 6.5 m | 4.0 % | 0 % |
| San Francisco 2023-12-25 | 1.1 m | 3.7 m | 7.2 m | 11.2 m | 5.1 % | 0 % |
| San Francisco 2024-12-19 | 1.0 m | 1.8 m | 2.1 m | 3.2 m | 6.5 % | 0 % |
| San Francisco 2025-03-01 | 1.2 m | 3.5 m | 3.2 m | 4.6 m | 1.2 % | 0 % |
| Washington 2023-11-14 | 2.5 m | 1.8 m | 4.0 m | 6.5 m | 13.5 % | 0 % |
| Washington 2023-11-26 | 3.2 m | 2.1 m | 3.3 m | 9.5 m | 0 % | 0.5 % |
| Portugal 2023-11-08 | 3.9 m | 2.7 m | 2.6 m | 3.9 m | 0 % | 0 % |
| Portugal 2023-11-14 | 7.5 m | 6.0 m | 2.6 m | 3.1 m | 4.0 % | 0 % |

`BathymetryValidationHarness` ran the whole chain from the original product, with calibration, for San Francisco 2025-02-17.
Its depths differ from those above by 0.5 m (median at 8-40 m), one step of the search. But 8 % of the tile centers differ by more than 5 m, and about a sixth
of all filled centers are filled in only one of the two runs: this scene is sensitive to small changes of the input.

The tables were made before the search for a separate peak (§2.2) and the higher threshold for very small regions. Both should
leave them unchanged, because all eight scenes had a peak in the range and regions of more than 200 independent tiles. They
have not been run again.

Limits:

- The depths are averages over several kilometres. Pixels near the coast get the depth of tiles up to half a tile farther
  out, which is mostly too large. Where the coast is not straight, they stay empty.
- Water shallower than 8 m has not been validated: no scene has a tile with a smaller mean depth. Pixels there get the depth
  of deeper tiles. In Washington 90 % of the pixels with 5-8 m were filled, 9 m too deep on average, and 37 % of those with
  2-5 m, 11 m too deep. In Portugal it was up to 15 m.
- Refraction is not modelled. The swell sector is fixed around the direction in deep water. Simulated swell turned by 50
  degrees still gave 11.5 m for 12 m.
- The scenes have swell of 11 to 20 s. Shorter swell is only tested in simulations.
- In simulations with a JONSWAP spectrum the depth is right for periods up to about 16 s and too large for longer swell:
  10 to 30 % from about 18 s, and up to 50 % around 35 m depth at 20 to 21 s.
- Wind streaks in the deep-water region were only simulated. Strong ones across the swell raise the background, and 20 m came
  out as 21 to 30 m. Along the swell, 20 m came out as 17 to 20 m. If the swell has no peak of its own beside them, the
  depths can be half the true ones, with a high quality. There is a warning in that case.
- Other waves in place of the swell, such as wind sea in a sheltered bay, give a wrong depth with a high quality. Simulated
  waves of 60 to 120 m in deep water came out as 5 to 9 m where the swell offshore had 10 to 12 s. The operator cannot detect this.
- The result for one scene can be much worse than for another (2025-02-17: 25-40 m comes out 9 m
  off, mostly too small, and the scene is hardly better than a constant guess).
- The target of the original spec, an RMSE below 3 m at 10-40 m, is met by the tile centers of four scenes
  (at 8-40 m) and by the pixels of none.

Still open: a comparison with the Copernicus Marine coastal bathymetry product (Nov 2025). The German Bight, planned
originally as a site, has no deep water in the same scene.

## 8. Why the first method was replaced

Until 2026-12-29 the operator took the strongest wave of each 640 m tile and solved the dispersion relation for it, with a
wave period from the deep water or from the user. In simulations with a single wave the error was below 1 m. In the first
three real scenes the RMSE was 10 to 15 m at 20-25 m depth and 17 to 24 m at 30-40 m, and in one scene 71 % of the deep water got a depth. The
strongest bin of a single tile is often a speckle peak at a shorter wavelength.

What was tried before §2, all worse:

- the peak of spectra averaged over adjacent tiles: 4 to 15 m, and 4 to 40 % of the deep water filled,
- matching without the slope and shoaling factors: 7 to 10 m in the first three scenes,
- matching with a spectrum cut at 500 m: about 20 m too deep.

The first version of §2.4 (2026-12-29) took waves below the third ring as absent. For swell from about 16 s on, the result then
jumped to a few depths (16, 20.5, 27, 38 and 57 m) whatever the true one. It also had no "no swell" result: speckle alone gave
3 to 4 m with a quality above 0.9. Neither showed in the tests, which had a narrow swell everywhere. Tried for the missing
waves and rejected: holding the third ring, using the measured rings, leaving the rings out of the fit (error 12 to 22 m in
the scene of 2023-12-25), and a limit calculated from the window alone (13 to 30 % too deep in simulations at 12 to 16 s).

Test any change on all scenes. One scene is not enough to choose a setting.

With the old method these parameters were removed: `wavePeriodMode`, `wavePeriod`, `azimuthCutoffWavelength`,
`convergenceTol`, `maxNewtonIterations`. A wave period cannot replace the deep-water region, because the method needs the
whole spectrum. The azimuth cutoff is only partly covered: it is contained in the deep-water spectrum, but it is not
transformed with depth.

## 9. Out of scope

- Automatic coastline/AOI delineation (user supplies `coastalMaskBandName`).
- Current-induced dispersion modification (surface currents Doppler-shift
  the apparent dispersion relation — a known second-order effect in the
  advanced literature, excluded here).
- True geostatistical kriging for §2.5 (IDW only in v1; kriging flagged as
  a future enhancement if interpolation quality proves insufficient).
- Temporal averaging across repeat passes to improve depth-estimate
  stability (v1 is single-scene).
- **Wavelet-based spectral estimation** — recent literature (Portuguese
  nearshore and Eastern Florida Sentinel-1 studies, 2024) reports wavelets
  extending the valid depth-inversion range further into the shoaling zone
  than a windowed-FFT approach can, since wavelets handle the
  non-stationary wavelength-shortening signal better than an approach
  assuming local stationarity per tile. Flagged here as a credible Tier-2
  upgrade path for a future version, not adopted for v1: FFT is simpler to
  implement correctly and validate first, and the dependency (JTransforms)
  is already available, whereas a wavelet implementation would need new
  library research.
- **Deep-learning / physics-enhanced hybrid retrieval** — recent work
  (2025) reports substantially better accuracy than the classical
  wave-dispersion approach (one study: RMSE 1.44m -> 0.78m in the 0-30m
  range using a physics-informed DL model on dual-pol Sentinel-1).
  Deliberately excluded here, consistent with the ML-exclusion policy
  applied throughout this gap-analysis batch (Water-Extent-Mapping,
  Sea-Ice-Classification) — noted so the accuracy ceiling of the classical
  v1 approach is known, not hidden, in case this tradeoff needs revisiting
  later.

## 10. References

- Wiehle, S., Pleskachevsky, A., & Gebhardt, C. (2019). *Automatic bathymetry
  retrieval from SAR images.* CEAS Space Journal, 11(1), 105-114.
  doi:10.1007/s12567-018-0234-4
- Alpers, W., & Hennings, I. (1984). *A theory of the imaging mechanism of
  underwater bottom topography by real and synthetic aperture radar.*
  Journal of Geophysical Research, 89(C6), 10529-10546.
- Bell, P.S. (1999). *Shallow water bathymetry derived from an analysis of
  X-band marine radar images of waves.* Coastal Engineering, 37(3-4),
  513-527.
- Co-ReSyF project (ESA-funded), methodology archived on Zenodo.
- Copernicus Marine Service, global coastal satellite-derived bathymetry
  product (launched Nov 2025; intertidal/optical/wave-kinematics layers).
- `SAR-Application-Operators-Gap-Analysis.md` §B.3 #6.
