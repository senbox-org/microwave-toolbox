/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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

import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

/** The input guards of RemoveAntennaPatternOp, without data. */
public class TestRemoveAntennaPatternOpGuards {

    private static final OperatorSpi spi = new RemoveAntennaPatternOp.Spi();


    private static org.esa.snap.core.datamodel.Product envisat(final String type, final boolean groundRange,
                                                               final int antennaFlag, final int calibrated) {
        final Product p = TestUtils.createProduct(type, 10, 10);
        final org.esa.snap.core.datamodel.MetadataElement abs =
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(p);
        abs.setAttributeString(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.MISSION, "ENVISAT");
        abs.setAttributeDouble(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.radar_frequency, 5331);
        abs.setAttributeString(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.PRODUCT_TYPE, type);
        abs.setAttributeString(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.SAMPLE_TYPE,
                groundRange ? "DETECTED" : "COMPLEX");
        abs.setAttributeInt(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.srgr_flag, groundRange ? 1 : 0);
        abs.setAttributeInt(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.ant_elev_corr_flag, antennaFlag);
        abs.setAttributeInt(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.abs_calibration_flag, calibrated);
        final org.esa.snap.core.datamodel.Band band = p.addBand("Amplitude", org.esa.snap.core.datamodel.ProductData.TYPE_FLOAT32);
        band.setUnit(org.esa.snap.engine_utilities.datamodel.Unit.AMPLITUDE);
        return p;
    }

    private void assertRefused(final Product source, final String text) {
        final RemoveAntennaPatternOp op = (RemoveAntennaPatternOp) spi.createOperator();
        op.setSourceProduct(source);
        try {
            op.getTargetProduct();
            org.junit.Assert.fail("expected a refusal: " + text);
        } catch (org.esa.snap.core.gpf.OperatorException e) {
            org.junit.Assert.assertTrue(e.getMessage(), e.getMessage().contains(text));
        }
    }

    /** "IMS and not APS" let APS and WSS through, and the ASAR calibrator writes nothing for slant range. */
    @Test
    public void testSlantRangeAsarIsRefused() {
        for (String type : new String[]{"ASA_IMS_1P", "ASA_APS_1P", "ASA_WSS_1P"}) {
            assertRefused(envisat(type, false, 1, 0), "slant range");
        }
    }

    /** Without the pattern applied the gain removed was 0, and the output all zeros. */
    @Test
    public void testDetectedProductWithoutPatternIsRefused() {
        assertRefused(envisat("ASA_IMP_1P", true, 0, 0), "not applied");
    }

    @Test
    public void testCalibratedProductIsRefused() {
        assertRefused(envisat("ASA_IMP_1P", true, 1, 1), "calibrated");
    }
}
