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
package eu.esa.sar.orbits.io.biomass;

import com.bc.ceres.annotation.STTM;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Orbits;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Behaviour of {@link BiomassPODOrbitFile} on synthetic Earth Explorer orbit files: acquisition
 * window, merging of adjacent MAAP items, coverage and gap checks, cache reuse and eviction.
 * Orbit: uniform linear motion, so a cubic fit reproduces it exactly.
 */
public class TestBiomassPODOrbitFile {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final double X0 = 7_000_000, VX = 7_000, VY = 1_000, VZ = -500;
    private static final double SECONDS_PER_DAY = 86400.0;

    private static ProductData.UTC utc(final String text) throws Exception {
        return ProductData.UTC.parse(text, "yyyy-MM-dd HH:mm:ss");
    }

    /** Epoch of the synthetic motion. */
    private static double epoch() throws Exception {
        return utc("2026-12-14 20:00:00").getMJD();
    }

    private static String compact(final ProductData.UTC t) {
        return ProductData.UTC.createDateFormat("yyyyMMdd'T'HHmmss").format(t.getAsDate());
    }

    /** Earth Explorer time of a whole number of seconds after {@link #epoch()}. */
    private static String eeTime(final long secondsAfterEpoch) {
        return "UTC=" + java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
                .format(java.time.LocalDateTime.of(2026, 12, 14, 20, 0).plusSeconds(secondsAfterEpoch)) + ".000000";
    }

    private static long secondsAfterEpoch(final ProductData.UTC t) throws Exception {
        return Math.round((t.getMJD() - epoch()) * SECONDS_PER_DAY);
    }

    /** Orbit XML with vectors every {@code stepS} seconds in [start, stop], minus the vectors in the skip range. */
    private static String orbitXml(final ProductData.UTC start, final ProductData.UTC stop, final int stepS,
                                   final double skipFrom, final double skipTo) throws Exception {
        final StringBuilder osv = new StringBuilder();
        int count = 0;
        for (long sec = secondsAfterEpoch(start); sec <= secondsAfterEpoch(stop); sec += stepS) {
            final double mjd = epoch() + sec / SECONDS_PER_DAY;
            if (mjd > skipFrom && mjd < skipTo) {
                continue;
            }
            final double t = sec;
            osv.append("<OSV><UTC>").append(eeTime(sec)).append("</UTC>")
                    .append("<X>").append(X0 + VX * t).append("</X><Y>").append(VY * t).append("</Y><Z>")
                    .append(VZ * t).append("</Z><VX>").append(VX).append("</VX><VY>").append(VY)
                    .append("</VY><VZ>").append(VZ).append("</VZ></OSV>\n");
            count++;
        }
        return "<?xml version=\"1.0\"?>\n<Earth_Explorer_File><Earth_Explorer_Header><Fixed_Header>"
                + "<Mission>BIOMASS</Mission><File_Type>AUX_ORB___</File_Type><Validity_Period>"
                + "<Validity_Start>" + eeTime(secondsAfterEpoch(start)) + "</Validity_Start><Validity_Stop>" + eeTime(secondsAfterEpoch(stop))
                + "</Validity_Stop></Validity_Period><Source><Creator_Version>03.05</Creator_Version></Source>"
                + "</Fixed_Header></Earth_Explorer_Header><Data_Block><List_of_OSVs count=\"" + count + "\">\n"
                + osv + "</List_of_OSVs></Data_Block></Earth_Explorer_File>\n";
    }

    /** MAAP-named orbit file in {@code folder}. */
    private static File orbitFile(final File folder, final String start, final String stop, final String code)
            throws Exception {
        return orbitFile(folder, start, stop, code, -1, -1);
    }

