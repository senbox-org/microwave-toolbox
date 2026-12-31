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

import eu.esa.sar.calibration.gpf.CalibrationOp;
import eu.esa.sar.calibration.gpf.support.Calibrator;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The calibrations that went on with a missing or misread constant, or took a calibrated band for another
 * quantity (review 2026-12-29). Data-free: one intensity band of DN^2 = 100.
 */
public class TestCalibrationGuards {

    private static final double THETA = 30, DN2 = 100;

    private static MetadataElement element(final MetadataElement parent, final String... names) {
        MetadataElement result = parent;
        for (String name : names) {
            if (result.getElement(name) == null) {
                result.addElement(new MetadataElement(name));
            }
            result = result.getElement(name);
        }
        return result;
    }

    private static Product product(final String mission, final String band) {
        final Product p = new Product("p", mission.equals("NISAR") ? "RSLC" : "GRD", 10, 10);
        final Band b = p.addBand(band, ProductData.TYPE_FLOAT32);
        b.setUnit(Unit.INTENSITY);
        final float[] values = new float[100];
        Arrays.fill(values, (float) DN2);
        b.setRasterData(ProductData.createInstance(values));
        final float[] angle = new float[4];
        Arrays.fill(angle, (float) THETA);
        p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 10, 10, angle));
        final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        abs.setAttributeString(AbstractMetadata.MISSION, mission);
        abs.setAttributeDouble(AbstractMetadata.radar_frequency, 5405);
        abs.setAttributeString(AbstractMetadata.PRODUCT_TYPE, p.getProductType());
        abs.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        abs.setAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        abs.setAttributeInt(AbstractMetadata.abs_calibration_flag, 0);
        abs.setAttributeDouble(AbstractMetadata.incidence_near, THETA);
        abs.setAttributeDouble(AbstractMetadata.incidence_far, THETA);
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        return p;
    }

    private static MetadataElement abs(final Product p) {
        return AbstractMetadata.getAbstractedMetadata(p);
    }

    private static double sigma0(final Product source) throws Exception {
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setSourceProduct(source);
        final float[] v = new float[1];
        op.getTargetProduct().getBand("Sigma0_VV").readPixels(5, 5, 1, 1, v);
        return v[0];
    }

    private static void assertRefused(final Product source, final String text) throws Exception {
        try {
            sigma0(source);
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

    /** The CEOS reader gives the factor in dB: about -80 made every sigma0 negative. */
    @Test
    public void strixFactorInDbIsConverted() throws Exception {
        final Product p = product("STRIX-1", "Intensity_VV");
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, -30);
        abs(p).getAttribute(AbstractMetadata.calibration_factor).setUnit("dB");
        assertEquals(DN2 * 1e-3, sigma0(p), 1e-6);
    }

    /** The GRD reader sets no factor: the header default, 99999, was taken for one. */
    @Test
    public void strixWithoutFactorIsRefused() throws Exception {
        final Product p = product("STRIX-1", "Intensity_VV");
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, AbstractMetadata.NO_METADATA);
        assertRefused(p, "no calibration factor");
    }

    @Test
    public void iceyeWithoutFactorIsRefused() throws Exception {
        final Product p = product("ICEYE", "Intensity_VV");
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, AbstractMetadata.NO_METADATA);
        assertRefused(p, "no calibration factor");
    }

    /** K = 1 was used without a word. */
    @Test
    public void nisarWithoutConstantIsRefused() throws Exception {
        assertRefused(product("NISAR", "Intensity_VV"), "no radiometric calibration constant");
    }

    /** RSLC pixels are beta0 (the reader gives K = 1 per polarisation): sigma0 = beta0 sin(theta). */
    @Test
    public void nisarRslcPixelsAreBeta0() throws Exception {
        final double sin = Math.sin(Math.toRadians(THETA)), tan = Math.tan(Math.toRadians(THETA));
        final Product source = product("NISAR", "Intensity_VV");
        final MetadataElement meta = AbstractMetadata.addBandAbstractedMetadata(abs(source), "Band_VV");
        meta.setAttributeString(AbstractMetadata.polarization, "VV");
        meta.setAttributeDouble(AbstractMetadata.calibration_factor, 1.0);

        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setParameter("outputBetaBand", true);
        op.setParameter("outputGammaBand", true);
        op.setSourceProduct(source);
        final Product target = op.getTargetProduct();
        final float[] v = new float[1];
        target.getBand("Sigma0_VV").readPixels(5, 5, 1, 1, v);
        assertEquals("sigma0", DN2 * sin, v[0], 1e-4);
        target.getBand("Beta0_VV").readPixels(5, 5, 1, 1, v);
        assertEquals("beta0", DN2, v[0], 1e-4);
        target.getBand("Gamma0_VV").readPixels(5, 5, 1, 1, v);
        assertEquals("gamma0", DN2 * tan, v[0], 1e-4);
    }

    /** The scales are for DN: a calibrated band was scaled again. */
    @Test
    public void umbraCalibratedInputIsRefused() throws Exception {
        final Product p = product("Umbra", "Sigma0_VV");
        p.addTiePointGrid(new TiePointGrid("sigma0_scale", 2, 2, 0, 0, 10, 10, new float[]{1, 1, 1, 1}));
        p.addTiePointGrid(new TiePointGrid("beta0_scale", 2, 2, 0, 0, 10, 10, new float[]{1, 1, 1, 1}));
        p.addTiePointGrid(new TiePointGrid("gamma0_scale", 2, 2, 0, 0, 10, 10, new float[]{1, 1, 1, 1}));
        assertRefused(p, "calibrated already");
    }

    /** A Gamma0 band of a calibrated product was taken for the product's sigma_nought. */
    @Test
    public void capellaCalibratedGammaIsConvertedFromGamma() throws Exception {
        final Product p = product("Capella", "Gamma0_VV");
        abs(p).setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        element(AbstractMetadata.getOriginalProductMetadata(p), "ProductMetadata", "collect", "image")
                .setAttributeString("radiometry", "sigma_nought");
        assertEquals(DN2 * Math.cos(Math.toRadians(THETA)), sigma0(p), 1e-4);
    }

    /** A scalar constant gave a LUT of one value, and index 1 was read for every pixel. */
    @Test
    public void saocomScalarConstantIsUsed() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_VV").setAttributeDouble("calibrationConstant", 2);
        assertEquals(DN2 / 4, sigma0(p), 1e-6);
    }

    /** The factor stayed 1. */
    @Test
    public void saocomWithoutLutOrFactorIsRefused() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, AbstractMetadata.NO_METADATA);
        assertRefused(p, "neither a calibration LUT nor a calibration factor");
    }

    /** The LUT spans the full swath. */
    @Test
    public void saocomSubsetWithLutIsRefused() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_VV").setAttributeString("sigmaNought", "2 2 2");
        abs(p).setAttributeInt(AbstractMetadata.subset_offset_x, 50);
        assertRefused(p, "subset");
    }

    /** GeoTIFF products have no Leader: the constant is in BAND_META, and every tile failed. */
    @Test
    public void risat1GeoTiffConstantIsReadFromBandMeta() throws Exception {
        final Product leader = product("RISAT1", "Intensity_VV");
        final MetadataElement leaderOrig = AbstractMetadata.getOriginalProductMetadata(leader);
        element(leaderOrig, "ProductMetadata").setAttributeString("IncidenceAngle", "35");
        element(leaderOrig, "VV_Metadata", "Leader", "Radiometric").setAttributeDouble("Calibration_constant", 20);

        final Product geoTiff = product("RISAT1", "Intensity_VV");
        final MetadataElement meta = element(AbstractMetadata.getOriginalProductMetadata(geoTiff), "ProductMetadata");
        meta.setAttributeString("IncidenceAngle", "35");
        meta.setAttributeString("Calibration_Constant_VV", "20");

        final double expected = sigma0(leader);
        assertTrue(expected > 0);
        assertEquals(expected, sigma0(geoTiff), 1e-6 * expected);
    }

    @Test
    public void risat1WithoutConstantIsRefused() throws Exception {
        final Product p = product("RISAT1", "Intensity_VV");
        element(AbstractMetadata.getOriginalProductMetadata(p), "ProductMetadata").setAttributeString("IncidenceAngle", "35");
        assertRefused(p, "no calibration constant");
    }

    /** The reader nests the file's XML root in the file element: the LUT was looked for one level too high. */
    @Test
    public void saocomLutUnderTheFileRootIsRead() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_VV.xml", "calibrationLut").setAttributeString("sigmaNought", "2 2 2");
        assertEquals(DN2 / 4, sigma0(p), 1e-6);
    }

    /** A value that is not a number skipped the file, and the factor stayed 1. */
    @Test
    public void saocomUnreadableLutIsRefused() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_VV.xml", "calibrationLut").setAttributeString("sigmaNought", "2 x 2");
        assertRefused(p, "is not a number");
    }

    /** The other polarisation had a LUT: this one was calibrated with a factor of 1. */
    @Test
    public void saocomPolarisationWithoutItsLutIsRefused() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_HH.xml", "calibrationLut").setAttributeString("sigmaNought", "2 2 2");
        assertRefused(p, "no calibration LUT for");
    }

    /** A crop from x = 0 has no offset: the full-swath LUT was stretched over it. */
    @Test
    public void saocomCropFromTheFirstPixelIsRefused() throws Exception {
        final Product p = product("SAOCOM", "Intensity_VV");
        element(abs(p), "calibration", "calibrationLut_VV.xml", "calibrationLut").setAttributeString("sigmaNought", "2 3 4");
        element(AbstractMetadata.getOriginalProductMetadata(p), "product", "features", "imageAttributes", "bands", "band")
                .setAttributeInt("nCols", 20);
        assertRefused(p, "delivered 20 wide");
    }

    /** "10.1" was before "6.8" as text, and "VMP2 6.8" read as 26.8 with the letters stripped. */
    @Test
    public void ersProcessingVersionsCompareAsNumbers() {
        assertTrue(ERSCalibrator.pvBefore68("6.7"));
        assertTrue(ERSCalibrator.pvBefore68("V6.7"));
        assertTrue(ERSCalibrator.pvBefore68("VMP2 6.7"));
        assertTrue(!ERSCalibrator.pvBefore68("6.8"));
        assertTrue(!ERSCalibrator.pvBefore68("6.10"));
        assertTrue(!ERSCalibrator.pvBefore68("10.1"));
        assertTrue(!ERSCalibrator.pvBefore68("VMP2 6.8"));
    }

    /** The constants are keyed by polarisation: frequency B's replaced A's. */
    @Test
    public void nisarFrequenciesWithDifferentConstantsAreRefused() throws Exception {
        final Product p = product("NISAR", "Intensity_VV");
        for (String[] meta : new String[][]{{"Band_VV", "1"}, {"Band_VV_S", "2"}}) {
            final MetadataElement band = AbstractMetadata.addBandAbstractedMetadata(abs(p), meta[0]);
            band.setAttributeString(AbstractMetadata.polarization, "VV");
            band.setAttributeDouble(AbstractMetadata.calibration_factor, Double.parseDouble(meta[1]));
        }
        assertRefused(p, "different calibration constants");
    }

    /** Refused when the product is opened, not when the first tile is written. */
    @Test
    public void umbraWithoutScalesOrIncidenceGridRefusesSigma0AtOnce() throws Exception {
        final Product p = product("Umbra", "Amplitude_VV");
        p.getBand("Amplitude_VV").setUnit(Unit.AMPLITUDE);
        p.removeTiePointGrid(p.getTiePointGrid("incident_angle"));
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, 1e-4);
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setSourceProduct(p);
        try {
            op.getTargetProduct();
            fail("expected a refusal at initialize");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), String.valueOf(e.getMessage()).contains("only Beta0")
                    || String.valueOf(e.getCause()).contains("only Beta0"));
        }
    }

    /**
     * A Kompsat-5 GeoTIFF product without its GIM: K / cell * DN * RF^2 * sin(theta), as terrain correction. As the
     * delivered products, it has no MBI: requiring one refused every Kompsat-5 product.
     */
    private static Product kompsat5() {
        final Product p = product("Kompsat5", "Intensity_VV");
        abs(p).setAttributeString(AbstractMetadata.ACQUISITION_MODE, "STANDARD");
        abs(p).setAttributeDouble(AbstractMetadata.rescaling_factor, 2);
        abs(p).setAttributeDouble(AbstractMetadata.ref_inc_angle, THETA);
        final MetadataElement root = element(AbstractMetadata.getOriginalProductMetadata(p), "Auxiliary", "Root");
        final MetadataElement subSwath = element(root, "SubSwaths", "SubSwath");
        subSwath.setAttributeDouble("CalibrationConstant", 0.5);
        final MetadataElement sbi = element(subSwath, "SBI");
        sbi.setAttributeDouble("ColumnSpacing", 1);
        sbi.setAttributeDouble("LineSpacing", 2);
        return p;
    }

    @Test
    public void kompsat5IsCalibratedWithTheRescalingFactorSquared() throws Exception {
        final double sin = Math.sin(Math.toRadians(THETA));
        assertEquals(0.5 / 2 * DN2 * 4 * sin, sigma0(kompsat5()), 1e-4);

        final Product p = kompsat5(); // terrain correction gives the same at the ellipsoid angle (RF^2 was dropped)
        final Calibrator c = new Kompsat5Calibrator();
        c.initialize(null, p, p, true, false);
        assertEquals(0.5 / 2 * DN2 * 4 * sin, c.applyCalibration(DN2, 5, 5, 0, 0, 0, THETA, "Sigma0_VV", "VV",
                Unit.UnitType.INTENSITY, new int[1], "Intensity_VV"), 1e-4);
    }

    /** The header default, 99999, gave RF^2 = 1e10. */
    @Test
    public void kompsat5WithoutRescalingFactorIsRefused() throws Exception {
        final Product p = kompsat5();
        abs(p).setAttributeDouble(AbstractMetadata.rescaling_factor, AbstractMetadata.NO_METADATA);
        assertRefused(p, "rescaling factor");
    }

    /** A missing metadata element was a null pointer before the clear error. */
    @Test
    public void kompsat5WithoutAuxiliaryMetadataSaysWhat() throws Exception {
        final Product p = kompsat5();
        AbstractMetadata.getOriginalProductMetadata(p).removeElement(
                AbstractMetadata.getOriginalProductMetadata(p).getElement("Auxiliary"));
        assertRefused(p, "Auxiliary/Root/SubSwaths/SubSwath/SBI");
    }

    /** An annotation-only product, as S1 bandless1: "none of the polarisations null is in it" did not say so. */
    @Test
    public void productWithoutBandsSaysSo() throws Exception {
        final Product p = iceye();
        p.removeBand(p.getBand("Intensity_VV"));
        assertRefused(p, "The product has no bands to calibrate");
    }

    private static Product iceye() {
        final Product p = product("ICEYE", "Intensity_VV");
        abs(p).setAttributeDouble(AbstractMetadata.calibration_factor, 0.5);
        return p;
    }

    private static void assertOpRefused(final Product source, final String text, final Object... params) {
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        for (int i = 0; i < params.length; i += 2) {
            op.setParameter((String) params[i], params[i + 1]);
        }
        op.setSourceProduct(source);
        try {
            op.getTargetProduct();
            fail("expected a refusal: " + text);
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(text));
        }
    }

    private static Product complexIceye() {
        final Product p = new Product("p", "SLC", 10, 10);
        for (String[] b : new String[][]{{"i_VV", Unit.REAL}, {"q_VV", Unit.IMAGINARY}}) {
            final Band band = p.addBand(b[0], ProductData.TYPE_FLOAT32);
            band.setUnit(b[1]);
            band.setRasterData(ProductData.createInstance(new float[100]));
        }
        p.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, 10, 10, new float[]{30, 30, 30, 30}));
        final MetadataElement a = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        a.setAttributeString(AbstractMetadata.MISSION, "ICEYE");
        a.setAttributeDouble(AbstractMetadata.radar_frequency, 9650);
        a.setAttributeString(AbstractMetadata.PRODUCT_TYPE, "SLC");
        a.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        a.setAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        a.setAttributeInt(AbstractMetadata.abs_calibration_flag, 0);
        a.setAttributeDouble(AbstractMetadata.calibration_factor, 0.5);
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
        return p;
    }

    /** dB of signed i and q samples. */
    @Test
    public void complexOutputInDbIsRefused() throws Exception {
        assertOpRefused(complexIceye(), "cannot be in dB", "outputImageInComplex", true, "outputImageScaleInDb", true);
    }

    /** Beta0 and Gamma0 of complex output were written as sigma0. */
    @Test
    public void complexOutputWithBetaOrGammaIsRefused() throws Exception {
        assertOpRefused(complexIceye(), "sigma0 only", "outputImageInComplex", true, "outputBetaBand", true);
        assertOpRefused(complexIceye(), "sigma0 only", "outputImageInComplex", true, "createGammaBand", true);
    }

    /** A polarisation filter that matched nothing gave an empty product. */
    @Test
    public void aSelectionWithoutBandsIsRefused() throws Exception {
        assertOpRefused(iceye(), "No band of the product is calibrated", "selectedPolarisations", new String[]{"HH"});
    }

    /** A file kept in the graph from an ENVISAT product made other missions refuse "Latest Auxiliary File". */
    @Test
    public void anExternalFileIsPassedOnlyWithExternalAuxiliaryFile() throws Exception {
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setParameter("auxFile", "Latest Auxiliary File");
        op.setParameter("externalAuxFile", new java.io.File("ASA_XCA.N1"));
        op.setSourceProduct(iceye());
        final float[] v = new float[1];
        op.getTargetProduct().getBand("Sigma0_VV").readPixels(5, 5, 1, 1, v);
        assertTrue("calibrated, not refused: " + v[0], v[0] > 0);
    }

    /** A dB source gave a linear Sigma0_VV_dB, and with dB output Sigma0_VV_dB_dB. */
    @Test
    public void aDbSourceGivesSigma0Names() throws Exception {
        final Product p = product("ICEYE", "Sigma0_VV_dB");
        p.getBand("Sigma0_VV_dB").setUnit(Unit.INTENSITY_DB);
        abs(p).setAttributeInt(AbstractMetadata.abs_calibration_flag, 1);
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setSourceProduct(p);
        final Product target = op.getTargetProduct();
        assertTrue(java.util.Arrays.toString(target.getBandNames()), target.getBand("Sigma0_VV") != null);
    }

    /** With the pattern removed and the Product Auxiliary File, the pattern was not put back: a wrong sigma0. */
    @Test
    public void asarWithoutItsPatternRefusesTheProductAuxFile() {
        final Product p = new Product("p", "ASA_IMP_1P", 10, 10);
        p.addBand("Intensity_VV", ProductData.TYPE_FLOAT32).setUnit(Unit.INTENSITY);
        final MetadataElement a = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        a.setAttributeString(AbstractMetadata.MISSION, "ENVISAT");
        a.setAttributeString(AbstractMetadata.PRODUCT_TYPE, "ASA_IMP_1P");
        a.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        a.setAttributeString(AbstractMetadata.SWATH, "IS2");
        a.setAttributeInt(AbstractMetadata.srgr_flag, 1);
        a.setAttributeInt(AbstractMetadata.ant_elev_corr_flag, 0); // removed
        a.setAttributeInt(AbstractMetadata.abs_calibration_flag, 0);
        final ASARCalibrator c = new ASARCalibrator();
        c.setAuxFileFlag(CalibrationOp.PRODUCT_AUX);
        try {
            c.initialize(null, p, p, false, false);
            fail("the Product Auxiliary File was accepted");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("antenna pattern was removed"));
        }
    }

    /** 0 dB is a valid value: the dB band took the source's no-data, 0, and masked it. */
    @Test
    public void aDbBandHasNaNNoData() throws Exception {
        final CalibrationOp op = new CalibrationOp();
        op.setSpi(new CalibrationOp.Spi());
        op.setParameterDefaultValues();
        op.setParameter("outputImageScaleInDb", true);
        op.setSourceProduct(iceye());
        final Band band = op.getTargetProduct().getBand("Sigma0_VV_dB");
        assertTrue(band.isNoDataValueUsed());
        assertTrue(String.valueOf(band.getNoDataValue()), Double.isNaN(band.getNoDataValue()));
        final float[] v = new float[1];
        band.readPixels(5, 5, 1, 1, v);
        assertTrue("a measured pixel: " + v[0], Float.isFinite(v[0]));
    }
}
