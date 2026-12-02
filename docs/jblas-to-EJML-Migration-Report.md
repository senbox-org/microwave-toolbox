# Replacing jblas with EJML in the jLinda InSAR core

Technical report · Microwave Toolbox (SNAP 15) · December 2026

---

## Summary

The jLinda InSAR core of the Microwave Toolbox used jblas, a linear-algebra library that wraps native BLAS/LAPACK. jblas is no longer maintained. Its native libraries fail to load on some Windows installations and on ARM/Apple Silicon, and the Windows build is an unoptimised reference BLAS.

We replaced jblas with pure-Java code: EJML 0.44 for real linear algebra (EJML already ships with SNAP) and a small project-owned complex-matrix type for the element-wise complex arithmetic of interferometry. After the change the toolbox loads no native linear-algebra code.

Results:

- **Same output.** On 20 of 21 correctness metrics, end-to-end runs on real Sentinel-1 data give exactly the same values as jblas. The remaining metric differs by 3e-15. A dedicated equivalence test compares the old jblas code with the new code on the same inputs. Most kernels match bit for bit; FFT-based and solver-based kernels agree to within 1e-12 and 1e-9 relative.
- **No performance loss.** End-to-end processing time is equal to jblas or up to 2% faster for every tested workflow. The interferogram step is 3–22% faster. Per-tile kernels are equally fast or faster on Linux, where jblas uses an optimised native BLAS.
- **No change for users.** Operators, parameters and products are unchanged. Unit tests in all affected modules pass, with no test expectations relaxed.

## Background

jblas served jLinda in two ways:

1. **Small dense linear algebra.** jblas solved normal equations for polynomial fits (flat-earth phase, coregistration polynomials, orbit fits, baseline models, slant-to-height) and the per-pixel 2-unknown least squares of the phase-ramp coherence estimator. The matrices are small: 6×6 to 21×21.
2. **Complex matrices.** jblas held tile-sized complex data for interferogram formation, coherence estimation, spectral filtering (range, azimuth, Goldstein) and FFT-based cross-correlation. This work is almost entirely element-wise; there is no complex linear algebra.

These sit in five modules: jlinda-core, jlinda-nest, sar-op-insar, sar-op-sentinel1, and sar-io (Gaofen-3 orbit refinement).

## Approach

| Use | Replacement |
|---|---|
| Real matrices, solves, Cholesky | EJML `DMatrixRMaj` (row-major) with EJML's LU, Cholesky and QR solvers |
| Complex matrices | `DComplexMatrix`, a project-owned row-major interleaved `[re, im]` array with only the operations jLinda uses |
| Element-wise functions | `ElementMath` helper, calling the same `java.lang.Math` functions per element as jblas |
| FFTs | JTransforms (unchanged) |

We chose row-major storage on purpose. jblas stores matrices column by column, but SNAP tiles are stored row by row, so every tile copy into and out of jblas was a strided transpose. We measured this layout cost directly: copying a 1024×1024 complex tile takes 18 ms in and 22 ms out with jblas's column-major layout, against 4.4 ms and 3.8 ms row-major. Keeping a jblas-shaped layout would have kept this cost.

Because jblas is column-major, any code that indexed raw storage, derived (row, column) from a flat index, or relied on summation or search order had to be re-derived rather than translated. Examples are the FFT bridge, block copies, summed-area tables and argmax ties. Where jblas behaviour depended on storage order (sums, means, first-maximum search), the port keeps the column order so results match.

## Verification

### Unit tests

All existing tests of the affected modules pass. The jLinda core tests have the same results before and after migration for all 31 test classes, and no expected value or tolerance was changed.

| Module | Tests | Failures | Skipped |
|---|---:|---:|---:|
| jlinda-core | 160 | 0 | 19 |
| jlinda-nest | 12 | 0 | 0 |
| sar-io | 340 | 0 | 154 |
| sar-op-insar | 306 | 0 | 34 |
| sar-op-sentinel1 | 124 | 0 | 39 |

### Equivalence with jblas

The pre-migration sources, which use jblas, were kept as a test-only reference. An equivalence test feeds the same inputs to both versions and compares every output element. It passes on Windows and on Linux.

| Kernel | Agreement with jblas |
|---|---|
| Interferogram formation, coherence (summed-area, sliding window, phase-ramp corrected), multilook, setdata, 1-D FFTs, one-axis oversampling | bit-identical |
| Sub-pixel peak search; cross-correlation offsets | identical offsets; peak value within 1e-14 |
| 2-D FFT, 2-D oversampling, Goldstein and convolution phase filters | ≤ 1e-12 relative (FFT pass order) |
| Polynomial fits (1-D and 2-D, degree 1–5) | ≤ 1e-9 relative (EJML Cholesky vs LAPACK) |
| Polynomial grid evaluation | ≤ 1e-14 relative (factors regrouped for row-major speed) |

### End-to-end on real data

