/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.jlinda.core.coregistration.warp;

import com.bc.ceres.annotation.STTM;
import org.jlinda.core.coregistration.SimpleLUT;
import org.junit.Test;

import javax.media.jai.InterpolationTable;
import javax.media.jai.RenderedOp;
import javax.media.jai.TiledImage;
import javax.media.jai.WarpGeneralPolynomial;
import javax.media.jai.WarpPolynomial;
import java.awt.Rectangle;

import static org.jlinda.core.coregistration.warp.WarpFixtures.*;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The plain-Java warp: positions as JAI computes them and the Java version of JAI's LUT interpolation
 * must reproduce the JAI warp bit for bit, background included.
 */
public class TestWarpTablePlanner {

    private static final Rectangle[] TARGETS = {new Rectangle(0, 0, 128, 96), new Rectangle(128, 96, 128, 96),
                                                new Rectangle(256, 192, 44, 68)};

    @Test
    @STTM("SNAP-4403")
    public void mirrorMatchesJaiBitForBit() {
        final TiledImage image = floatImage(20261206L);
        for (String method : LUT_METHODS) {
            final InterpolationTable table = table(method);
            for (int order = 1; order <= 2; order++) {
                final WarpPolynomial warp = warp(order, 3.37, -2.81);
                for (Rectangle t : TARGETS) {
                    assertBitIdentical(method + " order " + order + " " + t, warp, image, table, t);
                }
            }
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void mirrorMatchesJaiAcrossTileSeams() {
        final TiledImage image = floatImage(7L);
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final Rectangle t = new Rectangle(37, 21, 100, 90);
        for (int order = 1; order <= 2; order++) {
            assertBitIdentical("seams order " + order, warp(order, 3.37, -2.81), image, table, t);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void mirrorMatchesJaiWhenOutputBoundsStartInsideTarget() {
        final TiledImage image = floatImage(11L);
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final WarpPolynomial warp = warp(1, -40.5, -30.25);
        final Rectangle t = new Rectangle(0, 0, 128, 96);
        final RenderedOp jaiImage = jaiImage(warp, image, table);
        assertTrue("JAI output bounds should start inside the target: " + jaiImage.getBounds(),
                   jaiImage.getMinX() > 0 && jaiImage.getMinY() > 0);
        assertBitIdentical("output bounds inside target", warp, image, table, t);

        final WarpTile tile = plan(warp, image, table, t);
        assertEquals(WarpTablePlanner.OUTSIDE, tile.positions()[0], 0f);
    }

    @Test
    @STTM("SNAP-4403")
    public void allBackgroundTileNeedsNoSource() {
        final TiledImage image = floatImage(13L);
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final WarpPolynomial warp = warp(1, 1000.0, 0.0);
        final Rectangle t = new Rectangle(0, 0, 128, 96);
        final WarpTile tile = WarpTablePlanner.plan(
                warp, jaiImage(warp, image, table), new Rectangle(0, 0, W, H), table, t,
                box -> {
                    fail("the source must not be read: " + box);
                    return null;
                });
        assertEquals(0, tile.srcW());
        WarpTableMath.run(tile);
        for (float v : tile.output()) {
            assertEquals(0f, v, 0f);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void int16SourceCastLikeJaiFormat() {
        final TiledImage image = shortImage(17L);
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final WarpPolynomial warp = warp(1, 3.37, -2.81);
        for (Rectangle t : TARGETS) {
            assertBitIdentical("int16 " + t, warp, image, table, t);
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void scaleIsSumOfAbsoluteTerms() {
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final float[] tH = table.getHorizontalTableDataFloat();
        final float[] tV = table.getVerticalTableDataFloat();
        final int width = table.getWidth();
        final float[] src = new float[10 * 10];
        for (int i = 0; i < src.length; i++) {
            src[i] = (i % 3 == 0 ? -1f : 1f) * (1f + i);
        }
        final float sx = 4.3f;
        final float sy = 4.7f;
        final int xi = 4;
        final int yi = 4;
        final int fx = (int) ((sx - xi) * 128f);
        final int fy = (int) ((sy - yi) * 128f);
        double expected = 0;
        for (int k = 0; k < width; k++) {
            double row = 0;
            for (int j = 0; j < width; j++) {
                row += Math.abs(tH[width * fx + j] * src[(yi - 2 + k) * 10 + (xi - 2 + j)]);
            }
            expected += Math.abs(tV[width * fy + k]) * row;
        }
        final float s = WarpTableMath.scale(sx, sy, src, 0, 0, 10, 0, 10, 0, 10, width, table.getLeftPadding(),
                                            table.getTopPadding(), 7, tH, tV);
        assertEquals(expected, s, 1e-6 * expected);
    }

    /**
     * Cross InSAR Resampling's case: a general polynomial that scales the image up (target larger than source),
     * so JAI's output bounds and the target grid differ in size. Target tiles cover the JAI image, edges included.
     */
    @Test
    @STTM("SNAP-4403")
    public void mirrorMatchesJaiForScaledGeneralPolynomial() {
        final TiledImage image = floatImage(19L);
        // target (x, y) -> source (x / 1.17 + 0.3, y / 1.12 - 0.2): the target is ~17% wider, ~12% taller
        final WarpGeneralPolynomial warp = new WarpGeneralPolynomial(
                new float[]{0.3f, 1f / 1.17f, 0f}, new float[]{-0.2f, 0f, 1f / 1.12f});
        for (String method : new String[]{SimpleLUT.CC6P, SimpleLUT.TS16P}) {
            final InterpolationTable table = table(method);
            final RenderedOp jaiImage = jaiImage(warp, image, table);
            final Rectangle bounds = jaiImage.getBounds();
            for (int y = bounds.y; y < bounds.y + bounds.height; y += 96) {
                for (int x = bounds.x; x < bounds.x + bounds.width; x += 128) {
                    assertBitIdentical(method + " scaled", warp, image, table, new Rectangle(x, y, 128, 96));
                }
            }
        }
    }

    /**
     * A target tile entirely outside JAI's output bounds: JAI's getData refuses it, the plain-Java path returns
     * background (zeros) without reading the source.
     */
    @Test
    @STTM("SNAP-4403")
    public void tileOutsideJaiBoundsIsBackground() {
        final TiledImage image = floatImage(23L);
        final InterpolationTable table = table(SimpleLUT.CC6P);
        final WarpPolynomial warp = warp(1, 3.37, -2.81);
        final RenderedOp jaiImage = jaiImage(warp, image, table);
        final Rectangle t = new Rectangle(jaiImage.getMinX() + jaiImage.getWidth() + 10, 0, 128, 96);
        try {
            jaiImage.getData(t);
            fail("JAI was expected to refuse a rectangle outside its bounds");
        } catch (IllegalArgumentException expected) {
            // JAI: "the specified region is not contained in the image"
        }
        final WarpTile tile = WarpTablePlanner.plan(warp, jaiImage, new Rectangle(0, 0, W, H), table, t,
                box -> {
                    fail("the source must not be read: " + box);
                    return null;
                });
        WarpTableMath.run(tile);
        for (float v : tile.output()) {
            assertEquals(0f, v, 0f);
        }
    }

    /** The planner and the math assume a square table with the same subsampling on both axes, as SNAP builds. */
    @Test
    @STTM("SNAP-4403")
    public void asymmetricTableIsRefused() {
        final TiledImage image = floatImage(29L);
        final WarpPolynomial warp = warp(1, 3.37, -2.81);
        final float[] h = new float[6 * 128];
        final InterpolationTable[] tables = {
                new InterpolationTable(2, 1, 6, 4, 7, 7, 32, h, new float[4 * 128]),   // 6 wide, 4 high
                new InterpolationTable(2, 2, 6, 6, 7, 6, 32, h, new float[6 * 64]),    // different subsampling
        };
        for (InterpolationTable table : tables) {
            try {
                WarpTablePlanner.plan(warp, jaiImage(warp, image, table(SimpleLUT.CC6P)), new Rectangle(0, 0, W, H),
                                      table, new Rectangle(0, 0, 64, 64), reader(image));
                fail("an asymmetric table must be refused: " + table.getWidth() + "x" + table.getHeight()
                     + ", subsample bits " + table.getSubsampleBitsH() + "/" + table.getSubsampleBitsV());
            } catch (IllegalArgumentException expected) {
                // the plain-Java warp only reproduces JAI for square, equally subsampled tables
            }
        }
    }

    private static void assertBitIdentical(String label, javax.media.jai.Warp warp, TiledImage image,
                                           InterpolationTable table, Rectangle t) {
        final float[] ref = jai(jaiImage(warp, image, table), t);
        final float[] got = mirror(warp, image, table, t);
        assertEquals(label + ": length", ref.length, got.length);
        for (int i = 0; i < ref.length; i++) {
            if (Float.floatToIntBits(ref[i]) != Float.floatToIntBits(got[i])) {
                fail(label + ": pixel (" + (t.x + i % t.width) + ", " + (t.y + i / t.width) + ") JAI " + ref[i]
                     + " mirror " + got[i]);
            }
        }
    }
}
