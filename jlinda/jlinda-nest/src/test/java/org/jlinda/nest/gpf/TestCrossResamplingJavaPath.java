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
package org.jlinda.nest.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.After;
import org.junit.Test;

import javax.media.jai.JAI;
import javax.media.jai.Warp;
import java.awt.Rectangle;
import java.io.File;
import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * CrossResamplingOp's plain-Java warp: output bit-identical to its JAI path ({@code -Dsar.warp.useJai=true}) on
 * an ASAR IMS subset (int16 i/q) resampled to the ERS geometry (a target of a different size than the source).
 */
public class TestCrossResamplingJavaPath {

    static {
        TestUtils.initTestEnvironment();
    }

    private static final File INPUT = TestData.inputASAR_IMS;

    @After
    public void tearDown() {
        System.clearProperty(CrossResamplingOp.USE_JAI_PROPERTY);
        JAI.getDefaultInstance().getTileCache().flush();
    }

    private static final class Run {
        final float[][] bands;
        final long javaTiles;
        final int width;
        final int height;

        Run(float[][] bands, long javaTiles, int width, int height) {
            this.bands = bands;
            this.javaTiles = javaTiles;
            this.width = width;
            this.height = height;
        }
    }

    private static Run run(boolean useJai) throws Exception {
        if (useJai) {
            System.setProperty(CrossResamplingOp.USE_JAI_PROPERTY, "true");
        } else {
            System.clearProperty(CrossResamplingOp.USE_JAI_PROPERTY);
        }
        final Product source = ProductIO.readProduct(INPUT);
        final CrossResamplingOp op = new CrossResamplingOp();
        op.setSourceProduct(source);
        op.setParameter("targetGeometry", "ERS");
        try {
            final Product target = op.getTargetProduct();
            final int w = target.getSceneRasterWidth();
            final int h = target.getSceneRasterHeight();
            final float[][] bands = new float[2][];
            for (int b = 0; b < 2; b++) {
                final Band band = target.getBandAt(b);
                bands[b] = band.getSourceImage().getData(new Rectangle(w, h))
                        .getSamples(0, 0, w, h, 0, (float[]) null);
            }
            return new Run(bands, op.javaWarpTiles(), w, h);
        } finally {
            op.dispose();
            source.dispose();
            JAI.getDefaultInstance().getTileCache().flush();
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void javaPathMatchesJai() throws Exception {
        assumeTrue(INPUT + " not found", INPUT.exists());
        final Run jai = run(true);
        final Run java = run(false);
        assertEquals("the JAI run must not use the Java path", 0, jai.javaTiles);
        assertTrue("the Java path should compute the tiles", java.javaTiles > 0);
        for (int b = 0; b < 2; b++) {
            int valid = 0;
            for (int i = 0; i < jai.bands[b].length; i++) {
                if (Float.floatToIntBits(jai.bands[b][i]) != Float.floatToIntBits(java.bands[b][i])) {
                    fail("band " + b + " pixel " + (i % jai.width) + "," + (i / jai.width) + " JAI "
                         + jai.bands[b][i] + " Java " + java.bands[b][i]);
                }
                if (jai.bands[b][i] != 0f) {
                    valid++;
                }
            }
            assertTrue("band " + b + ": most pixels should be valid (" + valid + ")",
                       valid > jai.bands[b].length / 2);
        }
    }

    /**
     * The warp maps each target pixel to its source position at the same time: target line k lies at source line
     * k / (PRF_target / PRF_source) and target pixel k at source pixel k / (RSR_target / RSR_source) (line 0 and
     * pixel 0 keep the first-line time and the first-pixel range time).
     */
    @Test
    @STTM("SNAP-4403")
    public void warpMapsTargetToSourceByTheSamplingRatios() throws Exception {
        assumeTrue(INPUT + " not found", INPUT.exists());
        final Product source = ProductIO.readProduct(INPUT);
        final CrossResamplingOp op = new CrossResamplingOp();
        op.setSourceProduct(source);
        op.setParameter("targetGeometry", "ERS");
        try {
            final Product target = op.getTargetProduct();
            final MetadataElement src = AbstractMetadata.getAbstractedMetadata(source);
            final MetadataElement tgt = AbstractMetadata.getAbstractedMetadata(target);
            final double ratioPRF = tgt.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency)
                                    / src.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency);
            final double ratioRSR = tgt.getAttributeDouble(AbstractMetadata.range_sampling_rate)
                                    / src.getAttributeDouble(AbstractMetadata.range_sampling_rate);
            assertTrue("ERS and ASAR sampling must differ: " + ratioPRF + ", " + ratioRSR,
                       Math.abs(ratioPRF - 1) > 1e-3 && Math.abs(ratioRSR - 1) > 1e-3);
            final Warp warp = warpOf(op);
            final float[] pos = new float[2];
            for (int[] p : new int[][]{{0, 0}, {50, 0}, {0, 50}, {target.getSceneRasterWidth() - 1,
                                                                   target.getSceneRasterHeight() - 1}}) {
                warp.warpRect(p[0], p[1], 1, 1, pos);
                assertEquals("source pixel of target (" + p[0] + ", " + p[1] + ")", p[0] / ratioRSR, pos[0], 1e-3);
                assertEquals("source line of target (" + p[0] + ", " + p[1] + ")", p[1] / ratioPRF, pos[1], 1e-3);
            }
        } finally {
            op.dispose();
            source.dispose();
        }
    }

    /** The operator's target-to-source warp (the one JAI and the Java path use). */
    private static Warp warpOf(CrossResamplingOp op) throws Exception {
        for (Field f : CrossResamplingOp.class.getDeclaredFields()) {
            if (Warp.class.isAssignableFrom(f.getType()) && !f.getName().toLowerCase().contains("reverse")) {
                f.setAccessible(true);
                return (Warp) f.get(op);
            }
        }
        throw new AssertionError("no Warp field in CrossResamplingOp");
    }
}
