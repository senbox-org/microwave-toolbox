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
package eu.esa.sar.orbits.gpf;

import eu.esa.sar.orbits.io.biomass.BiomassPODOrbitFile;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeFalse;

/** ApplyOrbitFileOp on BIOMASS products: the annotation orbit is kept unless MAAP is selected and configured. */
public class TestApplyOrbitFileBiomass {

    @Before
    public void setUp() {
        TestUtils.initTestEnvironment();
    }

    private static Product biomassProduct() throws Exception {
        final Product product = TestUtils.createProduct("SCS", 10, 10);
        TestUtils.createBand(product, "i_HH", ProductData.TYPE_FLOAT32, "real", 10, 10, true);
        TestUtils.createBand(product, "q_HH", ProductData.TYPE_FLOAT32, "imaginary", 10, 10, true);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeString(AbstractMetadata.MISSION, "BIOMASS");
        absRoot.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 435.0);   // P-band, MHz
        final ProductData.UTC t = absRoot.getAttributeUTC(AbstractMetadata.first_line_time);
        AbstractMetadata.setOrbitStateVectors(absRoot, new OrbitStateVector[]{
                new OrbitStateVector(t, 1, 2, 3, 4, 5, 6),
                new OrbitStateVector(new ProductData.UTC(t.getMJD() + 10 / 86400.0), 7, 8, 9, 10, 11, 12)});
        return product;
    }

    private static void assertAnnotationOrbitKept(final Product target) throws Exception {
        final OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(AbstractMetadata.getAbstractedMetadata(target));
        assertEquals(2, osv.length);
        assertEquals(1, osv[0].x_pos, 0);
        assertEquals(12, osv[1].z_vel, 0);
    }

    @Test
    public void testDefaultOrbitTypeKeepsTheAnnotationOrbit() throws Exception {
        final ApplyOrbitFileOp op = new ApplyOrbitFileOp();
        op.setSourceProduct(biomassProduct());
        assertAnnotationOrbitKept(op.getTargetProduct());
    }

    @Test
    public void testPreciseWithoutMaapTokenKeepsTheAnnotationOrbit() throws Exception {
        assumeFalse("an ESA MAAP token is configured on this machine", BiomassPODOrbitFile.isMaapConfigured());
        final ApplyOrbitFileOp op = new ApplyOrbitFileOp();
        op.setSourceProduct(biomassProduct());
        op.setParameter("orbitType", BiomassPODOrbitFile.PRECISE + " (Auto Download)");
        assertAnnotationOrbitKept(op.getTargetProduct());
    }
}
