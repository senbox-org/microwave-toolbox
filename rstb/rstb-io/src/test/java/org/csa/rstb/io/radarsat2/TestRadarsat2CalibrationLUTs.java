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
package org.csa.rstb.io.radarsat2;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Original_Product_Metadata/lutSigma, lutGamma and lutBeta must hold the gains of lutSigma.xml,
 * lutGamma.xml and lutBeta.xml. The reader opened lutSigma.xml for all three (review: RS2
 * readCalibrationLUT, fixed), so gamma0/beta0 calibration from this metadata was silently sigma0.
 */
@RunWith(LongTestRunner.class)
public class TestRadarsat2CalibrationLUTs {

    private static final File FOLDER = new File(TestData.inputSAR
            + "RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC");

    private static double firstGainOnDisk(final String lutFile) throws Exception {
        final String xml = new String(Files.readAllBytes(new File(FOLDER, lutFile).toPath()), StandardCharsets.UTF_8);
        final Matcher m = Pattern.compile("<gains>\\s*([-+0-9.eE]+)").matcher(xml);
        if (!m.find()) {
            throw new IllegalStateException("no gains in " + lutFile);
        }
        return Double.parseDouble(m.group(1));
    }

    private static double firstGainInMetadata(final Product product, final String lut) {
        final MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement elem = orig.getElement(lut);
        assertNotNull(lut + " missing from Original_Product_Metadata", elem);
        final String gains = elem.getAttributeString("gains").trim();
        return Double.parseDouble(gains.split("[ ,]+")[0]);
    }

    private static void assertLut(final Product product, final String lut) throws Exception {
        final double expected = firstGainOnDisk(lut + ".xml");
        assertEquals(lut + " first gain", expected, firstGainInMetadata(product, lut), expected * 1e-6);
    }

    @Test
    @STTM("SNAP-4412")
    public void calibrationLutsMatchTheirFiles() throws Exception {
        final File productXml = new File(FOLDER, "product.xml");
        assumeTrue(TestData.checkAvailable(productXml));
        final Product product = ProductIO.readProduct(productXml);
        assertNotNull(product);
        try {
            assertLut(product, "lutSigma");
            assertLut(product, "lutGamma");
            assertLut(product, "lutBeta");
        } finally {
            product.dispose();
        }
    }
}
