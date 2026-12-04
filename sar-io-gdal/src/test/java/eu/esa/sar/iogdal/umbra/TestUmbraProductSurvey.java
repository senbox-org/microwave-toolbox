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
import com.bc.ceres.test.LongTestRunner;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

/**
 * Opens every real Umbra detected / geocoded delivery under -Dumbra.products.dir (GEC, CSI, MM GeoTIFFs,
 * SIDD / CSI-SIDD NITFs and zip deliveries) and checks the product against the delivery's own metadata,
 * parsed independently here.
 * <p>
 * Run with {@code -Denable.long.tests=true -Dumbra.products.dir=E:/EO/Umbra}.
 */
@RunWith(LongTestRunner.class)
public class TestUmbraProductSurvey {

    private static final double MAX_CENTRE_ERROR_M = 1000.0;

    @Test
    @STTM("SNAP-4345")
    public void openAllUmbraDetectedProductsUnderProductsDir() throws Exception {
        final String dir = System.getProperty("umbra.products.dir");
        assumeTrue("set -Dumbra.products.dir to run", dir != null);

        final List<Path> inputs;
        try (Stream<Path> s = Files.walk(Paths.get(dir))) {
            inputs = s.filter(Files::isRegularFile).filter(TestUmbraProductSurvey::isSurveyInput)
                    .sorted().collect(Collectors.toList());
        }
        assertFalse("no Umbra products under " + dir, inputs.isEmpty());

        final List<String> failures = new ArrayList<>();
        for (Path path : inputs) {
            try {
                surveyOne(path.toFile());
            } catch (Throwable t) {
                failures.add(path.getFileName() + ": " + t);
                System.out.println("FAIL " + path + ": " + t);
            }
        }
        if (!failures.isEmpty()) {
            fail(failures.size() + " of " + inputs.size() + " Umbra products failed:\n" + String.join("\n", failures));
        }
    }

    static boolean isSurveyInput(Path p) {
        final String n = p.getFileName().toString().toUpperCase(Locale.ROOT);
        if (!n.contains("UMBRA") && !n.endsWith(".ZIP")) {
            return false;
        }
        if (n.endsWith(".TIF")) {
            return true;
        }
        if (n.endsWith(".NITF")) {
            return n.contains("SIDD");
        }
        return n.endsWith(".ZIP") && zipHasUmbraContent(p.toFile());
    }

    private static boolean zipHasUmbraContent(File zip) {
        try (ZipFile z = new ZipFile(zip)) {
            return z.stream().anyMatch(e -> e.getName().toUpperCase(Locale.ROOT).contains("UMBRA"));
        } catch (IOException e) {
            return false;
        }
    }

