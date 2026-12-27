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
package eu.esa.sar.io.generic;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductWriter;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;

import static org.junit.Assert.assertEquals;

/**
 * Band-sequential layout regardless of tile order (review B20): GPF writes tiles of several bands interleaved,
 * which drove the old name-change band counter past the band count; mixed element sizes per band.
 */
public class TestGenericBSQWriter {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int W = 6, H = 4;

    private static float a(int x, int y) {
        return 100 * y + x + 0.25f;
    }

    private static short b(int x, int y) {
        return (short) (-(100 * y + x));
    }

    @Test
    @STTM("SNAP-4412")
    public void interleavedTilesLandBandSequential() throws Exception {
        final Product product = new Product("p", "t", W, H);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final Band bandA = product.addBand("a", ProductData.TYPE_FLOAT32);
        final Band bandB = product.addBand("b", ProductData.TYPE_INT16);
        product.addBand("virtual", "a * 2");

        final File out = new File(tmp.getRoot(), "p.bin");
        final ProductWriter writer = new GenericBSQWriterPlugIn().createWriterInstance();
        writer.writeProductNodes(product, out);
        // tiles of 3x2, alternating bands: a(0,0) b(0,0) a(3,0) b(3,0) ...
        for (int ty = 0; ty < H; ty += 2) {
            for (int tx = 0; tx < W; tx += 3) {
                final float[] fa = new float[6];
                final short[] sb = new short[6];
                for (int j = 0, k = 0; j < 2; j++) {
                    for (int i = 0; i < 3; i++, k++) {
                        fa[k] = a(tx + i, ty + j);
                        sb[k] = b(tx + i, ty + j);
                    }
                }
                writer.writeBandRasterData(bandA, tx, ty, 3, 2, ProductData.createInstance(fa), ProgressMonitor.NULL);
                writer.writeBandRasterData(bandB, tx, ty, 3, 2, ProductData.createInstance(sb), ProgressMonitor.NULL);
            }
        }
        writer.close();
        product.dispose();

        final ByteBuffer buf = ByteBuffer.wrap(Files.readAllBytes(out.toPath())).order(ByteOrder.nativeOrder());
        assertEquals("float32 band then int16 band, no virtual band", W * H * 4 + W * H * 2, buf.capacity());
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                assertEquals(a(x, y), buf.getFloat((y * W + x) * 4), 0f);
                assertEquals(b(x, y), buf.getShort(W * H * 4 + (y * W + x) * 2));
            }
        }
    }
}
