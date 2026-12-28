/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.sicd.EcefOrbitPropagator;
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdOrbit;
import eu.esa.sar.commons.sicd.SicdProjection;
import eu.esa.sar.commons.sicd.SicdRadiometric;
import eu.esa.sar.commons.sicd.ZeroDopplerGeometry;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.dem.dataio.EarthGravitationalModel96;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.jdom2.Document;
import org.junit.Test;

import java.awt.Rectangle;
import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.*;

public class TestInversePFAOp {

    static final String R_LOOKING = "umbra05_20230508_sicd.xml";
    static final String L_LOOKING = "umbra09_20250109_sicd.xml";

    static MetadataElement sicdTree(String resource) throws Exception {
        try (InputStream in = TestInversePFAOp.class.getResourceAsStream(resource)) {
            assertNotNull(resource, in);
            Document doc = XMLSupport.LoadXML(in);
            MetadataElement tmp = new MetadataElement("tmp");
            AbstractMetadataIO.AddXMLMetadata(doc.getRootElement(), tmp);
            MetadataElement sicd = tmp.getElement("SICD");
            tmp.removeElement(sicd);
            return sicd;
        }
    }

    /**
     * PFA source in the native reader's layout whose i band holds the source x index and q band the source y
     * index, so each resampled output pixel reports the source position it was interpolated from.
     */
    static Product coordinateSource(String resource) throws Exception {
        return coordinateSource(resource, false);
    }