    private static void surveyOne(File f) throws Exception {
        final String name = f.getName().toUpperCase(Locale.ROOT);
        final boolean isZip = name.endsWith(".ZIP");
        final JSONObject[] meta = findMetadata(f);

        ProductReader reader = ProductIO.getProductReaderForInput(f);
        assertNotNull(f + ": no reader", reader);
        if (name.endsWith(".TIF") && !(reader instanceof UmbraProductReader)) {
            // Cloud-optimised GeoTIFFs are also INTENDED for SNAP's GDAL GTiff reader; which INTENDED reader
            // ProductIO returns then depends on plug-in order (SNAP Desktop asks the user). Umbra must be INTENDED.
            final UmbraReaderPlugIn umbra = new UmbraReaderPlugIn();
            assertEquals(f + " tie with " + reader, DecodeQualification.INTENDED, umbra.getDecodeQualification(f));
            assertEquals(f + " -> " + reader, DecodeQualification.INTENDED, reader.getReaderPlugIn().getDecodeQualification(f));
            System.out.println("TIE " + f.getName() + " Umbra and " + reader.getReaderPlugIn().getClass().getSimpleName());
            reader = umbra.createReaderInstance();
        }
        final boolean noMetadata = meta[0] == null && meta[1] == null;
        if (isZip && noMetadata && !(reader instanceof UmbraProductReader)) {
            // a zip of a bare GeoTIFF without Umbra metadata may be left to a generic reader
            System.out.println("GENERIC " + f.getName() + " -> " + reader.getReaderPlugIn().getClass().getSimpleName());
            assertRefused(new UmbraReaderPlugIn().createReaderInstance(), f);
            return;
        }
        if (name.endsWith(".NITF")) {
            assertTrue(f + " -> " + reader, reader instanceof UmbraSICDProductReader);
        } else {
            assertTrue(f + " -> " + reader, reader instanceof UmbraProductReader);
        }

        if (isZip && noMetadata) {
            assertRefused(reader, f);
            return;
        }

        final Product p = reader.readProductNodes(f, null);
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(p);
            final int w = p.getSceneRasterWidth(), h = p.getSceneRasterHeight();
            assertEquals("width", w, abs.getAttributeInt(AbstractMetadata.num_samples_per_line));
            assertEquals("height", h, abs.getAttributeInt(AbstractMetadata.num_output_lines));

            // the stated detected-image size: rows are lines, columns samples
            final int[] statedSize = statedDetectedSize(meta);
            final boolean detectedTif = name.endsWith(".TIF") && !name.contains("_CSI");
            final boolean subset = detectedTif && statedSize != null && (statedSize[0] != w || statedSize[1] != h);

            assertNotNull("geocoding", p.getSceneGeoCoding());
            final double[] expCentre = expectedCentreLatLon(meta);
            final GeoPos centre = p.getSceneGeoCoding().getGeoPos(new PixelPos(w / 2.0, h / 2.0), null);
            final double err = distanceMeters(centre.lat, centre.lon, expCentre[0], expCentre[1]);
            if (subset) {
                // a cut of the delivered GEC (the small test fixture): its centre is not the scene centre
                System.out.println("SUBSET " + f.getName() + " " + w + "x" + h + " of stated "
                        + statedSize[0] + "x" + statedSize[1] + "; centre check skipped");
            } else {
                assertTrue("scene centre " + centre + " is " + (int) err + " m from " + expCentre[0] + "," + expCentre[1],
                        err < MAX_CENTRE_ERROR_M);
            }

            final Instant expStart = expectedStart(meta);
            final ProductData.UTC first = abs.getAttributeUTC(AbstractMetadata.first_line_time);
            assertEquals("first_line_time " + first, expStart, toInstant(first));
            final ProductData.UTC last = abs.getAttributeUTC(AbstractMetadata.last_line_time);
            assertTrue("last_line_time " + last + " before first " + first, last.getMJD() >= first.getMJD());

            final String pol = abs.getAttributeString(AbstractMetadata.mds1_tx_rx_polar);
            assertTrue("pol " + pol, pol.equals("VV") || pol.equals("HH") || pol.equals("HV") || pol.equals("VH"));

            final String pass = abs.getAttributeString(AbstractMetadata.PASS);
            assertTrue("PASS " + pass, pass.equals("ASCENDING") || pass.equals("DESCENDING"));
            final String sicdPass = siblingSicdPass(f);
            if (sicdPass != null) {
                assertEquals("PASS vs sibling SICD orbit", sicdPass, pass);
            }

            final Band band = p.getBandAt(0);
            final int bw = Math.min(64, w), bh = Math.min(64, h);
            final Raster data = band.getSourceImage().getData(new Rectangle(w / 2 - bw / 2, h / 2 - bh / 2, bw, bh));
            double sum = 0;
            for (int y = data.getMinY(); y < data.getMinY() + bh; y++) {
                for (int x = data.getMinX(); x < data.getMinX() + bw; x++) {
                    sum += Math.abs(data.getSampleDouble(x, y, 0));
                }
            }
            assertTrue(band.getName() + " centre block is all zero", sum > 0);

            System.out.println("OK " + f.getName() + " " + p.getProductType() + " " + w + "x" + h + " pol " + pol
                    + " " + pass + " start " + first + " centre err " + (int) err + " m bands "
                    + String.join(",", p.getBandNames()));
        } finally {
            p.dispose();
        }
    }

    /** A zip without any Umbra metadata file must be refused with an explanation, not an NPE. */
    private static void assertRefused(ProductReader reader, File f) {
        try {
            Product p = reader.readProductNodes(f, null);
            p.dispose();
            fail(f + " has no Umbra metadata but was opened");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("no Umbra metadata"));
            System.out.println("REFUSED " + f.getName() + ": " + expected.getMessage());
        }
    }

    /** PASS of the native-read SICD sitting next to the input, or null when there is none. */
    private static String siblingSicdPass(File f) throws IOException {
        final File parent = f.getParentFile();
        final String prefix = collectPrefix(f.getName());
        final File[] sicds = parent.listFiles((d, n) -> n.toUpperCase(Locale.ROOT).endsWith("_SICD.NITF")
                && (prefix == null || n.startsWith(prefix)));
        if (sicds == null || sicds.length != 1 || f.getName().toUpperCase(Locale.ROOT).endsWith(".ZIP")) {
            return null;
        }
        final Product sicd = ProductIO.readProduct(sicds[0]);
        try {
            return AbstractMetadata.getAbstractedMetadata(sicd).getAttributeString(AbstractMetadata.PASS);
        } finally {
            sicd.dispose();
        }
    }

    private static String collectPrefix(String name) {
        final int i = name.toUpperCase(Locale.ROOT).indexOf("UMBRA-");
        return i < 0 ? null : name.substring(0, Math.min(name.length(), i + 8));
    }

    /** [primary Umbra metadata (METADATA.json / MM.json / plain json), STAC item] for the delivery. */
    private static JSONObject[] findMetadata(File f) throws Exception {
        final JSONObject[] out = new JSONObject[2];
        if (f.getName().toUpperCase(Locale.ROOT).endsWith(".ZIP")) {
            try (ZipFile z = new ZipFile(f)) {
                final Enumeration<? extends ZipEntry> en = z.entries();
                while (en.hasMoreElements()) {
                    final ZipEntry e = en.nextElement();
                    final String n = e.getName();
                    if (n.startsWith("__MACOSX") || !n.toLowerCase(Locale.ROOT).endsWith(".json")) {
                        continue;
                    }
                    try (Reader r = new InputStreamReader(z.getInputStream(e), StandardCharsets.UTF_8)) {
                        store(out, n, (JSONObject) new JSONParser().parse(r));
                    }
                }
            }
            return out;
        }
        final String prefix = collectPrefix(f.getName());
        final File[] jsons = f.getParentFile().listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".json")
                && (prefix == null || n.startsWith(prefix)));
        if (jsons != null) {
            for (File j : jsons) {
                try (Reader r = Files.newBufferedReader(j.toPath(), StandardCharsets.UTF_8)) {
                    store(out, j.getName(), (JSONObject) new JSONParser().parse(r));
                }
            }
        }
        return out;
    }

    private static void store(JSONObject[] out, String name, JSONObject json) {
        if (name.toLowerCase(Locale.ROOT).contains(".stac")) {
            out[1] = json;
        } else {
            out[0] = json;
        }
    }

    private static JSONObject collect(JSONObject json) {
        final JSONArray collects = (JSONArray) json.get("collects");
        return collects == null ? null : (JSONObject) collects.get(0);
    }

    private static double[] expectedCentreLatLon(JSONObject[] meta) {
        if (meta[0] != null && collect(meta[0]) != null) {
            final JSONArray c = (JSONArray) ((JSONObject) collect(meta[0]).get("sceneCenterPointLla")).get("coordinates");
            return new double[]{((Number) c.get(1)).doubleValue(), ((Number) c.get(0)).doubleValue()};
        }
        final JSONObject polygon = meta[0] != null ? (JSONObject) meta[0].get("scene_extent_geojson")
                : (JSONObject) meta[1].get("geometry");
        final JSONArray ring = (JSONArray) ((JSONArray) polygon.get("coordinates")).get(0);
        double lat = 0, lon = 0;
        final int n = ring.size() - 1; // closed ring: last vertex repeats the first
        for (int i = 0; i < n; i++) {
            final JSONArray v = (JSONArray) ring.get(i);
            lon += ((Number) v.get(0)).doubleValue();
            lat += ((Number) v.get(1)).doubleValue();
        }
        return new double[]{lat / n, lon / n};
    }

    /** {columns, rows} of the detected image stated in the metadata, or null. */
    private static int[] statedDetectedSize(JSONObject[] meta) {
        if (meta[0] == null) {
            return null;
        }
        final JSONObject derived = (JSONObject) meta[0].get("derivedProducts");
        if (derived != null && derived.get("GEC") instanceof JSONArray) {
            final JSONObject gec = (JSONObject) ((JSONArray) derived.get("GEC")).get(0);
            return new int[]{((Number) gec.get("numColumns")).intValue(), ((Number) gec.get("numRows")).intValue()};
        }
        final JSONObject snake = (JSONObject) meta[0].get("derived_products");
        if (snake != null && snake.get("detected_image") instanceof JSONObject) {
            final JSONObject det = (JSONObject) snake.get("detected_image");
            return new int[]{((Number) det.get("num_cols")).intValue(), ((Number) det.get("num_rows")).intValue()};
        }
        return null;
    }

    private static Instant expectedStart(JSONObject[] meta) {
        final String s;
        if (meta[0] != null && collect(meta[0]) != null) {
            s = (String) collect(meta[0]).get("startAtUTC");
        } else if (meta[0] != null) {
            s = (String) ((JSONObject) meta[0].get("qa")).get("collect_start_utc");
        } else {
            s = (String) ((JSONObject) meta[1].get("properties")).get("start_datetime");
        }
        String iso = s.trim().replace(' ', 'T');
        if (iso.endsWith("Z") || iso.matches(".*[+-]\\d\\d:\\d\\d$")) {
            return java.time.OffsetDateTime.parse(iso).toInstant();
        }
        return java.time.LocalDateTime.parse(iso).toInstant(java.time.ZoneOffset.UTC);
    }

    private static Instant toInstant(ProductData.UTC utc) {
        final Instant mjd2000 = Instant.parse("2000-01-01T00:00:00Z");
        return mjd2000.plusSeconds(utc.getDaysFraction() * 86400L + utc.getSecondsFraction())
                .plusNanos(utc.getMicroSecondsFraction() * 1000L);
    }

    private static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        final double r = 6371008.8;
        final double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
        final double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }
}
