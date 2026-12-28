/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.calibration.gpf.calibrators;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import static org.junit.Assert.*;

public class TestUmbraCalibrator {

    private static Product umbraSlc() {
        final Product p = new Product("zd", "SLC", 10, 10);
        final Band i = p.addBand("i_VV", ProductData.TYPE_FLOAT32);
        i.setUnit(Unit.REAL);
        final Band q = p.addBand("q_VV", ProductData.TYPE_FLOAT32);
        q.setUnit(Unit.IMAGINARY);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.algorithm, "PFA reformatted to zero-Doppler (Inverse-PFA)");
        return p;
    }

    /**
     * A reformatted SICD without a Radiometric block has no scale grids; the abstracted calibration_factor then
     * still holds the header placeholder (99999), which must not be used as a calibration constant.
     */
    @Test
    @STTM("SNAP-4345")
    public void refusesSourceWithoutScaleGridsOrCalibrationFactor() {
        final Product src = umbraSlc();
        assertEquals(AbstractMetadata.NO_METADATA,
                AbstractMetadata.getAbstractedMetadata(src).getAttributeDouble(AbstractMetadata.calibration_factor), 0);
        try {
            new UmbraCalibrator().initialize(null, src, new Product("t", "SLC", 10, 10), false, false);
            fail("expected OperatorException");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no calibration metadata"));
        }
    }
}
