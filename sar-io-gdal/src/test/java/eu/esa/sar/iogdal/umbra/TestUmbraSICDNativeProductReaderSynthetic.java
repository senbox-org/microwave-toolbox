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
package eu.esa.sar.iogdal.umbra;

import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.iogdal.sicd.SyntheticSicdNitf;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class TestUmbraSICDNativeProductReaderSynthetic {

    private static final int ROWS = 6;   // SICD rows (range) -> raster x
    private static final int COLS = 10;  // SICD cols (azimuth) -> raster y

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    static String sicdXml(int rows, int cols) throws IOException {
        try (InputStream in = TestUmbraSICDNativeProductReaderSynthetic.class
                .getResourceAsStream("umbra05_20230508_sicd.xml")) {
            assertNotNull(in);
            String xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (rows > 0) {
                xml = xml.replace("<NumRows>8764</NumRows>", "<NumRows>" + rows + "</NumRows>")
                        .replace("<NumCols>12363</NumCols>", "<NumCols>" + cols + "</NumCols>");
            }
            return xml;
        }
    }

    private File writeSicd(String xml) throws IOException {
        File f = new File(tmp.getRoot(), "x_UMBRA-05_SICD.nitf");
        SyntheticSicdNitf.write(f, "SICD000", "Umbra-05", "SICD: test_Umbra-05", new int[]{ROWS}, COLS,
                "RE32F_IM32F", "NC", xml);
        return f;
    }

    private Product open(File f) throws IOException {
        return new UmbraSICDNativeProductReader(null).readProductNodes(f, null);
    }

    private static float[] read(Band band, int x, int y, int w, int h) throws IOException {
        ProductData buf = ProductData.createInstance(ProductData.TYPE_FLOAT32, w * h);
        band.getProductReader().readBandRasterData(band, x, y, w, h, buf, ProgressMonitor.NULL);
        return (float[]) buf.getElems();
    }

    @Test
    @STTM("SNAP-4345")
    public void productIsTransposedWithIqAndIntensity() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        assertEquals(ROWS, p.getSceneRasterWidth());
        assertEquals(COLS, p.getSceneRasterHeight());
        assertNotNull(p.getBand("i_VV"));
        assertNotNull(p.getBand("q_VV"));
        assertNotNull(p.getBand("Intensity_VV"));
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void pixelAtXYIsSicdRowXColY() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        assertEquals(4007f, read(p.getBand("i_VV"), 4, 7, 1, 1)[0], 0f);
        assertEquals(-4007f, read(p.getBand("q_VV"), 4, 7, 1, 1)[0], 0f);
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void subsampledReadPicksEveryNthPixel() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        UmbraSICDNativeProductReader reader = (UmbraSICDNativeProductReader) p.getProductReader();
        ProductData buf = ProductData.createInstance(ProductData.TYPE_FLOAT32, 15);
        reader.readBandRasterDataImpl(0, 0, 6, 10, 2, 2, p.getBand("i_VV"), 0, 0, 3, 5, buf, ProgressMonitor.NULL);
        float[] d = (float[]) buf.getElems();
        for (int j = 0; j < 5; j++) {
            for (int i = 0; i < 3; i++) {
                assertEquals("i=" + i + " j=" + j, (2 * i) * 1000 + 2 * j, d[j * 3 + i], 0f);
            }
        }
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void edgeTileReadsLastRowAndColumn() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        assertArrayEquals(new float[]{4008, 5008, 4009, 5009}, read(p.getBand("i_VV"), 4, 8, 2, 2), 0f);
        p.dispose();
    }

    /** Grid/Col/UVectECF negated: increasing SICD column runs against the velocity, as in left-looking Umbra SICDs. */
    static String reversedColumnXml(int rows, int cols) throws IOException {
        String xml = sicdXml(rows, cols);
        String col = "<Col><UVectECF><X>-0.40661156736314297</X><Y>-0.08948009368032217</Y><Z>0.9092086371965706</Z></UVectECF>";
        assertTrue(xml.contains(col));
        return xml.replace(col, "<Col><UVectECF><X>0.40661156736314297</X><Y>0.08948009368032217</Y><Z>-0.9092086371965706</Z></UVectECF>");
    }

    @Test
    @STTM("SNAP-4345")
    public void reversedColumnProductIsFlippedSoYIncreasesWithTime() throws Exception {
        Product p = open(writeSicd(reversedColumnXml(ROWS, COLS)));
        assertEquals(4002f, read(p.getBand("i_VV"), 4, 7, 1, 1)[0], 0f);
        assertEquals(-4002f, read(p.getBand("q_VV"), 4, 7, 1, 1)[0], 0f);
        assertArrayEquals(new float[]{4001, 5001, 4000, 5000}, read(p.getBand("i_VV"), 4, 8, 2, 2), 0f);
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void reversedColumnSubsampledRead() throws Exception {
        Product p = open(writeSicd(reversedColumnXml(ROWS, COLS)));
        UmbraSICDNativeProductReader reader = (UmbraSICDNativeProductReader) p.getProductReader();
        ProductData buf = ProductData.createInstance(ProductData.TYPE_FLOAT32, 15);
        reader.readBandRasterDataImpl(0, 0, 6, 10, 2, 2, p.getBand("i_VV"), 0, 0, 3, 5, buf, ProgressMonitor.NULL);
        float[] d = (float[]) buf.getElems();
        for (int j = 0; j < 5; j++) {
            for (int i = 0; i < 3; i++) {
                assertEquals("i=" + i + " j=" + j, (2 * i) * 1000 + (COLS - 1 - 2 * j), d[j * 3 + i], 0f);
            }
        }
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void reversedColumnGeoCodingIsMirroredInY() throws Exception {
        Product normal = open(writeSicd(sicdXml(ROWS, COLS)));
        File g = new File(tmp.newFolder(), "x_UMBRA-05_SICD.nitf");
        SyntheticSicdNitf.write(g, "SICD000", "Umbra-05", "SICD: test_Umbra-05", new int[]{ROWS}, COLS,
                "RE32F_IM32F", "NC", reversedColumnXml(ROWS, COLS));
        Product flipped = open(g);
        // ReaderUtils.addGeoCoding spans tie points over the pixel centres y in [0.5, H - 0.5], so its mirror is
        // y -> H - y (re-baselined: it spanned [0.5, H + 0.5] before snap-engine P3h)
        for (double[] xy : new double[][]{{0.5, 1.5}, {5.5, 1.5}, {0.5, 9.5}, {3.0, 2.0}}) {
            GeoPos a = flipped.getSceneGeoCoding().getGeoPos(new PixelPos(xy[0], xy[1]), null);
            GeoPos b = normal.getSceneGeoCoding().getGeoPos(new PixelPos(xy[0], COLS - xy[1]), null);
            assertEquals(b.getLat(), a.getLat(), 1e-6);
            assertEquals(b.getLon(), a.getLon(), 1e-6);
        }
        normal.dispose();
        flipped.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void abstractedMetadataFromSicd() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        assertEquals("Umbra", abs.getAttributeString(AbstractMetadata.MISSION));
        assertEquals("SICD", abs.getAttributeString(AbstractMetadata.PRODUCT_TYPE));
        assertEquals("COMPLEX", abs.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        assertEquals("PFA", abs.getAttributeString(AbstractMetadata.algorithm));
        assertEquals("SPOTLIGHT", abs.getAttributeString(AbstractMetadata.ACQUISITION_MODE));
        assertEquals("ASCENDING", abs.getAttributeString(AbstractMetadata.PASS));
        assertEquals("right", abs.getAttributeString(AbstractMetadata.antenna_pointing));
        assertEquals(9600.0104185653, abs.getAttributeDouble(AbstractMetadata.radar_frequency), 1e-6);
        assertEquals(0.3460691006521341, abs.getAttributeDouble(AbstractMetadata.range_spacing), 1e-12);
        assertEquals(0.4117585054112364, abs.getAttributeDouble(AbstractMetadata.azimuth_spacing), 1e-12);
        assertEquals(ROWS, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
        assertEquals(COLS, abs.getAttributeInt(AbstractMetadata.num_output_lines));
        assertEquals("08-MAY-2023 02:50:45.997936", abs.getAttributeUTC(AbstractMetadata.first_line_time).format());
        assertEquals(AbstractMetadata.NO_METADATA,
                abs.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel), 0);
        assertTrue(AbstractMetadata.getOrbitStateVectors(abs).length >= 45);
        assertNotNull(AbstractMetadata.getOriginalProductMetadata(p).getElement("SICD"));
        assertNotNull(p.getSceneGeoCoding());
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void otherPolarizationWithoutJsonFallsBackToVV() throws Exception {
        Product p = open(writeSicd(sicdXml(ROWS, COLS)));
        assertEquals("VV", AbstractMetadata.getAbstractedMetadata(p).getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void otherPolarizationUsesSidecarJson() throws Exception {
        File f = writeSicd(sicdXml(ROWS, COLS));
        Files.write(new File(tmp.getRoot(), "x_UMBRA-05_METADATA.json").toPath(),
                "{\"collects\":[{\"polarizations\":[\"HH\"]}]}".getBytes(StandardCharsets.UTF_8));
        Product p = open(f);
        assertNotNull(p.getBand("i_HH"));
        assertNotNull(p.getBand("q_HH"));
        p.dispose();
    }

    @Test
    @STTM("SNAP-4345")
    public void sizeMismatchIsRejected() throws Exception {
        File f = writeSicd(sicdXml(-1, -1));
        try {
            open(f).dispose();
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("does not match NITF"));
        }
    }
}
