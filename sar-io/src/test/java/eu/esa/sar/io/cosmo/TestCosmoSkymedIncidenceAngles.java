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
package eu.esa.sar.io.cosmo;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** Early COSMO-SkyMed Second Generation ScanSAR DGM products annotate 0 at the image and the angle at the root. */
public class TestCosmoSkymedIncidenceAngles {

    private static double near(final Double image, final Double root) {
        final Product product = new Product("csg", "DGM_B", 4, 4);
        final MetadataElement global = new MetadataElement("Global_Attributes"), band = new MetadataElement("IMG");
        AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot()).addElement(global);
        if (image != null) {
            band.setAttributeDouble("Near_Incidence_Angle", image);
        }
        if (root != null) {
            global.setAttributeDouble("Near_Incidence_Angle", root);
        }
        return CosmoSkymedNetCDFReader.getIncidenceAngle(product, band, "Near_Incidence_Angle");
    }

    @Test
    @STTM("SNAP-4412")
    public void theProductsAngleIsUsedWhenTheImageHasNone() {
        assertEquals(30, near(30.0, 17.75), 0);
        assertEquals(17.75, near(0.0, 17.75), 0);
        assertEquals(17.75, near(null, 17.75), 0);
        assertEquals(0, near(0.0, null), 0);
    }
}
