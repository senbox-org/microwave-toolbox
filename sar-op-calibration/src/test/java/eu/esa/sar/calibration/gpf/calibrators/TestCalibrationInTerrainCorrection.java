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
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import eu.esa.sar.calibration.gpf.support.CalibrationFactory;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import eu.esa.sar.calibration.gpf.support.CalibratorRegistry;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The calibrators as terrain correction with radiometric normalisation calls them. Data-free. */
public class TestCalibrationInTerrainCorrection {

    private static final double SPACING = 10;
    private static final double ELLIPSOID = 40;

    private static MetadataElement element(final MetadataElement parent, final String name) {
        final MetadataElement element = new MetadataElement(name);
        parent.addElement(element);
        return element;
    }

    /** A product whose sigma0 table of each swath is k (1 + column / 100), k = 1, 2, ... per swath. */
    private static Product product(final String mission, final String type, final int offsetX, final String[] swaths,
                                   final String... bands) {
        final Product p = new Product("p", type, 50, 20);
        for (String name : bands) {
            final Band band = p.addBand(name, ProductData.TYPE_FLOAT32);
            band.setUnit(Unit.INTENSITY);
        }
        // the ellipsoid angle of the scene, ELLIPSOID: at a local angle of ELLIPSOID, sigma0 on the projected
        // local angle is sigma0 on the ellipsoid
        p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 50, 20,
                new float[]{(float) ELLIPSOID, (float) ELLIPSOID, (float) ELLIPSOID, (float) ELLIPSOID}));
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, mission);
        abs.setAttributeString(AbstractMetadata.PRODUCT_TYPE, type);
        abs.setAttributeString(AbstractMetadata.ACQUISITION_MODE, "IW");
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        abs.setAttributeString(AbstractMetadata.ProcessingSystemIdentifier, "Sentinel-1 IPF 003.10");
        abs.setAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        abs.setAttributeInt(AbstractMetadata.subset_offset_x, offsetX);
        abs.setAttributeDouble(AbstractMetadata.range_spacing, SPACING);
        abs.setAttributeDouble(AbstractMetadata.azimuth_spacing, SPACING);

        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        final MetadataElement calibration = element(orig, "calibration"), annotation = element(orig, "annotation");
        int k = 1;
        for (String swath : swaths) {
            final MetadataElement productElem = element(element(annotation,
                    "s1a-" + swath.toLowerCase() + "-x-vv"), "product");
            final MetadataElement info = element(element(productElem, "imageAnnotation"), "imageInformation");
            if (type.equals("SLC")) { // bursts: a TOPS SLC before deburst
                element(element(productElem, "swathTiming"), "burstList").setAttributeString("count", "9");
            }
            info.setAttributeInt("numberOfLines", 1001);
            info.setAttributeDouble("rangePixelSpacing", SPACING);
            info.setAttributeDouble("azimuthPixelSpacing", SPACING);
            final MetadataElement cal = element(element(calibration, "cal-" + swath), "calibration");
            final MetadataElement header = element(cal, "adsHeader");
            header.setAttributeString("polarisation", "VV");
            header.setAttributeString("swath", swath);
            header.setAttributeString("startTime", "2024-01-01T00:00:00.000000");
            header.setAttributeString("stopTime", "2024-01-01T00:00:10.000000");
            final MetadataElement list = element(cal, "calibrationVectorList");
            list.setAttributeInt("count", 2);
            for (int i = 0; i < 2; i++) {
                final MetadataElement vector = element(list, "calibrationVector" + i);
                vector.setAttributeString("azimuthTime", "2024-01-01T00:00:" + i + "0.000000");
                vector.setAttributeString("line", String.valueOf(1000 * i));
                final MetadataElement pixel = element(vector, "pixel");
                pixel.setAttributeString("pixel", "0 100 300");
                pixel.setAttributeString("count", "3");
                element(vector, "sigmaNought").setAttributeString("sigmaNought", k + " " + 2 * k + " " + 4 * k);
            }
            k++;
        }
        return p;
    }

    private static <C extends BaseCalibrator & Calibrator> double sigma0(final C calibrator, final Product source,
                                                                         final String band, final double x) {
        calibrator.setUserSelections(source, new String[]{"VV"}, true, false, false, false);
        calibrator.initialize(null, source, source, true, false);
        return calibrator.applyCalibration(100, x, 5, 0, 0, 0, ELLIPSOID, band, "VV", Unit.UnitType.INTENSITY, new int[1]);
    }

    @Test
    @STTM("SNAP-4412")
    public void theTablesOfASubsetStartAtItsOffset() {
        final String[] iw = {"IW"};
        assertEquals(25, sigma0(new Sentinel1Calibrator(), product("SENTINEL-1A", "GRD", 0, iw, "Sigma0_VV"),
                "Sigma0_VV", 100), 1e-6);
        assertEquals("column 150", 100 / 6.25, sigma0(new Sentinel1Calibrator(),
                product("SENTINEL-1A", "GRD", 140, iw, "Sigma0_VV"), "Sigma0_VV", 10), 1e-6);
        assertEquals("column 150", 100 / 6.25, sigma0(new SpacetyCalibrator(),
                product("Spacety", "SLC", 140, iw, "Sigma0_VV"), "Sigma0_VV", 10), 1e-6);
    }

    /**
     * Terrain correction asks for sigma0 on the projected local angle, sigma0 sin(local) / sin(ellipsoid): sigma0 on
     * the ellipsoid was returned whatever the local angle (review 2026-12-29).
     */
    @Test
    @STTM("SNAP-4412")
    public void theSigma0IsOnTheProjectedLocalAngle() {
        for (BaseCalibrator c : new BaseCalibrator[]{new Sentinel1Calibrator(), new SpacetyCalibrator()}) {
            final Product p = product(c instanceof SpacetyCalibrator ? "Spacety" : "SENTINEL-1A",
                    c instanceof SpacetyCalibrator ? "SLC" : "GRD", 0, new String[]{"IW"}, "Sigma0_VV");
            c.setUserSelections(p, new String[]{"VV"}, true, false, false, false);
            final Calibrator calibrator = (Calibrator) c;
            calibrator.initialize(null, p, p, true, false);
            final double local = 25;
            final double expected = 25 * Math.sin(Math.toRadians(local)) / Math.sin(Math.toRadians(ELLIPSOID));
            assertEquals(c.getClass().getSimpleName(), expected, calibrator.applyCalibration(100, 100, 5, 0, 0, 0,
                    local, "Sigma0_VV", "VV", Unit.UnitType.INTENSITY, new int[1]), 1e-6);
        }
    }

    /** The metadata describes three swaths after a cut that left IW1 out. */
    @Test
    @STTM("SNAP-4412")
    public void everySwathTakesItsOwnTableAndOffset() {
        final String[] swaths = {"IW1", "IW2", "IW3"};
        final Product alone = product("SENTINEL-1A", "GRD", 100, swaths, "Sigma0_IW2_VV");
        assertEquals(100 / 16.0, sigma0(new Sentinel1Calibrator(), alone, "Sigma0_IW2_VV", 0), 1e-6);

        final Product two = product("SENTINEL-1A", "GRD", 100, swaths, "Sigma0_IW2_VV", "Sigma0_IW3_VV");
        final MetadataElement iw3 = element(AbstractMetadata.getAbstractedMetadata(two), "Band_IW3_VV");
        iw3.setAttributeInt("swath_offset_x", -100);
        iw3.setAttributeInt("swath_offset_y", 0);
        assertEquals(100 / 16.0, sigma0(new Sentinel1Calibrator(), two, "Sigma0_IW2_VV", 0), 1e-6);
        assertEquals(100 / 9.0, sigma0(new Sentinel1Calibrator(), two, "Sigma0_IW3_VV", 0), 1e-6);
    }

    @Test
    @STTM("SNAP-4412")
    public void aMultilookedOrSubsampledSentinel1ProductIsRefused() {
        final Product multilooked = product("SENTINEL-1A", "GRD", 0, new String[]{"IW"}, "Sigma0_VV");
        AbstractMetadata.getAbstractedMetadata(multilooked).setAttributeDouble(AbstractMetadata.range_spacing, 4 * SPACING);
        final Product subsampled = product("SENTINEL-1A", "GRD", 0, new String[]{"IW"}, "Sigma0_VV");
        element(element(subsampled.getMetadataRoot(), Product.HISTORY_ROOT_NAME), "SubsetInfo")
                .setAttributeInt("SubSampling.x", 2);
        for (Product p : new Product[]{multilooked, subsampled}) {
            try {
                sigma0(new Sentinel1Calibrator(), p, "Sigma0_VV", 10);
                fail("the table's columns are not the product's");
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("Calibration must be applied before"));
            }
        }
    }

    /** Terrain correction passes i^2 + q^2 of an SLC, a power: it was divided by the table's value, not its square. */
    @Test
    @STTM("SNAP-4412")
    public void anIqPairIsCalibratedAsItsIntensity() {
        for (BaseCalibrator c : new BaseCalibrator[]{new Sentinel1Calibrator(), new SpacetyCalibrator()}) {
            final Product p = product(c instanceof SpacetyCalibrator ? "Spacety" : "SENTINEL-1A", "SLC", 0,
                    new String[]{"IW"}, "Sigma0_VV");
            c.setUserSelections(p, new String[]{"VV"}, true, false, false, false);
            final Calibrator calibrator = (Calibrator) c;
            calibrator.initialize(null, p, p, true, false);
            for (Unit.UnitType unit : new Unit.UnitType[]{Unit.UnitType.INTENSITY, Unit.UnitType.REAL, Unit.UnitType.IMAGINARY}) {
                assertEquals(unit.toString(), 25, calibrator.applyCalibration(100, 100, 5, 0, 0, 0, 40, "Sigma0_VV", "VV",
                        unit, new int[1]), 1e-6);
            }
        }
    }

    /** A swath's annotation puts pixel p, line l at latitude 50 - l / 1000, longitude 10 + p / 1000. */
    private static void addGeolocation(final Product p, final int trueX, final int trueY) {
        final MetadataElement annotation = AbstractMetadata.getOriginalProductMetadata(p).getElement("annotation")
                .getElementAt(0).getElement("product");
        final MetadataElement header = element(annotation, "adsHeader");
        header.setAttributeString("swath", "IW2");
        header.setAttributeString("polarisation", "VV");
        final MetadataElement list = element(element(annotation, "geolocationGrid"), "geolocationGridPointList");
        for (int l = 0; l <= 1000; l += 100) {
            for (int x = 0; x <= 300; x += 100) {
                final MetadataElement point = element(list, "geolocationGridPoint" + l + '_' + x);
                point.setAttributeString("line", String.valueOf(l));
                point.setAttributeString("pixel", String.valueOf(x));
                point.setAttributeString("latitude", String.valueOf(50 - l / 1000.0));
                point.setAttributeString("longitude", String.valueOf(10 + x / 1000.0));
            }
        }
        final float n = (float) (50 - trueY / 1000.0), w = (float) (10 + trueX / 1000.0);
        final TiePointGrid lat = new TiePointGrid("IW2_latitude", 2, 2, 0.5, 0.5, 100, 100, new float[]{n, n, n - 0.1f, n - 0.1f});
        final TiePointGrid lon = new TiePointGrid("IW2_longitude", 2, 2, 0.5, 0.5, 100, 100, new float[]{w, w + 0.1f, w, w + 0.1f});
        p.addTiePointGrid(lat);
        p.addTiePointGrid(lon);
        p.getBandAt(0).setGeoCoding(new org.esa.snap.core.datamodel.TiePointGeoCoding(lat, lon));
    }

    /** Subset by geographic region or reference band moves an SLC's pixels but not the recorded offset. */
    @Test
    @STTM("SNAP-4412")
    public void aSubsetWithoutItsOffsetIsRefused() {
        final int[][] cases = {{140, 0, 0}, {140, 140, 0}, {0, 0, 0}, {140, 0, 1}}; // true and recorded column, has region
        for (int[] c : cases) {
            final Product p = product("SENTINEL-1A", "SLC", c[1], new String[]{"IW2"}, "Sigma0_IW2_VV");
            addGeolocation(p, c[0], 0);
            final MetadataElement info = element(element(p.getMetadataRoot(), Product.HISTORY_ROOT_NAME), "SubsetInfo");
            if (c[2] == 1) {
                info.setAttributeInt("SubRegion.x", 0); // nothing to doubt
            }
            boolean refused = false;
            try {
                sigma0(new Sentinel1Calibrator(), p, "Sigma0_IW2_VV", 10);
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("geographic region"));
                refused = true;
            }
            assertEquals(java.util.Arrays.toString(c), c == cases[0], refused);
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void normalisationOfComplexOutputIsRefused() {
        final Band i = new Band("i_VV", ProductData.TYPE_FLOAT32, 4, 4), intensity = new Band("I", ProductData.TYPE_FLOAT32, 4, 4);
        i.setUnit(Unit.REAL);
        intensity.setUnit(Unit.INTENSITY);
        CalibrationFactory.checkNormalisationOutput(false, i);
        CalibrationFactory.checkNormalisationOutput(true, intensity);
        try {
            CalibrationFactory.checkNormalisationOutput(true, intensity, i);
            fail("i and q were taken for a power each");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("complex output"));
        }
    }

    /** All other calibrators took a calibrated product for an uncalibrated one: -56 dB for Sentinel-1. */
    @Test
    @STTM("SNAP-4412")
    public void normalisationRefusesACalibratedProductUnlessTheCalibratorTakesIt() {
        final Product p = product("X", "GRD", 0, new String[0], "Sigma0_VV");
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        final Set<String> accepted = new TreeSet<>();
        for (Calibrator calibrator : CalibratorRegistry.getInstance().getAllCalibrators()) {
            abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 0);
            CalibrationFactory.checkNormalisationInput(calibrator, p);
            abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
            try {
                CalibrationFactory.checkNormalisationInput(calibrator, p);
                accepted.add(calibrator.getClass().getSimpleName());
            } catch (OperatorException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("calibrated already"));
            }
        }
        accepted.remove("RCMCalibrator"); // on the class path in some builds
        assertEquals(new TreeSet<>(List.of("BiomassCalibrator", "CosmoSkymedCalibrator", "IceyeCalibrator",
                "SaocomCalibrator")), accepted);
    }

    /** A calibrated Beta0 or Gamma0 band is converted to sigma0 first, from its own name. */
    @Test
    @STTM("SNAP-4412")
    public void aCalibratedSaocomBandIsTakenForItsOwnQuantity() {
        final Product p = product("SAOCOM", "SLC", 0, new String[0], "Sigma0_VV", "Beta0_VV", "Gamma0_VV");
        AbstractMetadata.getAbstractedMetadata(p).setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        p.removeTiePointGrid(p.getTiePointGrid("incident_angle"));
        p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 50, 20, new float[]{30, 30, 30, 30}));
        final SaocomCalibrator c = new SaocomCalibrator();
        c.setIncidenceAngleForSigma0("Use projected local incidence angle from DEM");
        c.initialize(null, p, p, true, false);
        final double[] v = new double[3];
        final String[] names = {"Sigma0_VV", "Beta0_VV", "Gamma0_VV"};
        final double sigma0 = 0.2, theta = Math.toRadians(30);
        final double[] stored = {sigma0, sigma0 / Math.sin(theta), sigma0 / Math.cos(theta)};
        for (int i = 0; i < 3; i++) {
            final double retro = c.applyRetroCalibration(5, 5, stored[i], "VV", Unit.UnitType.INTENSITY, new int[1]);
            v[i] = c.applyCalibration(retro, 5, 5, 0, 0, 0, 40, "Sigma0_VV", "VV", Unit.UnitType.INTENSITY,
                    new int[1], names[i]);
        }
        assertEquals("Sigma0", sigma0 * Math.sin(Math.toRadians(40)) / Math.sin(theta), v[0], 1e-6);
        assertEquals("Beta0", v[0], v[1], 1e-6);
        assertEquals("Gamma0", v[0], v[2], 1e-6);
    }

    /** The calibrated source band copied beside the normalised one is a Sigma0 band too, on another angle. */
    @Test
    @STTM("SNAP-4412")
    public void onlyTheNormalisedBandsAreConverted() {
        final Product p = new Product("p", "t", 4, 4);
        for (String name : new String[]{"Sigma0_VV", "Sigma0_VV2", "projectedLocalIncidenceAngle",
                "localIncidenceAngle", "incidenceAngleFromEllipsoid"}) {
            p.addBand(name, ProductData.TYPE_FLOAT32);
        }
        final List<String> normalised = List.of("Sigma0_VV");
        final String selection = eu.esa.sar.commons.SARGeocoding.USE_INCIDENCE_ANGLE_FROM_ELLIPSOID;
        CalibrationFactory.createSigmaNoughtVirtualBand(p, selection, normalised);
        CalibrationFactory.createGammaNoughtVirtualBand(p, selection, normalised);
        CalibrationFactory.createBetaNoughtVirtualBand(p, normalised);
        assertEquals(5 + 3, p.getNumBands());
        for (Band band : p.getBands()) {
            assertTrue(band.getName(), !(band instanceof VirtualBand)
                    || !((VirtualBand) band).getExpression().contains("Sigma0_VV2"));
        }
    }

    private static void assertInitializeRefused(final Product p, final String text) {
        final Sentinel1Calibrator c = new Sentinel1Calibrator();
        c.setUserSelections(p, new String[]{"VV"}, true, false, false, false);
        try {
            c.initialize(null, p, p, true, false);
            fail("expected a refusal: " + text);
        } catch (OperatorException e) {
            Throwable t = e;
            boolean found = false;
            while (t != null && !found) {
                found = t.getMessage() != null && t.getMessage().contains(text);
                t = t.getCause();
            }
            assertTrue(e.getMessage(), found);
        }
    }

    /** A deburst of several swaths names its bands i_VV: the band-name test of TOPS let it through. */
    @Test
    public void aMergedDeburstOfAnIwSlcIsRefused() {
        final Product p = product("SENTINEL-1A", "SLC", 0, new String[]{"IW1"}, "i_VV", "q_VV");
        p.getBand("i_VV").setUnit(Unit.REAL);
        p.getBand("q_VV").setUnit(Unit.IMAGINARY);
        AbstractMetadata.getAbstractedMetadata(p).setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        final MetadataElement annotation = AbstractMetadata.getOriginalProductMetadata(p).getElement("annotation");
        for (MetadataElement a : annotation.getElements()) { // debursted: no bursts left
            a.getElement("product").getElement("swathTiming").getElement("burstList").setAttributeString("count", "0");
        }
        assertInitializeRefused(p, "before deburst");
    }

    /** The i/q branch does not undo a calibration: the LUT^2 was divided out a second time. */
    @Test
    public void aCalibratedComplexProductIsRefused() {
        final Product p = product("SENTINEL-1A", "SLC", 0, new String[]{"IW1"}, "i_IW1_VV", "q_IW1_VV");
        p.getBand("i_IW1_VV").setUnit(Unit.REAL);
        p.getBand("q_IW1_VV").setUnit(Unit.IMAGINARY);
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        assertInitializeRefused(p, "calibrated already");
    }
}
