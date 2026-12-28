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

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.io.nisar.NisarProductReaderPlugIn;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * NISAR Doppler metadata (review 2d): the dopplerCentroid LUT rows are fitted to dop_coef polynomials in
 * (two-way slant-range time - slant_range_time) seconds, which reproduce the LUT values.
 */
public class TestNisarDoppler {

    private static final File RSLC = new File(TestData.inputSAR + "NISAR",
            "NISAR_L1_PR_RSLC_036_083_D_080_2005_SHSH_A_20261122T231741_20261122T231746_P05036_N_P_J_001.h5");
    private static final double C = 299792458.0;

    @Test
    @STTM("SNAP-4412")
    public void fitRecoversACubic() {
        final double[] x = new double[50], y = new double[50];
        for (int i = 0; i < x.length; i++) {
            x[i] = (i - 25) * 1.3e-5;
            y[i] = 900 + 2.0e5 * x[i] - 3.0e9 * x[i] * x[i] + 4.0e13 * x[i] * x[i] * x[i];
        }
        final double[] c = NisarSubReader.fitPolynomial(x, y, 3);
        assertEquals(900, c[0], 1e-9);
        assertEquals(2.0e5, c[1], 1e-4);
        assertEquals(-3.0e9, c[2], 1e1);
        assertEquals(4.0e13, c[3], 1e6);
    }

    @Test
    @STTM("SNAP-4412")
    public void rslcDopplerPolynomialsReproduceTheLut() throws Exception {
        assumeTrue(RSLC + " not found", TestData.checkAvailable(RSLC));
        final Product product = new NisarProductReaderPlugIn().createReaderInstance().readProductNodes(RSLC, null);
        try {
            final AbstractMetadata.DopplerCentroidCoefficientList[] dop =
                    AbstractMetadata.getDopplerCentroidCoefficients(AbstractMetadata.getAbstractedMetadata(product));
            assertEquals(31, dop.length);
            assertEquals(4, dop[0].coefficients.length);
            // LUT axis: slantRange 862649.52932471 + 2000 m * index; values from the HDF5 (h5py)
            assertEquals(944.4633875129593, eval(dop[0], 862649.52932471), 0.25);
            assertEquals(952.3523233360514, eval(dop[0], 862649.52932471 + 105 * 2000), 0.25);
            assertEquals(949.4811337693308, eval(dop[15], 862649.52932471 + 20 * 2000), 0.25);
            assertEquals(953.5210574099978, eval(dop[30], 862649.52932471 + 105 * 2000), 0.25);
        } finally {
            product.dispose();
        }
    }

    private static double eval(final AbstractMetadata.DopplerCentroidCoefficientList d, final double slantRange) {
        final double x = 2 * slantRange / C - d.slant_range_time * 1e-9;
        double f = 0, p = 1;
        for (double c : d.coefficients) {
            f += c * p;
            p *= x;
        }
        return f;
    }
}
