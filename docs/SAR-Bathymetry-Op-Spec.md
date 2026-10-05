# SAR Bathymetry Retrieval Operator — Spec

**Status:** implemented (`eu.esa.sar.fex.gpf.oceantools.BathymetryRetrievalOp`)
**Owner:** sar-op-feature-extraction
**Companion to:** existing `WindFieldEstimationOp` (both are empirical/
spectral ocean retrievals on the same GRD/wave-mode product family; see
§8 for a possible spectral-estimation code-sharing opportunity to audit
during implementation, not assumed here).

## 1. Motivation

Open-water areas imaging swell in the wave-visible range show wavelength
shortening as waves shoal into shallow water, via the linear dispersion
relation. This is a well-established, non-ML technique for nearshore
bathymetry (10-60 m depth range) used operationally by DLR (Wiehle &
Lehner) and the ESA-funded Co-ReSyF project. `sar-op-feature-extraction`
has no bathymetry capability; this is the single cryosphere/ocean-adjacent
"physical inversion" gap identified in
`SAR-Application-Operators-Gap-Analysis.md` §B.3.

This is explicitly the highest-effort of the four specs written in this
batch (Tier 2/3 per the gap analysis) — a tiled 2-D spectral pipeline plus
an iterative non-linear solve, as opposed to the mostly-thresholding logic
of the other three. The spec below scopes a v1 that is honest about this:
single dominant swell train, deep-water-calibrated wave period, and a
required coastal AOI mask (the method is not meaningful outside the
shallow-water range it was derived for).

## 2. Algorithm

Following Wiehle & Lehner (2018) and the underlying SAR-wave-imaging
theory (Alpers & Hennings, 1984) and dispersion inversion (Bell, 1999 —
originally formulated for marine radar, directly applicable to SAR
wave-imagette intensity).

### 2.1 Tiling

Within the user-supplied `coastalMaskBandName` AOI, divide the image into
square tiles of `tileSize` meters (default 400 m, consistent with typical
Sentinel-1 wave-mode imagette sizing) with `tileOverlap` fraction overlap
(default 0.5). Each tile is zero-padded to the next power of two for FFT
efficiency.

### 2.2 Spectral estimation

Per tile: detrend (subtract tile mean), apply a 2-D Hanning window, compute
the 2-D FFT as two passes of a 1-D FFT using `edu.emory.mathcs.jtransforms.fft.DoubleFFT_1D`
— **not** commons-math3 as an earlier draft of this spec assumed: confirmed
by reading `WindFieldEstimationOp.java` (same module), which already does
tiled 2-D FFT via JTransforms (`perform2DFFT`/`computeSpectrum`) and
annulus-based wavenumber-band filtering (`applyAnnulusToSpec`) for its own
wind-direction estimation. That machinery is a close structural match for
this op's needs and is worth reusing/adapting rather than re-implementing;
it does **not** include azimuth-cutoff compensation, which this op still
needs to add new. Form the power spectrum `S(kx, ky)`.

Restrict the search to the physically plausible ocean-swell wavenumber
band:

```
k_min = 2*pi / maxWavelength     (default maxWavelength = 500 m)
k_max = 2*pi / minWavelength     (default minWavelength = 50 m)
```

Find the spectral peak `(kx*, ky*)` within the annulus `k_min <= |k| <=
k_max`, giving dominant wavelength `lambda = 2*pi / |k*|` and propagation
direction `theta = atan2(ky*, kx*)`.

**Azimuth cutoff note:** SAR imaging smears short-azimuth-wavelength
components (platform-motion-induced velocity bunching), which biases
naive peak detection toward range-traveling wave components. Apply the
same azimuth-cutoff compensation already needed for any SAR wave spectrum
—audit whether `WindFieldEstimationOp` already implements this (it
operates on the same wave/cross-spectrum family) and reuse that code
rather than re-deriving it; if it doesn't, implement the standard
Gaussian-decay compensation (Kerbaol, Chapron & Vachon, 1998) here and
flag for extraction into a shared `sar-commons` utility.

### 2.3 Dispersion inversion

The linear (deep-to-intermediate water) dispersion relation:

```
omega^2 = g * k * tanh(k * d)                                     (eq. 1)
```

`g = 9.81 m/s^2`, `k = 2*pi/lambda` (from §2.2), `omega = 2*pi/T` where `T`
is the wave period (from §2.4). Solve for depth `d` via Newton-Raphson:

