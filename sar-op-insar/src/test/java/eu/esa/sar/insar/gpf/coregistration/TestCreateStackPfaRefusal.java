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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ProcessorTest;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * A PFA-focused SICD (e.g. Umbra) is not laid out in zero-Doppler time, so CreateStack must refuse it
 * and point the user to the Inverse-PFA Reformat operator.
 */
public class TestCreateStackPfaRefusal extends ProcessorTest {

    @Test
    @STTM("SNAP-4345")
    public void refusesPfaFocusedProduct() {
        final Product reference = TestCreateStackTiePointGeocoded.createRadarGeometryProduct();
        final Product pfa = TestCreateStackTiePointGeocoded.createRadarGeometryProduct();
        pfa.setName("umbra_sicd");
        AbstractMetadata.getAbstractedMetadata(pfa).setAttributeString(AbstractMetadata.algorithm, "PFA");

        final CreateStackOp op = (CreateStackOp) new CreateStackOp.Spi().createOperator();
        op.setSourceProducts(reference, pfa);
        op.setTestParameters(CreateStackOp.MASTER_EXTENT, CreateStackOp.INITIAL_OFFSET_ORBIT);
        try {
            op.getTargetProduct();
            fail("a PFA-focused product must be refused");
        } catch (OperatorException expected) {
            final String m = String.valueOf(expected.getMessage());
            assertTrue("message should name the PFA product, was: " + m, m.contains("umbra_sicd"));
            assertTrue("message should point to Inverse-PFA, was: " + m, m.contains("Inverse-PFA"));
        } finally {
            op.dispose();
            reference.dispose();
            pfa.dispose();
        }
    }
}
