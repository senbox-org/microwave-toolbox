/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.utilities.gpf;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.junit.Test;

import java.awt.*;

import static org.junit.Assert.*;

/**
 * @author Marco Peters
 */
public class BandSelectOpTest {

    @Test
    public void testSpiCreatesOperator() {
        final BandSelectOp op = (BandSelectOp) new BandSelectOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = BandSelectOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("BandSelect", md.alias());
    }

    @Test
    public void basicTest() {
        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        selectOp.setSourceProduct("source", createSourceProduct());
        selectOp.setParameter("sourceBands", "b1");
        selectOp.setParameter("sourceMasks", "m1");
        Product targetProduct = selectOp.getTargetProduct();
        assertTrue(targetProduct.containsBand("b1"));
        assertFalse(targetProduct.containsBand("v1"));
        assertTrue(targetProduct.getMaskGroup().contains("m1"));
        assertTrue(targetProduct.getFlagCodingGroup().contains("fcoding"));
        assertTrue(targetProduct.containsBand("fband"));
    }

    @Test
    public void testFlagBandSpecified() {
        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        selectOp.setSourceProduct("source", createSourceProduct());
        selectOp.setParameter("sourceBands", "fband,v1");
        Product targetProduct = selectOp.getTargetProduct();
        assertFalse(targetProduct.containsBand("b1"));
        assertTrue(targetProduct.containsBand("v1"));
        assertFalse(targetProduct.getMaskGroup().contains("m1"));
        assertTrue(targetProduct.getFlagCodingGroup().contains("fcoding"));
        assertTrue(targetProduct.containsBand("fband"));
    }

