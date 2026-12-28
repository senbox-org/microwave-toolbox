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

import org.esa.snap.core.datamodel.TiePointGrid;
import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** COSMO-SkyMed GeoTIFF products (sar-io-gdal, attribs.xml) lack the reference values the calibration needs. Data-free. */
public class TestCosmoSkymedCalibratorGeoTiff {

    @Test
    @STTM("SNAP-4412")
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

    /** Second generation, in the GeoTIFF reader's layout: attribute names with spaces below HDF5Attributes. */
    private static Product csg(final String constantApplied, final Double rescalingFactor) {
        final Product product = new Product("csg", "DGM", 4, 4);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "CSK");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.PRODUCT_TYPE, "DGM_B");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        // as annotated: compensated, so the first-generation formula would correct them again
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spread_comp_flag, 1);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.inc_angle_comp_flag, 1);
        if (rescalingFactor != null) {
            AbstractMetadata.setAttribute(abs, AbstractMetadata.rescaling_factor, rescalingFactor);
        }
        final MetadataElement attributes = new MetadataElement("HDF5Attributes");
        final MetadataElement root = new MetadataElement("_ROOT_");
        root.setAttributeString("Mission ID", "CSG");
        root.setAttributeString("Calibration Constant Compensation Flag", constantApplied);
        attributes.addElement(root);
        AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot()).addElement(attributes);
        return product;
    }

    private static final double THETA_E = 30, THETA_LOCAL = 40;

    private static double sin(final double degrees) {
        return Math.sin(Math.toRadians(degrees));
    }

    /** As terrain correction calls it: the result is sigma0 on the projected local incidence angle. */
    private static double calibrate(final Product product, final double amplitude) {
        final float t = (float) THETA_E;
        product.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 4, 4, new float[]{t, t, t, t}));
        final CosmoSkymedCalibrator calibrator = new CosmoSkymedCalibrator();
        calibrator.initialize(null, product, product, false, true);
        return calibrator.applyCalibration(amplitude, 0, 0, 0, 0, 0, THETA_LOCAL, "Amplitude_HH", "HH",
                Unit.UnitType.AMPLITUDE, new int[1]);
    }

    @Test
    @STTM("SNAP-4412")
    public void secondGenerationIsTheSquaredAmplitudeOverTheSquaredFactor() {
        final double sigma0 = 0.09 * sin(THETA_LOCAL) / sin(THETA_E);
        assertEquals(sigma0, calibrate(csg("1", 1.0), 0.3), 1e-9);
        assertEquals(sigma0, calibrate(csg("1", 0.002), 0.3 * 0.002), 1e-9);
    }

    private static void assertRefused(final Product product, final String message) {
        try {
            calibrate(product, 0.3);
            fail("calibrated");
        } catch (OperatorException e) {
            assertTrue(String.valueOf(e.getMessage()), String.valueOf(e.getMessage()).contains(message));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void secondGenerationWithoutAnAppliedConstantOrFactorIsRefused() {
        assertRefused(csg("0", 1.0), "constant is not applied");
        assertRefused(csg("1", null), "no rescaling factor");
    }

    @Test
    @STTM("SNAP-4412")
    public void aCalibratedProductIsNotCalibratedAgain() {
        final Product product = csg("1", 0.002);
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(product),
                AbstractMetadata.abs_calibration_flag, 1);
        assertEquals(0.09 * sin(THETA_LOCAL) / sin(THETA_E), calibrate(product, 0.3), 1e-9);
    }

    @Test
    @STTM("SNAP-4412")
    public void normalisationWithoutIncidenceAnglesIsRefused() {
        final Product product = csg("1", 1.0);
        final CosmoSkymedCalibrator calibrator = new CosmoSkymedCalibrator();
        calibrator.initialize(null, product, product, false, true);
        try {
            calibrator.applyCalibration(0.3, 0, 0, 0, 0, 0, THETA_LOCAL, "Amplitude_HH", "HH",
                    Unit.UnitType.AMPLITUDE, new int[1]);
            fail("normalised by an unknown angle");
        } catch (OperatorException e) {
            assertTrue(String.valueOf(e.getMessage()), String.valueOf(e.getMessage()).contains("incidence angle"));
        }
    }

    /** 0.3 as sigma0, gamma0 and beta0 are three different backscatters. */
    @Test
    @STTM("SNAP-4412")
    public void aCalibratedBandIsConvertedFromItsQuantity() {
        final double[] sigma0 = {0.3, 0.3 * Math.cos(Math.toRadians(THETA_E)), 0.3 * sin(THETA_E)};
        final String[] names = {"Sigma0_HH", "Gamma0_HH", "Beta0_HH"};
        for (int b = 0; b < 3; b++) {
            final Product product = csg("1", 0.002);
            AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(product),
                    AbstractMetadata.abs_calibration_flag, 1);
            final float t = (float) THETA_E;
            product.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 4, 4, new float[]{t, t, t, t}));
            final CosmoSkymedCalibrator calibrator = new CosmoSkymedCalibrator();
            calibrator.initialize(null, product, product, false, true);
            assertEquals(names[b], sigma0[b] * sin(THETA_LOCAL) / sin(THETA_E), calibrator.applyCalibration(0.3, 0, 0, 0,
                    0, 0, THETA_LOCAL, "Sigma0_HH", "HH", Unit.UnitType.INTENSITY, new int[1], names[b]), 1e-8);
        }
    }
}
