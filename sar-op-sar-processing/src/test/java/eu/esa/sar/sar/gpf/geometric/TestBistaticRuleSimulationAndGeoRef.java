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
import eu.esa.sar.commons.OrbitStateVectors;
import eu.esa.sar.commons.S1BistaticCorrection;
import eu.esa.sar.commons.test.TestData;
import eu.esa.sar.insar.gpf.support.SARPosition;
import eu.esa.sar.sentinel1.gpf.TOPSARDeburstOp;
import eu.esa.sar.sentinel1.gpf.TOPSARSplitOp;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * SAR-Simulation and Update-Geo-Reference place a target in azimuth by the Terrain-Correction rule
 * (SNAP-4397):
 * <ul>
 *   <li>{@code bistatic_correction_applied == 0}: full bistatic term R/c;</li>
 *   <li>flag 1, Sentinel-1: the residual rank*PRI - (tau + tau_mid)/2;</li>
 *   <li>flag 1, other missions: no term (both operators formerly added R/c here, double-correcting).</li>
 * </ul>
 * Uses the Rosamond IW2 sub-swath and JPL reflector 14 (tau = 6.0055 ms: residual -0.2006 lines). The
 * "other mission" case relabels the same product, so it is the pure zero-Doppler geometry the other two are
 * measured against.
 */
public class TestBistaticRuleSimulationAndGeoRef {

    private static final File SLC = new File(TestData.inputSAR
            + "S1/corner_reflectors/JPL/Rosamond/S1A_IW_SLC__1SDV_20250415T135221_20250415T135248_058768_0747CA_07E0.SAFE.zip");

    private static final double LAT = 34.80544025;
    private static final double LON = -118.07892281;
    private static final double ALT = 661.1556;
    private static final double LINE_TIME = 2.055556299999998e-03;
    private static final double TAU_MID_IW2 = 5.841399527272036e-03;

