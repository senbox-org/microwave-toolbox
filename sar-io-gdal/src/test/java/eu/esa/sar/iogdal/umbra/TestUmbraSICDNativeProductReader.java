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


import eu.esa.sar.commons.test.TestData;
import com.bc.ceres.annotation.STTM;
import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.test.LongTestRunner;
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdOrbit;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static eu.esa.sar.iogdal.umbra.TestUmbraSICDProductReader.inputSICD;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Real-data checks for the native Umbra SICD reader.
 * Run with -Dtests.data.dir=E:/TestData/s1tbx/SAR/ -Denable.long.tests=true;
 * add -Dumbra.products.dir=<folder> to open every SICD under that folder.
 */
@RunWith(LongTestRunner.class)
public class TestUmbraSICDNativeProductReader {

    private static float[] read(Band band, int x, int y, int w, int h) throws Exception {
        ProductData buf = ProductData.createInstance(ProductData.TYPE_FLOAT32, w * h);
        band.getProductReader().readBandRasterData(band, x, y, w, h, buf, ProgressMonitor.NULL);
        return (float[]) buf.getElems();
    }

    private static double sec(ProductData.UTC t, SicdMetadata s) {
        return (t.getMJD() - s.collectStart().getMJD()) * 86400.0;
    }

    /** Asserts the OSV span covers the SCP zero-Doppler time with MARGIN_S on both sides. */
    private static void assertOsvCoverZeroDoppler(Product p) {
        MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(p).getElement("SICD"));
        OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(abs);
        double tzd = SicdOrbit.zeroDopplerTime(SicdOrbit.propagator(s), s.scpEcf(), s.scpTime());
        double t0 = sec(osv[0].time, s), tN = sec(osv[osv.length - 1].time, s);
        assertTrue(p.getName() + " tzd=" + tzd + " span [" + t0 + "," + tN + "]",
                tzd - t0 >= SicdOrbit.MARGIN_S - 1e-3 && tN - tzd >= SicdOrbit.MARGIN_S - 1e-3);
        assertTrue(p.getName(), t0 <= s.tStartProc() - SicdOrbit.MARGIN_S + 1e-3);
    }

    /** Raster +y must run with the platform velocity, so first_line_time at y=0 is consistent with the geocoding. */
    private static void assertYAlongTrack(Product p) {
        SicdMetadata s = new SicdMetadata(AbstractMetadata.getOriginalProductMetadata(p).getElement("SICD"));
        double x = p.getSceneRasterWidth() / 2.0;
        GeoPos top = p.getSceneGeoCoding().getGeoPos(new PixelPos(x, 0.5), null);
        GeoPos bottom = p.getSceneGeoCoding().getGeoPos(new PixelPos(x, p.getSceneRasterHeight() - 0.5), null);
        PosVector a = new PosVector(), b = new PosVector();
        GeoUtils.geo2xyzWGS84(top.getLat(), top.getLon(), 0, a);
        GeoUtils.geo2xyzWGS84(bottom.getLat(), bottom.getLon(), 0, b);
        double[] v = s.arpVel(s.scpTime());
        double dot = (b.x - a.x) * v[0] + (b.y - a.y) * v[1] + (b.z - a.z) * v[2];
        assertTrue(p.getName() + " +y runs against the velocity (side " + s.sideOfTrack() + ")", dot > 0);
    }

    @Test
    @STTM("SNAP-4345")
    public void fixtureOpensWithCorrectPixels() throws Exception {
        assumeTrue(inputSICD + " not found", TestData.checkAvailable(inputSICD));
        Product p = ProductIO.readProduct(inputSICD);
        try {
            assertTrue(p.getProductReader() instanceof UmbraSICDNativeProductReader);
            assertEquals(8764, p.getSceneRasterWidth());
            assertEquals(12363, p.getSceneRasterHeight());
            assertNotNull(p.getBand("Intensity_VV"));
            Band i = p.getBand("i_VV"), q = p.getBand("q_VV");
            assertEquals(-0.0016989997820928693f, read(i, 4370, 6198, 1, 1)[0], 0f);
            assertEquals(-0.0031074387952685356f, read(q, 4370, 6198, 1, 1)[0], 0f);
            assertEquals(-0.0010845493525266647f, read(i, 1000, 2000, 1, 1)[0], 0f);
            assertEquals(-0.0037367031909525394f, read(q, 1000, 2000, 1, 1)[0], 0f);

            MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
            assertEquals("VV", abs.getAttributeString(AbstractMetadata.mds1_tx_rx_polar));
            assertEquals("ASCENDING", abs.getAttributeString(AbstractMetadata.PASS));
            assertEquals("PFA", abs.getAttributeString(AbstractMetadata.algorithm));

            GeoPos gp = p.getSceneGeoCoding().getGeoPos(new PixelPos(4370.5, 6198.5), null);
            assertEquals(25.781397505106774, gp.getLat(), 0.001);
            assertEquals(-80.1865083966605, gp.getLon(), 0.001);

            assertOsvCoverZeroDoppler(p);
            assertYAlongTrack(p);
        } finally {
            p.dispose();
        }
    }

    @Test
    @STTM("SNAP-4345")
    public void openAllUmbraSicdsUnderProductsDir() throws Exception {
        String dir = System.getProperty("umbra.products.dir");
        assumeTrue("set -Dumbra.products.dir to run", dir != null);
        List<Path> sicds;
        try (Stream<Path> s = Files.walk(Paths.get(dir))) {
            sicds = s.filter(x -> {
                String n = x.getFileName().toString().toUpperCase();
                return n.contains("SICD") && !n.contains("SIDD") && n.endsWith(".NITF");
            }).sorted().collect(Collectors.toList());
        }
        assertFalse("no SICDs under " + dir, sicds.isEmpty());
        for (Path path : sicds) {
            File f = path.toFile();
            ProductReader reader = ProductIO.getProductReaderForInput(f);
            assertTrue(f + " -> " + reader, reader instanceof UmbraSICDNativeProductReader);
            Product p = reader.readProductNodes(f, null);
            try {
                assertEquals(f.getName(), 3, p.getNumBands());
                assertOsvCoverZeroDoppler(p);
                assertYAlongTrack(p);
                int x = p.getSceneRasterWidth() / 2 - 32, y = p.getSceneRasterHeight() / 2 - 32;
                float[] iv = read(p.getBandAt(0), x, y, 64, 64);
                float[] qv = read(p.getBandAt(1), x, y, 64, 64);
                double energy = 0;
                for (int k = 0; k < iv.length; k++) energy += iv[k] * iv[k] + qv[k] * qv[k];
                assertTrue(f.getName() + " centre block is all zero", energy > 0);
                System.out.println("SICD OK " + f.getName() + " " + p.getSceneRasterWidth() + "x"
                        + p.getSceneRasterHeight() + " pol " + p.getBandAt(0).getName()
                        + " OSVs " + AbstractMetadata.getOrbitStateVectors(AbstractMetadata.getAbstractedMetadata(p)).length);
            } finally {
                p.dispose();
            }
        }
    }
}
