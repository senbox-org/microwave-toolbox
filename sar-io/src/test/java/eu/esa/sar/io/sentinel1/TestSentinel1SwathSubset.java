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
package eu.esa.sar.io.sentinel1;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.subset.GeometrySubsetRegion;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.GeometryFactory;

import java.awt.Rectangle;
import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

/**
 * A subset of an IW SLC by geometry: every sub-swath has its own pixel grid, and one scene rectangle cut another place
 * out of each. The subset must keep the swath that covers the place, hold its pixels, and be geocoded there.
 */
@RunWith(LongTestRunner.class)
public class TestSentinel1SwathSubset {

    private static final File SLC = new File(TestData.inputSAR
            + "S1/S1A_IW_SLC__1SDV_20180620T222319_20180620T222347_022446_026E52_B227.zip");

    @Test
    @STTM("SNAP-4412")
    public void geometryKeepsThePlaceInItsSwath() throws Exception {
        assumeTrue(SLC + " not found", TestData.checkAvailable(SLC));
        final Product full = new Sentinel1ProductReaderPlugIn().createReaderInstance().readProductNodes(SLC, null);
        try {
            final Band iw2 = full.getBand("i_IW2_VV");
            final int x = iw2.getRasterWidth() / 2, y = 7000;
            final GeoPos centre = iw2.getGeoCoding().getGeoPos(new PixelPos(x + 0.5, y + 0.5), null);

            final ProductSubsetDef def = new ProductSubsetDef();
            def.setSubsetRegion(new GeometrySubsetRegion(new GeometryFactory().toGeometry(new Envelope(
                    centre.lon - 0.03, centre.lon + 0.03, centre.lat - 0.02, centre.lat + 0.02)), 0));
            def.setNodeNames(new String[]{"i_IW1_VV", "i_IW2_VV", "q_IW2_VV", "i_IW3_VV"});
            final Product subset = new Sentinel1ProductReaderPlugIn().createReaderInstance().readProductNodes(SLC, def);
            try {
                assertNull("IW1 does not cover the place", subset.getBand("i_IW1_VV"));
                assertNull("IW3 does not cover the place", subset.getBand("i_IW3_VV"));
                final Band cut = subset.getBand("i_IW2_VV");
                assertNotNull(cut);
                final PixelPos at = cut.getGeoCoding().getPixelPos(centre, null);
                assertEquals("centre column", cut.getRasterWidth() / 2.0, at.x, cut.getRasterWidth() / 4.0);
                assertEquals("centre line", cut.getRasterHeight() / 2.0, at.y, cut.getRasterHeight() / 4.0);

                // the pixels around the place, found in the subset by its geocoding, are the full product's
                final Rectangle inFull = new Rectangle(x - 20, y - 10, 40, 20);
                final double[] expected = ReaderConformance.read(iw2, inFull);
                double best = Double.MAX_VALUE;
                for (int dy = -2; dy <= 2; dy++) {
                    for (int dx = -2; dx <= 2; dx++) { // the geocoding's inverse is approximate by a pixel or two
                        final double[] actual = ReaderConformance.read(cut, new Rectangle(
                                (int) Math.floor(at.x) - 20 + dx, (int) Math.floor(at.y) - 10 + dy, 40, 20));
                        double difference = 0;
                        for (int k = 0; k < actual.length; k++) {
                            difference = Math.max(difference, Math.abs(actual[k] - expected[k]));
                        }
                        best = Math.min(best, difference);
                    }
                }
                assertEquals("subset pixels at the place", 0, best, 0);
            } finally {
                subset.dispose();
            }
        } finally {
            full.dispose();
        }
    }
}
