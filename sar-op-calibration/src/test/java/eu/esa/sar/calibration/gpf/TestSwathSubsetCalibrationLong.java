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
package eu.esa.sar.calibration.gpf;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.Sentinel1Utils;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.io.sentinel1.Sentinel1ProductReaderPlugIn;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Point;
import java.awt.Rectangle;
import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/** A region of an IW SLC read on its own has the sigma0, noise and near range of the same pixels of the full product. */
@RunWith(LongTestRunner.class)
public class TestSwathSubsetCalibrationLong {

    private static final File SLC = new File(TestData.inputSAR +
            "S1/SLC/S1A_IW_SLC__1SDV_20240504T180410_20240504T180437_053725_0686E4_637E.SAFE.zip");

    @Test
    @STTM("SNAP-4412")
    public void aSwathCutIsCalibratedAsTheFullProduct() throws Exception {
        assumeTrue(SLC.exists());
        final Product full = new Sentinel1ProductReaderPlugIn().createReaderInstance().readProductNodes(SLC, null);
        try {
            assertCut(full, new Rectangle(42293, 8298, 400, 200), "IW2");
            assertCut(full, new Rectangle(42000, 8298, 8000, 200), "IW2", "IW3"); // across two swaths
        } finally {
            full.dispose();
        }
    }

    private static void assertCut(final Product full, final Rectangle region, final String... swaths) throws Exception {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new PixelSubsetRegion(region, 0));
        final Product cut = new Sentinel1ProductReaderPlugIn().createReaderInstance().readProductNodes(SLC, def);
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(cut);
            for (String swath : swaths) {
                final Band raw = cut.getBand("i_" + swath + "_VV");
                assertNotNull(swath, raw);
                final Point at = Sentinel1Utils.getSubsetOffset(abs, swath, "VV");
                final int x = raw.getRasterWidth() - 70, y = raw.getRasterHeight() / 2; // (the left edge is black)
                assertSame(cut, full, raw.getName(), x, y, at);
                assertSame(run(new CalibrationOp(), new CalibrationOp.Spi(), cut),
                        run(new CalibrationOp(), new CalibrationOp.Spi(), full), "Sigma0_" + swath + "_VV", x, y, at);
                assertSame(run(new Sentinel1RemoveThermalNoiseOp(), new Sentinel1RemoveThermalNoiseOp.Spi(), cut),
                        run(new Sentinel1RemoveThermalNoiseOp(), new Sentinel1RemoveThermalNoiseOp.Spi(), full),
                        "Intensity_" + swath + "_VV", x, y, at);
            }
            final MetadataElement fullAbs = AbstractMetadata.getAbstractedMetadata(full);
            final double near = fullAbs.getElement("Band_" + swaths[0] + "_VV")
                    .getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel);
            assertEquals(near + abs.getAttributeInt(AbstractMetadata.subset_offset_x)
                            * fullAbs.getAttributeDouble(AbstractMetadata.range_spacing),
                    abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 0.01);
        } finally {
            cut.dispose();
        }
    }

    private static Product run(final Operator op, final org.esa.snap.core.gpf.OperatorSpi spi, final Product source) {
        op.setSpi(spi);
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        op.setParameter("selectedPolarisations", new String[]{"VV"});
        return op.getTargetProduct();
    }

    private static void assertSame(final Product cut, final Product full, final String band, final int x, final int y,
                                   final Point at) throws Exception {
        final float[] a = new float[60 * 8], b = new float[60 * 8];
        assertNotNull(band + " in " + String.join(",", cut.getBandNames()), cut.getBand(band));
        cut.getBand(band).readPixels(x, y, 60, 8, a);
        full.getBand(band).readPixels(at.x + x, at.y + y, 60, 8, b);
        double sum = 0;
        for (float v : b) {
            sum += Math.abs(v);
        }
        assertEquals("signal", true, sum > 0);
        assertArrayEquals(band, b, a, (float) (1e-5 * sum / b.length));
    }
}
