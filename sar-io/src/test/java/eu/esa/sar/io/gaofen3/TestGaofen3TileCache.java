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
package eu.esa.sar.io.gaofen3;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.ImageIOFile;
import eu.esa.sar.io.geotiffxml.GeoTiffUtils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageInputStream;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.File;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/**
 * I and Q share one image, and the tile cache was keyed by image and rectangle only: Q returned the cached I tile, and
 * a stepped read the full-resolution one. Data-free.
 */
public class TestGaofen3TileCache {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int SIZE = 64;

    private static int value(final int sample, final int x, final int y) {
        return (sample == 0 ? 1000 : 9000) + 100 * y + x;
    }

    private static void check(final Gaofen3ProductReader reader, final Band band, final int sample, final int step)
            throws Exception {
        final ProductData buffer = ProductData.createInstance(new float[16]);
        reader.readBandRasterDataImpl(0, 0, 4 * step, 4 * step, step, step, band, 0, 0, 4, 4, buffer, ProgressMonitor.NULL);
        for (int i = 0; i < 16; i++) {
            assertEquals(band.getName() + " step " + step + " pixel " + i, value(sample, i % 4 * step, i / 4 * step),
                    buffer.getElemFloatAt(i), 0.01);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void tilesAreKeyedBySampleAndFullResolutionOnly() throws Exception {
        final WritableRaster raster = Raster.createInterleavedRaster(DataBuffer.TYPE_USHORT, SIZE, SIZE, 2, null);
        for (int y = 0; y < SIZE; y++) {
            for (int x = 0; x < SIZE; x++) {
                raster.setSample(x, y, 0, value(0, x, y));
                raster.setSample(x, y, 1, value(1, x, y));
            }
        }
        final ComponentColorModel gray = new ComponentColorModel(
                java.awt.color.ColorSpace.getInstance(java.awt.color.ColorSpace.CS_GRAY), true, false,
                java.awt.Transparency.TRANSLUCENT, DataBuffer.TYPE_USHORT);
        final File tif = tmp.newFile("gf3_HH_.tiff");
        ImageIO.write(new BufferedImage(gray, raster, false, null), "tiff", tif);

        final FileImageInputStream stream = new FileImageInputStream(tif);
        final ImageIOFile img = new ImageIOFile("gf3_HH_.tiff", stream, GeoTiffUtils.getTiffIIOReader(stream), 1, 2,
                ProductData.TYPE_INT32, tif);
        final Band i = new Band("i_HH", ProductData.TYPE_FLOAT32, SIZE, SIZE);
        i.setUnit("real");
        final Band q = new Band("q_HH", ProductData.TYPE_FLOAT32, SIZE, SIZE);
        q.setUnit("imaginary");
        final Map<Band, ImageIOFile.BandInfo> infos = new HashMap<>();
        infos.put(i, new ImageIOFile.BandInfo(i, img, 0, 0));
        infos.put(q, new ImageIOFile.BandInfo(q, img, 0, 1));

        final Gaofen3ProductReader reader = new Gaofen3ProductReader(new Gaofen3ProductReaderPlugIn());
        final Field dataDir = Gaofen3ProductReader.class.getDeclaredField("dataDir");
        dataDir.setAccessible(true);
        dataDir.set(reader, new Gaofen3ProductDirectory(tmp.newFile("GF3_x.meta.xml")) {
            @Override
            public ImageIOFile.BandInfo getBandInfo(final Band band) {
                return infos.get(band);
            }

            @Override
            public boolean isSLC() {
                return true;
            }

            @Override
            String[] getPolarisations() {
                return new String[]{"HH"};
            }

            @Override
            double getQVal(final String pol) {
                return 32767;
            }

            @Override
            double getCalConst(final String pol) {
                return 0;
            }
        });
        try {
            check(reader, i, 0, 1);
            check(reader, q, 1, 1);
            check(reader, i, 0, 2);
            check(reader, q, 1, 3);
            check(reader, i, 0, 1);
        } finally {
            img.close();
        }
    }
}