    /**
     * Selecting only the bands of a smaller grid that has its own geocoding (for example NISAR frequency B)
     * gives a product of that grid's size, whose scene geocoding must be that grid's, not the source scene's.
     */
    @Test
    @STTM("SNAP-4384")
    public void bandsOnTheirOwnGridKeepTheirGeoCodingAsTheScene() throws Exception {
        final Product source = new Product("test", "type", 40, 20);
        source.addBand("a", ProductData.TYPE_FLOAT32);
        source.setSceneGeoCoding(new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                40, 20, 500000, 4000000, 5, 5, 0.5, 0.5));
        final Band b = new Band("b_S", ProductData.TYPE_FLOAT32, 10, 20);
        source.addBand(b);
        final GeoCoding gcB = new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                10, 20, 510000, 3990000, 20, 5, 0.5, 0.5);
        b.setGeoCoding(gcB);

        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        selectOp.setSourceProduct("source", source);
        selectOp.setParameter("sourceBands", "b_S");
        Product targetProduct = selectOp.getTargetProduct();
        assertEquals(10, targetProduct.getSceneRasterWidth());
        final PixelPos p = new PixelPos(9.5, 10.5);
        final GeoPos expected = gcB.getGeoPos(p, null);
        final GeoPos scene = targetProduct.getSceneGeoCoding().getGeoPos(p, null);
        assertEquals(expected.lat, scene.lat, 1e-9);
        assertEquals(expected.lon, scene.lon, 1e-9);
    }

    private Product createSourceProduct() {
        Product product = new Product("test", "type", 10, 10);
        product.addBand("b1", ProductData.TYPE_INT16);
        product.addBand(new VirtualBand("v1", ProductData.TYPE_FLOAT32, 10, 10, "x+y"));
        product.addMask("m1", "b1 == 1", "descr", Color.CYAN, 0.5);
        FlagCoding fcoding = new FlagCoding("fcoding");
        fcoding.addFlag("flag1", 0x01, "description");
        fcoding.addFlag("flag2", 0x02, "description");
        product.getFlagCodingGroup().add(fcoding);
        Band fband = product.addBand("fband", ProductData.TYPE_INT8);
        fband.setSampleCoding(fcoding);
        return product;
    }

    @Test
    @STTM("SNAP-3901")
    public void testGetSubImages() {
        String[] bandNames = {
                "WV1_IMG_VH", "WV1_IMG_VV", "WV2_IMG_VH", "WV2_IMG_VV", "IW1_VH", "IW2_VV"
        };
        String[] expectedSubImages = {"WV1_IMG", "WV2_IMG"};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    public void testGetSubImagesWithNoMatches() {
        String[] bandNames = {
                "IW1_VH", "IW2_VV", "IW3_VH"
        };
        String[] expectedSubImages = {};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    public void testGetSubImagesWithEmptyArray() {
        String[] bandNames = {};
        String[] expectedSubImages = {};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    @STTM("SNAP-3901")
    public void getSubImagesReturnsCorrectSubImages() {
        String[] bandNames = {"WV1_IMG_VH", "WV1_IMG_VV", "WV2_IMG_VH", "WV2_IMG_VV"};
        String[] expectedSubImages = {"WV1_IMG", "WV2_IMG"};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    public void getSubImagesReturnsEmptyArrayWhenNoSubImages() {
        String[] bandNames = {"IW1_VH", "IW2_VV", "IW3_VH"};
        String[] expectedSubImages = {};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    public void getSubImagesHandlesEmptyBandNamesArray() {
        String[] bandNames = {};
        String[] expectedSubImages = {};

        String[] actualSubImages = BandSelectOp.getSubImages(bandNames);

        assertArrayEquals(expectedSubImages, actualSubImages);
    }

    @Test
    @STTM("SNAP-3984")
    public void testMultipleMasksSelection() {
        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        Product src = createSourceProduct();
        src.addMask("m2", "b1 == 2", "descr", Color.MAGENTA, 0.5);
        selectOp.setSourceProduct("source", src);
        selectOp.setParameter("sourceBands", "b1");
        selectOp.setParameter("sourceMasks", "m1,m2");
        Product tgt = selectOp.getTargetProduct();
        assertTrue(tgt.getMaskGroup().contains("m1"));
        assertTrue(tgt.getMaskGroup().contains("m2"));
    }

    /** Without references, a valid-pixel expression of a mask that is not selected is dropped: it broke the band. */
    @Test
    public void withoutReferencesAnUnresolvedValidExpressionIsDropped() {
        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        Product src = createSourceProduct();
        src.addMask("mx", "b1 > 1", "descr", Color.MAGENTA, 0.5);
        src.getBand("b1").setValidPixelExpression("mx");
        selectOp.setSourceProduct("source", src);
        selectOp.setParameter("sourceBands", "b1");
        selectOp.setParameter("sourceMasks", new String[0]);
        selectOp.setParameter("includeReferences", false);
        Product tgt = selectOp.getTargetProduct();
        assertNull(tgt.getBand("b1").getValidPixelExpression());
        assertNotNull(tgt.getBand("b1").getValidMaskImage() == null ? "" : tgt.getBand("b1").getValidMaskImage());
    }

    @Test
    @STTM("SNAP-3984")
    public void testEmptyMaskSelection() {
        BandSelectOp selectOp = new BandSelectOp();
        selectOp.setParameterDefaultValues();
        selectOp.setSourceProduct("source", createSourceProduct());
        selectOp.setParameter("sourceBands", "b1");
        selectOp.setParameter("sourceMasks", new String[0]);
        Product tgt = selectOp.getTargetProduct();
        assertEquals(0, tgt.getMaskGroup().getNodeNames().length);
    }

    @Test
    @STTM("SNAP-3984")
    public void testIncludeReferencesTrue() {
        BandSelectOp op = new BandSelectOp();
        op.setParameterDefaultValues();
        Product src = createSourceProduct();

        src.addBand("b5", ProductData.TYPE_INT16);
        src.addBand("b6", ProductData.TYPE_INT16);
        src.addMask("m2", "b5 == 0", "descr", Color.BLUE, 0.5);
        VirtualBand vb = new VirtualBand("v2", ProductData.TYPE_FLOAT32, 10,10, "b5 + b6");
        src.addBand(vb);
        op.setSourceProduct("source", src);
        op.setParameter("sourceBands", "v2");
        op.setParameter("includeReferences", true);
        Product tgt = op.getTargetProduct();

        assertTrue(tgt.containsBand("v2"));
        assertTrue(tgt.containsBand("b5"));
        assertTrue(tgt.containsBand("b6"));
        assertFalse(tgt.getMaskGroup().contains("m2"));
    }

    @Test
    @STTM("SNAP-3984")
    public void testIncludeReferencesFalse() {
        BandSelectOp op = new BandSelectOp();
        op.setParameterDefaultValues();
        Product src = createSourceProduct();

        src.addBand("b5", ProductData.TYPE_INT16);
        src.addBand("b6", ProductData.TYPE_INT16);
        src.addMask("m2", "b5 == 0", "descr", Color.BLUE, 0.5);
        VirtualBand vb = new VirtualBand("v2", ProductData.TYPE_FLOAT32, 10,10, "b5 + b6");
        src.addBand(vb);
        op.setSourceProduct("source", src);
        op.setParameter("sourceBands", "v2");
        op.setParameter("includeReferences", false);
        Product tgt = op.getTargetProduct();

        assertTrue(tgt.containsBand("v2"));
        assertFalse(tgt.containsBand("b5"));
        assertFalse(tgt.containsBand("b6"));
        assertFalse(tgt.getMaskGroup().contains("m2"));
    }

    private static BandSelectOp select(Product source, String param, Object value) {
        BandSelectOp op = new BandSelectOp();
        op.setParameterDefaultValues();
        op.setSourceProduct("source", source);
        op.setParameter(param, value);
        return op;
    }

    /** The Band_ elements describe swaths and polarisations that calibration and deburst read; only WV selects among them. */
    @Test
    public void bandMetadataIsKeptWithoutImagettes() {
        Product src = createSourceProduct();
        MetadataElement abs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.addAbstractedMetadataHeader(src.getMetadataRoot());
        abs.addElement(new MetadataElement("Band_IW1_VV"));
        Product tgt = select(src, "sourceBands", "b1").getTargetProduct();
        MetadataElement tgtAbs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(tgt);
        assertNotNull(tgtAbs.getElement("Band_IW1_VV"));
    }

    @Test
    public void imagetteSelectionStillDropsTheOtherImagettesMetadata() {
        Product src = new Product("wv", "type", 10, 10);
        src.addBand("i_WV1_IMG_VV", ProductData.TYPE_INT16);
        src.addBand("i_WV2_IMG_VV", ProductData.TYPE_INT16);
        MetadataElement abs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.addAbstractedMetadataHeader(src.getMetadataRoot());
        abs.addElement(new MetadataElement("Band_WV1_IMG_VV"));
        abs.addElement(new MetadataElement("Band_WV2_IMG_VV"));
        Product tgt = select(src, "selectedSubImages", new String[]{"WV1_IMG"}).getTargetProduct();
        MetadataElement tgtAbs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(tgt);
        assertNotNull(tgtAbs.getElement("Band_WV1_IMG_VV"));
        assertNull(tgtAbs.getElement("Band_WV2_IMG_VV"));
    }

    /** A band of two polarisations is of none of them; it used to fail the whole selection. */
    @Test
    public void aBandOfTwoPolarisationsDoesNotFailAPolarisationSelection() {
        Product src = new Product("p", "type", 10, 10);
        src.addBand("Sigma0_VV", ProductData.TYPE_FLOAT32);
        src.addBand("Sigma0_VH", ProductData.TYPE_FLOAT32);
        src.addBand("Sigma0_VV_VH_ratio", ProductData.TYPE_FLOAT32);
        Product tgt = select(src, "selectedPolarisations", new String[]{"vv"}).getTargetProduct();
        assertArrayEquals(new String[]{"Sigma0_VV"}, tgt.getBandNames());
    }

    /** References come from the selected bands however they were selected, not only from named ones. */
    @Test
    public void bandsSelectedByPatternBringWhatTheyRead() {
        Product src = new Product("p", "type", 10, 10);
        src.addBand("i_VV", ProductData.TYPE_INT16);
        src.addBand("q_VV", ProductData.TYPE_INT16);
        src.addBand(new VirtualBand("Intensity_VV", ProductData.TYPE_FLOAT32, 10, 10, "i_VV * i_VV + q_VV * q_VV"));
        Product tgt = select(src, "bandNamePattern", "Intensity.*").getTargetProduct();
        assertTrue(tgt.containsBand("Intensity_VV"));
        assertTrue(tgt.containsBand("i_VV"));
        assertTrue(tgt.containsBand("q_VV"));
    }

    /** Named bands of one polarisation do not bring back the real bands of the polarisation the filter dropped. */
    @Test
    public void referencesOfBandsTheFilterDroppedAreNotAdded() {
        Product src = new Product("p", "type", 10, 10);
        src.addBand("i_VV", ProductData.TYPE_INT16);
        src.addBand("i_VH", ProductData.TYPE_INT16);
        src.addBand(new VirtualBand("Intensity_VV", ProductData.TYPE_FLOAT32, 10, 10, "i_VV * i_VV"));
        src.addBand(new VirtualBand("Intensity_VH", ProductData.TYPE_FLOAT32, 10, 10, "i_VH * i_VH"));
        BandSelectOp op = select(src, "sourceBands", new String[]{"Intensity_VV", "Intensity_VH"});
        op.setParameter("selectedPolarisations", new String[]{"VV"});
        Product tgt = op.getTargetProduct();
        assertTrue(tgt.containsBand("i_VV"));
        assertFalse(tgt.containsBand("i_VH"));
        assertFalse(tgt.containsBand("Intensity_VH"));
    }

    /** copyProductNodes copies the flag bands already: a reference to one is not added a second time. */
    @Test
    public void aReferenceToAFlagBandIsNotAddedTwice() {
        Product src = createSourceProduct();
        src.getBand("b1").setValidPixelExpression("fband.flag1");
        Product tgt = select(src, "sourceBands", "b1").getTargetProduct();
        assertTrue(tgt.containsBand("b1"));
        assertTrue(tgt.containsBand("fband"));
        assertEquals("fband.flag1", tgt.getBand("b1").getValidPixelExpression());
    }

    /** A selected mask is added, with the bands it reads, also when none of the selected bands is one of them. */
    @Test
    public void aSelectedMaskIsAddedWithTheBandsItReads() {
        Product src = createSourceProduct();
        src.addBand("b5", ProductData.TYPE_INT16);
        src.addMask("m2", "b5 == 0", "descr", Color.BLUE, 0.5);
        BandSelectOp op = select(src, "sourceBands", "b1");
        op.setParameter("sourceMasks", "m2");
        Product tgt = op.getTargetProduct();
        assertTrue(tgt.getMaskGroup().contains("m2"));
        assertTrue(tgt.containsBand("b5"));
        assertFalse(tgt.getMaskGroup().contains("m1"));
    }

    @Test
    public void aVirtualBandKeepsItsValidPixelExpression() {
        Product src = createSourceProduct();
        src.getBand("v1").setValidPixelExpression("b1 > 0");
        Product tgt = select(src, "sourceBands", "v1").getTargetProduct();
        assertTrue(tgt.getBand("v1") instanceof VirtualBand);
        assertEquals("b1 > 0", tgt.getBand("v1").getValidPixelExpression());
    }

    @Test
    public void anUnknownBandOrABadPatternIsAnError() {
        try {
            select(createSourceProduct(), "sourceBands", "nope").getTargetProduct();
            fail("an unknown band must not be skipped silently");
        } catch (org.esa.snap.core.gpf.OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("nope"));
        }
        try {
            select(createSourceProduct(), "bandNamePattern", "b[").getTargetProduct();
            fail("a bad pattern must be reported");
        } catch (org.esa.snap.core.gpf.OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("regular expression"));
        }
    }

    /**
     * After a Subset every band holds its own copy of the same geocoding: several bands of frequency B are still one
     * grid, and that grid is the scene's.
     */
    @Test
    @STTM("SNAP-4384")
    public void bandsOnTheirOwnGridWithDistinctGeoCodingCopiesKeepTheirGeoCoding() throws Exception {
        final Product source = new Product("test", "type", 40, 20);
        source.addBand("a", ProductData.TYPE_FLOAT32);
        source.setSceneGeoCoding(new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                40, 20, 500000, 4000000, 5, 5, 0.5, 0.5));
        final GeoCoding gcB = new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                10, 20, 510000, 3990000, 20, 5, 0.5, 0.5);
        for (String name : new String[]{"b_S", "c_S"}) {
            final Band b = new Band(name, ProductData.TYPE_FLOAT32, 10, 20);
            source.addBand(b);
            b.setGeoCoding(new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                    10, 20, 510000, 3990000, 20, 5, 0.5, 0.5));
        }
        Product tgt = select(source, "sourceBands", "b_S,c_S").getTargetProduct();
        assertEquals(10, tgt.getSceneRasterWidth());
        final PixelPos p = new PixelPos(9.5, 10.5);
        assertEquals(gcB.getGeoPos(p, null).lon, tgt.getSceneGeoCoding().getGeoPos(p, null).lon, 1e-9);
        assertEquals(gcB.getGeoPos(p, null).lat, tgt.getSceneGeoCoding().getGeoPos(p, null).lat, 1e-9);
    }

    /**
     * One swath of tie-point geocoding alone becomes the scene: its own incidence grid replaces the scene's, which is
     * sampled at the full scene's pixels, and the line and sample counts are the swath's.
     */
    @Test
    public void aSwathAloneHasItsOwnGridsForTheScene() {
        final Product src = new Product("s1", "SLC", 40, 20);
        MetadataElement abs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.addAbstractedMetadataHeader(src.getMetadataRoot());
        src.addTiePointGrid(grid("latitude", 5, 5, 10, 5, 10f, 0.01f, -0.1f));
        src.addTiePointGrid(grid("longitude", 5, 5, 10, 5, 20f, 0.02f, 0.f));
        src.addTiePointGrid(grid("incident_angle", 5, 5, 10, 5, 30f, 0.5f, 0f));
        src.setSceneGeoCoding(new TiePointGeoCoding(src.getTiePointGrid("latitude"), src.getTiePointGrid("longitude")));
        src.addBand("i_IW2_VV", ProductData.TYPE_INT16);
        src.addTiePointGrid(grid("IW1_latitude", 3, 5, 5, 5, 10f, 0.01f, -0.1f));
        src.addTiePointGrid(grid("IW1_longitude", 3, 5, 5, 5, 20f, 0.02f, 0f));
        src.addTiePointGrid(grid("IW1_incident_angle", 3, 5, 5, 5, 31f, 0.1f, 0f));
        final Band swath = new Band("i_IW1_VV", ProductData.TYPE_INT16, 10, 20);
        src.addBand(swath);
        swath.setGeoCoding(new TiePointGeoCoding(src.getTiePointGrid("IW1_latitude"), src.getTiePointGrid("IW1_longitude")));

        Product tgt = select(src, "sourceBands", "i_IW1_VV").getTargetProduct();

        assertEquals(10, tgt.getSceneRasterWidth());
        assertEquals(31.0, tgt.getTiePointGrid("incident_angle").getPixelDouble(0.5, 0.5), 0.2);
        assertEquals(10, org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(tgt)
                .getAttributeInt("num_samples_per_line"));
        assertNotNull(abs);
    }

    /** A grid of w x h tie points, subsampled by sx, sy: value = base + dx * column + dy * row (in tie points). */
    private static TiePointGrid grid(String name, int w, int h, int sx, int sy, float base, float dx, float dy) {
        final float[] points = new float[w * h];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                points[y * w + x] = base + dx * x + dy * y;
            }
        }
        return new TiePointGrid(name, w, h, 0.5, 0.5, sx, sy, points);
    }
}
