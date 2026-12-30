#!/usr/bin/env python3
"""
Scores the output of SAR-Bathymetry against reference depths, per docs/SAR-Bathymetry-Op-Spec.md Section 7.

Requires: numpy, rasterio  (pip install numpy rasterio)

Usage:
    # Check of this script's own arithmetic, without files:
    python compare_against_reference.py --self-test

    # The output of BathymetryValidationHarness, which holds the reference elevation as band 3:
    python compare_against_reference.py --op-output bathymetry.tif

    # Another reference on the same grid as the output, with positive depths:
    python compare_against_reference.py --op-output bathymetry.tif --reference depths.tif --reference-band 1 --reference-is-depth

The figures are per pixel. Those of the specification are also given for tile centers, which are a little better.
"""
import argparse
import sys

import numpy as np


def score(estimate: np.ndarray, reference: np.ndarray, min_depth: float, max_depth: float) -> dict:
    """
    Computes bias/RMSE/correlation between two co-registered depth arrays (meters, NaN = no data),
    both overall and for reference depths in [min_depth, max_depth], the range of the target in
    SAR-Bathymetry-Op-Spec.md Section 7. Errors grow with depth.
    """
    if estimate.shape != reference.shape:
        raise ValueError(f"shape mismatch: estimate {estimate.shape} vs reference {reference.shape} "
                          f"- reproject/resample the reference onto the operator output's grid first")

    valid = np.isfinite(estimate) & np.isfinite(reference)
    n_valid = int(np.count_nonzero(valid))
    if n_valid == 0:
        return {"n_valid": 0, "n_in_range": 0}

    diff = estimate[valid] - reference[valid]
    stats = {
        "n_valid": n_valid,
        "bias": float(np.mean(diff)),
        "rmse": float(np.sqrt(np.mean(diff ** 2))),
        "correlation": float(np.corrcoef(estimate[valid], reference[valid])[0, 1]) if n_valid > 1 else float("nan"),
    }

    in_range = valid & (reference >= min_depth) & (reference <= max_depth)
    n_in_range = int(np.count_nonzero(in_range))
    stats["n_in_range"] = n_in_range
    stats["filled_in_range"] = n_in_range / max(1, int(np.count_nonzero(
        (reference >= min_depth) & (reference <= max_depth))))
    if n_in_range > 0:
        diff_r = estimate[in_range] - reference[in_range]
        stats["bias_in_range"] = float(np.mean(diff_r))
        stats["rmse_in_range"] = float(np.sqrt(np.mean(diff_r ** 2)))

    return stats


def report(stats: dict, rmse_target: float, min_depth: float, max_depth: float) -> bool:
    print(f"Valid co-registered pixels compared: {stats['n_valid']}")
    if stats["n_valid"] == 0:
        print("No overlapping valid data - cannot score.")
        return False
    print(f"  overall: bias={stats['bias']:+.2f} m, rmse={stats['rmse']:.2f} m, "
          f"r={stats['correlation']:.3f}")
    print(f"Reference depth {min_depth:.0f} to {max_depth:.0f} m: {stats['n_in_range']} pixels, "
          f"{100 * stats['filled_in_range']:.0f} % of this water has a depth")
    if stats["n_in_range"] == 0:
        print(f"  no reference samples fall in [{min_depth:.0f}, {max_depth:.0f}] m - cannot score "
              f"against the spec's target range.")
        return False
    print(f"  bias={stats['bias_in_range']:+.2f} m, rmse={stats['rmse_in_range']:.2f} m "
          f"(target: < {rmse_target:.1f} m)")
    passed = stats["rmse_in_range"] < rmse_target
    verdict = "PASS" if passed else "FAIL"
    comparator = "<" if passed else ">="
    print(f"{verdict} - rmse_in_range {comparator} {rmse_target:.1f} m target")
    return passed


