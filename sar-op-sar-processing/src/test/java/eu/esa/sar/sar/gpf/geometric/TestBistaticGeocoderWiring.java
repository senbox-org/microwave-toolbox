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
package eu.esa.sar.sar.gpf.geometric;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.sentinel1.gpf.TOPSARDeburstOp;
import eu.esa.sar.sentinel1.gpf.TOPSARSplitOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.Constants;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assume.assumeTrue;

/**
 * Fast checks that GSLC-Terrain-Correction and SARSim-Terrain-Correction pick up the Sentinel-1 bistatic
 * residual from the product metadata and apply the same azimuth offset as Range-Doppler Terrain-Correction
 * and SAR-Simulation ({@code TestS1BistaticResidualTerrainCorrection},
 * {@code TestBistaticRuleSimulationAndGeoRef}). SAR-Simulation predicts the simulated image with this offset
 * and SARSim-Terrain-Correction geocodes with it, so the two must agree for the chain to stay consistent.
 * No DEM is read.
 */
public class TestBistaticGeocoderWiring {

    private static final File SLC = new File(TestData.inputSAR
            + "S1/corner_reflectors/JPL/Rosamond/S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip");

    /** Two-way range time of JPL Rosamond reflector 14 in IW2. */
    private static final double TAU = 6.0055e-3;
    private static final double SLANT_RANGE = TAU * Constants.halfLightSpeed;
    private static final double TAU_MID_IW2 = 5.841399527272036e-03;
    /** rank*PRI - (tau + tau_mid)/2 for IW2 [s]. */
    private static final double RESIDUAL = 8 / 1.451627112193990e+03 - (TAU + TAU_MID_IW2) / 2;

    private static Product slc;
    private static Product iw2Split;
    private static Product iw2Deburst;

    @BeforeClass
    public static void setUp() throws Exception {
        if (!SLC.exists()) {
            return;
        }
        slc = ProductIO.readProduct(SLC);
        final TOPSARSplitOp split = new TOPSARSplitOp();
        split.setSourceProduct(slc);
        split.setParameter("subswath", "IW2");
        split.setParameter("selectedPolarisations", new String[]{"VV"});
        iw2Split = split.getTargetProduct();
        final TOPSARDeburstOp deburst = new TOPSARDeburstOp();
        deburst.setSourceProduct(iw2Split);
        iw2Deburst = deburst.getTargetProduct();
    }

    @AfterClass
    public static void tearDown() {
        if (slc != null) {
            slc.dispose();
        }
    }

    @Test
    @STTM("SNAP-4397")
    public void gslcAppliesTheSentinel1Residual() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final GSLCGeocodingOp op = new GSLCGeocodingOp();
        op.setSourceProduct(iw2Split);
        op.getTargetProduct();

        final S1BistaticCorrection residual = (S1BistaticCorrection) get(op, "bistaticResidual");
        assertNotNull("Sentinel-1 residual must be active", residual);
        assertArrayEquals(new String[]{"IW2"}, residual.getSwathNames());
        assertEquals(-0.2006 * 2.055556299999998e-03, RESIDUAL, 5e-6);
        assertEquals(RESIDUAL, op.bistaticAzimuthOffsetDays(SLANT_RANGE) * Constants.secondsInDay, 1e-9);

        // without the IPF bulk correction the full R/c applies
        set(op, "skipBistaticCorrection", false);
        assertEquals(SLANT_RANGE / Constants.lightSpeed, op.bistaticAzimuthOffsetDays(SLANT_RANGE) * Constants.secondsInDay, 1e-12);
    }

    /** After ETAD resampled its bistatic azimuth layer into the pixels, GSLC must not apply the residual again. */
    @Test
    @STTM("SNAP-4397")
    public void gslcSuppressesTheResidualAfterEtad() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(iw2Split);
        absRoot.setAttributeInt(S1BistaticCorrection.ETAD_AZIMUTH_APPLIED, 1);
        try {
            final GSLCGeocodingOp op = new GSLCGeocodingOp();
            op.setSourceProduct(iw2Split);
            op.getTargetProduct();
            assertNull(get(op, "bistaticResidual"));
            assertEquals(0.0, op.bistaticAzimuthOffsetDays(SLANT_RANGE), 0.0);
        } finally {
            absRoot.removeAttribute(absRoot.getAttribute(S1BistaticCorrection.ETAD_AZIMUTH_APPLIED));
        }
    }

    @Test
    @STTM("SNAP-4397")
    public void sarSimTerrainCorrectionFollowsTheRule() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        // Sentinel-1 with the bulk correction: the residual, as SAR-Simulation applies it
        assertEquals(RESIDUAL, sarSimTCOffsetSeconds("SENTINEL-1A", 1), 1e-9);
        // other missions with the bulk correction: nothing
        assertEquals(0.0, sarSimTCOffsetSeconds("TSX", 1), 0.0);
        // no bulk correction: the full R/c
        assertEquals(SLANT_RANGE / Constants.lightSpeed, sarSimTCOffsetSeconds("SENTINEL-1A", 0), 1e-12);
    }

    /** SARSim-Terrain-Correction's offset at the reflector after its own metadata set-up, for a relabelled product. */
    private static double sarSimTCOffsetSeconds(final String mission, final int flag) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(iw2Deburst);
        final String oldMission = absRoot.getAttributeString(AbstractMetadata.MISSION);
        final int oldFlag = absRoot.getAttributeInt(AbstractMetadata.bistatic_correction_applied);
        absRoot.setAttributeString(AbstractMetadata.MISSION, mission);
        absRoot.setAttributeInt(AbstractMetadata.bistatic_correction_applied, flag);
        try {
            final SARSimTerrainCorrectionOp op = new SARSimTerrainCorrectionOp();
            set(op, "sourceProduct", iw2Deburst);
            final Method getMetadata = SARSimTerrainCorrectionOp.class.getDeclaredMethod("getMetadata");
            getMetadata.setAccessible(true);
            getMetadata.invoke(op);
            return op.bistaticAzimuthOffsetDays(SLANT_RANGE) * Constants.secondsInDay;
        } finally {
            absRoot.setAttributeString(AbstractMetadata.MISSION, oldMission);
            absRoot.setAttributeInt(AbstractMetadata.bistatic_correction_applied, oldFlag);
        }
    }

    private static Field field(final Class<?> c, final String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                final Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                // try the superclass
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object get(final Object o, final String name) throws Exception {
        return field(o.getClass(), name).get(o);
    }

    private static void set(final Object o, final String name, final Object value) throws Exception {
        field(o.getClass(), name).set(o, value);
    }
}