    private static File orbitFile(final File folder, final String start, final String stop, final String code,
                                  final double skipFrom, final double skipTo) throws Exception {
        final ProductData.UTC s = utc(start);
        final ProductData.UTC e = utc(stop);
        folder.mkdirs();
        final File f = new File(folder, "BIO_AUX_ORB____" + compact(s) + "_" + compact(e) + "_01_" + code + ".EOF");
        Files.write(f.toPath(), orbitXml(s, e, 10, skipFrom, skipTo).getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private static MetadataElement absRoot(final String first, final String last, final String svt) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(new MetadataElement("root"));
        if (first != null) {
            absRoot.setAttributeUTC(AbstractMetadata.first_line_time, utc(first));
        }
        if (last != null) {
            absRoot.setAttributeUTC(AbstractMetadata.last_line_time, utc(last));
        }
        if (svt != null) {
            absRoot.setAttributeUTC(AbstractMetadata.STATE_VECTOR_TIME, utc(svt));
        }
        return absRoot;
    }

    private File monthFolder() {
        return new File(tmp.getRoot(), "2026" + File.separator + "12");
    }

    private static final BiomassPODOrbitFile.OrbitSource NO_DOWNLOAD = (s, e, f) -> {
        throw new AssertionError("the cache should have been used");
    };

    // ------------------------------------------------------------------ acquisition window

    @Test
    public void testWindowFromLineTimes() throws Exception {
        final ProductData.UTC[] w = BiomassPODOrbitFile.acquisitionWindow(
                absRoot("2026-12-14 20:59:30", "2026-12-14 20:59:00", "2026-12-14 20:58:00"));
        assertEquals(utc("2026-12-14 20:59:00").getMJD(), w[0].getMJD(), 1e-12);    // reversed lines are ordered
        assertEquals(utc("2026-12-14 20:59:30").getMJD(), w[1].getMJD(), 1e-12);
    }

    @Test
    public void testMissingStateVectorTimeDoesNotOverrideGoodLineTimes() throws Exception {
        final ProductData.UTC[] w = BiomassPODOrbitFile.acquisitionWindow(
                absRoot("2026-12-14 20:59:00", "2026-12-14 20:59:30", null));
        assertEquals(utc("2026-12-14 20:59:00").getMJD(), w[0].getMJD(), 1e-12);
    }

    @Test
    public void testImplausibleLineTimesFallBackToStateVectorTime() throws Exception {
        ProductData.UTC[] w = BiomassPODOrbitFile.acquisitionWindow(absRoot(null, null, "2026-12-14 20:58:00"));
        assertEquals(utc("2026-12-14 20:58:00").getMJD(), w[0].getMJD(), 1e-12);
        assertEquals(w[0].getMJD(), w[1].getMJD(), 0);
        w = BiomassPODOrbitFile.acquisitionWindow(absRoot("2026-12-10 00:00:00", "2026-12-14 00:00:00", "2026-12-14 20:58:00"));
        assertEquals(utc("2026-12-14 20:58:00").getMJD(), w[0].getMJD(), 1e-12);
    }

    @Test(expected = IOException.class)
    public void testNoUsableTimeFails() throws Exception {
        BiomassPODOrbitFile.acquisitionWindow(absRoot(null, null, null));
    }

    // ------------------------------------------------------------------ coverage

    private static List<Orbits.OrbitVector> vectors(final String start, final String stop, final double skipFrom,
                                                    final double skipTo) throws Exception {
        final List<Orbits.OrbitVector> list = new ArrayList<>();
        for (double mjd = utc(start).getMJD(); mjd <= utc(stop).getMJD() + 1e-9; mjd += 10 / SECONDS_PER_DAY) {
            if (mjd <= skipFrom || mjd >= skipTo) {
                list.add(new Orbits.OrbitVector(mjd));
            }
        }
        return list;
    }

    @Test
    public void testCoverageToleratesOneVectorIntervalAtTheEnds() throws Exception {
        final List<Orbits.OrbitVector> v = vectors("2026-12-14 20:47:00", "2026-12-14 21:01:00", -1, -1);
        BiomassPODOrbitFile.checkCoverage(v, utc("2026-12-14 20:50:00"), utc("2026-12-14 20:55:00"), "t");
        BiomassPODOrbitFile.checkCoverage(v, utc("2026-12-14 20:46:55"), utc("2026-12-14 21:01:08"), "t");
        for (String[] w : new String[][]{{"2026-12-14 20:46:30", "2026-12-14 20:50:00"},
                {"2026-12-14 20:55:00", "2026-12-14 21:01:30"}}) {
            try {
                BiomassPODOrbitFile.checkCoverage(v, utc(w[0]), utc(w[1]), "t");
                fail("extrapolation beyond one vector interval must be refused: " + w[0] + " - " + w[1]);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("acquisition spans"));
            }
        }
    }