def self_test() -> None:
    """Pure-numpy sanity check of score()/report() - no files, no network, no SNAP needed."""
    rng = np.random.default_rng(42)
    n = 10000
    reference_flat = rng.uniform(0, 60, size=n)
    noise_sigma = 1.5  # m, deliberately well under the 3 m target
    estimate_flat = reference_flat + rng.normal(0, noise_sigma, size=n)
    estimate_flat[::37] = np.nan  # sprinkle some "no estimate" pixels

    reference = reference_flat.reshape(100, 100)
    estimate = estimate_flat.reshape(100, 100)

    stats = score(estimate, reference, min_depth=10.0, max_depth=40.0)
    expected_valid = int(np.count_nonzero(np.isfinite(estimate)))
    assert stats["n_valid"] == expected_valid, f"n_valid mismatch: {stats['n_valid']} vs {expected_valid}"
    assert abs(stats["rmse_in_range"] - noise_sigma) < 0.15, (
        f"rmse_in_range {stats['rmse_in_range']:.3f} should be close to the injected noise sigma "
        f"{noise_sigma}")
    assert abs(stats["bias_in_range"]) < 0.1, f"bias_in_range {stats['bias_in_range']:.3f} should be ~0"
    passed = report(stats, rmse_target=3.0, min_depth=10.0, max_depth=40.0)
    assert passed, "self-test data (1.5 m noise) must pass a 3 m target"

    print()
    # A deliberately much noisier "estimate" must FAIL the same target.
    bad_estimate = reference + rng.normal(0, 8.0, size=reference.shape)
    bad_stats = score(bad_estimate, reference, min_depth=10.0, max_depth=40.0)
    bad_passed = report(bad_stats, rmse_target=3.0, min_depth=10.0, max_depth=40.0)
    assert not bad_passed, "8 m-noise data must fail a 3 m target"

    print()
    # Shape mismatch must raise, not silently misalign pixels.
    try:
        score(np.zeros((10, 10)), np.zeros((10, 11)), 10.0, 40.0)
        raise AssertionError("shape mismatch must raise ValueError")
    except ValueError:
        pass

    print("self-test OK: score()/report() behave correctly on synthetic data.")


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__,
                                      formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--op-output", help="GeoTIFF written by BathymetryValidationHarness")
    parser.add_argument("--op-band", type=int, default=1, help="Band with the depths in meters (default 1)")
    parser.add_argument("--reference", help="Raster on the same grid with the reference (default: the op output)")
    parser.add_argument("--reference-band", type=int, default=3, help="Band of the reference (default 3)")
    parser.add_argument("--reference-is-depth", action="store_true",
                         help="The reference is positive below the sea. By default it is an elevation.")
    parser.add_argument("--min-depth", type=float, default=10.0, help="Range of the target (default 10 m)")
    parser.add_argument("--max-depth", type=float, default=40.0, help="Range of the target (default 40 m)")
    parser.add_argument("--rmse-target", type=float, default=3.0,
                         help="Spec's target RMSE in meters within [min-depth, max-depth] "
                              "(default 3.0, the target in spec Section 7)")
    parser.add_argument("--self-test", action="store_true",
                         help="Run a pure-numpy sanity check of this script's own metric logic "
                              "and exit (no files, no network, no SNAP needed)")
    args = parser.parse_args()

    if args.self_test:
        self_test()
        return 0

    if not args.op_output:
        parser.error("--op-output is required (or pass --self-test)")

    try:
        import rasterio
    except ImportError:
        print("This requires rasterio: pip install rasterio", file=sys.stderr)
        return 2

    with rasterio.open(args.op_output) as src:
        estimate = src.read(args.op_band).astype("float64")
        estimate_nodata = src.nodata
    with rasterio.open(args.reference or args.op_output) as src:
        reference = src.read(args.reference_band).astype("float64")
        reference_nodata = src.nodata

    if estimate_nodata is not None:
        estimate = np.where(estimate == estimate_nodata, np.nan, estimate)
    if reference_nodata is not None:
        reference = np.where(reference == reference_nodata, np.nan, reference)
    if not args.reference_is_depth:
        reference = -reference

    stats = score(estimate, reference, args.min_depth, args.max_depth)
    passed = report(stats, args.rmse_target, args.min_depth, args.max_depth)
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
