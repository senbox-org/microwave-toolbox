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
package eu.esa.sar.io.iceye;

import eu.esa.sar.commons.test.ReaderTest;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * The Doppler centroid model the reader hands to Demodulate for a spotlight SLC,
 * centroid(t) = centre + rate * t with t from mid-aperture.
 */
public class TestIceyeSpotlightDoppler extends ReaderTest {

    private static final File LONDON = new File(TestData.inputSAR
            + "Iceye/ICEYE_SLH_SLC_GRD_Example_SAR_Dataset_London_UK_2020/ICEYE_SLC_SLH_30180_20200603T035624.h5");

    private static final File JURONG = new File(TestData.inputSAR
            + "Iceye/SLC/ICEYE_SLC_GRD_Example_Spotlight_SAR_Imagery/ICEYE_SLC_Data_Jurong_Island_Singapore_SL_092019/"
            + "ICEYE_SLC_SL_10402_20190920T075151.h5");

    public TestIceyeSpotlightDoppler() {
        super(new IceyeProductReaderPlugIn());
    }

    /** Estimates run from -1654.67 Hz in steps of 414.96 Hz; a pulse-pair measurement of the image gives about +250 Hz at mid-aperture. */
    @Test
    public void testReaderWritesTheModelOfTheFile() throws Exception {
        assumeTrue(TestData.checkAvailable(LONDON));
        final Product product = testReader(LONDON.toPath());
        final MetadataElement doppler = AbstractMetadata.getAbstractedMetadata(product).getElement("dopplerSpotlight");
        assertEquals(212.7, firstValue(doppler, "dopplerCentroidSpotlight"), 1);
        assertEquals(4844, firstValue(doppler, "dopplerRateSpotlight"), 2);
    }

    /**
     * The corner coordinates in the file fit its orbit at its own line times (within 0.03 ms), so the times are
     * corrected already. Without the flag Terrain Correction takes off another 2.2 ms, 15 m on the ground.
     */
    @Test
    public void testLineTimesAreMarkedAsBistaticCorrected() throws Exception {
        assumeTrue(TestData.checkAvailable(LONDON));
        final Product product = testReader(LONDON.toPath());
        assertEquals(1, AbstractMetadata.getAbstractedMetadata(product)
                .getAttributeInt(AbstractMetadata.bistatic_correction_applied));
    }

    /**
     * The spotlight SLCs of 2019 hold one estimate, all zeros. A pulse-pair measurement of both products on disk
     * gives half the line rate at mid-aperture (6.7 kHz), rising by about 5000 Hz/s as doppler_rate_coeffs says.
     */
    @Test
    public void testProductWithoutEstimates() throws Exception {
        assumeTrue(TestData.checkAvailable(JURONG));
        final Product product = testReader(JURONG.toPath());
        final MetadataElement doppler = AbstractMetadata.getAbstractedMetadata(product).getElement("dopplerSpotlight");
        assertEquals(13403.595 / 2, firstValue(doppler, "dopplerCentroidSpotlight"), 1);
        assertEquals(5084.791, firstValue(doppler, "dopplerRateSpotlight"), 0.01);
    }

    private static double firstValue(final MetadataElement element, final String name) {
        return Double.parseDouble(element.getAttributeString(name).split(",")[0]);
    }


    /**
     * The ten estimates of ICEYE_SLC_SLH_50153_20210405T124010 (Rotterdam). The centroid rises by
     * 442.75 Hz every 85.488 ms, +5179 Hz/s, whereas doppler_rate_coeffs of the same file is
     * -5176 Hz/s: that is the rate of a target, not of the centroid.
     */
    @Test
    public void testCentreAndRateComeFromTheEstimates() {
        final double step = 0.769395 / 9;
        final double[] times = new double[10];
        final double[] centroids = new double[10];
        for (int i = 0; i < 10; ++i) {
            times[i] = -0.769395 / 2 + i * step;
            centroids[i] = -1496.2724609375 + i * 442.7466362847222;
        }
        final double[] model = IceyeSLCProductReader.fitDopplerCentroid(times, centroids);
        assertEquals(496.0874, model[0], 1e-3);
        assertEquals(9 * 442.7466362847222 / 0.769395, model[1], 1e-6);
    }

    /** The estimates need not be centred on mid-aperture. */
    @Test
    public void testOffCentreEstimates() {
        final double[] model = IceyeSLCProductReader.fitDopplerCentroid(
                new double[]{0.1, 0.2, 0.4}, new double[]{130, 160, 220});
        assertEquals(100, model[0], 1e-9);
        assertEquals(300, model[1], 1e-9);
    }

    @Test
    public void testSingleEstimateHasNoRate() {
        final double[] model = IceyeSLCProductReader.fitDopplerCentroid(new double[]{0.3}, new double[]{250});
        assertEquals(250, model[0], 0);
        assertEquals(0, model[1], 0);
    }
}
