# Warp CPU path without JAI — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans. Steps use checkbox (`- [ ]`) syntax.

**Goal:** WarpOp and CrossResamplingOp compute LUT-interpolated warps with plain Java instead of JAI, bit-identical, ~100× faster.

**Architecture:** Shared planner/math in jlinda-core (ported from `feature/gpu-acceleration`); operators route eligible tiles to it; `-Dsar.warp.useJai=true` switches back.

**Tech Stack:** Java 21, JAI 1.1.4 (reference), JUnit 4, Maven reactor.

**Spec:** `docs/superpowers/specs/2026-12-06-warp-java-cpu-path-design.md`

## Global Constraints

- Output bit-identical to the JAI path (compare with `Float.floatToIntBits`).
- Java path only for LUT methods, non-demod bands, source types UINT8/INT16/UINT16/INT32/FLOAT32.
- Switch-back property name: `sar.warp.useJai`.
- No snap-gpu dependency anywhere on this branch.
- New tests: `@STTM("SNAP-4403")`.
- Test command base: `mvn -o -q test -pl jlinda/jlinda-core,jlinda/jlinda-nest,sar-op-insar,sar-op-sar-processing -Djacoco.skip=true -Dtests.data.dir=E:/TestData/s1tbx -Dsurefire.failIfNoSpecifiedTests=false`.
- No git commit/push (user commits).

## Review Focus

1. A target tile that straddles a JAI tile seam inside WarpOp (source tile grid ≠ target tile grid) — still bit-identical.
2. Warp order 3 (WarpCubic) through WarpOp — bit-identical.
3. Integer sources (int16 SLC) read through the operator's source tile — cast like JAI `format`.
4. Concurrent tiles sharing the per-band cached JAI warp image — no race, cache cleared on dispose.
5. CrossResamplingOp's scaled target (target size ≠ source size) — output bounds handled.

---

### Task 1: Shared warp package in jlinda-core

**Files:** Create `jlinda/jlinda-core/src/main/java/org/jlinda/core/coregistration/warp/{WarpTile,WarpTablePlanner,WarpTableMath}.java`; tests `jlinda/jlinda-core/src/test/java/org/jlinda/core/coregistration/warp/{WarpFixtures,TestWarpTablePlanner}.java`.

**Produces:** `WarpTile` (getters as GPU-branch `WarpTableRequest`, plus `pixelCount()`, `output()`; no sink), `WarpTablePlanner.plan(Warp, RenderedImage, Rectangle, InterpolationTable, Rectangle, Function<Rectangle,float[]>) → WarpTile`, `WarpTablePlanner.OUTSIDE`, `WarpTableMath.{warpPixel, scale, run(WarpTile)}`.

- [ ] Port the six GPU-branch planner tests (mirror bit-for-bit, seams, bounds inside target, all-background, int16 cast, scale) against the new package; run → compile failure.
- [ ] Port the classes (drop TileRequest/sink); run → 6 pass.

### Task 2: WarpOp Java path

**Files:** Modify `sar-op-insar/.../coregistration/WarpOp.java`; test `sar-op-insar/src/test/java/eu/esa/sar/insar/gpf/coregistration/TestWarpJavaPath.java`.

- [ ] Tests (fail first: `javaWarpTiles()` missing / 0): Java mode bit-identical to `sar.warp.useJai=true` for CC6P orders 1, 2, 3 and all five LUTs (order 1); source band with a 96-px tile grid on a 128-px target grid (seams); INT16 secondary; INT8/FLOAT64 secondary and demod band → `javaWarpTiles()==0` and identical; bilinear → 0; `sar.warp.useJai=true` → 0.
- [ ] Implement: eligibility, cached JAI warp image per band (cleared in `dispose`), planner reader via `getSourceTile(...).getRawSamples().getElemFloatAt`, counter, property.
- [ ] Run Task 2 tests + `TestWarpOp,TestWarpOpTooFewGCPs`.

### Task 3: CrossResamplingOp Java path

**Files:** Modify `jlinda/jlinda-nest/.../gpf/CrossResamplingOp.java`; test `jlinda/jlinda-nest/src/test/java/org/jlinda/nest/gpf/TestCrossResamplingJavaPath.java`.

- [ ] Test (fails first): Java output bit-identical to `sar.warp.useJai=true` on a small product with the metadata CrossResampling needs; Java tile counter > 0.
- [ ] Implement same routing; remove the per-tile `System.out.println`s.

### Task 4: Refined Lee golden test

**Files:** `sar-op-sar-processing/src/test/java/.../SpeckleFilters/TestRefinedLeeGolden.java` + `src/test/resources/.../SpeckleFilters/refined_lee_golden.bin` (copied from the GPU branch).

- [ ] Port the golden test with a minimal fixture (same seed/product); run → pass on master code (it pins existing behaviour; the GPU branch generated the file from the unchanged Java path).

### Task 5: Timing, roadmap, report

- [ ] `sar-op-insar/src/test/.../TestWarpJavaPathTimingLongTest.java` (LongTestRunner): synthetic 2×4096² float stack, Java vs JAI at p=1 and all cores; prints times, asserts Java faster.
- [ ] Roadmap: keep §8.6; add §8.7 (Warp + CrossResampling Java path, done) with measured numbers.
- [ ] Full test run (all tasks' tests); final whole-branch review.
