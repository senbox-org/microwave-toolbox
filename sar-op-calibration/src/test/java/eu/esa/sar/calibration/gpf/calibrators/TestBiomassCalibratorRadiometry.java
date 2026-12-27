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
        assertEquals(0.4 * V, calibrator(0.4f, true).applyCalibration(V, 10, 10, 0, 0, 0, 40, "Intensity_HH",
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
}
