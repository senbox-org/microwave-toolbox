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
package eu.esa.sar.calibration.gpf.calibrators;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** COSMO-SkyMed GeoTIFF products (sar-io-gdal, attribs.xml) lack the reference values the calibration needs. Data-free. */
public class TestCosmoSkymedCalibratorGeoTiff {

    @Test
    public void geoTiffProductIsRefusedWithAClearMessage() {
        final Product product = new Product("csg", "DGM", 4, 4);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "CSK");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.PRODUCT_TYPE, "DGM_B");
        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot());
        orig.addElement(new MetadataElement("HDF5Attributes")); // the GeoTIFF reader's layout
        try {
            new CosmoSkymedCalibrator().initialize(null, product, product, false, true);
            fail("calibrated a product without reference slant range or incidence angle");
        } catch (OperatorException e) {
            assertTrue(String.valueOf(e.getMessage()), String.valueOf(e.getMessage()).contains("not supported"));
        }
    }
}
