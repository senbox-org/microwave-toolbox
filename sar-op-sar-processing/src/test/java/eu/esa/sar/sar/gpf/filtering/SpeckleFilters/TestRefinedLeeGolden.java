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
package eu.esa.sar.sar.gpf.filtering.SpeckleFilters;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.sar.gpf.filtering.SpeckleFilterOp;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Random;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * Pins the Refined Lee filter's output bit for bit on a synthetic speckled intensity image: single-look gamma
 * speckle over a mean field with a vertical step edge and a diagonal stripe (every edge direction), a constant
 * block, a block of zeros (no-data) and a column of NaN. Any change to the filter's arithmetic shows up here.
 * Regenerate the golden file only for an intended change: {@code -Drefinedlee.golden.write=true}.
 */
public class TestRefinedLeeGolden {

    static {
        TestUtils.initTestEnvironment();
    }

    private static final String GOLDEN = "refined_lee_golden.bin";
    private static final long SEED = 20261205L;
    private static final int WIDTH = 300;
    private static final int HEIGHT = 260;
    private static final int TILE = 128;
    private static final Rectangle CONSTANT_BLOCK = new Rectangle(40, 40, 20, 20);
    private static final Rectangle ZERO_BLOCK = new Rectangle(200, 180, 15, 15);
    private static final int NAN_COLUMN = 77;

    private static float[] speckle() {
        final Random random = new Random(SEED);
        final float[] data = new float[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                double mean = x < WIDTH / 2 ? 0.1 : 0.4;
                if (Math.abs((x - y) % 60) < 8) {
                    mean *= 3.0;
                }
                final double u = 1.0 - random.nextDouble();
                data[y * WIDTH + x] = (float) (-mean * Math.log(u));
            }
        }
        fill(data, CONSTANT_BLOCK, 0.25f);
        fill(data, ZERO_BLOCK, 0f);
        for (int y = 0; y < HEIGHT; y++) {
            data[y * WIDTH + NAN_COLUMN] = Float.NaN;
        }
        return data;
    }

    private static void fill(float[] data, Rectangle r, float value) {
        for (int y = r.y; y < r.y + r.height; y++) {
            for (int x = r.x; x < r.x + r.width; x++) {
                data[y * WIDTH + x] = value;
            }
        }
    }

    private static float[] refinedLee() {
        final Product source = TestUtils.createProduct("GRD", WIDTH, HEIGHT);
        source.setPreferredTileSize(new Dimension(TILE, TILE));
        final Band band = source.addBand("Intensity_VV", ProductData.TYPE_FLOAT32);
        band.setUnit(Unit.INTENSITY);
        band.setNoDataValue(0.0);
        band.setNoDataValueUsed(true);
        band.setData(ProductData.createInstance(speckle()));
        final SpeckleFilterOp op = new SpeckleFilterOp();
        op.setSourceProduct(source);
        op.setFilter(SpeckleFilterOp.LEE_REFINED_FILTER);
        try {
            final Band target = op.getTargetProduct().getBandAt(0);
            final Rectangle all = new Rectangle(target.getRasterWidth(), target.getRasterHeight());
            return target.getSourceImage().getData(all).getSamples(0, 0, all.width, all.height, 0, (float[]) null);
        } finally {
            op.dispose();
            source.dispose();
        }
    }

    @Test
    @STTM("SNAP-4403")
    public void outputIsBitIdenticalToGolden() throws Exception {
        final float[] samples = refinedLee();
        if (Boolean.getBoolean("refinedlee.golden.write")) {
            final Path out = Paths.get("src/test/resources/eu/esa/sar/sar/gpf/filtering/SpeckleFilters", GOLDEN);
            Files.createDirectories(out.getParent());
            try (DataOutputStream dos = new DataOutputStream(Files.newOutputStream(out))) {
                dos.writeInt(samples.length);
                for (float v : samples) {
                    dos.writeFloat(v);
                }
            }
            return;
        }
        final float[] golden = readGolden();
        assertEquals(golden.length, samples.length);
        for (int i = 0; i < samples.length; i++) {
            assertEquals("pixel " + (i % WIDTH) + "," + (i / WIDTH), Float.floatToIntBits(golden[i]),
                         Float.floatToIntBits(samples[i]));
        }
    }

    private static float[] readGolden() throws Exception {
        try (InputStream in = TestRefinedLeeGolden.class.getResourceAsStream(GOLDEN)) {
            assertNotNull("missing golden " + GOLDEN + " (generate with -Drefinedlee.golden.write=true)", in);
            final DataInputStream dis = new DataInputStream(in);
            final float[] golden = new float[dis.readInt()];
            for (int i = 0; i < golden.length; i++) {
                golden[i] = dis.readFloat();
            }
            return golden;
        }
    }
}