```
f(d)  = g*k*tanh(k*d) - omega^2
f'(d) = g*k^2*sech^2(k*d)
d_{n+1} = d_n - f(d_n)/f'(d_n)                                     (eq. 2)
```

initialized from the deep-water estimate `d_0 = omega^2 / (g*k)`, iterated
until `|f(d_n)| < convergenceTol` or `maxNewtonIterations` (default 20) is
reached. Reject (mark no-data) tiles where the solve diverges or converges
to `d < 0` or `d > depthMax` (default 60 m — the method's known validity
ceiling).

### 2.4 Wave period estimation

`T` is the one quantity the dispersion relation can't solve for from a
single tile's wavelength alone (eq. 1 has two unknowns, `d` and `omega`,
for one `k`). Two modes, selected by `wavePeriodMode`:

- `"deepWaterReference"` (default): the user supplies (or the operator
  auto-selects, if `deepWaterRegionBandName` is a provided mask) one or
  more tiles known to be in deep water (`d -> infinity`, dispersion
  relation reduces to `omega^2 = g*k`). `T` is computed from those tiles'
  own measured `k` and assumed constant across the scene (valid for swell,
  whose period doesn't change as it shoals — only wavelength and height
  do). This is the Wiehle & Lehner default and requires no external data.
- `"userSupplied"`: `T = wavePeriod` parameter (seconds), e.g. from a
  WAVEWATCH III hindcast or a nearby buoy at acquisition time — use when
  no deep-water reference region is visible in the scene.

### 2.5 Spatial interpolation

Tile-center depth estimates are irregular/sparse (some tiles are rejected
per §2.3). Interpolate to the full-resolution AOI grid via
`interpolationMethod` (default `"IDW"`, inverse-distance-weighted,
power 2, search radius `3 * tileSize`; `"nearest"` as a cheap fallback;
true kriging deferred — see §9).

## 3. Inputs

A single SNAP product with:

- A calibrated amplitude or intensity band (`Unit.AMPLITUDE`/
  `Unit.INTENSITY`) over open/coastal water — any single polarization;
  VV or HH preferred (better wave-imaging contrast than cross-pol).
- `coastalMaskBandName` (required) — binary mask restricting computation
  to the nearshore AOI where the method is valid; the operator does not
  attempt automatic coastline delineation (see §9).

Optional:
- `deepWaterRegionBandName` — binary mask flagging tiles to use for §2.4's
  `"deepWaterReference"` mode. If omitted in that mode, the operator uses
  the `depthMax`-deepest-estimated tiles from an initial deep-water-limit
  pass as a bootstrap (flagged as a lower-confidence fallback, logged as a
  processing-graph metadata note on the output product).

## 4. Parameters

| name | type | default | notes |
|---|---|---|---|
| `tileSize` | double | 400.0 | meters |
| `tileOverlap` | double | 0.5 | fraction |
| `minWavelength` | double | 50.0 | meters |
| `maxWavelength` | double | 500.0 | meters |
| `depthMax` | double | 60.0 | meters, validity ceiling |
| `wavePeriodMode` | "deepWaterReference"/"userSupplied" | "deepWaterReference" | §2.4 |
| `wavePeriod` | double | 10.0 | seconds, used if `userSupplied` |
| `deepWaterRegionBandName` | string | null | optional |
| `coastalMaskBandName` | string | — | required |
| `convergenceTol` | double | 1e-4 | Newton-Raphson stop criterion (on `f(d)`, m²/s⁴) |
| `maxNewtonIterations` | int | 20 | |
| `interpolationMethod` | "IDW"/"nearest" | "IDW" | §2.5 |
| `outputQuality` | boolean | true | emit spectral-peak SNR band |

## 5. Outputs (target product bands)

- `bathymetry` (float, meters, `Unit.METERS`) — interpolated depth.
- `bathymetry_quality` (float, [0,1], when `outputQuality=true`) —
  normalized spectral-peak-to-background-noise ratio at each tile,
  interpolated the same way as depth; low values flag unreliable estimates
  (e.g. multi-directional sea state, insufficient swell energy).
- `wave_period_used` (single scalar metadata attribute, not a raster band)
  — records the `T` value actually used, for provenance.

## 6. File layout

- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/oceantools/BathymetryRetrievalOp.java`
  — main operator (`@OperatorMetadata` alias `"SAR-Bathymetry"`, category
  `"Radar/SAR Applications/Ocean/Bathymetry"`).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/oceantools/bathymetry/SpectralEstimator.java`
  — §2.1/2.2 (tiling, windowing, 2-D FFT via two 1-D passes, peak
  detection, azimuth-cutoff compensation).
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/oceantools/bathymetry/DispersionInversion.java`
  — §2.3/2.4 Newton-Raphson solver, pure function, independently unit
  testable against the analytical dispersion relation.
- `sar-op-feature-extraction/src/main/java/eu/esa/sar/fex/gpf/oceantools/bathymetry/IDWInterpolator.java`
  — §2.5.
- `sar-op-feature-extraction/src/test/java/eu/esa/sar/fex/gpf/TestBathymetryRetrievalOp.java`.
- Add `eu.esa.sar.fex.gpf.oceantools.BathymetryRetrievalOp$Spi` to the GPF
  SPI service file.

Compute model: tile-parallel (each tile's FFT + solve is independent);
implement as a tile-list pass producing sparse depth estimates, followed
by a second full-raster pass for interpolation — not a single
`computeTileStack` call, since the interpolation step needs the full
sparse result set before it can run. Document this two-pass structure
explicitly in the operator's `doExecute`/`initialize` split.

## 7. Test plan

1. **Unit: dispersion inversion, noiseless** — given a synthetic `(k,
   omega)` pair generated from a known depth `d_true` via eq. 1, confirm
   `DispersionInversion.solve()` recovers `d_true` to within
   `convergenceTol`-implied precision.
2. **Unit: dispersion inversion, edge cases** — `d_true` near 0 (very
   shallow) and near `depthMax` (near-deep-water limit, `tanh(k*d) ≈ 1`,
   poorly conditioned) both either converge correctly or are cleanly
   rejected, never silently return a wrong value.
3. **Unit: spectral peak detection** — synthetic sinusoidal intensity
   pattern (single plane wave, known wavelength/direction) recovers
   `lambda`/`theta` to within one FFT bin.
4. **Integration: synthetic shoaling scene** — generate a tile grid with
   wavelength decreasing per the dispersion relation toward a synthetic
   "coastline" from a specified true bathymetry profile (e.g. linear
   ramp 0-50 m), run the full operator, assert recovered `bathymetry`
   matches the true profile within a stated RMSE (target < 3 m in the
   10-40 m range, consistent with published Co-ReSyF validation figures).
5. **Integration: real site** — a Sentinel-1 scene over a charted shallow
   coastal area with published Co-ReSyF or equivalent validation (e.g.
   German Bight), compare `bathymetry` against nautical-chart depths.
6. **Integration: Copernicus Marine reference comparison** — Copernicus
   Marine launched a global coastal satellite-derived bathymetry product
   (Nov 2025) including a wave-kinematics layer; unlike a single published
   validation site, this gives a standing, authoritative, free reference
   for *any* coastal Sentinel-1 scene, not just the handful of sites with
   their own published validation papers. Compare `bathymetry` against the
   corresponding Copernicus Marine tile for at least one scene outside the
   classic German Bight/Portuguese-coast validation sites, to check the
   implementation generalizes rather than having been tuned to one place.

## 8. Dependencies

- `edu.emory.mathcs.jtransforms.fft.DoubleFFT_1D` — already a transitive
  dependency of `sar-op-feature-extraction` (confirmed: already imported
  and used by `WindFieldEstimationOp.java` in the same module) — used for
  the two-pass separable 2-D FFT; requires tile padding to a power-of-two
  side length (handled in §2.1).
- No new third-party libraries.
- **Resolved (was an audit item):** `WindFieldEstimationOp` has reusable
  tiled-2D-FFT and annulus-wavenumber-filtering machinery (`perform2DFFT`/
  `computeSpectrum`/`applyAnnulusToSpec`), worth adapting rather than
  re-implementing from scratch, but it does **not** include azimuth-cutoff
  compensation — that part of §2.2 is still new code.

## 8a. Implementation notes (additions/corrections beyond the table above)

1. **Pixel spacing resolved via `CrsGeoCoding`-independent Vincenty distance,
   not metadata.** The operator computes `pixelSpacingX`/`pixelSpacingY`
   directly from the source product's geo-coding (two short geodesic
   distances at the scene center), rather than trying metadata
   `range_spacing`/`azimuth_spacing` first the way `ComputeSlopeAspectOp`
   does — simpler, and correct for any geocoding type (map-projected or
   tie-point), not just products carrying that specific metadata field.
2. **`sourceBandName` parameter added** (default empty = auto-detect
   VV/HH-preferred, falling back to any calibrated band) — the spec's own
   §4 table didn't list one, but ocean scenes are sometimes single-pol with
   no polarization token in the band name at all, so an explicit override
   is needed the same way the other three ops in this batch needed one.
3. **`interpolateNearest` added as its own `IDWInterpolator` method**
   rather than approximating "nearest" via IDW with an extreme power — a
   dedicated nearest-sample pick has none of the numerical edge cases
   (huge exponents, floating-point tie-breaking) an extreme-power
   approximation would.
4. **The wave-period bootstrap's exact selection rule, left ambiguous in
   this spec's original text** ("the `depthMax`-deepest-estimated tiles"
   — on inspection, physically ill-defined, since you can't estimate depth
   without already knowing the period you're trying to bootstrap): resolved
   as "the top decile of valid tiles by wavelength (lowest wavenumber),
   averaged via the deep-water limit `omega=sqrt(g*k)`" when no
   `deepWaterRegionBandName` is supplied. Documented in
   `resolveWavePeriod`'s javadoc, not left implicit.
5. **A real accuracy-conditioning finding, confirmed by direct
   calculation while building the integration test, not asserted from
   theory:** the depth-from-wavenumber inversion's sensitivity
   (`dDepth/dWavenumber`) grows sharply as depth approaches the method's
   deep-water asymptote relative to wavelength — e.g. at depth=45m with a
   ~150m wavelength (`depth/wavelength ≈ 0.3`), `dDepth/dWavenumber ≈
   -2500`, meaning an FFT-resolution-scale wavenumber error (unavoidable
   at any finite tile size) produces a depth error an order of magnitude
   larger than the same wavenumber error would at depth=10-20m
   (`dDepth/dWavenumber` roughly -350 to -1100 there). This is the
   method's own known conditioning near its validity ceiling — the spec's
   own test-plan item 2 already named this for the solver in isolation —
   not an implementation defect, confirmed by feeding the FFT's actual
   recovered wavenumber into `DispersionInversion.solve` directly and
   getting the identical result the full operator produced. Practical
   consequence for users: treat `depthMax` as a hard ceiling on what the
   method will *attempt*, not a claim that accuracy is uniform up to that
   ceiling — accuracy degrades well before 60m, closer to the 10-40m range
   the original Wiehle & Lehner/Co-ReSyF validation figures (§1, §7 item
   4-6) actually cover.
6. **Test coverage**: `TestDispersionInversion` (6), `TestSpectralEstimator`
   (5, including exact wavelength/direction recovery within one FFT bin
   for a known plane wave), `TestIDWInterpolator` (6), and
   `TestBathymetryRetrievalOp` (4, including an end-to-end synthetic
   two-depth-zone scene) all pass — 21 tests total, chosen (per finding 5
   above) to sit in the method's well-conditioned depth range rather than
   near its ceiling.

## 8b. Robustness fixes from an adversarial production-readiness review

A follow-up adversarial review (independent of the implementation pass,
and of this spec's own §8a) found and these were then fixed:

1. **No per-pixel validity masking in the spectral-estimation path.**
   `BathymetryRetrievalOp.readTile` only rejected a tile outright if a
   *majority* of its pixels were invalid/no-data; any minority-invalid
   tile (realistic and routine here, not a corner case — a tile
   straddling a coastal-mask/land boundary is exactly where this
   operator's nearshore AOI runs) still passed every pixel's raw value,
   including a no-data fill (commonly `0`), straight into
   `SpectralEstimator.findDominantWave` with no masking at all. That
   polluted the tile mean (and therefore the detrended/windowed signal)
   with the invalid region's value, creating a sharp *internal* step at
   the mask boundary that a Hann window — which only tapers the tile's
   outer edge — cannot suppress, injecting spurious spectral energy that
   could win the peak search and report a confidently-wrong (not
   low-quality-flagged) depth in exactly the near-shore region where
   accuracy matters most. Fixed: `readTile` now also returns a per-pixel
   validity mask; `SpectralEstimator.findDominantWave` gained an
   overload taking that mask, computing the tile mean over valid pixels
   only and zero-filling (the neutral "no deviation from the mean"
   value) any invalid pixel post-detrend rather than windowing its raw
   value.
2. **Azimuth-cutoff compensation's quality score was computed on the
   compensated power it is trying to boost, not the physical power that
   boost is approximating.** The Gaussian compensation factor
   (`exp(ky²·β²)`, capped at 100x) amplifies power at high azimuth
   wavenumber uniformly, whether that power is a real wave signal the
   azimuth MTF suppressed or just the ever-present speckle/leakage noise
   floor at that wavenumber — at this operator's own *default*
   parameters (`azimuthCutoffWavelength=200`), the cap saturates well
   inside the default search annulus, so a noise bin there could win the
   peak search and, scored on its own (amplified) power, still report
   high confidence. Fixed: peak *location* is still chosen on
   compensated power (that boost is still needed to recover a real
   high-ky wave the MTF suppressed), but `quality` is now scored on raw,
   uncompensated power at that same location against the raw background
   — an amplified-noise pick now honestly reports low confidence instead
   of inheriting the compensation factor's inflation. Also fixed a
   misleading comment on `MAX_AZIMUTH_COMPENSATION` that described the
   cap as acting near `k_azimuth -> 0` (where the Gaussian is ~1, i.e.
   no boost at all) rather than at large `|k_azimuth|`, where it
   actually engages.
3. **Newton-Raphson divergence (`Result.invalid()` reached via the
   solver's own convergence logic, not upfront parameter validation) was
   entirely untested** — traced by direct calculation and confirmed
   self-limiting (no infinite loop or oscillation risk: when no real
   root exists, `Math.cosh` overflow drives `sech -> 0` within a handful
   of iterations, hitting the existing `fPrime == 0.0` guard well inside
   `maxIterations`), but a regression to that guard would have gone
   undetected. Fixed by adding a test that constructs a genuine
   no-real-root case (`omega` above the dispersion relation's deep-water
   supremum for a given `k`) and asserts rejection.
4. **Test coverage gaps closed**: a minority-invalid tile masked
   correctly, the azimuth-compensation path active at all (every
   pre-existing test used `azimuthCutoffWavelength=0.0`), and the
   raw-vs-compensated-power confidence split (a deliberately
   adversarial two-wave tile where the compensated-power search picks
   the physically weaker signal, and confidence must reflect that) are
   now all tested. Total: 26 tests in this module's three math classes
   (up from 21), 189/189 in the full module regression.

Not fixed (left as-is, with reasoning): `IDWInterpolator`'s disclosed
"naive O(validPixels * numSamples)" cost (§2.5, acceptable per its own
javadoc "since the coastal AOI and the sparse sample count are both
expected to be modest") was estimated during this review at several
seconds to tens of seconds for a 2-million-pixel coastal AOI against a
few thousand samples, scaling linearly into the multi-minute range for a
larger full-scene coastal strip — a real, now-quantified cost, but
restructuring it with a spatial index is a larger v2 change than a
robustness "fix," consistent with how `Water-Extent-Mapping-Op-Spec.md`
§8b treated its own analogous full-scene memory-footprint finding.

## 9. Out of scope

- Automatic coastline/AOI delineation (user supplies `coastalMaskBandName`).
- Multi-partition directional wave spectra (mixed sea + swell systems);
  v1 assumes one dominant swell train per tile.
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

- Wiehle, S., & Lehner, S. (2018). *Automated Bathymetry Retrieval from
  SAR Image Time Series Using the Open Source Framework Co-ReSyF.* CEAS
  Space Journal, 10, 197-210.
- Alpers, W., & Hennings, I. (1984). *A theory of the imaging mechanism of
  underwater bottom topography by real and synthetic aperture radar.*
  Journal of Geophysical Research, 89(C6), 10529-10546.
- Bell, P.S. (1999). *Shallow water bathymetry derived from an analysis of
  X-band marine radar images of waves.* Coastal Engineering, 37(3-4),
  513-527.
- Kerbaol, V., Chapron, B., & Vachon, P.W. (1998). *Analysis of ERS-1/2
  synthetic aperture radar wave mode imagettes.* Journal of Geophysical
  Research, 103(C4), 7833-7846 (azimuth-cutoff compensation).
- Co-ReSyF project (ESA-funded), methodology archived on Zenodo.
- Copernicus Marine Service, global coastal satellite-derived bathymetry
  product (launched Nov 2025; intertidal/optical/wave-kinematics layers).
- `SAR-Application-Operators-Gap-Analysis.md` §B.3 #6.
