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
package eu.esa.sar.insar.gpf.utilities;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** Demodulate on a spotlight product whose reader found no Doppler centroid model. */
public class TestDemodulateOpSpotlight {

    @Test
    public void testMissingCentroidModelIsNamed() throws Exception {
        final Product product = TestUtils.createProduct("SLC", 20, 20);
        TestUtils.createBand(product, "i_VV_sec1", ProductData.TYPE_FLOAT32, Unit.REAL, 20, 20, true);
        TestUtils.createBand(product, "q_VV_sec1", ProductData.TYPE_FLOAT32, Unit.IMAGINARY, 20, 20, true);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, "Spotlight");
        final MetadataElement secondary = absRoot.createDeepClone();
        secondary.setName("SLC_sec");
        secondary.setAttributeString(AbstractMetadata.SECONDARY_BANDS, "i_VV_sec1 q_VV_sec1");
        final MetadataElement secondaries = new MetadataElement(AbstractMetadata.SECONDARY_METADATA_ROOT);
        secondaries.addElement(secondary);
        product.getMetadataRoot().addElement(secondaries);

        final DemodulateOp op = new DemodulateOp();
        op.setSourceProduct(product);
        try {
            op.getTargetProduct();
            fail("no error");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Doppler centroid"));
        }
    }
}
