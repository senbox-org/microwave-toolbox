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
import eu.esa.sar.calibration.gpf.support.CalibrationFactory;
import eu.esa.sar.commons.SARGeocoding;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** The bands that terrain correction with radiometric normalisation creates. Data-free. */
public class TestTerrainCorrectionNormalisedBands {

    private static void set(final Operator op, final String name, final Object value) throws Exception {
        final Field field = op.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(op, value);
    }

    private static Object get(final Operator op, final String name) throws Exception {
        final Field field = op.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(op);
    }

    private static void call(final Operator op, final String name) throws Exception {
        final Method method = op.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(op);
    }

    /** Two source bands of one polarisation both ask for Sigma0_VV: the second is numbered, and must be found so. */
    private static void assertEveryBandHasItsSource(final Operator op, final String map, final String... names) throws Exception {
        final Product source = new Product("source", "GRD", 10, 10);
        AbstractMetadata.addAbstractedMetadataHeader(source.getMetadataRoot());
        for (String name : names) {
            source.addBand(name, ProductData.TYPE_FLOAT32).setUnit(name.startsWith("Amplitude") ? Unit.AMPLITUDE : Unit.INTENSITY);
        }
        final Product target = new Product("target", "GRD", 10, 10);
        set(op, "sourceProduct", source);
        set(op, "targetProduct", target);
        if (op instanceof RangeDopplerGeocodingOp) {
            set(op, "absRoot", AbstractMetadata.getAbstractedMetadata(source));
        }
        set(op, "imgResampling", Resampling.NEAREST_NEIGHBOUR);
        set(op, "targetImageWidth", 10);
        set(op, "targetImageHeight", 10);
        set(op, "saveSigmaNought", true);
        set(op, "saveSelectedSourceBand", false);
        set(op, "saveProjectedLocalIncidenceAngle", true);
        set(op, "saveIncidenceAngleFromEllipsoid", true);
        call(op, "addSelectedBands");
        assertNotNull(target.getBand("Sigma0_VV"));
        assertNotNull(target.getBand("Sigma0_VV2"));
        for (Band band : target.getBands()) {
            if (!(band instanceof VirtualBand) && band.getName().startsWith("Sigma0")) {
                assertNotNull(band.getName(), ((Map<?, ?>) get(op, map)).get(band.getName()));
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void bandsOfOnePolarisationAreFoundAgain() throws Exception {
        assertEveryBandHasItsSource(new RangeDopplerGeocodingOp(), "targetBandNameToSourceBand", "Beta0_VV", "Gamma0_VV");
        assertEveryBandHasItsSource(new SARSimTerrainCorrectionOp(), "targetBandNameToSourceBandName",
                "Simulated", "Amplitude_VV", "Intensity_VV");
    }

    /** With the source bands saved beside the normalised ones, only the latter become Gamma0 and Beta0. */
    @Test
    @STTM("SNAP-4412")
    public void aSavedSourceBandIsNotConverted() throws Exception {
        for (Operator op : new Operator[]{new RangeDopplerGeocodingOp(), new SARSimTerrainCorrectionOp()}) {
            final Product source = new Product("source", "GRD", 10, 10);
            AbstractMetadata.addAbstractedMetadataHeader(source.getMetadataRoot());
            if (op instanceof SARSimTerrainCorrectionOp) {
                source.addBand("Simulated", ProductData.TYPE_FLOAT32).setUnit(Unit.INTENSITY);
            } else {
                set(op, "absRoot", AbstractMetadata.getAbstractedMetadata(source));
            }
            source.addBand("Sigma0_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.INTENSITY);
            final Product target = new Product("target", "GRD", 10, 10);
            set(op, "sourceProduct", source);
            set(op, "targetProduct", target);
            set(op, "imgResampling", Resampling.NEAREST_NEIGHBOUR);
            set(op, "targetImageWidth", 10);
            set(op, "targetImageHeight", 10);
            set(op, "saveSigmaNought", true);
            set(op, "saveBetaNought", true);
            set(op, "saveGammaNought", true);
            set(op, "saveSelectedSourceBand", true);
            set(op, "saveProjectedLocalIncidenceAngle", true);
            set(op, "saveIncidenceAngleFromEllipsoid", true);
            set(op, "incidenceAngleForSigma0", SARGeocoding.USE_PROJECTED_INCIDENCE_ANGLE_FROM_DEM);
            set(op, "incidenceAngleForGamma0", SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID);
            call(op, "addSelectedBands");
            assertNotNull("normalised", target.getBand("Sigma0_VV"));
            assertNotNull("the source band", target.getBand("Sigma0_VV2"));
            int virtual = 0;
            for (Band band : target.getBands()) {
                virtual += band instanceof VirtualBand ? 1 : 0;
            }
            assertEquals(op + ": Gamma0 and Beta0 of the normalised band", 2, virtual);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void virtualBandsOfOnePolarisationHaveNamesOfTheirOwn() {
        final Product product = new Product("p", "t", 4, 4);
        for (String name : new String[]{"Sigma0_VV", "Sigma0_VV2", "projectedLocalIncidenceAngle",
                "localIncidenceAngle", "incidenceAngleFromEllipsoid"}) {
            product.addBand(name, ProductData.TYPE_FLOAT32);
        }
        CalibrationFactory.createSigmaNoughtVirtualBand(product, SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID);
        CalibrationFactory.createGammaNoughtVirtualBand(product, SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID);
        CalibrationFactory.createBetaNoughtVirtualBand(product);
        assertEquals(5 + 6, product.getNumBands());
        assertTrue(((VirtualBand) product.getBand("Gamma0_VV_use_inci_angle_from_ellipsoid2")).getExpression()
                .startsWith("Sigma0_VV2=="));
    }

    /** The virtual band of either selection reads the projected angle, so both operators must save it. */
    @Test
    @STTM("SNAP-4412")
    public void theProjectedAngleIsSavedForTheOtherSelections() throws Exception {
        for (String selection : new String[]{SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID,
                SARGeocoding.USE_LOCAL_INCIDENCE_ANGLE_FROM_DEM}) {
            final SARSimTerrainCorrectionOp op = new SARSimTerrainCorrectionOp();
            set(op, "sourceProduct", new Product("p", "t", 4, 4));
            set(op, "saveSelectedSourceBand", false);
            set(op, "applyRadiometricNormalization", true);
            set(op, "saveSigmaNought", true);
            set(op, "incidenceAngleForSigma0", selection);
            call(op, "checkUserInput");
            assertTrue(selection, (Boolean) get(op, "saveProjectedLocalIncidenceAngle"));
        }
    }
}
