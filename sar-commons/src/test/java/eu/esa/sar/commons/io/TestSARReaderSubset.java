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
package eu.esa.sar.commons.io;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.junit.Test;

import java.awt.Rectangle;
import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * {@link SARReader#readProductNodes} applies the subset definition for readers that build the full scene
 * (review X1): region + sub-sampling in two stages, SAR metadata corrected for sub-sampling, ownership chain.
 */
public class TestSARReaderSubset {

    private static final int W = 100;
    private static final int H = 80;
    private static final double LTI = 0.002;         // s
    private static final double RANGE_SPACING = 5.0; // m
    private static final double AZ_SPACING = 4.0;    // m
    private static final double NEAR_RANGE = 800000.0;
    private static final double FIRST_MJD = 7000.5;
    private static final double LON0 = 10.0, LAT0 = 50.0, DEG = 0.001; // pixel (x, y) centre: LON0 + x DEG, LAT0 - y DEG

    /** A detected slant-range scene, near range on the RIGHT (incidence falls with x), pixel = x + 1000 y. */
    private static class Reader extends SARReader {
        private final boolean timeDecreases;
        int closed;

        Reader(final boolean timeDecreases) {
            super(null);
            this.timeDecreases = timeDecreases;
        }

        @Override
        protected Product readProductNodesImpl() {
            final Product p = new Product("synthetic", "SLC", W, H);
            p.addBand("Amplitude_VV", ProductData.TYPE_FLOAT32);
            p.addBand("Intensity_VV", ProductData.TYPE_FLOAT32);
            final TiePointGrid inc = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, 2, 2, 0, 0, W - 1, H - 1,
                    new float[]{40f, 30f, 40f, 30f});
            p.addTiePointGrid(inc);
            try {
                p.setSceneGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                        org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, W, H, LON0, LAT0, DEG, DEG));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }

            final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
            final double span = (H - 1) * LTI / 86400.0;
            final double first = timeDecreases ? FIRST_MJD + span : FIRST_MJD;
            final double last = timeDecreases ? FIRST_MJD : FIRST_MJD + span;
            AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time, new ProductData.UTC(first));
            AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, new ProductData.UTC(last));
            AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, LTI);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spacing, RANGE_SPACING);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_spacing, AZ_SPACING);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, NEAR_RANGE);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.srgr_flag, 0);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 5405.0);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.num_output_lines, H);
            AbstractMetadata.setAttribute(abs, AbstractMetadata.num_samples_per_line, W);
            return p;
        }

        @Override
        protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                              int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                              int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                              ProgressMonitor pm) {
            int k = 0;
            for (int j = 0; j < destHeight; j++) {
                for (int i = 0; i < destWidth; i++) {
                    destBuffer.setElemFloatAt(k++, value(sourceOffsetX + i * sourceStepX, sourceOffsetY + j * sourceStepY));
                }
            }
        }

        @Override
        public void close() throws IOException {
            closed++;
            super.close();
        }
    }

    private static float value(final int x, final int y) {
        return x + 1000f * y;
    }

    private static ProductSubsetDef def(final Rectangle region, final int step) {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new PixelSubsetRegion(region, 0));
        def.setSubSampling(step, step);
        return def;
    }

    private static double seconds(final MetadataElement abs, final String name) {
        return abs.getAttributeUTC(name).getMJD() * 86400.0;
    }

    @Test
    @STTM("SNAP-4412")
    public void regionAndSubSamplingAreAppliedWithSarMetadata() throws Exception {
        final Reader reader = new Reader(false);
        final Rectangle region = new Rectangle(10, 20, 62, 41);
        final Product sub = reader.readProductNodes(null, def(region, 3));
        try {
            final int w = (region.width - 1) / 3 + 1;
            final int h = (region.height - 1) / 3 + 1;
            assertEquals(w, sub.getSceneRasterWidth());
            assertEquals(h, sub.getSceneRasterHeight());

            final float[] px = new float[w * h];
            sub.getBand("Amplitude_VV").readPixels(0, 0, w, h, px);
            for (int j = 0; j < h; j++) {
                for (int i = 0; i < w; i++) {
                    assertEquals(value(region.x + 3 * i, region.y + 3 * j), px[j * w + i], 0f);
                }
            }

            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(h, abs.getAttributeInt(AbstractMetadata.num_output_lines));
            assertEquals(w, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
            assertEquals(3 * LTI, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-12);
            assertEquals(3 * RANGE_SPACING, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-9);
            assertEquals(3 * AZ_SPACING, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-9);

            final double first = seconds(abs, AbstractMetadata.first_line_time);
            assertEquals(FIRST_MJD * 86400.0 + region.y * LTI, first, 1e-5);
            assertEquals(first + (h - 1) * 3 * LTI, seconds(abs, AbstractMetadata.last_line_time), 1e-5);

            // near range is on the right: the subset's last column is full column 10 + 20*3 = 70, 29 columns from 99
            assertEquals(NEAR_RANGE + (W - 1 - (region.x + (w - 1) * 3)) * RANGE_SPACING,
                    abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 1e-6);
        } finally {
            sub.dispose();
        }
        assertEquals("disposing the subset closes the full product's reader", 1, reader.closed);
    }

    @Test
    @STTM("SNAP-4412")
    public void timeRunningBackwardsKeepsItsDirection() throws Exception {
        final Rectangle region = new Rectangle(0, 30, W, 31);
        final Product sub = new Reader(true).readProductNodes(null, def(region, 2));
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            final double fullFirst = FIRST_MJD * 86400.0 + (H - 1) * LTI;
            final double first = seconds(abs, AbstractMetadata.first_line_time);
            assertEquals(fullFirst - region.y * LTI, first, 1e-5);
            assertEquals(first - (sub.getSceneRasterHeight() - 1) * 2 * LTI,
                    seconds(abs, AbstractMetadata.last_line_time), 1e-5);
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void bandSelectionAloneIsApplied() throws Exception {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setNodeNames(new String[]{"Intensity_VV"});
        final Product sub = new Reader(false).readProductNodes(null, def);
        try {
            assertEquals(W, sub.getSceneRasterWidth());
            assertNull(sub.getBand("Amplitude_VV"));
            assertNotNull(sub.getBand("Intensity_VV"));
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void bandSelectionWithSubSamplingKeepsNearRangeOnTheRight() throws Exception {
        // selecting bands used to drop incident_angle in stage 1, so stage 2 took near range to be on the left and
        // left slant_range_to_first_pixel (and snap-engine's corner/SRGR update) at the full product's value
        final Rectangle region = new Rectangle(10, 20, 62, 41);
        final ProductSubsetDef def = def(region, 3);
        def.setNodeNames(new String[]{"Intensity_VV"});
        final Product sub = new Reader(false).readProductNodes(null, def);
        try {
            final int w = (region.width - 1) / 3 + 1;
            assertNull(sub.getBand("Amplitude_VV"));
            assertNull("a grid kept only to decide near range is not handed out",
                    sub.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE));
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            final int nearColumn = region.x + (w - 1) * 3; // the subset's last column, in source pixels
            assertEquals(NEAR_RANGE + (W - 1 - nearColumn) * RANGE_SPACING,
                    abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 1e-6);
            // snap-engine's corner update with near range on the right: first_near at the last column, first_far
            // at the first (with the grid dropped it put first_near at the left edge, 0.06 deg away); within 1.5
            // steps: sub-sampled geocoding places a pixel centre at the middle of its step (up to one step off)
            assertEquals(LON0 + nearColumn * DEG, abs.getAttributeDouble(AbstractMetadata.first_near_long), 1.5 * DEG);
            assertEquals(LON0 + region.x * DEG, abs.getAttributeDouble(AbstractMetadata.first_far_long), 1.5 * DEG);
            assertEquals(LAT0 - region.y * DEG, abs.getAttributeDouble(AbstractMetadata.first_near_lat), 1.5 * DEG);
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void geometryRegionIsCut() throws Exception {
        // ProductSubsetDef.getRegion() knows pixel regions only: a geometry region came back as the whole scene
        final org.locationtech.jts.geom.Geometry box = new org.locationtech.jts.geom.GeometryFactory().toGeometry(
                new org.locationtech.jts.geom.Envelope(LON0 + 20 * DEG, LON0 + 49 * DEG, LAT0 - 39 * DEG, LAT0 - 10 * DEG));
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new org.esa.snap.core.subset.GeometrySubsetRegion(box, 0));
        final Product sub = new Reader(false).readProductNodes(null, def);
        try {
            assertTrue("width " + sub.getSceneRasterWidth(), sub.getSceneRasterWidth() >= 30 && sub.getSceneRasterWidth() <= 32);
            assertTrue("height " + sub.getSceneRasterHeight(), sub.getSceneRasterHeight() >= 30 && sub.getSceneRasterHeight() <= 32);
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(sub.getSceneRasterHeight(), abs.getAttributeInt(AbstractMetadata.num_output_lines));
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void requestedIncidenceGridIsKept() throws Exception {
        final ProductSubsetDef def = def(new Rectangle(0, 0, W, H), 2);
        def.setNodeNames(new String[]{"Intensity_VV", OperatorUtils.TPG_INCIDENT_ANGLE});
        final Product sub = new Reader(false).readProductNodes(null, def);
        try {
            assertNotNull(sub.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE));
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void ignoreMetadataAloneLeavesTheProductAsRead() throws Exception {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setIgnoreMetadata(true);
        final Reader reader = new Reader(false);
        final Product product = reader.readProductNodes(null, def);
        try {
            assertSame(reader, product.getProductReader());
            assertNotNull(AbstractMetadata.getAbstractedMetadata(product));
            assertEquals(W, product.getSceneRasterWidth());
        } finally {
            product.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void pixelRegionIsClippedToTheScene() throws Exception {
        final Product sub = new Reader(false).readProductNodes(null, def(new Rectangle(90, 70, 40, 40), 1));
        try {
            assertEquals(10, sub.getSceneRasterWidth()); // beyond the scene edge the subset was padded with zeros
            assertEquals(10, sub.getSceneRasterHeight());
            final float[] px = new float[100];
            sub.getBand("Amplitude_VV").readPixels(0, 0, 10, 10, px);
            assertEquals(value(99, 79), px[99], 0f);
        } finally {
            sub.dispose();
        }
        try {
            new Reader(false).readProductNodes(null, def(new Rectangle(W, 0, 10, 10), 1)).dispose();
            org.junit.Assert.fail("a region outside the scene must raise");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("outside"));
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void unsetMetadataIsNotScaled() throws Exception {
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
                for (String name : new String[]{AbstractMetadata.line_time_interval, AbstractMetadata.range_spacing,
                        AbstractMetadata.azimuth_spacing, AbstractMetadata.slant_range_to_first_pixel}) {
                    abs.setAttributeDouble(name, AbstractMetadata.NO_METADATA);
                }
                return p;
            }
        };
        final Product sub = reader.readProductNodes(null, def(new Rectangle(10, 20, 60, 40), 2));
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            for (String name : new String[]{AbstractMetadata.line_time_interval, AbstractMetadata.range_spacing,
                    AbstractMetadata.azimuth_spacing, AbstractMetadata.slant_range_to_first_pixel}) {
                assertEquals(name, AbstractMetadata.NO_METADATA, abs.getAttributeDouble(name), 0); // was 199998
            }
            // the first and last line time give the time of a line; the unset interval is not needed
            assertEquals(FIRST_MJD * 86400.0 + 20 * LTI, seconds(abs, AbstractMetadata.first_line_time), 1e-5);
            assertEquals(FIRST_MJD * 86400.0 + 58 * LTI, seconds(abs, AbstractMetadata.last_line_time), 1e-5);
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void selectingAVirtualBandKeepsTheBandsItReads() throws Exception {
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                p.addBand(new org.esa.snap.core.datamodel.VirtualBand("twice", ProductData.TYPE_FLOAT32, W, H,
                        "2 * Amplitude_VV"));
                return p;
            }
        };
        final ProductSubsetDef def = def(new Rectangle(10, 20, 30, 20), 1);
        def.setNodeNames(new String[]{"twice"});
        final Product sub = reader.readProductNodes(null, def);
        try {
            assertNull(sub.getBand("Intensity_VV"));
            final float[] px = new float[1];
            sub.getBand("twice").readPixels(0, 0, 1, 1, px);
            assertEquals(2 * value(10, 20), px[0], 0f);
        } finally {
            sub.dispose();
        }
    }

    /** The scene plus a swath of 60 x 40 pixels whose pixel (0, 0) is the scene's (40, 10), as Sentinel-1 TOPS bands. */
    private static Reader swathReader() {
        return new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                final int w = 60, h = 40;
                final Band swath = new Band("i_IW2_VV", ProductData.TYPE_FLOAT32, w, h);
                p.addBand(swath);
                final float w0 = (float) (LON0 + 40 * DEG), e0 = (float) (w0 + (w - 1) * DEG);
                final float n0 = (float) (LAT0 - 10 * DEG), s0 = (float) (n0 - (h - 1) * DEG);
                final TiePointGrid lat = new TiePointGrid("IW2_latitude", 2, 2, 0.5, 0.5, w - 1, h - 1,
                        new float[]{n0, n0, s0, s0});
                final TiePointGrid lon = new TiePointGrid("IW2_longitude", 2, 2, 0.5, 0.5, w - 1, h - 1,
                        new float[]{w0, e0, w0, e0});
                final TiePointGrid inc = new TiePointGrid("IW2_incident_angle", 2, 2, 0.5, 0.5, w - 1, h - 1,
                        new float[]{0, w - 1, 0, w - 1}); // = the swath column
                p.addTiePointGrid(lat);
                p.addTiePointGrid(lon);
                p.addTiePointGrid(inc);
                swath.setGeoCoding(new org.esa.snap.core.datamodel.TiePointGeoCoding(lat, lon));
                return p;
            }
        };
    }

    private static void assertSwathCutAtTheSamePlace(final ProductSubsetDef def, final int sceneX, final int sceneY,
                                                     final int w, final int h) throws Exception {
        final Product sub = swathReader().readProductNodes(null, def);
        try {
            final Band swath = sub.getBand("i_IW2_VV");
            assertEquals(w, swath.getRasterWidth(), 2);
            assertEquals(h, swath.getRasterHeight(), 2);
            final float[] px = new float[1];
            swath.readPixels(0, 0, 1, 1, px); // the synthetic reader returns x + 1000 y of the swath's own pixels
            final int x = Math.round(px[0]) % 1000, y = Math.round(px[0]) / 1000;
            assertEquals("swath column", sceneX - 40, x, 1);
            assertEquals("swath line", sceneY - 10, y, 1);
            final org.esa.snap.core.datamodel.GeoPos pos = swath.getGeoCoding().getGeoPos(
                    new org.esa.snap.core.datamodel.PixelPos(0.5, 0.5), null);
            assertEquals(LON0 + (40 + x) * DEG, pos.lon, 0.1 * DEG);
            assertEquals(LAT0 - (10 + y) * DEG, pos.lat, 0.1 * DEG);
            assertEquals("the swath's grids move with it", x,
                    sub.getTiePointGrid("IW2_incident_angle").getPixelDouble(0.5, 0.5), 0.01);
            final Band scene = sub.getBand("Amplitude_VV");
            scene.readPixels(0, 0, 1, 1, px);
            final int x0 = Math.round(px[0]) % 1000, y0 = Math.round(px[0]) / 1000;
            assertEquals(sceneX, x0, 1);
            assertEquals(sceneY, y0, 1);

            // the scene's own geocoding, corners, times and near range, not another swath's or the full product's
            final org.esa.snap.core.datamodel.GeoPos origin = sub.getSceneGeoCoding().getGeoPos(
                    new org.esa.snap.core.datamodel.PixelPos(10.5, 3.5), null);
            assertEquals(LON0 + (x0 + 10) * DEG, origin.lon, 0.1 * DEG);
            assertEquals(LAT0 - (y0 + 3) * DEG, origin.lat, 0.1 * DEG);
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            final int near = x0 + sub.getSceneRasterWidth() - 1; // near range is on the right
            assertEquals(LAT0 - y0 * DEG, abs.getAttributeDouble(AbstractMetadata.first_near_lat), 0.1 * DEG);
            assertEquals(LON0 + near * DEG, abs.getAttributeDouble(AbstractMetadata.first_near_long), 0.1 * DEG);
            assertEquals(FIRST_MJD * 86400 + y0 * LTI, seconds(abs, AbstractMetadata.first_line_time), 0.1 * LTI);
            assertEquals(NEAR_RANGE + (W - 1 - near) * RANGE_SPACING,
                    abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 0.01);
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void pixelRegionCutsEverySwathAtTheSamePlace() throws Exception {
        assertSwathCutAtTheSamePlace(def(new Rectangle(55, 25, 20, 15), 1), 55, 25, 20, 15);
        assertSwathCutAtTheSamePlace(def(new Rectangle(55, 25, 5, 4), 1), 55, 25, 5, 4); // engine outline step 0
    }

    @Test
    @STTM("SNAP-4412")
    public void geometryRegionCutsEverySwathAtTheSamePlace() throws Exception {
        final ProductSubsetDef def = new ProductSubsetDef();
        def.setSubsetRegion(new org.esa.snap.core.subset.GeometrySubsetRegion(
                new org.locationtech.jts.geom.GeometryFactory().toGeometry(new org.locationtech.jts.geom.Envelope(
                        LON0 + 55 * DEG, LON0 + 74 * DEG, LAT0 - 39 * DEG, LAT0 - 25 * DEG)), 0));
        assertSwathCutAtTheSamePlace(def, 55, 25, 20, 15);
    }

    @Test
    @STTM("SNAP-4412")
    public void swathOutsideTheRegionIsLeftOut() throws Exception {
        final Product sub = swathReader().readProductNodes(null, def(new Rectangle(0, 20, 30, 15), 1));
        try {
            assertNotNull(sub.getBand("Amplitude_VV"));
            assertNull(sub.getBand("i_IW2_VV"));
            assertEquals(30, sub.getSceneRasterWidth());
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void unsetLineTimesStayUnset() throws Exception {
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(p),
                        AbstractMetadata.last_line_time, AbstractMetadata.NO_METADATA_UTC);
                return p;
            }
        };
        final Product sub = reader.readProductNodes(null, def(new Rectangle(10, 20, 60, 40), 2));
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(FIRST_MJD * 86400.0, seconds(abs, AbstractMetadata.first_line_time), 1e-5);
            assertEquals(AbstractMetadata.NO_METADATA_UTC.getMJD(),
                    abs.getAttributeUTC(AbstractMetadata.last_line_time).getMJD(), 0);
        } finally {
            sub.dispose();
        }
    }

    /** The scene plus a layer of the same extent with pixels 1 / factor times the scene's (NISAR GUNW, RSLC B). */
    private static Reader layerReader(final int width, final int height, final boolean ownGeoCoding) {
        return new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                final Band layer = new Band("layer", ProductData.TYPE_FLOAT32, width, height);
                p.addBand(layer);
                if (ownGeoCoding) {
                    final double dx = DEG * W / width, dy = DEG * H / height;
                    try {
                        layer.setGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                                org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, width, height,
                                LON0 + (dx - DEG) / 2, LAT0 - (dy - DEG) / 2, dx, dy));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                return p;
            }
        };
    }

    @Test
    @STTM("SNAP-4412")
    public void aFinerLayerDoesNotBecomeTheScene() throws Exception {
        for (boolean ownGeoCoding : new boolean[]{true, false}) {
            final Product sub = layerReader(4 * W, 4 * H, ownGeoCoding).readProductNodes(null,
                    def(new Rectangle(40, 20, 30, 24), 1));
            try {
                assertEquals(30, sub.getSceneRasterWidth());
                assertEquals(24, sub.getSceneRasterHeight());
                assertEquals(30, sub.getBand("Amplitude_VV").getRasterWidth());
                assertEquals(120, sub.getBand("layer").getRasterWidth(), 4); // to a scene pixel
                assertEquals(96, sub.getBand("layer").getRasterHeight(), 4);
                final float[] px = new float[1];
                sub.getBand("layer").readPixels(0, 0, 1, 1, px);
                assertEquals(160, px[0] % 1000, 2);
                assertEquals(80, (int) (px[0] / 1000), 2);
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
                assertEquals(RANGE_SPACING, abs.getAttributeDouble(AbstractMetadata.range_spacing), 0);
                assertEquals(AZ_SPACING, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 0);
                assertEquals(30, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
                assertEquals(LON0 + 40 * DEG, sub.getSceneGeoCoding().getGeoPos(
                        new org.esa.snap.core.datamodel.PixelPos(0.5, 0.5), null).lon, 0.01 * DEG);
            } finally {
                sub.dispose();
            }
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void theSpacingFollowsALayerThatBecomesTheScene() throws Exception {
        final ProductSubsetDef def = def(new Rectangle(40, 20, 30, 24), 1);
        def.setNodeNames(new String[]{"layer"});
        final Product sub = layerReader(W / 4, H, true).readProductNodes(null, def);
        try {
            assertEquals(sub.getBand("layer").getRasterWidth(), sub.getSceneRasterWidth());
            assertEquals(7.5, sub.getSceneRasterWidth(), 1);
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(4 * RANGE_SPACING, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-3);
            assertEquals(AZ_SPACING, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 0);
            assertEquals(LTI, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 0);
        } finally {
            sub.dispose();
        }
    }

    /** A swath keeps the scene's spacing, however far the scene's sparse geocoding misjudges its pixels. */
    @Test
    @STTM("SNAP-4412")
    public void aSwathAloneKeepsTheSpacing() throws Exception {
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = super.readProductNodesImpl();
                final Band swath = new Band("i_IW2_VV", ProductData.TYPE_FLOAT32, 40, 30);
                p.addBand(swath);
                try { // from the scene's (40, 10), 1.13 of its pixels apart
                    swath.setGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                            org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, 40, 30,
                            LON0 + 40 * DEG, LAT0 - 10 * DEG, 1.13 * DEG, 1.13 * DEG));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return p;
            }
        };
        final ProductSubsetDef def = def(new Rectangle(50, 15, 20, 20), 1);
        def.setNodeNames(new String[]{"i_IW2_VV"});
        final Product sub = reader.readProductNodes(null, def);
        try {
            assertEquals(sub.getBand("i_IW2_VV").getRasterWidth(), sub.getSceneRasterWidth());
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(RANGE_SPACING, abs.getAttributeDouble(AbstractMetadata.range_spacing), 0);
            assertEquals(AZ_SPACING, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 0);
            assertEquals(LTI, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 0);
        } finally {
            sub.dispose();
        }
    }

    /** Alone, a layer coarser or finer than the scene is the scene: its size, corners, spacing and near range. */
    @Test
    @STTM("SNAP-4412")
    public void aLayerAloneIsTheSceneWhateverItsSize() throws Exception {
        final Rectangle region = new Rectangle(W / 10, H / 10, W * 8 / 10, H * 8 / 10); // finer: more than W x H pixels
        for (double finer : new double[]{0.25, 4}) {
            final ProductSubsetDef def = def(region, 1);
            def.setNodeNames(new String[]{"layer"});
            final Product sub = layerReader((int) (finer * W), (int) (finer * H), true).readProductNodes(null, def);
            try {
                final Band layer = sub.getBand("layer");
                assertEquals(layer.getRasterSize(), sub.getSceneRasterSize());
                assertEquals(finer * region.width, layer.getRasterWidth(), Math.max(2, finer));
                assertEquals(finer * region.height, layer.getRasterHeight(), Math.max(2, finer));
                assertNull(sub.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE));
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
                assertEquals(RANGE_SPACING / finer, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-3);
                assertEquals(AZ_SPACING / finer, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-3);
                assertEquals(LTI / finer, abs.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-6);
                // near range is on the right
                assertEquals(NEAR_RANGE + (W - region.x - region.width) * RANGE_SPACING,
                        abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 0.01);
                assertEquals(LON0 + (region.x + region.width) * DEG,
                        abs.getAttributeDouble(AbstractMetadata.last_near_long), 5 * DEG);
                assertEquals(LAT0 - (region.y + region.height) * DEG,
                        abs.getAttributeDouble(AbstractMetadata.last_near_lat), 5 * DEG);
            } finally {
                sub.dispose();
            }
        }
    }

    /** One pixel has no outline to place a region on: it failed the subset of all the other bands too. */
    @Test
    @STTM("SNAP-4412")
    public void aSinglePixelRasterDoesNotFailTheSubset() throws Exception {
        final ProductSubsetDef def = def(new Rectangle(40, 20, 30, 24), 1);
        def.setNodeNames(new String[]{"Amplitude_VV"});
        final Product sub = layerReader(1, 1, true).readProductNodes(null, def);
        try {
            assertEquals(30, sub.getBand("Amplitude_VV").getRasterWidth());
        } finally {
            sub.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void aOneLineImageKeepsItsTimes() throws Exception {
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = new Product("line", "SLC", W, 1);
                p.addBand("Amplitude_VV", ProductData.TYPE_FLOAT32);
                final MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
                for (String name : new String[]{AbstractMetadata.first_line_time, AbstractMetadata.last_line_time}) {
                    AbstractMetadata.setAttribute(abs, name, new ProductData.UTC(FIRST_MJD));
                }
                AbstractMetadata.setAttribute(abs, AbstractMetadata.radar_frequency, 5405.0);
                return p;
            }
        };
        final Product sub = reader.readProductNodes(null, def(new Rectangle(10, 0, 30, 1), 1));
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(FIRST_MJD * 86400, seconds(abs, AbstractMetadata.first_line_time), 1e-5);
            assertEquals(FIRST_MJD * 86400, seconds(abs, AbstractMetadata.last_line_time), 1e-5);
        } finally {
            sub.dispose();
        }
    }

    private static final double SWATH_FIRST_MJD = 7000.6, SWATH_NEAR_RANGE = 810000;

    /** {@link #swathReader()} with the metadata Sentinel-1 has per swath: its own first line and near range. */
    private static Reader annotatedSwathReader() {
        final Reader swaths = swathReader();
        return new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = swaths.readProductNodesImpl();
                final MetadataElement band = new MetadataElement("Band_IW2_VV");
                band.setAttributeUTC(AbstractMetadata.first_line_time, new ProductData.UTC(SWATH_FIRST_MJD));
                band.setAttributeDouble(AbstractMetadata.line_time_interval, LTI);
                band.setAttributeDouble(AbstractMetadata.slant_range_to_first_pixel, SWATH_NEAR_RANGE);
                AbstractMetadata.getAbstractedMetadata(p).addElement(band);
                return p;
            }
        };
    }

    /** The calibration and noise vectors of a swath count its own pixels: so must the offset of a swath cut alone. */
    @Test
    @STTM("SNAP-4412")
    public void aSwathAloneIsDescribedInItsOwnPixels() throws Exception {
        final ProductSubsetDef def = def(new Rectangle(55, 25, 20, 15), 1);
        def.setNodeNames(new String[]{"i_IW2_VV", "incident_angle"});
        final Product sub = annotatedSwathReader().readProductNodes(null, def);
        try {
            final Band swath = sub.getBand("i_IW2_VV");
            final float[] px = new float[1];
            swath.readPixels(0, 0, 1, 1, px);
            final int x = Math.round(px[0]) % 1000, y = Math.round(px[0]) / 1000;
            assertEquals(15, x, 1);
            assertEquals(15, y, 1);
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(new java.awt.Point(x, y), eu.esa.sar.commons.Sentinel1Utils.getSubsetOffset(abs, "IW2", "VV"));
            assertEquals(SWATH_FIRST_MJD * 86400 + y * LTI, seconds(abs, AbstractMetadata.first_line_time), 0.1 * LTI);
            assertEquals(SWATH_FIRST_MJD * 86400 + (y + swath.getRasterHeight() - 1) * LTI,
                    seconds(abs, AbstractMetadata.last_line_time), 0.1 * LTI);
            // near range is on the right
            assertEquals(SWATH_NEAR_RANGE + (60 - x - swath.getRasterWidth()) * RANGE_SPACING,
                    abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 0.01);
            assertEquals("the scene's grid is the swath's", x + 3,
                    sub.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE).getPixelDouble(3.5, 2.5), 0.01);
        } finally {
            sub.dispose();
        }
    }

    /** Bursts of 15 lines that start every 12 line times: a line's time counts from its own burst's start. */
    @Test
    @STTM("SNAP-4412")
    public void theLineTimesOfASwathFollowItsBursts() throws Exception {
        final Reader swaths = annotatedSwathReader();
        final Reader reader = new Reader(false) {
            @Override
            protected Product readProductNodesImpl() {
                final Product p = swaths.readProductNodesImpl();
                AbstractMetadata.getAbstractedMetadata(p).getElement("Band_IW2_VV")
                        .setAttributeString(AbstractMetadata.annotation, "iw2.xml");
                MetadataElement elem = AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot());
                for (String name : new String[]{"annotation", "iw2.xml", "product", "swathTiming"}) {
                    final MetadataElement child = new MetadataElement(name);
                    elem.addElement(child);
                    elem = child;
                }
                elem.setAttributeString("linesPerBurst", "15");
                final MetadataElement bursts = new MetadataElement("burstList");
                elem.addElement(bursts);
                for (int b = 0; b < 3; b++) {
                    final MetadataElement burst = new MetadataElement("burst" + b);
                    burst.setAttributeString("azimuthTime", ProductData.UTC.createDateFormat(
                            "yyyy-MM-dd'T'HH:mm:ss").format(new ProductData.UTC(SWATH_FIRST_MJD).getAsDate()) + String.format(
                            java.util.Locale.ROOT, ".%06d", Math.round(b * 12 * LTI * 1e6)));
                    bursts.addElement(burst);
                }
                return p;
            }
        };
        for (int[] rows : new int[][]{{25, 5}, {36, 5}, {20, 25}, {23, 3}}) { // in one burst, and across bursts
            final ProductSubsetDef def = def(new Rectangle(55, rows[0], 20, rows[1]), 1);
            def.setNodeNames(new String[]{"i_IW2_VV"});
            final Product sub = reader.readProductNodes(null, def);
            try {
                final float[] px = new float[1];
                sub.getBand("i_IW2_VV").readPixels(0, 0, 1, 1, px);
                double first = Double.MAX_VALUE, last = 0;
                for (int k = 0; k < sub.getSceneRasterHeight(); k++) {
                    final int line = Math.round(px[0]) / 1000 + k;
                    final double time = SWATH_FIRST_MJD * 86400 + (line / 15 * 12 + line % 15) * LTI;
                    first = Math.min(first, time);
                    last = Math.max(last, time);
                }
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
                assertEquals("first of " + rows[0], first, seconds(abs, AbstractMetadata.first_line_time), 1e-4);
                assertEquals("last of " + rows[0], last, seconds(abs, AbstractMetadata.last_line_time), 1e-4);
            } finally {
                sub.dispose();
            }
        }
    }

    /** Beside the scene, or another swath, a swath keeps its own offset, also through a later subset. */
    @Test
    @STTM("SNAP-4412")
    public void everySwathKeepsItsOwnOffset() throws Exception {
        final Product sub = annotatedSwathReader().readProductNodes(null, def(new Rectangle(55, 25, 20, 15), 1));
        try {
            final float[] px = new float[1];
            sub.getBand("i_IW2_VV").readPixels(0, 0, 1, 1, px);
            final int x = Math.round(px[0]) % 1000, y = Math.round(px[0]) / 1000;
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
            assertEquals(55, abs.getAttributeInt(AbstractMetadata.subset_offset_x));
            assertEquals(25, abs.getAttributeInt(AbstractMetadata.subset_offset_y));
            assertEquals(new java.awt.Point(x, y), eu.esa.sar.commons.Sentinel1Utils.getSubsetOffset(abs, "IW2", "VV"));
            assertEquals("a band without its own", new java.awt.Point(55, 25),
                    eu.esa.sar.commons.Sentinel1Utils.getSubsetOffset(abs, "IW1", "VV"));
            abs.setAttributeInt(AbstractMetadata.subset_offset_x, 58);
            assertEquals(new java.awt.Point(x + 3, y), eu.esa.sar.commons.Sentinel1Utils.getSubsetOffset(abs, "IW2", "VV"));
        } finally {
            sub.dispose();
        }
    }

    /** Selected without a region, a layer of another size is the scene as it is with one: whole, spacing and grids. */
    @Test
    @STTM("SNAP-4412")
    public void aLayerSelectedWithoutARegionIsTheScene() throws Exception {
        for (double finer : new double[]{0.25, 2}) {
            final int w = (int) (finer * W), h = (int) (finer * H);
            final ProductSubsetDef def = new ProductSubsetDef();
            def.setNodeNames(new String[]{"layer", "incident_angle"});
            final Product sub = layerReader(w, h, true).readProductNodes(null, def);
            try {
                assertEquals(w, sub.getSceneRasterWidth());
                assertEquals(h, sub.getSceneRasterHeight());
                assertEquals(w, sub.getBand("layer").getRasterWidth());
                assertEquals(h, sub.getBand("layer").getRasterHeight());
                final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sub);
                assertEquals(RANGE_SPACING / finer, abs.getAttributeDouble(AbstractMetadata.range_spacing), 0.02);
                assertEquals(AZ_SPACING / finer, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 0.02);
                assertEquals(w, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
                assertIncidenceOfTheScene(sub, 0, finer);
            } finally {
                sub.dispose();
            }
        }
    }

    /** The scene's grids are sampled in the scene's pixels: a layer that becomes the scene needs them in its own. */
    @Test
    @STTM("SNAP-4412")
    public void theGridsFollowALayerThatBecomesTheScene() throws Exception {
        for (double finer : new double[]{0.25, 2}) {
            final ProductSubsetDef def = def(new Rectangle(40, 20, 32, 24), 1);
            def.setNodeNames(new String[]{"layer", "incident_angle"});
            final Product sub = layerReader((int) (finer * W), (int) (finer * H), true).readProductNodes(null, def);
            try {
                final float[] px = new float[1];
                sub.getBand("layer").readPixels(0, 0, 1, 1, px);
                assertIncidenceOfTheScene(sub, Math.round(px[0]) % 1000, finer);
            } finally {
                sub.dispose();
            }
        }
    }

    /** The incidence angle falls from 40 at the scene's x = 0 to 30 at x = W - 1. */
    private static void assertIncidenceOfTheScene(final Product sub, final int firstColumn, final double finer) {
        final TiePointGrid grid = sub.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE);
        assertEquals(sub.getSceneRasterWidth(), grid.getRasterWidth());
        for (double x : new double[]{1.5, sub.getSceneRasterWidth() - 1.5}) {
            assertEquals(40 - 10 * (firstColumn + x) / finer / (W - 1), grid.getPixelDouble(x, 1.5), 0.05);
        }
    }
}
