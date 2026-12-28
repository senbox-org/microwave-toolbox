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
package org.csa.rstb.io.conformance;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.test.GeolocationCheck;
import eu.esa.sar.commons.test.KnownDefect;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.Product;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

/**
 * Orbit + timing + slant range (or SRGR) metadata must agree with each reader's own geocoding
 * (docs/io_modules_review.md, Phase 0). A km-scale disagreement means terrain correction will put the
 * image in the wrong place even though the quick-look geocoding looks right.
 */
@RunWith(LongTestRunner.class)
public class TestGeolocationConsistency {

    // slant/ground range error allowed: the geocoding may be computed on terrain or at a scene height
    private static final double MAX_RANGE_ERROR_METRES = 100;
    private static final double MAX_AZIMUTH_ERROR_METRES = 50;

    private static void check(final String relPath) throws Exception {
        check(relPath, MAX_RANGE_ERROR_METRES);
    }

    private static void check(final String relPath, final double maxRangeErrorMetres) throws Exception {
        check(relPath, maxRangeErrorMetres, 0);
    }

    private static void check(final String relPath, final double maxRangeErrorMetres,
                              final double sceneHeightMetres) throws Exception {
        check(relPath, maxRangeErrorMetres, MAX_AZIMUTH_ERROR_METRES, sceneHeightMetres);
    }

    private static void check(final String relPath, final double maxRangeErrorMetres, final double maxAzimuthErrorMetres,
                              final double sceneHeightMetres) throws Exception {
        final File file = new File(TestData.inputSAR + relPath);
        assumeTrue(TestData.checkAvailable(file));
        final Product product = ProductIO.readProduct(file);
        assertNotNull("no reader for " + file, product);
        try {
            for (GeolocationCheck.Sample s : GeolocationCheck.evaluate(product, sceneHeightMetres)) {
                System.out.println(relPath.substring(relPath.lastIndexOf('/') + 1) + " " + s);
            }
            GeolocationCheck.assertConsistent(product, sceneHeightMetres, maxRangeErrorMetres, maxAzimuthErrorMetres);
        } finally {
            product.dispose();
        }
    }

    private static final String RS1_SGF = "RS1/RS1_m0700850_S7_20121103_232202_HH_SGF/RS1_m0700850_S7_20121103_232202_HH_SGF.vol";
    private static final String RS1_SCW = "RS1/RS1_A0631591_SCWA_20130328_113301_HH_SCW01f/RS1_A0631591_SCWA_20130328_113301_HH_SCW.vol";

    @Test
    @STTM("SNAP-4412")
    public void radarsat1Sgf() throws Exception {
        // B25 (orbit Greenwich angle) + B26 (slant range sampled mid-swath) fixed: was ~7 km range, ~1.2 km
        // azimuth; now <= 93 m range, 12-41 m azimuth at the near and far columns
        check(RS1_SGF, 150, 250, 0);
        // left: azimuth bows to ~200 m in the middle column only, i.e. the product's tie-point geocoding
        // between columns, not the orbit (review G3)
        KnownDefect.expectFailure("G3", () -> check(RS1_SGF));
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat1ScanSar() throws Exception {
        // B25 + B26 fixed: was ~87 km range, ~10 km azimuth; now <= 1.7 km range, ~1 km azimuth at the edge
        // columns and ~6 km in the middle column
        check(RS1_SCW, 2000, 7000, 0);
        KnownDefect.expectFailure("G3", () -> check(RS1_SCW));
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2Slc() throws Exception {
        check("RS2/RS2_OK76385_PK678063_DK606752_FQ2_20080415_143807_HH_VV_HV_VH_SLC/product.xml");
    }

    @Test
    @STTM("SNAP-4412")
    public void radarsat2Sgf() throws Exception {
        // 400-470 m in range, growing towards far range, while the RS2 SLC agrees to ~37 m. Terrain height
        // would shrink towards far range instead, so this points at the SGF ground-range (SRGR) metadata.
        // Not yet explained (review finding G2).
        KnownDefect.expectFailure("G2", () ->
                check("RS2/RS2_OK76385_PK678077_DK606766_S7_20081111_141314_HH_HV_SGF.zip"));
    }

    @Test
    @STTM("SNAP-4412")
    public void rcmSlc() throws Exception {
        // Winnipeg: the geolocation grid is at terrain height, about 235 m above the ellipsoid
        check("RCM/OpenData/Winnipeg/RCM1_OK1050595_PK1051816_1_3MCP24_20200219_123901_CH_CV_SLC/manifest.safe",
                MAX_RANGE_ERROR_METRES, 235);
    }

    @Test
    @STTM("SNAP-4412")
    public void rcmGrc() throws Exception {
        // review B28 fixed: the GRC was flagged slant range (6.5 km near range falling to 0.4 km far range)
        check("RCM/OpenData/Winnipeg/RCM1_OK1052791_PK1052795_1_3MCP24_20200219_123901_CH_CV_GRC/manifest.safe",
                MAX_RANGE_ERROR_METRES, 235);
    }
}
