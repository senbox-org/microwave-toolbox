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

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import static eu.esa.sar.calibration.gpf.calibrators.BiomassCalibrator.CALTYPE.BETA0;
import static eu.esa.sar.calibration.gpf.calibrators.BiomassCalibrator.CALTYPE.GAMMA;
import static eu.esa.sar.calibration.gpf.calibrators.BiomassCalibrator.CALTYPE.SIGMA0;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * BIOMASS L1 pixels are beta nought: beta0 needs no factor, and without the LUTs sigma0 and gamma0 are beta0 times the
 * sine and tangent of the incidence angle. The annotation's calibration constant is applied by the processor already.
 */
public class TestBiomassCalibratorRadiometry {

    private static final double THETA = 30, V = 0.25;

    private static BiomassCalibrator calibrator(final Float lut, final boolean incidence) {
        final Product p = new Product("biomass", "SCS", 100, 100);
        p.addBand("Intensity_HH", ProductData.TYPE_FLOAT32);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "BIOMASS");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        final MetadataElement band = AbstractMetadata.addBandAbstractedMetadata(abs, "Band_HH");
        AbstractMetadata.setAttribute(band, AbstractMetadata.polarization, "HH");
        AbstractMetadata.setAttribute(band, AbstractMetadata.calibration_factor, 1234.5);
        if (lut != null) {
            p.addTiePointGrid(grid("sigmaNought", lut));
            p.addTiePointGrid(grid("gammaNought", 2 * lut));
        }
        if (incidence) {
            p.addTiePointGrid(grid("incident_angle", (float) THETA));
        }
        final BiomassCalibrator c = new BiomassCalibrator();
        c.initialize(null, p, p, true, false);
        return c;
    }

    private static TiePointGrid grid(final String name, final float v) {
        return new TiePointGrid(name, 2, 2, 0, 0, 100, 100, new float[]{v, v, v, v});
    }

    private static double factor(final BiomassCalibrator.CALTYPE type, final Float lut, final boolean incidence) {
        return calibrator(lut, incidence).getLutValue(type, 10, 10, "HH");
    }

    @Test
    @STTM("SNAP-4412")
    public void betaIsThePixelValue() {
        assertEquals(1, factor(BETA0, 0.4f, true), 0);
        assertEquals(1, factor(BETA0, null, true), 0);
        assertEquals(1, factor(BETA0, null, false), 0);
    }

    @Test
    @STTM("SNAP-4412")
    public void withoutLutsTheEllipsoidAngleGivesSigmaAndGamma() {
        assertEquals(Math.sin(Math.toRadians(THETA)), factor(SIGMA0, null, true), 1e-7);
        assertEquals(Math.tan(Math.toRadians(THETA)), factor(GAMMA, null, true), 1e-7);
    }

    @Test
    @STTM("SNAP-4412")
    public void lutsAreUsedWhenPresent() {
        assertEquals(0.4, factor(SIGMA0, 0.4f, true), 1e-7);
        assertEquals(0.8, factor(GAMMA, 0.4f, true), 1e-7);
        assertEquals(0.4 * V, calibrator(0.4f, true).applyCalibration(V, 10, 10, 0, 0, 0, THETA, "Intensity_HH",
                "HH", Unit.UnitType.INTENSITY, null), 1e-7);
    }

    @Test
    @STTM("SNAP-4412")
    public void neitherLutNorIncidenceAngleRaises() {
        for (BiomassCalibrator.CALTYPE type : new BiomassCalibrator.CALTYPE[]{SIGMA0, GAMMA}) {
            try {
                factor(type, null, false);
                fail("" + type);
            } catch (OperatorException expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("incidence angle"));
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void complexPixelsArePassedAsPower() {
        for (Unit.UnitType unit : new Unit.UnitType[]{Unit.UnitType.REAL, Unit.UnitType.IMAGINARY}) {
            assertEquals(0.4 * V, calibrator(0.4f, true).applyCalibration(V, 10, 10, 0, 0, 0, THETA, "i_HH",
                    "HH", unit, null), 1e-7);
        }
    }

    /** A calibrated product, of one band, calibrated to the given quantity by the operator. */
    private static Product recalibrate(final Product calibrated, final boolean beta) {
        final eu.esa.sar.calibration.gpf.CalibrationOp op =
                (eu.esa.sar.calibration.gpf.CalibrationOp) new eu.esa.sar.calibration.gpf.CalibrationOp.Spi().createOperator();
        op.setSourceProduct(calibrated);
        op.setParameter("outputSigmaBand", !beta);
        op.setParameter("outputBetaBand", beta);
        return op.getTargetProduct();
    }

    private static Product sigma0Product() {
        final Product p = new Product("biomass", "SCS", 100, 100);
        p.setStartTime(AbstractMetadata.parseUTC("01-JAN-2026 00:00:00.000"));
        p.setEndTime(AbstractMetadata.parseUTC("01-JAN-2026 00:00:10.000"));
        final org.esa.snap.core.datamodel.Band band = p.addBand("Sigma0_HH", ProductData.TYPE_FLOAT32);
        band.setUnit(Unit.INTENSITY);
        final float[] data = new float[100 * 100];
        java.util.Arrays.fill(data, (float) (0.4 * V));
        band.setData(ProductData.createInstance(data));
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "BIOMASS");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.abs_calibration_flag, 1);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 435.0);
        final MetadataElement elem = AbstractMetadata.addBandAbstractedMetadata(abs, "Band_HH");
        AbstractMetadata.setAttribute(elem, AbstractMetadata.polarization, "HH");
        AbstractMetadata.setAttribute(elem, AbstractMetadata.calibration_factor, 1234.5);
        p.addTiePointGrid(grid("sigmaNought", 0.4f));
        p.addTiePointGrid(grid("gammaNought", 0.8f));
        p.addTiePointGrid(grid("incident_angle", (float) THETA));
        return p;
    }

    @Test
    @STTM("SNAP-4412")
    public void aCalibratedProductIsConvertedToAnotherQuantity() throws Exception {
        final Product beta = recalibrate(sigma0Product(), true);
        final float[] v = new float[1];
        beta.getBand("Beta0_HH").readPixels(5, 5, 1, 1, v);
        assertEquals(V, v[0], 1e-6);
    }

    @Test
    @STTM("SNAP-4412")
    public void terrainCorrectionDoesNotCalibrateACalibratedProductAgain() {
        final Product p = sigma0Product();
        final BiomassCalibrator c = new BiomassCalibrator();
        c.initialize(null, p, p, true, false);
        assertEquals(0.4 * V, c.applyCalibration(0.4 * V, 10, 10, 0, 0, 0, THETA, "Sigma0_HH", "HH",
                Unit.UnitType.INTENSITY, null), 1e-7);
    }

    /** Sigma0, Gamma0 and Beta0 side by side: each source band is converted from its own quantity. */
    @Test
    @STTM("SNAP-4412")
    public void aProductOfSeveralQuantitiesIsConvertedBandByBand() throws Exception {
        final String[] names = {"Sigma0_HH", "Gamma0_HH", "Beta0_HH"};
        final double[] values = {0.4 * V, 0.8 * V, V};
        for (int b = 0; b < 3; b++) {
            final Product p = sigma0Product();
            for (int k = 1; k < 3; k++) {
                final org.esa.snap.core.datamodel.Band band = p.addBand(names[k], ProductData.TYPE_FLOAT32);
                band.setUnit(Unit.INTENSITY);
                final float[] data = new float[100 * 100];
                java.util.Arrays.fill(data, (float) values[k]);
                band.setData(ProductData.createInstance(data));
            }
            final BiomassCalibrator c = new BiomassCalibrator();
            c.initialize(null, p, p, true, false);
            assertEquals("terrain correction of " + names[b], 0.4 * V, c.applyCalibration(values[b], 10, 10, 0, 0, 0, THETA,
                    "Sigma0_HH", "HH", Unit.UnitType.INTENSITY, null, names[b]), 1e-7);

            final eu.esa.sar.calibration.gpf.CalibrationOp op =
                    (eu.esa.sar.calibration.gpf.CalibrationOp) new eu.esa.sar.calibration.gpf.CalibrationOp.Spi().createOperator();
            op.setSourceProduct(p);
            op.setParameter("sourceBands", new String[]{names[b]});
            final float[] v = new float[1];
            op.getTargetProduct().getBand("Sigma0_HH").readPixels(5, 5, 1, 1, v);
            assertEquals("calibration of " + names[b], 0.4 * V, v[0], 1e-6);
        }
    }
}