    @Test
    public void testGapNearTheAcquisitionIsRefused() throws Exception {
        final double from = utc("2026-12-14 20:50:00").getMJD();
        final double to = utc("2026-12-14 20:55:00").getMJD();
        final List<Orbits.OrbitVector> v = vectors("2026-12-14 20:47:00", "2026-12-14 21:01:00", from, to);
        try {
            BiomassPODOrbitFile.checkCoverage(v, utc("2026-12-14 20:49:00"), utc("2026-12-14 20:56:00"), "t");
            fail("a gap during the acquisition must be refused");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("gap"));
        }
        // far from the acquisition the gap does not matter
        BiomassPODOrbitFile.checkCoverage(v, utc("2026-12-14 20:58:00"), utc("2026-12-14 21:00:00"), "t");
    }

    // ------------------------------------------------------------------ retrieval

    @Test
    public void testAdjacentCachedItemsAreMergedWithoutDownload() throws Exception {
        final File a = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "AAAAAA");
        final File b = orbitFile(monthFolder(), "2026-12-14 21:00:00", "2026-12-14 21:14:00", "BBBBBB");
        orbitFile(monthFolder(), "2026-12-14 22:00:00", "2026-12-14 22:14:00", "CCCCCC");    // unrelated
        final BiomassPODOrbitFile orbit = new BiomassPODOrbitFile(
                absRoot("2026-12-14 20:59:00", "2026-12-14 21:03:00", "2026-12-14 20:59:00"), 3, NO_DOWNLOAD, tmp.getRoot());
        assertEquals(a, orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE));
        assertEquals(List.of(a, b), orbit.getOrbitFiles());
        assertEquals("03.05", orbit.getVersion());

        // across the boundary (vectors of both files, duplicates at 21:00-21:01 dropped)
        for (String time : new String[]{"2026-12-14 20:59:03", "2026-12-14 21:00:35", "2026-12-14 21:02:57"}) {
            final double mjd = utc(time).getMJD();
            final double t = (mjd - epoch()) * SECONDS_PER_DAY;
            final Orbits.OrbitVector v = orbit.getOrbitData(mjd);
            assertEquals(time, X0 + VX * t, v.xPos, 1e-3);
            assertEquals(time, VY * t, v.yPos, 1e-3);
            assertEquals(time, VZ * t, v.zPos, 1e-3);
            assertEquals(time, VX, v.xVel, 1e-6);
        }
    }

    @Test
    public void testUnreadableCachedFileIsReplaced() throws Exception {
        monthFolder().mkdirs();
        final File stale = new File(monthFolder(), "BIO_AUX_ORB____20261214T204700_20261214T210100_01_STALE0.EOF");
        Files.write(stale.toPath(), "<?xml version=\"1.0\"?><Earth_Explorer_File><Data_Block/></Earth_Explorer_File>"
                .getBytes(StandardCharsets.UTF_8));
        final AtomicInteger fetches = new AtomicInteger();
        final BiomassPODOrbitFile orbit = new BiomassPODOrbitFile(
                absRoot("2026-12-14 20:50:00", "2026-12-14 20:51:00", "2026-12-14 20:50:00"), 3,
                (s, e, folder) -> {
                    fetches.incrementAndGet();
                    try {
                        return List.of(orbitFile(folder, "2026-12-14 20:47:00", "2026-12-14 21:01:00", "FRESH0"));
                    } catch (Exception ex) {
                        throw new IOException(ex);
                    }
                }, tmp.getRoot());
        final File used = orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
        assertTrue(used.getName().contains("FRESH0"));
        assertEquals(1, fetches.get());
        assertFalse("the unusable cached file is removed", stale.exists());
    }

    @Test
    public void testUnreadableDownloadIsNotKept() throws Exception {
        final BiomassPODOrbitFile orbit = new BiomassPODOrbitFile(
                absRoot("2026-12-14 20:50:00", "2026-12-14 20:51:00", "2026-12-14 20:50:00"), 3,
                (s, e, folder) -> {
                    folder.mkdirs();
                    final File f = new File(folder, "BIO_AUX_ORB____20261214T204700_20261214T210100_01_BAD000.EOF");
                    Files.write(f.toPath(), "<Earth_Explorer_File/>".getBytes(StandardCharsets.UTF_8));
                    return List.of(f);
                }, tmp.getRoot());
        try {
            orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("BAD000"));
        }
        assertEquals(0, monthFolder().list((d, n) -> n.endsWith(".EOF")).length);
    }

    @Test
    public void testNothingFoundIsReported() throws Exception {
        final BiomassPODOrbitFile orbit = new BiomassPODOrbitFile(
                absRoot("2026-12-14 20:50:00", "2026-12-14 20:51:00", null), 3, (s, e, f) -> List.of(), tmp.getRoot());
        try {
            orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("No BIOMASS AUX_ORB file"));
        }
    }

    @Test
    public void testCachedHtmlPageIsIgnored() throws Exception {
        monthFolder().mkdirs();
        final File html = new File(monthFolder(), "BIO_AUX_ORB____20261214T204700_20261214T210100_01_HTML00.EOF");
        Files.write(html.toPath(), "<!DOCTYPE html><html>login</html>".getBytes(StandardCharsets.UTF_8));
        assertTrue(BiomassPODOrbitFile.findCachedOrbitFiles(monthFolder(),
                utc("2026-12-14 20:50:00"), utc("2026-12-14 20:51:00"), Set.of()).isEmpty());
    }

    @Test
    public void testOrbitAlreadyAppliedMatchesIdentifiersExactly() throws Exception {
        final File a = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "AAAAAA");
        final BiomassPODOrbitFile orbit = new BiomassPODOrbitFile(
                absRoot("2026-12-14 20:50:00", "2026-12-14 20:51:00", null), 3, NO_DOWNLOAD, tmp.getRoot());
        orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
        final MetadataElement product = AbstractMetadata.addAbstractedMetadataHeader(new MetadataElement("p"));
        for (String source : new String[]{a.getName(), a.getAbsolutePath(), a.getName().replace(".EOF", ""),
                a.getName() + ".zip"}) {
            product.setAttributeString(AbstractMetadata.VECTOR_SOURCE, source);
            assertTrue(source, orbit.isOrbitAlreadyApplied(product));
        }
        for (String source : new String[]{"BIO", "AUX_ORB", " ", "other.EOF"}) {
            product.setAttributeString(AbstractMetadata.VECTOR_SOURCE, source);
            assertFalse(source, orbit.isOrbitAlreadyApplied(product));
        }
    }

    // ------------------------------------------------------------------ the cache is not destroyed

    private static final BiomassPODOrbitFile.OrbitSource OFFLINE = (s, e, f) -> {
        throw new IOException("no network");
    };

    private BiomassPODOrbitFile orbit(final String first, final String last, final int degree,
                                      final BiomassPODOrbitFile.OrbitSource source) throws Exception {
        return new BiomassPODOrbitFile(absRoot(first, last, null), degree, source, tmp.getRoot());
    }

    private static void assertFails(final BiomassPODOrbitFile orbit, final String message) throws Exception {
        try {
            orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
            fail("expected: " + message);
        } catch (IOException e) {
            assertTrue(e.toString(), e.getMessage().contains(message));
        }
    }

    private File unreadable(final String name) throws IOException {
        monthFolder().mkdirs();
        final File f = new File(monthFolder(), name);
        Files.write(f.toPath(), "<Earth_Explorer_File/>".getBytes(StandardCharsets.UTF_8));
        return f;
    }

    private void assertFolderHolds(final File... files) {
        final Set<String> expected = new java.util.TreeSet<>();
        for (File f : files) {
            expected.add(f.getName());
        }
        assertEquals(expected, new java.util.TreeSet<>(List.of(monthFolder().list())));
    }

    @Test
    @STTM("SNAP-4410")
    public void testFailedDownloadLeavesTheCacheUntouched() throws Exception {
        final File good = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "GOOD00");
        final File bad = unreadable("BIO_AUX_ORB____20261214T210000_20261214T211400_01_BAD000.EOF");
        final byte[] badContent = Files.readAllBytes(bad.toPath());
        assertFails(orbit("2026-12-14 20:59:00", "2026-12-14 21:03:00", 3, OFFLINE), "no network");
        assertFolderHolds(good, bad);
        assertArrayEquals(badContent, Files.readAllBytes(bad.toPath()));
    }

    @Test
    @STTM("SNAP-4410")
    public void testOnlyTheUnreadableFileOfAChainIsReplaced() throws Exception {
        final File good = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "GOOD00");
        final File bad = unreadable("BIO_AUX_ORB____20261214T210000_20261214T211400_01_SAME00.EOF");
        // like the real download: a file already there under the final name is reused
        final BiomassPODOrbitFile orbit = orbit("2026-12-14 20:59:00", "2026-12-14 21:03:00", 3, (s, e, folder) -> {
            assertFalse("would be reused by the download", bad.exists());
            try {
                return List.of(good, orbitFile(folder, "2026-12-14 21:00:00", "2026-12-14 21:14:00", "SAME00"));
            } catch (Exception ex) {
                throw new IOException(ex);
            }
        });
        orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
        assertEquals(List.of(good, bad), orbit.getOrbitFiles());
        assertFolderHolds(good, bad);
        // and the repaired cache now works offline
        orbit("2026-12-14 20:59:00", "2026-12-14 21:03:00", 3, OFFLINE).retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
    }

    @Test
    @STTM("SNAP-4410")
    public void testAnotherCachedFileIsUsedInsteadOfAnUnreadableOne() throws Exception {
        final File good = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "AAAAAA");
        final File bad = unreadable("BIO_AUX_ORB____20261214T204700_20261214T210100_01_ZZZZZZ.EOF");
        assertEquals(good, orbit("2026-12-14 20:50:00", "2026-12-14 20:51:00", 3, NO_DOWNLOAD)
                .retrieveOrbitFile(BiomassPODOrbitFile.PRECISE));
        assertFolderHolds(good, bad);
    }

    @Test
    @STTM("SNAP-4410")
    public void testUnreadableZipIsNeverDeleted() throws Exception {
        monthFolder().mkdirs();
        final File zip = new File(monthFolder(), "BIO_AUX_ORB____20261214T204700_20261214T210100_01_USER00.ZIP");
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(zip.toPath()))) {
            out.putNextEntry(new java.util.zip.ZipEntry("product/"));
        }
        final BiomassPODOrbitFile orbit = orbit("2026-12-14 20:50:00", "2026-12-14 20:51:00", 3, (s, e, folder) -> {
            try {
                return List.of(orbitFile(folder, "2026-12-14 20:47:00", "2026-12-14 21:01:00", "FRESH0"));
            } catch (Exception ex) {
                throw new IOException(ex);
            }
        });
        final File used = orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
        assertFolderHolds(used, zip);
    }

    @Test
    @STTM("SNAP-4410")
    public void testTooHighPolynomialDegreeDeletesNothing() throws Exception {
        final File good = orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "GOOD00");
        assertFails(orbit("2026-12-14 20:50:00", "2026-12-14 20:51:00", 800, OFFLINE), "no network");
        assertFolderHolds(good);
        assertFails(orbit("2026-12-14 20:50:00", "2026-12-14 20:51:00", 800, (s, e, f) -> List.of(good)),
                "polynomial degree 800");
        assertFolderHolds(good);
        assertFails(orbit("2026-12-14 20:50:00", "2026-12-14 20:51:00", 0, OFFLINE), "at least 1");
    }

    // ------------------------------------------------------------------ interpolation

    @Test
    @STTM("SNAP-4410")
    public void testEveryPolynomialDegreeWorksUpToBothEnds() throws Exception {
        orbitFile(monthFolder(), "2026-12-14 20:47:00", "2026-12-14 21:01:00", "GOOD00");
        for (int degree = 1; degree <= 6; degree++) {
            final BiomassPODOrbitFile orbit = orbit("2026-12-14 20:47:00", "2026-12-14 21:00:59", degree, NO_DOWNLOAD);
            orbit.retrieveOrbitFile(BiomassPODOrbitFile.PRECISE);
            for (int second = -5; second <= 14 * 60 + 5; second++) {
                final double t = 47 * 60 + second;
                final Orbits.OrbitVector v = orbit.getOrbitData(epoch() + t / SECONDS_PER_DAY);
                assertEquals("degree " + degree + " at " + second, X0 + VX * t, v.xPos, 0.05);
            }
        }
    }
}
