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
package eu.esa.sar.io.gamma;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * GAMMA .par times: "date: 2003  3  9" plus start_time/end_time in seconds of day. The reader's date
 * parse failed on the double spaces and every product started at 01-JAN-2000 (review B13, fixed); the
 * acceptance fixture Gamma_rslc.json used to pin that value.
 */
@RunWith(LongTestRunner.class)
public class TestGammaProductTimes {

    @Test
    @STTM("SNAP-4412")
    public void startAndEndTimeComeFromTheParFile() throws Exception {
        final File par = new File(TestData.inputSAR + "Gamma/rslc/20030309.rslc.par");
        assumeTrue(TestData.checkAvailable(par));
        final Product product = ProductIO.readProduct(par);
        assertNotNull(product);
        try {
            // 2003-03-09 + 31510.858421 s and + 31518.120238 s
            final double start = ProductData.UTC.parse("09-MAR-2003 08:45:10.858421").getMJD();
            final double end = ProductData.UTC.parse("09-MAR-2003 08:45:18.120238").getMJD();
            final double oneMsInDays = 1e-3 / 86400.0;
            assertEquals("start time (MJD)", start, product.getStartTime().getMJD(), oneMsInDays);
            assertEquals("end time (MJD)", end, product.getEndTime().getMJD(), oneMsInDays);
        } finally {
            product.dispose();
        }
    }
}
