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
package eu.esa.sar.orbits.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.orbits.io.biomass.OfflineBiomassOrbits;
import eu.esa.sar.orbits.io.biomass.BiomassPODOrbitFile;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;

/** ApplyOrbitFileOp on BIOMASS products: the annotation orbit is kept unless MAAP is selected and configured. */
public class TestApplyOrbitFileBiomass {

    @Before
    public void setUp() {
        TestUtils.initTestEnvironment();
    }

    private static Product biomassProduct() throws Exception {
        final Product product = TestUtils.createProduct("SCS", 10, 10);
        TestUtils.createBand(product, "i_HH", ProductData.TYPE_FLOAT32, "real", 10, 10, true);
        TestUtils.createBand(product, "q_HH", ProductData.TYPE_FLOAT32, "imaginary", 10, 10, true);
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeString(AbstractMetadata.MISSION, "BIOMASS");
        absRoot.setAttributeString(AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        absRoot.setAttributeDouble(AbstractMetadata.radar_frequency, 435.0);   // P-band, MHz
        final ProductData.UTC t = absRoot.getAttributeUTC(AbstractMetadata.first_line_time);
        AbstractMetadata.setOrbitStateVectors(absRoot, new OrbitStateVector[]{
                new OrbitStateVector(t, 1, 2, 3, 4, 5, 6),
                new OrbitStateVector(new ProductData.UTC(t.getMJD() + 10 / 86400.0), 7, 8, 9, 10, 11, 12)});
        return product;
    }

    private static void assertAnnotationOrbitKept(final Product target) throws Exception {
        final OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(AbstractMetadata.getAbstractedMetadata(target));
        assertEquals(2, osv.length);
        assertEquals(1, osv[0].x_pos, 0);
        assertEquals(12, osv[1].z_vel, 0);
    }

    @Test
    public void testDefaultOrbitTypeKeepsTheAnnotationOrbit() throws Exception {
        final ApplyOrbitFileOp op = new ApplyOrbitFileOp();
        op.setSourceProduct(biomassProduct());
        assertAnnotationOrbitKept(op.getTargetProduct());
    }

    @Test
    public void testPreciseWithoutMaapTokenKeepsTheAnnotationOrbit() throws Exception {
        final ApplyOrbitFileOp op = new ApplyOrbitFileOp();
        op.maapConfigured = () -> false;
        op.setSourceProduct(biomassProduct());
        op.setParameter("orbitType", BiomassPODOrbitFile.PRECISE + " (Auto Download)");
        assertAnnotationOrbitKept(op.getTargetProduct());
    }

    // ------------------------------------------------------------------ precise orbit applied

    private static final String PRECISE = BiomassPODOrbitFile.PRECISE + " (Auto Download)";
    private static final LocalDateTime FIRST_LINE = LocalDateTime.of(2026, 12, 14, 20, 50, 0);
    private static final int ORBIT_LEAD_S = 120;     // the orbit file starts this long before the first line
    private static final double X0 = 7_000_000, VX = 7_000;

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static ProductData.UTC utc(final LocalDateTime t) throws Exception {
        return ProductData.UTC.parse(t.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), "yyyy-MM-dd HH:mm:ss");
    }

    /** An acquisition of 21 s, the duration of a BIOMASS frame. */
    private static Product timedBiomassProduct() throws Exception {
        final Product product = biomassProduct();
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeUTC(AbstractMetadata.first_line_time, utc(FIRST_LINE));
        absRoot.setAttributeUTC(AbstractMetadata.last_line_time, utc(FIRST_LINE.plusSeconds(21)));
        return product;
    }

    /** Orbit file as BIOMASS delivers it: Earth_Observation_File root and one vector per second. */
    private File cacheOrbitFile() throws Exception {
        final LocalDateTime start = FIRST_LINE.minusSeconds(ORBIT_LEAD_S);
        final int count = 4 * ORBIT_LEAD_S;
        final DateTimeFormatter name = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");
        final StringBuilder xml = new StringBuilder("<?xml version=\"1.0\"?>\n<Earth_Observation_File>"
                + "<Earth_Observation_Header/><Data_Block type=\"xml\"><List_of_OSVs count=\"" + count + "\">\n");
        for (int i = 0; i < count; i++) {
            xml.append("<OSV><UTC>UTC=").append(start.plusSeconds(i).format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")))
                    .append(".000000</UTC><X>").append(X0 + VX * i).append("</X><Y>2</Y><Z>3</Z><VX>").append(VX)
                    .append("</VX><VY>5</VY><VZ>6</VZ></OSV>\n");
        }
        xml.append("</List_of_OSVs></Data_Block></Earth_Observation_File>");
        final File folder = tmp.newFolder("2026", "12");
        final File file = new File(folder, "BIO_AUX_ORB____" + start.format(name) + "_"
                + start.plusSeconds(count - 1).format(name) + "_01_TEST00.EOF");
        Files.write(file.toPath(), xml.toString().getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private ApplyOrbitFileOp preciseOp(final Product source, final boolean continueOnFail) {
        final ApplyOrbitFileOp op = new ApplyOrbitFileOp();
        op.maapConfigured = () -> true;
        op.biomassOrbits = OfflineBiomassOrbits.in(tmp.getRoot());
        op.setSourceProduct(source);
        op.setParameter("orbitType", PRECISE);
        op.setParameter("continueOnFail", continueOnFail);
        return op;
    }

    @Test
    @STTM("SNAP-4410")
    public void testPreciseOrbitIsApplied() throws Exception {
        final File orbitFile = cacheOrbitFile();
        final Product source = timedBiomassProduct();
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(
                preciseOp(source, false).getTargetProduct());

        final OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(absRoot);
        assertTrue("one vector per second, 10 s before to 10 s after: " + osv.length, osv.length >= 40);
        final double first = utc(FIRST_LINE).getMJD();
        assertEquals(-10, (osv[0].time_mjd - first) * 86400, 1e-3);
        assertTrue((osv[osv.length - 1].time_mjd - first) * 86400 > 21);
        for (OrbitStateVector v : osv) {
            final double t = (v.time_mjd - first) * 86400 + ORBIT_LEAD_S;
            assertEquals(X0 + VX * t, v.x_pos, 0.05);
            assertEquals(2, v.y_pos, 1e-3);
            assertEquals(3, v.z_pos, 1e-3);
            assertEquals(VX, v.x_vel, 1e-3);
            assertEquals(5, v.y_vel, 1e-3);
            assertEquals(6, v.z_vel, 1e-3);
        }
        final String used = absRoot.getAttributeString(AbstractMetadata.orbit_state_vector_file);
        assertTrue(used, used.startsWith("Biomass Precise") && used.endsWith(orbitFile.getName()));
        assertAnnotationOrbitKept(source);      // the source product is not modified
    }

    @Test
    @STTM("SNAP-4410")
    public void testMissingPreciseOrbitFails() throws Exception {
        try {
            preciseOp(timedBiomassProduct(), false).getTargetProduct();
            fail("the user asked for the precise orbit");
        } catch (OperatorException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("nothing to download"));
        }
    }

    @Test
    @STTM("SNAP-4410")
    public void testMissingPreciseOrbitKeepsTheAnnotationOrbitOnRequest() throws Exception {
        assertAnnotationOrbitKept(preciseOp(timedBiomassProduct(), true).getTargetProduct());
    }
}
