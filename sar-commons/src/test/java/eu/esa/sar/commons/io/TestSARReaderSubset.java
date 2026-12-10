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
    private static final class Reader extends SARReader {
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
}
