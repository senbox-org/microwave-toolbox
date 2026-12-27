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
package eu.esa.sar.io.gamma;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.test.ReaderConformance;
import eu.esa.sar.commons.test.SARTests;
import eu.esa.sar.commons.test.TestData;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.awt.Rectangle;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

/**
 * GAMMA reads: every detected band starts at its own first pixel (it was shifted by the band's position in the
 * product), and column sub-sampling steps through the pixels in both the detected and the complex branch.
 */
public class TestGammaRead {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final int W = 7, H = 4;

    private static void writeFloats(File f, float base) throws Exception {
        final ByteBuffer buf = ByteBuffer.allocate(W * H * 4).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < W * H; i++) {
            buf.putFloat(base + i);
        }
        Files.write(f.toPath(), buf.array());
    }

    @Test
    @STTM("SNAP-4412")
    public void everyDetectedBandStartsAtItsFirstPixel() throws Exception {
        final File dir = tmp.newFolder("gamma");
        writeFloats(new File(dir, "scene.mli"), 0);
        writeFloats(new File(dir, "scene.mli2"), 1000);
        final File par = new File(dir, "scene.mli.par");
        Files.write(par.toPath(), ("Gamma Interferometric SAR Processor (ISP) - Image Parameter File\n\n"
                + "title:     synthetic\nsensor:    TEST\ndate:      2003  3  9\n"
                + "start_time:             31510.858421   s\ncenter_time:            31514.489329   s\n"
                + "end_time:               31518.120238   s\nazimuth_line_time:     6.0520178e-04  s\n"
                + "line_header_size:                  0\nrange_samples:                  " + W + "\n"
                + "azimuth_lines:                 " + H + "\nrange_looks:                       1\n"
                + "azimuth_looks:                     1\nimage_format:               FLOAT\n"
                + "range_pixel_spacing:            7.8   m\nazimuth_pixel_spacing:          4.0   m\n"
                + "radar_frequency:        5.3310040e+09   Hz\nprf:                      1652.4156   Hz\n")
                .getBytes(StandardCharsets.US_ASCII));
        final Product p = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(par, null);
        try {
            assertEquals(2, p.getNumBands());
            for (Band b : p.getBands()) {
                final float base = b.getName().endsWith("2") ? 1000 : 0;
                final double[] row = ReaderConformance.read(b, new Rectangle(0, 1, W, 1));
                final double[] expected = new double[W];
                for (int x = 0; x < W; x++) {
                    expected[x] = base + W + x;
                }
                assertArrayEquals(b.getName(), expected, row, 0);
            }
            ReaderConformance.assertSteppedReadMatchesFull(p, new Rectangle(0, 0, W, H), 2);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4412")
    public void complexSteppedRead() throws Exception {
        final File par = new File(SARTests.inputPathProperty + "/SAR/Gamma/rslc/20030309.rslc.par");
        assumeTrue(TestData.checkAvailable(par));
        final Product p = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(par, null);
        try {
            ReaderConformance.assertSteppedReadMatchesFull(p, new Rectangle(300, 501, 64, 48), 3);
        } finally {
            p.dispose();
        }
    }

    /**
     * GAMMA write then read: a float64 band next to the complex pair must not spread the complex rows apart
     * (the writer seeked with the largest element size, 8, while writing 4-byte floats).
     */
    @Test
    @STTM("SNAP-4412")
    public void complexRoundTripWithFloat64BandPresent() throws Exception {
        final File par = new File(SARTests.inputPathProperty + "/SAR/Gamma/rslc/20030309.rslc.par");
        assumeTrue(TestData.checkAvailable(par));
        final Product src = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(par, null);
        final File dir = tmp.newFolder("written");
        try {
            final org.esa.snap.core.gpf.common.SubsetOp subsetOp = new org.esa.snap.core.gpf.common.SubsetOp();
            subsetOp.setSourceProduct(src);
            subsetOp.setRegion(new Rectangle(100, 200, 40, 30));
            final Product sub = subsetOp.getTargetProduct();
            // the GAMMA reader builds no geocoding; the writer's header needs one
            sub.setSceneGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                    org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, 40, 30, 15.0, 37.5, 0.001, 0.001));
            final Band extra = new Band("extra", org.esa.snap.core.datamodel.ProductData.TYPE_FLOAT64, 40, 30);
            sub.addBand(extra);
            extra.setSourceImage(org.esa.snap.core.datamodel.VirtualBand.createSourceImage(extra, "X + 0.5"));

            final Band srcI = bandWithUnit(sub, "real"), srcQ = bandWithUnit(sub, "imaginary");
            final double[] expectedI = ReaderConformance.read(srcI, new Rectangle(0, 0, 40, 30));
            final double[] expectedQ = ReaderConformance.read(srcQ, new Rectangle(0, 0, 40, 30));

            final File out = new File(dir, "20030309.rslc.par");
            org.esa.snap.core.dataio.ProductIO.writeProduct(sub, out, "Gamma", false);

            final Product back = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(out, null);
            try {
                // header values (review B10-B12): times survive write -> read, spacing keeps its decimals, earth
                // radius is the geocentric radius at the scene centre latitude
                final double oneMs = 1e-3 / 86400.0;
                assertEquals(sub.getStartTime().getMJD(), back.getStartTime().getMJD(), oneMs);
                assertEquals(sub.getEndTime().getMJD(), back.getEndTime().getMJD(), oneMs);
                final java.util.Map<String, String> header = readPar(out);
                final double spacing = org.esa.snap.engine_utilities.datamodel.AbstractMetadata.getAbstractedMetadata(sub)
                        .getAttributeDouble(org.esa.snap.engine_utilities.datamodel.AbstractMetadata.range_spacing);
                assertEquals(spacing, firstNumber(header.get("range_pixel_spacing")), 1e-9);
                final double lat = Math.toRadians(sub.getSceneGeoCoding().getGeoPos(
                        new org.esa.snap.core.datamodel.PixelPos(20, 15), null).getLat());
                final double a = 6378137.0, bb = 6356752.314245;
                final double geocentric = Math.sqrt((Math.pow(a * a * Math.cos(lat), 2) + Math.pow(bb * bb * Math.sin(lat), 2))
                        / (Math.pow(a * Math.cos(lat), 2) + Math.pow(bb * Math.sin(lat), 2)));
                assertEquals(geocentric, firstNumber(header.get("earth_radius_below_sensor")), 1.0);
                final double near = firstNumber(header.get("near_range_slc"));
                assertEquals(near + 39 * spacing, firstNumber(header.get("far_range_slc")), 1e-6);
                assertArrayEquals(expectedI, ReaderConformance.read(bandWithUnit(back, "real"), new Rectangle(0, 0, 40, 30)), 0);
                assertArrayEquals(expectedQ, ReaderConformance.read(bandWithUnit(back, "imaginary"), new Rectangle(0, 0, 40, 30)), 0);
            } finally {
                back.dispose();
            }
        } finally {
            src.dispose();
        }
    }

    private static Band bandWithUnit(Product p, String unit) {
        for (Band b : p.getBands()) {
            if (unit.equals(b.getUnit())) {
                return b;
            }
        }
        throw new AssertionError("no " + unit + " band in " + p.getName());
    }

    private static java.util.Map<String, String> readPar(File par) throws Exception {
        final java.util.Map<String, String> map = new java.util.HashMap<>();
        for (String line : Files.readAllLines(par.toPath())) {
            final int colon = line.indexOf(':');
            if (colon > 0) {
                map.put(line.substring(0, colon).trim(), line.substring(colon + 1).trim());
            }
        }
        return map;
    }

    private static double firstNumber(String value) {
        return Double.parseDouble(value.trim().split("\\s+")[0]);
    }

    /** A quicklook or note named after the image is not a band. */
    @Test
    @STTM("SNAP-4412")
    public void filesOfAnotherSizeAreNotBands() throws Exception {
        final File dir = tmp.newFolder("sidecars");
        writeFloats(new File(dir, "scene.mli"), 0);
        Files.write(new File(dir, "scene.mli.bmp").toPath(), new byte[500]);
        Files.write(new File(dir, "scene.mli.txt").toPath(), new byte[3]);
        final File par = new File(dir, "scene.mli.par");
        Files.write(par.toPath(), ("Gamma Interferometric SAR Processor (ISP) - Image Parameter File\n\n"
                + "title:     synthetic\nsensor:    TEST\ndate:      2003  3  9\n"
                + "line_header_size:                  0\nrange_samples:                  " + W + "\n"
                + "azimuth_lines:                 " + H + "\nimage_format:               FLOAT\n")
                .getBytes(StandardCharsets.US_ASCII));
        final Product p = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(par, null);
        try {
            assertEquals("[scene.mli]", java.util.Arrays.toString(p.getBandNames()));
        } finally {
            p.dispose();
        }
    }

    /** A detected band is float32 in GAMMA, whatever its type in SNAP; it was written as it is, labelled SCOMPLEX. */
    @Test
    @STTM("SNAP-4412")
    public void detectedRoundTrip() throws Exception {
        final Product src = new Product("scene", "GRD", W, H);
        final org.esa.snap.core.datamodel.MetadataElement abs = org.esa.snap.engine_utilities.datamodel.AbstractMetadata
                .addAbstractedMetadataHeader(src.getMetadataRoot());
        org.esa.snap.engine_utilities.datamodel.AbstractMetadata.setAttribute(abs,
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        final org.esa.snap.core.datamodel.ProductData.UTC time =
                org.esa.snap.core.datamodel.ProductData.UTC.parse("09-MAR-2003 08:45:10");
        src.setStartTime(time);
        src.setEndTime(time);
        for (String name : new String[]{org.esa.snap.engine_utilities.datamodel.AbstractMetadata.first_line_time,
                org.esa.snap.engine_utilities.datamodel.AbstractMetadata.last_line_time}) {
            org.esa.snap.engine_utilities.datamodel.AbstractMetadata.setAttribute(abs, name, time);
        }
        src.setSceneGeoCoding(new org.esa.snap.core.datamodel.CrsGeoCoding(
                org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, W, H, 15.0, 37.5, 0.001, 0.001));
        final Band band = new Band("scene.mli", org.esa.snap.core.datamodel.ProductData.TYPE_UINT16, W, H);
        band.setUnit("amplitude");
        src.addBand(band);
        final short[] data = new short[W * H];
        for (int i = 0; i < data.length; i++) {
            data[i] = (short) (40000 + i); // unsigned
        }
        band.setData(org.esa.snap.core.datamodel.ProductData.createUnsignedInstance(data));
        final File out = new File(tmp.newFolder("detected"), "scene.mli.par");
        try {
            org.esa.snap.core.dataio.ProductIO.writeProduct(src, out, "Gamma", false);
        } finally {
            src.dispose();
        }
        assertEquals("FLOAT", readPar(out).get("image_format").trim());
        final Product back = new GammaProductReaderPlugIn().createReaderInstance().readProductNodes(out, null);
        try {
            final double[] read = ReaderConformance.read(back.getBand("scene.mli"), new Rectangle(0, 0, W, H));
            for (int i = 0; i < read.length; i++) {
                assertEquals(40000 + i, read[i], 0);
            }
        } finally {
            back.dispose();
        }
    }
}