    /**
     * As {@link #coordinateSource(String)}; the SICD's ValidData polygon is dropped unless {@code keepValidData}, so
     * that geometry tests see the whole image.
     */
    static Product coordinateSource(String resource, boolean keepValidData) throws Exception {
        MetadataElement sicdElem = sicdTree(resource);
        MetadataElement imageData = sicdElem.getElement("ImageData");
        if (!keepValidData && imageData.getElement("ValidData") != null) {
            imageData.removeElement(imageData.getElement("ValidData"));
        }
        SicdMetadata s = new SicdMetadata(sicdElem);
        int w = s.numRows(), h = s.numCols();
        Product p = new Product("src", "SICD", w, h);
        VirtualBand i = new VirtualBand("i_VV", ProductData.TYPE_FLOAT32, w, h, "X - 0.5");
        i.setUnit(Unit.REAL);
        p.addBand(i);
        VirtualBand q = new VirtualBand("q_VV", ProductData.TYPE_FLOAT32, w, h, "Y - 0.5");
        q.setUnit(Unit.IMAGINARY);
        p.addBand(q);
        MetadataElement abs = AbstractMetadata.addAbstractedMetadataHeader(p.getMetadataRoot());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.algorithm, "PFA");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.mds1_tx_rx_polar, "VV");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setOrbitStateVectors(abs, SicdOrbit.stateVectors(s));
        AbstractMetadata.addOriginalProductMetadata(p.getMetadataRoot()).addElement(sicdElem);
        return p;
    }

    private static File flatDemDir;
    private static final Map<String, File> FLAT_DEMS = new HashMap<>();
    private static final double FLAT_DEM_PIXEL_DEG = 0.005;

    /**
     * External DEM flat at the SICD scene centre height over the SICD footprint, written once per SICD per JVM (other
     * test classes use it too, so it outlives any one class) and deleted at exit. Its heights are ellipsoidal and the
     * reformat reads them without the EGM, so the geometry is that of a flat scene at the SCP height, which is what
     * {@link #expectedSource} and {@link #targetPixelOf} assume.
     */
    static File flatDem(SicdMetadata s) throws Exception {
        return flatDem(s, s.scpLlh()[2], 0);
    }

    /** DEM flat at {@code height} over the SICD footprint moved north by {@code latOffset} degrees. */
    static synchronized File flatDem(SicdMetadata s, double height, double latOffset) throws Exception {
        final double[] scp = s.scpLlh();
        final String key = scp[0] + "," + scp[1] + "," + height + "," + latOffset;
        File f = FLAT_DEMS.get(key);
        if (f == null) {
            double latMin = 90, latMax = -90, lonMin = 180, lonMax = -180;
            for (double[] c : s.imageCorners()) {
                latMin = Math.min(latMin, c[0]);
                latMax = Math.max(latMax, c[0]);
                lonMin = Math.min(lonMin, c[1]);
                lonMax = Math.max(lonMax, c[1]);
            }
            latMin += latOffset;
            latMax += latOffset + 0.05;
            lonMin -= 0.05;
            final int w = (int) Math.ceil((lonMax + 0.05 - lonMin) / FLAT_DEM_PIXEL_DEG);
            final int h = (int) Math.ceil((latMax - (latMin - 0.05)) / FLAT_DEM_PIXEL_DEG);
            final Product dem = new Product("flat", "DEM", w, h);
            final float[] data = new float[w * h];
            Arrays.fill(data, (float) height);
            dem.addBand("elevation", ProductData.TYPE_FLOAT32).setRasterData(ProductData.createInstance(data));
            dem.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, w, h, lonMin, latMax,
                    FLAT_DEM_PIXEL_DEG, FLAT_DEM_PIXEL_DEG, 0.0, 0.0));
            if (flatDemDir == null) {
                final File dir = Files.createTempDirectory("inversepfa-dem").toFile();
                Runtime.getRuntime().addShutdownHook(new Thread(() -> FileUtils.deleteTree(dir)));
                flatDemDir = dir;
            }
            f = new File(flatDemDir, "flat" + FLAT_DEMS.size() + ".dim");
            ProductIO.writeProduct(dem, f, "BEAM-DIMAP", false);
            dem.dispose();
            FLAT_DEMS.put(key, f);
        }
        return f;
    }

    static Product reformat(Product src) throws Exception {
        return reformat(src, true);
    }

    static Product reformat(Product src, boolean trimFadedEdges) throws Exception {
        InversePFAOp op = new InversePFAOp();
        op.setSourceProduct(src);
        MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(src);
        MetadataElement sicd = orig == null ? null : orig.getElement("SICD");
        if (sicd != null) {   // without SICD metadata the operator refuses the source before it needs a DEM
            op.setParameter("demName", "External DEM");
            op.setParameter("externalDEMFile", flatDem(new SicdMetadata(sicd)));
            op.setParameter("externalDEMNoDataValue", -32768.0);
            op.setParameter("externalDEMApplyEGM", false);
        }
        op.setParameter("trimFadedEdges", trimFadedEdges);
        return op.getTargetProduct();
    }

    static Product reformatWithDem(Product src, String demName, File demFile, Boolean applyEgm) {
        InversePFAOp op = new InversePFAOp();
        op.setSourceProduct(src);
        op.setParameter("demName", demName);
        if (demFile != null) {
            op.setParameter("externalDEMFile", demFile);
        }
        op.setParameter("externalDEMNoDataValue", -32768.0);
        if (applyEgm != null) {
            op.setParameter("externalDEMApplyEGM", applyEgm);
        }
        op.setParameter("trimFadedEdges", false);
        return op.getTargetProduct();
    }

    static float sample(Band b, int x, int y) {
        return b.getSourceImage().getData(new Rectangle(x, y, 1, 1)).getSampleFloat(x, y, 0);
    }

    static double sec(ProductData.UTC t, SicdMetadata s) {
        return (t.getMJD() - s.collectStart().getMJD()) * 86400.0;
    }

    /** Independent expectation: target pixel → (t, R) → scene at SCP height → SICD pixel → source (x, y). */
    static double[] expectedSource(Product tgt, SicdMetadata s, int x, int y) {
        return expectedSource(tgt, s, x, y, s.scpLlh()[2]);
    }

    /** As {@link #expectedSource(Product, SicdMetadata, int, int)} for a flat scene at height h. */
    static double[] expectedSource(Product tgt, SicdMetadata s, int x, int y, double h) {
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);
        double t = sec(abs.getAttributeUTC(AbstractMetadata.first_line_time), s)
                + y * abs.getAttributeDouble(AbstractMetadata.line_time_interval);
        double r = abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel)
                + x * abs.getAttributeDouble(AbstractMetadata.range_spacing);
        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double[] scene = ZeroDopplerGeometry.groundPoint(o.state(t), r, h, s.scpEcf());
        double[] rc = new SicdProjection(s).sceneToImage(scene);
        return new double[]{rc[0], s.colReversedInTime() ? s.numCols() - 1 - rc[1] : rc[1]};
    }

    /** Target pixel (x, y) at which the SICD pixel (row, col) lands. */
    static int[] targetPixelOf(Product tgt, SicdMetadata s, double row, double col) {
        return targetPixelOf(tgt, s, row, col, s.scpLlh()[2]);
    }

    /** As {@link #targetPixelOf(Product, SicdMetadata, double, double)} for a flat scene at height h. */
    static int[] targetPixelOf(Product tgt, SicdMetadata s, double row, double col, double h) {
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);
        double[] scene = new SicdProjection(s).imageToHae(row, col, h);
        EcefOrbitPropagator o = SicdOrbit.propagator(s);
        double tzd = SicdOrbit.zeroDopplerTime(o, scene, s.scpTime());
        double[] st = o.state(tzd);
        double r = Math.sqrt(Math.pow(scene[0] - st[0], 2) + Math.pow(scene[1] - st[1], 2) + Math.pow(scene[2] - st[2], 2));
        double x = (r - abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel))
                / abs.getAttributeDouble(AbstractMetadata.range_spacing);
        double y = (tzd - sec(abs.getAttributeUTC(AbstractMetadata.first_line_time), s))
                / abs.getAttributeDouble(AbstractMetadata.line_time_interval);
        return new int[]{(int) Math.round(x), (int) Math.round(y)};
    }

    private static void assertResampledFromMappedSource(String resource) throws Exception {
        Product src = coordinateSource(resource);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        Product tgt = reformat(src);
        Band i = tgt.getBand("i_VV"), q = tgt.getBand("q_VV");
        int[] scp = s.scpPixel();
        double[][] sicdPixels = {{scp[0], scp[1]}, {1000.3, 2000.7}, {s.numRows() - 1500, s.numCols() - 2500},
                {s.numRows() / 3.0 + 7, s.numCols() * 0.8 + 9}};
        for (double[] rc : sicdPixels) {
            int[] xy = targetPixelOf(tgt, s, rc[0], rc[1]);
            double[] e = expectedSource(tgt, s, xy[0], xy[1]);
            String msg = resource + " target " + xy[0] + "," + xy[1];
            assertEquals(msg + " source x", e[0], sample(i, xy[0], xy[1]), 0.05);
            assertEquals(msg + " source y", e[1], sample(q, xy[0], xy[1]), 0.05);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void resamplesFromMappedSourcePositionRightLooking() throws Exception {
        assertResampledFromMappedSource(R_LOOKING);
    }

    @Test
    @STTM("SNAP-4345")
    public void resamplesFromMappedSourcePositionLeftLookingFlipped() throws Exception {
        assertResampledFromMappedSource(L_LOOKING);
    }

    @Test
    @STTM("SNAP-4345")
    public void targetIsZeroDopplerSlcWithConsistentMetadata() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        Product tgt = reformat(src);
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(tgt);

        assertNotEquals("PFA", abs.getAttributeString(AbstractMetadata.algorithm));
        assertEquals("COMPLEX", abs.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        assertEquals(0, abs.getAttributeInt(AbstractMetadata.srgr_flag));
        // SICD ARP times are already monostatic-equivalent: geocoders must not add the R/c bistatic delay (~15 m)
        assertEquals(1, abs.getAttributeInt(AbstractMetadata.bistatic_correction_applied, 0));
        assertEquals(s.rowSampleSpacing(), abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-9);
        assertEquals(s.colSampleSpacing(), abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-9);
        assertEquals(tgt.getSceneRasterWidth(), abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
        assertEquals(tgt.getSceneRasterHeight(), abs.getAttributeInt(AbstractMetadata.num_output_lines));
        assertTrue(tgt.getSceneRasterWidth() > s.numRows() / 2 && tgt.getSceneRasterHeight() > s.numCols() / 2);

        // OSVs cover the output zero-Doppler time span with margin
        OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(abs);
        double first = sec(abs.getAttributeUTC(AbstractMetadata.first_line_time), s);
        double last = sec(abs.getAttributeUTC(AbstractMetadata.last_line_time), s);
        assertEquals(last - first, (tgt.getSceneRasterHeight() - 1) * abs.getAttributeDouble(AbstractMetadata.line_time_interval), 1e-6);
        assertTrue(sec(osv[0].time, s) <= first - 5 && sec(osv[osv.length - 1].time, s) >= last + 5);

        // the SCP lands where the zero-Doppler geometry says, and the TPGs agree there
        int[] scpXY = targetPixelOf(tgt, s, s.scpPixel()[0], s.scpPixel()[1]);
        GeoPos gp = tgt.getSceneGeoCoding().getGeoPos(new PixelPos(scpXY[0] + 0.5, scpXY[1] + 0.5), null);
        assertEquals(s.scpLlh()[0], gp.lat, 2e-5);
        assertEquals(s.scpLlh()[1], gp.lon, 2e-5);
        TiePointGrid inc = tgt.getTiePointGrid("incident_angle");
        // incidence of the squinted imaging geometry (COA), not the zero-Doppler one (~35.8° here)
        assertEquals(s.incidenceAng(), inc.getPixelDouble(scpXY[0] + 0.5, scpXY[1] + 0.5), 0.02);
        TiePointGrid srt = tgt.getTiePointGrid("slant_range_time");
        double r = abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel)
                + scpXY[0] * abs.getAttributeDouble(AbstractMetadata.range_spacing);
        assertEquals(2 * r / 299792458.0 * 1e9, srt.getPixelDouble(scpXY[0] + 0.5, scpXY[1] + 0.5), 1.0);

        SicdRadiometric rad = new SicdRadiometric(s);
        assertEquals(rad.beta0(0, 0), tgt.getTiePointGrid("beta0_scale").getPixelDouble(scpXY[0] + 0.5, scpXY[1] + 0.5),
                1e-3 * rad.beta0(0, 0));
        assertEquals(rad.sigma0(0, 0), tgt.getTiePointGrid("sigma0_scale").getPixelDouble(scpXY[0] + 0.5, scpXY[1] + 0.5),
                1e-3 * rad.sigma0(0, 0));
        assertNotNull(tgt.getTiePointGrid("gamma0_scale"));
        assertNotNull(tgt.getBand("Intensity_VV"));
    }

    @Test
    @STTM("SNAP-4345")
    public void constantSourceKeepsAmplitude() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        ((VirtualBand) src.getBand("i_VV")).setExpression("3.0");
        ((VirtualBand) src.getBand("q_VV")).setExpression("-4.0");
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        Product tgt = reformat(src);
        int[] xy = targetPixelOf(tgt, s, 2000.5, 3000.5);
        assertEquals(3.0, sample(tgt.getBand("i_VV"), xy[0], xy[1]), 1e-4);
        assertEquals(-4.0, sample(tgt.getBand("q_VV"), xy[0], xy[1]), 1e-4);
    }

    /** Fade widths at the low-x, high-x, low-y and high-y source edges: all different, to catch swapped or flipped sides. */
    private static final int[] RAMPS = {300, 450, 350, 500};

    /** Source whose amplitude fades to zero over RAMPS pixels at its edges (power falls as its square). */
    private static Product fadedSource(String resource) throws Exception {
        Product src = coordinateSource(resource);
        int w = src.getSceneRasterWidth(), h = src.getSceneRasterHeight();
        String fade = "min(1, X / " + RAMPS[0] + ") * min(1, (" + w + " - X) / " + RAMPS[1] + ") * min(1, Y / " + RAMPS[2]
                + ") * min(1, (" + h + " - Y) / " + RAMPS[3] + ")";
        ((VirtualBand) src.getBand("i_VV")).setExpression(fade);
        ((VirtualBand) src.getBand("q_VV")).setExpression("0");
        return src;
    }

    /** i at the target pixel where source raster pixel (x, y) lands; 0 (no-data) when that is outside the target grid. */
    private static float iAtSource(Product tgt, SicdMetadata s, double x, double y) {
        double col = s.colReversedInTime() ? s.numCols() - 1 - y : y;
        int[] xy = targetPixelOf(tgt, s, x, col);
        if (xy[0] < 0 || xy[1] < 0 || xy[0] >= tgt.getSceneRasterWidth() || xy[1] >= tgt.getSceneRasterHeight()) {
            return 0f;
        }
        return sample(tgt.getBand("i_VV"), xy[0], xy[1]);
    }

    /**
     * With the default 1 dB threshold each edge is trimmed to 0.891 of its ramp (amplitude^2 = 10^-0.1). Points at
     * 0.8 of a ramp are therefore trimmed; on the untrimmed product they keep amplitude 0.8.
     */
    private static void assertFadedEdgesTrimmed(String resource) throws Exception {
        Product src = fadedSource(resource);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        int w = src.getSceneRasterWidth(), h = src.getSceneRasterHeight();
        Product tgt = reformat(src);
        double[][] faded = {{0.8 * RAMPS[0], h / 2.0}, {w - 0.8 * RAMPS[1], h / 2.0},
                {w / 2.0, 0.8 * RAMPS[2]}, {w / 2.0, h - 0.8 * RAMPS[3]}};
        double[][] kept = {{RAMPS[0] + 50, h / 2.0}, {w - RAMPS[1] - 50, h / 2.0},
                {w / 2.0, RAMPS[2] + 50}, {w / 2.0, h - RAMPS[3] - 50}};
        for (int k = 0; k < 4; k++) {
            assertEquals(resource + " faded edge " + k + " is no-data", 0f, iAtSource(tgt, s, faded[k][0], faded[k][1]), 0f);
            assertEquals(resource + " interior near edge " + k, 1f, iAtSource(tgt, s, kept[k][0], kept[k][1]), 1e-3);
        }
        // the corners of the valid window are the extreme points of the grid: all must be inside it, with full data
        double[][] windowCorners = {{RAMPS[0] + 50, RAMPS[2] + 50}, {w - RAMPS[1] - 50, RAMPS[2] + 50},
                {RAMPS[0] + 50, h - RAMPS[3] - 50}, {w - RAMPS[1] - 50, h - RAMPS[3] - 50}};
        for (double[] c : windowCorners) {
            assertEquals(resource + " valid-window corner " + c[0] + "," + c[1], 1f, iAtSource(tgt, s, c[0], c[1]), 1e-3);
        }
        // the zero-Doppler grid is the bounding box of the rotated valid window: its corners map to source positions
        // outside the window, which must be no-data, not faded data
        int tw = tgt.getSceneRasterWidth(), th = tgt.getSceneRasterHeight();
        int outside = 0;
        for (int[] c : new int[][]{{0, 0}, {tw - 1, 0}, {0, th - 1}, {tw - 1, th - 1}}) {
            double[] e = expectedSource(tgt, s, c[0], c[1]);
            boolean in = e[0] >= RAMPS[0] && e[0] <= w - RAMPS[1] && e[1] >= RAMPS[2] && e[1] <= h - RAMPS[3];
            boolean out = e[0] < 0.85 * RAMPS[0] || e[0] > w - 0.85 * RAMPS[1] || e[1] < 0.85 * RAMPS[2] || e[1] > h - 0.85 * RAMPS[3];
            float v = sample(tgt.getBand("i_VV"), c[0], c[1]);
            if (out) {
                outside++;
                assertEquals(resource + " corner " + c[0] + "," + c[1] + " (source " + e[0] + "," + e[1] + ")", 0f, v, 0f);
            } else if (in) {
                assertEquals(resource + " corner " + c[0] + "," + c[1], 1f, v, 1e-3);
            }
        }
        assertTrue(resource + " some grid corner lies outside the valid window", outside > 0);

        Product untrimmed = reformat(fadedSource(resource), false);
        assertTrue(resource + " trimmed grid is smaller", tgt.getSceneRasterWidth() < untrimmed.getSceneRasterWidth()
                && tgt.getSceneRasterHeight() < untrimmed.getSceneRasterHeight());
        for (int k = 0; k < 4; k++) {
            assertEquals(resource + " untrimmed keeps faded edge " + k, 0.8,
                    iAtSource(untrimmed, s, faded[k][0], faded[k][1]), 0.01);
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void trimsFadedEdgesRightLooking() throws Exception {
        assertFadedEdgesTrimmed(R_LOOKING);
    }

    @Test
    @STTM("SNAP-4345")
    public void trimsFadedEdgesLeftLookingFlipped() throws Exception {
        assertFadedEdgesTrimmed(L_LOOKING);
    }

    @Test
    @STTM("SNAP-4345")
    public void unfadedSourceKeepsTheFullGrid() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        ((VirtualBand) src.getBand("i_VV")).setExpression("3.0");
        ((VirtualBand) src.getBand("q_VV")).setExpression("-4.0");
        Product trimmed = reformat(src);
        Product full = reformat(src, false);
        assertEquals(full.getSceneRasterWidth(), trimmed.getSceneRasterWidth());
        assertEquals(full.getSceneRasterHeight(), trimmed.getSceneRasterHeight());
    }

    @Test
    @STTM("SNAP-4345")
    public void refusesNonPfaSource() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        AbstractMetadata.setAttribute(AbstractMetadata.getAbstractedMetadata(src), AbstractMetadata.algorithm, "RMA");
        try {
            reformat(src);
            fail("expected OperatorException");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("PFA"));
        }
    }

    /** Calibration grids follow the SICD polynomials far from the SCP, on the flipped (left-looking) layout. */
    @Test
    @STTM("SNAP-4345")
    public void calibrationGridsFollowSicdPolynomialsAwayFromScp() throws Exception {
        Product src = coordinateSource(L_LOOKING);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        Product tgt = reformat(src);
        SicdRadiometric rad = new SicdRadiometric(s);
        int[] scp = s.scpPixel();
        for (double[] rc : new double[][]{{s.numRows() - 1500, s.numCols() - 2500}, {1500, 2500}}) {
            int[] xy = targetPixelOf(tgt, s, rc[0], rc[1]);
            double xrow = (rc[0] - scp[0]) * s.rowSampleSpacing(), ycol = (rc[1] - scp[1]) * s.colSampleSpacing();
            for (String g : new String[]{"beta0_scale", "sigma0_scale"}) {
                double expected = g.startsWith("beta") ? rad.beta0(xrow, ycol) : rad.sigma0(xrow, ycol);
                double actual = tgt.getTiePointGrid(g).getPixelDouble(xy[0] + 0.5, xy[1] + 0.5);
                assertEquals(g + " at SICD " + rc[0] + "," + rc[1], expected, actual, 1e-4 * expected);
            }
        }
        // the range dependence is large enough over the image to catch an orientation error
        assertTrue(Math.abs(rad.sigma0(3000, 0) / rad.sigma0(-3000, 0) - 1) > 10e-4);
    }

    /** Rounding-level skew (Madrid 2023-08-07 has Row DeltaKCOA = -1.4e-14 cycles/m) is treated as none. */
    @Test
    @STTM("SNAP-4345")
    public void acceptsRoundingLevelSpectralSkew() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD").getElement("Grid").getElement("Row")
                .getElement("DeltaKCOAPoly").getElement("Coef").setAttributeString("Coef", "-1.4210854715202004e-14");
        assertNotNull(reformat(src).getBand("i_VV"));
    }

    /** A non-zero DeltaKCOA needs a Grid.Sgn-dependent deskew that no available SICD exercises: refuse it. */
    @Test
    @STTM("SNAP-4345")
    public void refusesSicdWithSpectralSkew() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        MetadataElement dk = AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD")
                .getElement("Grid").getElement("Col").getElement("DeltaKCOAPoly");
        dk.getElement("Coef").setAttributeString("Coef", "0.05"); // parsed XML keeps values as text
        try {
            reformat(src);
            fail("expected OperatorException");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("DeltaKCOA"));
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void refusesSourceWithoutSicdMetadata() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(src);
        orig.removeElement(orig.getElement("SICD"));
        try {
            reformat(src);
            fail("expected OperatorException");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("SICD"));
        }
    }

    @Test
    public void operatorMetadata() {
        OperatorMetadata md = InversePFAOp.class.getAnnotation(OperatorMetadata.class);
        assertEquals("Inverse-PFA", md.alias());
        assertEquals("Radar/SAR Utilities/Reformat", md.category());
        assertNotNull(new InversePFAOp.Spi().createOperator());
    }

    /** The SCP's target pixel samples the source where a flat scene at height h puts it. */
    private static void assertScpMappedAtHeight(Product tgt, SicdMetadata s, double h) {
        int[] scp = s.scpPixel();
        int[] xy = targetPixelOf(tgt, s, scp[0], scp[1], h);
        double[] e = expectedSource(tgt, s, xy[0], xy[1], h);
        assertEquals("source x at height " + h, e[0], sample(tgt.getBand("i_VV"), xy[0], xy[1]), 0.05);
        assertEquals("source y at height " + h, e[1], sample(tgt.getBand("q_VV"), xy[0], xy[1]), 0.05);
    }

    private static double geoidAtScp(SicdMetadata s) throws Exception {
        return EarthGravitationalModel96.instance().getEGM(s.scpLlh()[0], s.scpLlh()[1]);
    }

    @Test
    @STTM("SNAP-4345")
    public void externalDemHeightsGetTheGeoidByDefault() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        // orthometric heights that put the SCP back at its ellipsoidal height once the geoid is added
        double hRef = s.scpLlh()[2], n = geoidAtScp(s);
        assertTrue("geoid " + n, Math.abs(n) > 10);
        Product tgt = reformatWithDem(src, "External DEM", flatDem(s, hRef - n, 0), null);
        assertScpMappedAtHeight(tgt, s, hRef);
        tgt.dispose();
        src.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void demWithoutDataAtALowSceneFallsBackToTheGeoid() throws Exception {
        Product src = coordinateSource(R_LOOKING);   // Miami: SCP height 0.3 m, geoid about -25 m
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        Product tgt = reformatWithDem(src, "External DEM", flatDem(s, 100, 1.0), false);
        assertScpMappedAtHeight(tgt, s, geoidAtScp(s));
        tgt.dispose();
        src.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void refusesDemWithoutDataAtAnElevatedScene() throws Exception {
        Product src = coordinateSource(L_LOOKING);   // Greenbushes: SCP height 257 m
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        try {
            reformatWithDem(src, "External DEM", flatDem(s, 250, 1.0), false);
            fail("a DEM with no data at a scene 257 m up must be refused, not replaced by sea level");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no data at the scene centre"));
        }
        src.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void refusesExternalDemNameWithoutFile() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        try {
            reformatWithDem(src, "External DEM", null, false);
            fail("External DEM without a file must be refused");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("External DEM file is not specified"));
        }
        src.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void refusesExternalDemFileWithAnotherDemName() throws Exception {
        Product src = coordinateSource(R_LOOKING);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        try {
            reformatWithDem(src, "Copernicus 30m Global DEM", flatDem(s), false);
            fail("an external DEM file with another DEM selected must be refused, not silently ignored");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("External DEM"));
        }
        src.dispose();
    }

    /**
     * Umbra 2023 SICDs hold fill outside a sheared ValidData polygon: the output keeps the data just inside it and is
     * no-data just outside it, all along the sheared sides.
     */
    @Test
    @STTM("SNAP-4345")
    public void outsideTheValidDataPolygonIsNoData() throws Exception {
        Product src = coordinateSource(R_LOOKING, true);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(src).getElement("SICD"));
        double[][] vd = s.validData();
        assertNotNull(vd);
        Product tgt = reformat(src, false);
        Band i = tgt.getBand("i_VV"), q = tgt.getBand("q_VV");
        double cr = 0, cc = 0;
        for (double[] v : vd) {
            cr += v[0] / vd.length;
            cc += v[1] / vd.length;
        }
        int outsideChecked = 0;
        for (int e : new int[]{3, 12, 20, 27}) {   // one edge on each side of the polygon
            double[] a = vd[e], b = vd[(e + 1) % vd.length];
            double mr = (a[0] + b[0]) / 2, mc = (a[1] + b[1]) / 2;
            double len = Math.hypot(b[0] - a[0], b[1] - a[1]);
            double nr = -(b[1] - a[1]) / len, nc = (b[0] - a[0]) / len;
            if (nr * (cr - mr) + nc * (cc - mc) < 0) {
                nr = -nr;
                nc = -nc;
            }
            int[] in = targetPixelOf(tgt, s, mr + 30 * nr, mc + 30 * nc);
            double[] e1 = expectedSource(tgt, s, in[0], in[1]);
            assertEquals("edge " + e + " inside, source x", e1[0], sample(i, in[0], in[1]), 0.05);
            assertEquals("edge " + e + " inside, source y", e1[1], sample(q, in[0], in[1]), 0.05);
            int[] out = targetPixelOf(tgt, s, mr - 30 * nr, mc - 30 * nc);
            if (out[0] >= 0 && out[1] >= 0 && out[0] < tgt.getSceneRasterWidth() && out[1] < tgt.getSceneRasterHeight()) {
                assertEquals("edge " + e + " outside", 0f, sample(i, out[0], out[1]), 0f);
                assertEquals("edge " + e + " outside", 0f, sample(q, out[0], out[1]), 0f);
                outsideChecked++;
            }
        }
        assertTrue("outside points in the output raster: " + outsideChecked, outsideChecked >= 2);
        tgt.dispose();
        src.dispose();
    }
}