    private static Product slc;
    private static Product iw2;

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
        final TOPSARDeburstOp deburst = new TOPSARDeburstOp();
        deburst.setSourceProduct(split.getTargetProduct());
        iw2 = deburst.getTargetProduct();
    }

    @AfterClass
    public static void tearDown() {
        if (slc != null) {
            slc.dispose();
        }
    }

    // ---- Update-Geo-Reference --------------------------------------------------------------------

    @Test
    @STTM("SNAP-4397")
    public void updateGeoRefFollowsTheTerrainCorrectionRule() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final double[] s1 = geoRefPosition("SENTINEL-1A", 1);
        final double[] other = geoRefPosition("TSX", 1);
        final double[] noBulk = geoRefPosition("SENTINEL-1A", 0);
        assertRule(s1, other, noBulk);
    }

    // ---- SAR-Simulation ----------------------------------------------------------------------------

    @Test
    @STTM("SNAP-4397")
    public void sarSimulationFollowsTheTerrainCorrectionRule() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final double[] s1 = simulationPosition("SENTINEL-1A", 1);
        final double[] other = simulationPosition("TSX", 1);
        final double[] noBulk = simulationPosition("SENTINEL-1A", 0);
        assertRule(s1, other, noBulk);
    }

    /** SARPosition without setBistaticCorrection keeps the pure zero-Doppler geometry (DEM-assisted coregistration). */
    @Test
    @STTM("SNAP-4397")
    public void sarPositionDefaultIsUnchanged() throws Exception {
        assumeTrue(SLC + " not found", SLC.exists());
        final SARSimulationOp op = prepare(new SARSimulationOp(), "SENTINEL-1A", 1);
        final double[] def = sarPosition(op, false);
        final double[] tsx = simulationPosition("TSX", 1);
        assertEquals(tsx[0], def[0], 1e-9);
        assertEquals(tsx[1], def[1], 1e-9);
    }

    private static void assertRule(final double[] s1, final double[] other, final double[] noBulk) {
        // other mission, flag 1: no term at all; the reflector is at the zero-Doppler position
        final double tau = 2 * other[2] / Constants.lightSpeed;
        assertEquals("reflector in IW2 near 6.0055 ms", 6.0055e-3, tau, 2e-6);
        // Sentinel-1: residual 8/PRF - (tau + tau_mid)/2 = -0.2006 lines
        final double residualLines = (8 / 1.451627112193990e+03 - (tau + TAU_MID_IW2) / 2) / LINE_TIME;
        assertEquals(-0.2006, residualLines, 0.002);
        assertEquals("S1 residual [lines]", residualLines, s1[0] - other[0], 1e-4);
        // flag 0: full bistatic term R/c
        final double fullLines = other[2] / Constants.lightSpeed / LINE_TIME;
        assertEquals("full R/c [lines]", fullLines, noBulk[0] - other[0], 1e-4);
        assertTrue(fullLines > 1.2);
        assertEquals("range barely moves", 0.0, s1[1] - other[1], 0.01);
    }

    private static double[] geoRefPosition(final String mission, final int flag) throws Exception {
        final UpdateGeoRefOp op = prepare(new UpdateGeoRefOp(), mission, flag);
        final Class<?> pdClass = Class.forName(UpdateGeoRefOp.class.getName() + "$PositionData");
        final Constructor<?> ctor = pdClass.getDeclaredConstructor();
        ctor.setAccessible(true);
        final Object data = ctor.newInstance();
        final Method m = UpdateGeoRefOp.class.getDeclaredMethod("getPosition", double.class, double.class,
                double.class, int.class, int.class, int.class, int.class, pdClass);
        m.setAccessible(true);
        final Object ok = m.invoke(op, LAT, LON, ALT, 0, 0, iw2.getSceneRasterWidth(), iw2.getSceneRasterHeight(), data);
        assertEquals(Boolean.TRUE, ok);
        return new double[]{getD(pdClass, data, "azimuthIndex"), getD(pdClass, data, "rangeIndex"),
                getD(pdClass, data, "slantRange")};
    }

    private static double[] simulationPosition(final String mission, final int flag) throws Exception {
        return sarPosition(prepare(new SARSimulationOp(), mission, flag), true);
    }

    /** The per-pixel SARPosition exactly as SARSimulationOp.computeTileStack builds it. */
    private static double[] sarPosition(final SARSimulationOp op, final boolean withBistatic) throws Exception {
        final SARPosition p = new SARPosition(
                getD(op, "firstLineUTC"), getD(op, "lastLineUTC"), getD(op, "lineTimeInterval"),
                getD(op, "wavelength"), getD(op, "rangeSpacing"), iw2.getSceneRasterWidth(),
                (Boolean) get(op, "srgrFlag"), getD(op, "nearEdgeSlantRange"), (Boolean) get(op, "nearRangeOnLeft"),
                (OrbitStateVectors) get(op, "orbit"), (AbstractMetadata.SRGRCoefficientList[]) get(op, "srgrConvParams"));
        if (withBistatic) {
            p.setBistaticCorrection((Boolean) get(op, "bulkBistaticApplied"),
                    (S1BistaticCorrection) get(op, "bistaticResidual"));
        }
        final SARPosition.PositionData data = new SARPosition.PositionData();
        GeoUtils.geo2xyzWGS84(LAT, LON, ALT, data.earthPoint);
        assertTrue(p.getPosition(data));
        return new double[]{data.azimuthIndex, data.rangeIndex, data.slantRange};
    }

    /** Run the operator's own metadata/orbit set-up on a relabelled copy of the IW2 product (no DEM needed). */
    private static <T extends Operator> T prepare(final T op, final String mission, final int flag) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(iw2).createDeepClone();
        absRoot.setAttributeString(AbstractMetadata.MISSION, mission);
        absRoot.setAttributeInt(AbstractMetadata.bistatic_correction_applied, flag);
        set(op, "sourceProduct", iw2);
        set(op, "absRoot", absRoot);
        call(op, "getSourceImageDimension");
        call(op, "getMetadata");
        call(op, "computeSensorPositionsAndVelocities");
        final Object residual = get(op, "bistaticResidual");
        if ("SENTINEL-1A".equals(mission) && flag == 1) {
            assertNotNull(residual);
        } else {
            assertNull(residual);
        }
        return op;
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

    private static void set(final Object o, final String name, final Object v) throws Exception {
        field(o.getClass(), name).set(o, v);
    }

    private static Object get(final Object o, final String name) throws Exception {
        return field(o.getClass(), name).get(o);
    }

    private static double getD(final Object o, final String name) throws Exception {
        return ((Number) get(o, name)).doubleValue();
    }

    private static double getD(final Class<?> c, final Object o, final String name) throws Exception {
        return field(c, name).getDouble(o);
    }

    private static void call(final Object o, final String name) throws Exception {
        final Method m = o.getClass().getDeclaredMethod(name);
        m.setAccessible(true);
        m.invoke(o);
    }
}
