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
package eu.esa.sar.iogdal.iceye;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.junit.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;

import java.awt.Rectangle;
import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

/**
 * The ICEYE reader hands the file to another SAR reader. Both cut the subset: with a polygon and no region the second
 * cut moved the pixels again. The result must be what one cut of the full product gives.
 */
public class TestIceyePolygonSubset {

    private static ProductSubsetDef def(final boolean region) {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetPolygon(new GeometryFactory().createPolygon(new Coordinate[]{new Coordinate(100, 200),
                new Coordinate(300, 220), new Coordinate(280, 500), new Coordinate(120, 480), new Coordinate(100, 200)}));
        if (region) {
            def.setSubsetRegion(new PixelSubsetRegion(new Rectangle(100, 200, 201, 301), 0));
        }
        return def;
    }

    private static Product open(final ProductSubsetDef def) throws Exception {
        final File file = IceyeOpenDataFixtures.grdCog();
        return new IceyeCOGReaderPlugIn().createReaderInstance().readProductNodes(file, def);
    }

    @Test
    @STTM("SNAP-4412")
    public void polygonIsAppliedOnce() throws Exception {
        for (boolean region : new boolean[]{false, true}) {
            final Product full = open(null);
            final Product expected = ProductSubsetBuilder.createProductSubset(full, false, def(region), "e", "");
            final Product actual = open(def(region));
            try {
                assertEquals(expected.getSceneRasterWidth(), actual.getSceneRasterWidth());
                assertEquals(expected.getSceneRasterHeight(), actual.getSceneRasterHeight());
                final Rectangle all = new Rectangle(0, 0, expected.getSceneRasterWidth(), expected.getSceneRasterHeight());
                final String band = full.getBandAt(0).getName();
                assertArrayEquals("region " + region, ReaderConformance.read(expected.getBand(band), all),
                        ReaderConformance.read(actual.getBand(band), all), 0);
            } finally {
                actual.dispose();
                expected.dispose();
                full.dispose();
            }
        }
    }
}
