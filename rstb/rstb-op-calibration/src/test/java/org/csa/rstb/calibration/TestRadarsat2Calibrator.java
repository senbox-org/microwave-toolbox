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
package org.csa.rstb.calibration;

import eu.esa.sar.calibration.gpf.support.Calibrator;
import eu.esa.sar.calibration.gpf.support.CalibratorRegistry;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.io.File;
import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Unit tests for {@link Radarsat2Calibrator}.
 */
public class TestRadarsat2Calibrator {

    @Test
    public void testDefaultConstructor() {
        final Radarsat2Calibrator cal = new Radarsat2Calibrator();
        assertNotNull(cal);
    }

    @Test
    public void testSupportedMissionsIsExactlyRS2() {
        final String[] missions = new Radarsat2Calibrator().getSupportedMissions();
        assertNotNull(missions);
        assertArrayEquals("Radarsat2Calibrator should declare exactly mission RS2",
                new String[] { "RS2" }, missions);
    }

    @Test
    public void testSetExternalAuxFileRejectsNonNullFile() {
        final Radarsat2Calibrator cal = new Radarsat2Calibrator();
        try {
            cal.setExternalAuxFile(new File("dummy.xml"));
            fail("Radarsat2Calibrator must reject an external auxiliary file");
        } catch (OperatorException expected) {
            assertTrue("Error message should explain the rejection",
                    expected.getMessage().contains("Radarsat2"));
        }
    }

    @Test
    public void testSetExternalAuxFileAcceptsNull() {
        // Passing null must always be allowed, otherwise factory construction breaks.
        new Radarsat2Calibrator().setExternalAuxFile(null);
    }

    @Test
    public void testRegisteredInCalibratorRegistry() throws Exception {
        final Calibrator cal = CalibratorRegistry.getInstance().getCalibrator("RS2");
        assertNotNull("RS2 mission must resolve to a registered calibrator", cal);
        assertTrue(cal instanceof Radarsat2Calibrator);
    }

    @Test
    public void testRegistryLookupIsCaseInsensitive() throws Exception {
        final Calibrator cal = CalibratorRegistry.getInstance().getCalibrator("rs2");
        assertNotNull(cal);
        assertTrue(cal instanceof Radarsat2Calibrator);
    }

    @Test
    public void testRegistryReturnsFreshInstanceEachCall() throws Exception {
        final Calibrator first = CalibratorRegistry.getInstance().getCalibrator("RS2");
        final Calibrator second = CalibratorRegistry.getInstance().getCalibrator("RS2");
        assertNotNull(first);
        assertNotNull(second);
        // Registry instantiates a fresh calibrator per call (see CalibratorRegistry.getCalibrator).
        assertTrue("Registry must return a new instance per call", first != second);
    }

    @Test
    public void testRegisteredAsServiceProvider() {
        // Scan META-INF/services/<Calibrator>: Radarsat2Calibrator must be declared.
        final Calibrator[] all = CalibratorRegistry.getInstance().getAllCalibrators();
        assertNotNull(all);
        final boolean found = Arrays.stream(all)
                .anyMatch(c -> c instanceof Radarsat2Calibrator);
        assertTrue("Radarsat2Calibrator must appear in CalibratorRegistry.getAllCalibrators()", found);
    }

    @Test
    public void testFirstSupportedMissionResolvesViaRegistry() throws Exception {
        final String[] missions = new Radarsat2Calibrator().getSupportedMissions();
        for (String mission : missions) {
            final Calibrator resolved = CalibratorRegistry.getInstance().getCalibrator(mission);
            assertNotNull("Mission " + mission + " declared but not reachable through the registry",
                    resolved);
            assertEquals(Radarsat2Calibrator.class, resolved.getClass());
        }
    }

    /** As terrain correction calls it: the gains count the original product's columns. */
    @Test
    @com.bc.ceres.annotation.STTM("SNAP-4412")
    public void theGainsOfASubsetStartAtItsOffset() {
        final Product p = new Product("p", "SGF", 10, 5);
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, "RS2");
        abs.setAttributeInt(AbstractMetadata.subset_offset_x, 20);
        final double[] gains = new double[40];
        for (int i = 0; i < gains.length; i++) {
            gains[i] = 1 + i;
        }
        final MetadataElement lut = new MetadataElement("lutSigma");
        lut.addAttribute(new MetadataAttribute("gains", ProductData.createInstance(gains), true));
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot()).addElement(lut);
        p.addTiePointGrid(new org.esa.snap.core.datamodel.TiePointGrid("incident_angle", 2, 2, 0, 0, 10, 5,
                new float[]{30, 30, 30, 30}));
        final double angles = Math.sin(Math.toRadians(40)) / Math.sin(Math.toRadians(30));
        for (String selection : new String[]{"Use projected local incidence angle from DEM", "Use incidence angle from Ellipsoid"}) {
            final Radarsat2Calibrator c = new Radarsat2Calibrator();
            c.setIncidenceAngleForSigma0(selection);
            c.initialize(null, p, p, true, false);
            // an amplitude was divided by sin(theta) before it was squared: too high by 1 / sin(theta)
            for (Object[] in : new Object[][]{{100.0, Unit.UnitType.INTENSITY}, {10.0, Unit.UnitType.AMPLITUDE}}) {
                final Unit.UnitType unit = (Unit.UnitType) in[1];
                final double v = c.applyRetroCalibration(3, 1, (double) in[0], "HH", unit, new int[1]);
                assertEquals(selection + ' ' + unit, 100.0 / 24 * angles,
                        c.applyCalibration(v, 3, 1, 0, 0, 0, 40, "Sigma0_HH", "HH", unit, new int[1]), 1e-9);
            }
        }
    }
}