We ran the snap-validation harness on AWS (m6id.2xlarge, Linux) with Sentinel-1 data. It covered four InSAR workflows: TOPS InSAR with and without Enhanced Spectral Diversity, TOPS InSAR with ETAD corrections, and GSLC interferometry. The jblas baseline and the EJML candidate used the same SNAP installer and differed only in the migrated modules. Each side ran twice.

| Workflow | jblas | EJML | EJML / jblas | Interferogram step |
|---|---:|---:|---:|---:|
| TOPS InSAR | 379 s | 371 s | 0.979 | 0.84 |
| TOPS InSAR, no ESD | 307 s | 305 s | 0.993 | 0.88 |
| TOPS InSAR with ETAD | 453 s | 449 s | 0.992 | 0.78 |
| GSLC | 277 s | 277 s | 1.000 | 0.97 |

- Minimum heap showed no systematic change. The heap probe steps in 256 MB increments, and individual runs moved by one step in both directions on both sides.
- 20 of 21 correctness metrics, including the comparisons against ISCE3/COMPASS, gave exactly the same values as jblas. The remaining metric, a coherence statistic, differs by 3e-15.

## Performance

The decisive platform is Linux. There jblas loads an optimised native BLAS, whereas on Windows it ships an unoptimised reference BLAS that the pure-Java code outperforms everywhere. The table compares the shipped code with the pre-migration jblas code on Linux. Ratios below 1 mean EJML is faster.

| Operation | When it runs | jblas | EJML | Ratio |
|---|---|---:|---:|---:|
| Interferogram tile (phase, multiply, conjugate), 512² | per tile | 22.7 ms | 17.3 ms | 0.76 |
| Flat-earth phase evaluation, degree 5, 512² | per tile | 4.8 ms | 3.6 ms | 0.75 |
| Coherence, phase-ramp corrected | per tile | 58.9 ms | 23.6 ms | 0.40 |
| Coherence, summed-area | per tile | 8.7 ms | 8.9 ms | 1.02 |
| Goldstein phase filter, 256×512 | per tile | 93.9 ms | 76.8 ms | 0.82 |
| Cross-correlation, 32² to 128² windows | per window | 1.7–18.7 ms | 1.8–16.0 ms | 0.85–1.06 |
| Polynomial fit, degree 5, 501 points | per burst / secondary | 1.32 ms | 1.23 ms | 0.93 |

Laptop timings vary run to run, so ratios near 1 should be read as parity.

Three design decisions produced these gains:

- **Azimuth filter.** jblas applied the azimuth filter as a dense complex matrix product with a diagonal matrix. It is now a per-row scale, which gives identical results and is 50–500× faster.
- **Phase-ramp coherence.** The per-pixel fit no longer builds and solves a matrix system: its normal matrix is diagonal, so the solution is the mean phase difference along each axis, computed without allocation. Its phase is computed once per tile. (The 0.40 ratio above was measured with an LU solve per pixel; the closed form does strictly less work.)
- **Normal equations.** These use EJML's symmetric product AᵀA, which halves the work.

## Behaviour changes and defects found

The migration surfaced a few latent issues in the original code:

- **Azimuth filter, variable-Doppler mode.** It multiplied the data by a per-column filter matrix as a matrix product. That is only defined for square tiles and is not a filtering operation. It is now applied element-wise, and a second defect that left every column after the first unfiltered is fixed. The operator does not use this mode by default.
- **DInSAR.** NaN values were replaced by zero in only half of the complex buffer; they are now replaced in all of it.
- **Coherence with phase-ramp removal, one-pixel windows.** A coherence window one pixel wide along an axis made the ramp fit singular, and the operator failed. Such windows arise with the square-pixel option. The ramp along that axis is now taken as zero and coherence is computed.
- **Singular fits.** Where jblas stopped with an error on a singular system (for example a flat-earth fit with too few points), the new code also stops with an error rather than producing NaN. The same holds for NaN or infinite values in a normal matrix (baseline, orbit, slant-to-height and resampling-geometry fits), on which jblas's LAPACK routines stopped and EJML would not.
- **Ill-conditioned fits.** Where jblas solved an ill-conditioned symmetric system and only logged a warning (orbit and slant-to-height polynomial fits), the new code does the same: it falls back from Cholesky to LU instead of stopping.
- **Resampling kernels.** A normalisation step in the interpolation look-up table had never taken effect, because its result was discarded. The behaviour is kept unchanged on purpose, as resampling outputs were validated with it.
- **Grid evaluation.** The flat-earth polynomial is now evaluated with its products grouped differently, for row-major speed. Values change by about one unit in the last place.

No operator parameter, product format or band layout changed.

## Remaining steps

1. ~~Remove jblas completely~~ — done 2026-12-02. The comparison was accepted, and jblas is gone from the build: the root `pom.xml` no longer manages it, and `microwavetbx-benchmark` no longer depends on it. The equivalence test (`TestJblasParity`), its unchanged copies of the pre-migration sources (`linalg/jblasref`) and the jblas-vs-EJML benchmarks were deleted with it. They can be recovered from commit `0ae9afa1c` if ever needed. The measured results stay recorded in the migration specification.
2. Optionally, measure on macOS ARM, where jblas's native library quality is unknown.
