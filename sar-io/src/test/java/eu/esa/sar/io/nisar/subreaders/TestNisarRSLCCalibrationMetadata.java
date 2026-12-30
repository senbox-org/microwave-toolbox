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
package eu.esa.sar.io.nisar.subreaders;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * The Calibration operator needs a constant per polarisation: without one it refused every RSLC product.
 * RSLC pixels are beta0 (|s|^2 = beta0), so the constant is 1.
 */
public class TestNisarRSLCCalibrationMetadata {

    @Test
    public void eachBandPairGetsItsPolarisationAndConstant() {
        final Product product = new Product("p", "RSLC", 4, 3);
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        for (String[] pair : new String[][]{{"HH", "_HH"}, {"HV", "_HV"}, {"HH", "_HH_S"}}) {
            final Band i = product.addBand("i" + pair[1], ProductData.TYPE_FLOAT32);
            final Band q = product.addBand("q" + pair[1], ProductData.TYPE_FLOAT32);
            NisarRSLCProductReader.addBandCalibration(product, pair[0], pair[1], i, q);
        }

        final MetadataElement[] bands = AbstractMetadata.getBandAbsMetadataList(absRoot);
        assertEquals(3, bands.length);
        for (String[] expected : new String[][]{{"Band_HH", "HH"}, {"Band_HV", "HV"}, {"Band_HH_S", "HH"}}) {
            final MetadataElement band = absRoot.getElement(expected[0]);
            assertNotNull(expected[0], band);
            assertEquals(expected[1], band.getAttributeString(AbstractMetadata.polarization));
            assertEquals(1.0, band.getAttributeDouble(AbstractMetadata.calibration_factor), 0);
            assertEquals("COMPLEX", band.getAttributeString(AbstractMetadata.sample_type));
            final String suffix = expected[0].substring("Band".length());
            assertEquals("i" + suffix + " q" + suffix, band.getAttributeString(AbstractMetadata.band_names));
        }
    }
}
