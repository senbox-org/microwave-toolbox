# Warp CPU path without JAI — short design

Date: 2026-12-06. Branch `warp-java-cpu-path` (from master 05c7570f9). The user approved this in chat.
It is split out of `feature/gpu-acceleration` so it can merge to master well before the GPU work.

## Why

The GPU Warp work (`feature/gpu-acceleration`, report `2026-12-06-gpu-warp-report.md`) found that a plain-Java
version of JAI's table warp is bit-identical to JAI and 95–102× faster on the CPU. The setup was 2 × 2048² bands,
CC6P: 51.5 s → 0.54 s on 1 core, 15.0 s → 0.15 s on 12 cores. JAI's warp machinery costs ~6 µs per pixel:
- a new JAI warp op per tile, built in a `synchronized` method;
- whole JAI tiles computed for each target rectangle;
- generic per-pixel `RasterAccessor`/interpolation code.

Warp was 38% of the profiled Stripmap coregistration chain. This speeds it up for every user, GPU or not.

## Goals

- WarpOp's CPU path for the five LUT methods (CC4P, CC6P, TS6P, TS8P, TS16P) runs the plain-Java warp.
- Results stay **bit-identical** to the JAI path.
- CrossResamplingOp (jlinda "Cross InSAR Resampling", the same per-tile JAI warp pattern) gets the same path.
  Its three per-tile `System.out.println` calls are removed.
- The Refined Lee golden test, a pure-Java bit-identity pin of the existing filter output, moves here from the GPU
  branch.
- Roadmap: §8.6 (Cross-Correlation coarse registration without JAI) moves here from the master checkout. Warp and
  CrossResampling get entries marked done.

## Non-goals

- No change to bilinear, bicubic or sinc interpolation, which stay on JAI.
- No change to warp model fitting, GCP handling or residual files.
- No GPU code. The GPU branch rebases onto this later and wraps `WarpTile` in its `TileRequest`.

## Design

- **New package `org.jlinda.core.coregistration.warp` in jlinda-core**, next to `SimpleLUT`. Both sar-op-insar and
  jlinda-nest already depend on jlinda-core. It holds:
  - `WarpTile`: plain data, no GPU types. Per-pixel source positions, the source box, the table, and the output.
  - `WarpTablePlanner.plan(Warp, RenderedImage jaiWarpImage, Rectangle sourceBounds, InterpolationTable, Rectangle target, Function<Rectangle,float[]> sourceReader)`
    returns a `WarpTile`.
  - `WarpTableMath`: `warpPixel`, `scale`, `run(WarpTile)`.
- **How the positions match JAI.** The planner gets positions from JAI's own `warp.warpRect`, split at the JAI warp
  image's tile columns and clipped to its bounds. Positions outside the bounds get `OUTSIDE` (-1e9) and come out as 0,
  as JAI's `getData` leaves them. The source box comes from the same validity rule the math uses. All of this is ported
  unchanged from the GPU branch, where the bit-identity tests (seams, bounds, background tiles, int16) were RED→GREEN.
- **WarpOp.** The Java path is used when:
  - `interpTable != null` (a LUT method);
  - a warp exists;
  - the band is not a demod-phase band;
  - the source type casts to float like JAI's `format` op: UINT8, INT16, UINT16, INT32 or FLOAT32. INT8, UINT32 and
    FLOAT64 stay on JAI.

  The JAI warp `RenderedOp` is built once per source band and cached; only its bounds and tile grid are used.
  `long javaWarpTiles()` reports usage.
- **CrossResamplingOp.** Same rule and the same planner. Its target is scaled to a different size than the source;
  the planner already handles any `Warp` and any output bounds.
- **One intended difference from master in the Java path.** A target tile that lies entirely outside the JAI warp
  image's bounds now comes out as background (zeros). On master, JAI's `getData` refuses such a rectangle
  (`IllegalArgumentException`) and the operator fails. With an exact warp this only happens for a WarpOp shift of
  more than a tile. Everywhere else the output is bit-identical to JAI. Pinned by
  `TestWarpTablePlanner.tileOutsideJaiBoundsIsBackground`.
- **CrossResampling geometry fix (added after review; user-approved).**
  - **Problem.** Master's warp was fitted source → target, where JAI needs target → source. jLinda's polyFit2D
    coefficient order `[1, line, pixel]` was also passed to JAI as `[1, x, y]`, with the azimuth model as JAI's x.
    The result was target x ← source x·ratioPRF and target y ← source y·ratioRSR. For ASAR→ERS that is ~0.37% per
    axis (~18 px range, ~100 lines azimuth per frame), and the target overran JAI's bounds on ~1 in 5 full frames.
  - **Fix.** The warp is now the exact `WarpAffine` scaling: target line k → source line k / ratioPRF, target
    sample k → source sample k / ratioRSR, with the JAI pixel-centre translation 0.5 − 0.5/ratio. First-line and
    first-sample times are kept.
  - **Parameter.** `warpPolynomialOrder` stays as a parameter (graph compatibility) but is unused. It is removed
    from the UI, and the help is updated.
  - **Output.** This changes CrossResampling's output vs master by design. The Java path and the JAI path
    (`-Dsar.warp.useJai=true`) remain bit-identical to each other.
- **Table guard.** `WarpTablePlanner.plan` refuses a table that is not square with equal padding and subsampling
  on both axes (`IllegalArgumentException`). SNAP's look-up tables always are.
- **Switch back.** `-Dsar.warp.useJai=true` restores the JAI path in both operators: for comparisons in the field, and
  for the operator-level bit-identity tests.
- Ticket: SNAP-4403; tests carry `@STTM("SNAP-4403")`.

## Left to the builder

- Test product shapes.
- Whether the reader goes through `getSourceTile(...).getRawSamples()` (as on the GPU branch) or another read.
  Either must cast like JAI's `format` op.
