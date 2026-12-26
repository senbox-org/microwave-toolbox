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
package eu.esa.sar.cloud.opendata;

import org.esa.snap.core.datamodel.ProductData;
import org.json.simple.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * Offline tests of {@link MaapBiomassOrbitAccess}. The catalogue answers mirror the live ESA MAAP
 * STAC layout observed 2026-12-15 (ids, start/end_datetime, enclosure_xml / enclosure_xsd /
 * metadata / zipper assets).
 */
public class TestMaapBiomassOrbitAccess {

    private static final String ID = "BIO_AUX_ORB____20261214T204741_20261214T210159_01_E2GRVT";
    private static final String ORBIT_XML = "<?xml version=\"1.0\"?>\n<Earth_Explorer_File><Data_Block/></Earth_Explorer_File>\n";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private LocalHttpServer server;
    private final AtomicInteger tokenCalls = new AtomicInteger();

    @Before
    public void setUp() throws IOException {
        server = new LocalHttpServer();
        server.on("/token", (ex, req) -> {
            tokenCalls.incrementAndGet();
            if ("refresh_token".equals(req.param("grant_type")) && "offline+tok/=".equals(req.param("refresh_token"))
                    && "offline-token".equals(req.param("client_id")) && req.param("client_secret") != null) {
                LocalHttpServer.send(ex, 200, "application/json", "{\"access_token\":\"acc\",\"expires_in\":300}");
            } else {
                LocalHttpServer.send(ex, 400, "application/json",
                        "{\"error\":\"invalid_grant\",\"error_description\":\"Offline user session not found\"}");
            }
        });
    }

    @After
    public void tearDown() {
        server.close();
    }

    private MaapBiomassOrbitAccess client(String offlineToken) {
        return new MaapBiomassOrbitAccess(offlineToken, server.url("/catalogue/"), server.url("/token"),
                new HttpSupport(2, 1), TestDataSpaces.LOOPBACK);
    }

    private String feature(String id, String start, String end, String processed, boolean withXml) {
        final String base = server.url("/data/" + id);
        return "{\"id\":\"" + id + "\",\"properties\":{\"start_datetime\":\"" + start + "\",\"end_datetime\":\"" + end
                + "\",\"datetime\":\"" + start + "\",\"processing:datetime\":\"" + processed + "\",\"product:type\":\"AUX_ORB___\"},"
                + "\"assets\":{"
                + "\"product\":{\"href\":\"" + server.url("/data/zipper/" + id) + "\",\"type\":\"application/zip\",\"roles\":[\"data\",\"metadata\",\"archive\"]},"
                + "\"metadata_iso_19139\":{\"href\":\"" + server.url("/catalogue/items/" + id) + "?httpAccept=application/vnd.iso.19139%2Bxml\",\"type\":\"application/vnd.iso.19139+xml\",\"roles\":[\"metadata\"]},"
                + "\"enclosure_xsd\":{\"href\":\"" + base + "/support/bio_aux_orbit.xsd\",\"type\":\"text/xml\",\"roles\":[\"data\"]}"
                + (withXml ? ",\"enclosure_xml\":{\"href\":\"" + base + "/data/orbit.xml\",\"type\":\"text/xml\",\"roles\":[\"data\"]}" : "")
                + "}}";
    }

    private void catalogue(String... features) {
        server.on("/catalogue/collections/BiomassAux/items", (ex, req) -> LocalHttpServer.send(ex, 200,
                "application/geo+json", "{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", features) + "]}"));
    }

    // ------------------------------------------------------------------ time formatting

    @Test
    public void testToStacTimeRoundsToWholeSeconds() throws Exception {
        final ProductData.UTC t = ProductData.UTC.parse("2026-12-14 20:50:00.123456", "yyyy-MM-dd HH:mm:ss");
        assertEquals("2026-12-14T20:50:00Z", MaapBiomassOrbitAccess.toStacTime(t, false));
        assertEquals("2026-12-14T20:50:01Z", MaapBiomassOrbitAccess.toStacTime(t, true));
        final ProductData.UTC whole = ProductData.UTC.parse("2026-12-14 20:50:00", "yyyy-MM-dd HH:mm:ss");
        assertEquals("2026-12-14T20:50:00Z", MaapBiomassOrbitAccess.toStacTime(whole, true));
    }

    @Test
    public void testSearchRejectsProductDataUtcFormat() throws Exception {
        final ProductData.UTC t = ProductData.UTC.parse("2026-12-14 20:50:00.123456", "yyyy-MM-dd HH:mm:ss");
        for (String bad : new String[]{t.format(), "2026-12-14T20:50:00.123456Z", "2026-12-14 20:50:00Z"}) {
            try {
                client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, bad);
                fail("expected IllegalArgumentException for " + bad);
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("toStacTime"));
            }
        }
        assertTrue(server.requests.isEmpty());
    }

    // ------------------------------------------------------------------ search

    @Test
    public void testSearchQueryParameters() throws Exception {
        catalogue(feature(ID, "2026-12-14T20:47:40.937Z", "2026-12-14T21:01:58.937Z", "2026-12-15T16:45:29Z", true));
        final MaapBiomassOrbitAccess.Result r = client(null).search(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z", "2026-12-14T20:51:00Z");
        assertNotNull(r);
        assertEquals(ID, r.id);
        assertEquals(server.url("/data/" + ID + "/data/orbit.xml"), r.href);
        assertEquals(Instant.parse("2026-12-14T20:47:40.937Z"), r.getValidityStart());

        final LocalHttpServer.Request req = server.requestsTo("/catalogue/collections/BiomassAux/items").get(0);
        assertEquals("2026-12-14T20:50:00Z/2026-12-14T20:51:00Z", req.param("datetime"));
        assertEquals("cql2-text", req.param("filter-lang"));
        assertEquals("product:type='AUX_ORB___'", req.param("filter"));
        assertEquals(String.valueOf(MaapBiomassOrbitAccess.SEARCH_LIMIT), req.param("limit"));
        assertNull("search is anonymous", req.header("Authorization"));
        assertEquals("no token exchange for searching", 0, tokenCalls.get());
    }

    @Test
    public void testSearchByTimeUsesInstant() throws Exception {
        catalogue();
        assertNull(client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, "2026-12-14T20:50:00.123Z"));
        assertEquals("2026-12-14T20:50:00.123Z",
                server.requestsTo("/catalogue/collections/BiomassAux/items").get(0).param("datetime"));
    }

    @Test
    public void testSearchPrefersFullCoverageThenNewestProcessing() throws Exception {
        catalogue(
                // overlaps, but does not cover the end of the window
                feature("PARTIAL", "2026-12-14T20:40:00Z", "2026-12-14T20:50:30Z", "2026-12-16T00:00:00Z", true),
                feature("OLD", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z", "2026-12-15T10:00:00Z", true),
                feature("NEW", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z", "2026-12-15T12:00:00Z", true));
        final MaapBiomassOrbitAccess.Result r = client(null).search(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z", "2026-12-14T20:51:00Z");
        assertEquals("NEW", r.id);
    }

    @Test
    public void testSearchFallsBackToLargestOverlap() throws Exception {
        catalogue(
                feature("A", "2026-12-14T20:40:00Z", "2026-12-14T20:50:10Z", "2026-12-15T10:00:00Z", true),
                feature("B", "2026-12-14T20:50:10Z", "2026-12-14T21:05:00Z", "2026-12-15T10:00:00Z", true));
        final MaapBiomassOrbitAccess.Result r = client(null).search(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z", "2026-12-14T20:51:00Z");
        assertEquals("B", r.id);
    }

    @Test
    public void testItemWithoutOrbitXmlIsSkipped() throws Exception {
        catalogue(feature(ID, "2026-12-14T20:47:40Z", "2026-12-14T21:01:58Z", "2026-12-15T16:45:29Z", false));
        assertNull("the xsd, metadata record and zipper archive are not orbit files",
                client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, "2026-12-14T20:50:00Z"));
    }

    @Test
    public void testSelectOrbitAssetIgnoresSchemaAndMetadata() throws Exception {
        final JSONObject assets = (JSONObject) DataSpaces.parseObject("{"
                + "\"a_schema\":{\"href\":\"https://x/y/bio_aux_orbit.xsd\",\"type\":\"text/xml\",\"roles\":[\"data\"]},"
                + "\"b_meta\":{\"href\":\"https://x/items/1?httpAccept=application/gml%2Bxml\",\"type\":\"application/gml+xml\",\"roles\":[\"metadata\"]},"
                + "\"c_orbit\":{\"href\":\"https://x/y/orbit.EOF\",\"roles\":[\"data\"]}}", "test");
        assertEquals("https://x/y/orbit.EOF", MaapBiomassOrbitAccess.selectOrbitAsset(assets).get("href"));
    }

    @Test
    public void testSearchHttpErrorIsRaised() {
        server.on("/catalogue/collections/BiomassAux/items", (ex, req) -> LocalHttpServer.send(ex, 400,
                "application/json", "{\"error\":{\"code\":400,\"message\":\"Parameter datetime should have the following format\"}}"));
        try {
            client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, "2026-12-14T20:50:00Z");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP 400"));
        }
    }

    // ------------------------------------------------------------------ download

    private MaapBiomassOrbitAccess.Result hit() {
        return new MaapBiomassOrbitAccess.Result(ID, server.url("/data/" + ID + "/data/orbit.xml"));
    }

    @Test
    public void testDownloadExchangesTokenAndSavesEof() throws Exception {
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) -> {
            if ("Bearer acc".equals(req.header("Authorization"))) {
                LocalHttpServer.send(ex, 200, "text/xml", ORBIT_XML);
            } else {
                LocalHttpServer.send(ex, 401, "text/plain", "unauthorized");
            }
        });
        final File f = client("offline+tok/=").download(hit(), tmp.getRoot());
        assertEquals(ID + ".EOF", f.getName());
        assertEquals(ORBIT_XML, new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        assertEquals(1, tokenCalls.get());
    }

    @Test
    public void testExpiredOfflineTokenIsExplained() {
        try {
            client("expired").download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("90 days"));
        }
        assertTrue(server.requestsTo("/data/" + ID + "/data/orbit.xml").isEmpty());
    }

    @Test
    public void testMissingOfflineTokenIsExplained() {
        try {
            client(null).download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(MaapBiomassOrbitAccess.OFFLINE_TOKEN_PROPERTY));
            assertTrue(e.getMessage(), e.getMessage().contains(MaapBiomassOrbitAccess.MAAP_REPO));
        }
        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void testHttpErrorIsNeverCachedAsOrbit() throws Exception {
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) ->
                LocalHttpServer.send(ex, 403, "application/json", "{\"detail\":\"forbidden\"}"));
        try {
            client("offline+tok/=").download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP 403"));
        }
        assertFalse(new File(tmp.getRoot(), ID + ".EOF").exists());
    }

    @Test
    public void testNonXmlContentIsRejected() throws Exception {
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) ->
                LocalHttpServer.send(ex, 200, "application/json", "{\"status\":\"maintenance\"}"));
        try {
            client("offline+tok/=").download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("orbit XML"));
        }
        assertFalse(new File(tmp.getRoot(), ID + ".EOF").exists());
    }

    @Test
    public void testCachedFilesValidatedBeforeReuse() throws Exception {
        final File cached = new File(tmp.getRoot(), ID + ".EOF");
        Files.write(cached.toPath(), ORBIT_XML.getBytes(StandardCharsets.UTF_8));
        assertEquals(cached, client(null).download(hit(), tmp.getRoot()));
        assertTrue("valid cache: no token, no download", server.requests.isEmpty());

        // an error body cached by the previous implementation is replaced
        Files.write(cached.toPath(), "{\"detail\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8));
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) -> LocalHttpServer.send(ex, 200, "text/xml", ORBIT_XML));
        client("offline+tok/=").download(hit(), tmp.getRoot());
        assertEquals(ORBIT_XML, new String(Files.readAllBytes(cached.toPath()), StandardCharsets.UTF_8));
    }

    @Test
    public void testUnsafeIdIsRefused() {
        try {
            client("offline+tok/=").download(new MaapBiomassOrbitAccess.Result("..\\..\\x", "http://h/x.xml"), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsafe"));
        }
        assertTrue(Arrays.asList(tmp.getRoot().list()).isEmpty());
    }

    // ------------------------------------------------------------------ round 2

    @Test
    public void testHtmlPageWith200IsNotCachedAsOrbit() throws Exception {
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) -> LocalHttpServer.send(ex, 200, "text/html",
                "<!DOCTYPE html>\n<html><body>Sign in to ESA MAAP</body></html>"));
        try {
            client("offline+tok/=").download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("orbit XML"));
        }
        assertFalse(new File(tmp.getRoot(), ID + ".EOF").exists());
    }

    @Test
    public void testIsPlausibleOrbitFile() throws Exception {
        final File f = new File(tmp.getRoot(), ID + ".EOF");
        assertFalse(MaapBiomassOrbitAccess.isPlausibleOrbitFile(f));
        Files.write(f.toPath(), ORBIT_XML.getBytes(StandardCharsets.UTF_8));
        assertTrue(MaapBiomassOrbitAccess.isPlausibleOrbitFile(f));
        Files.write(f.toPath(), "<html>error</html>".getBytes(StandardCharsets.UTF_8));
        assertFalse(MaapBiomassOrbitAccess.isPlausibleOrbitFile(f));
    }

    @Test
    public void testNoOverlapGivesNull() throws Exception {
        catalogue(feature("FAR", "2026-12-14T10:00:00Z", "2026-12-14T10:10:00Z", "2026-12-15T10:00:00Z", true));
        assertNull(client(null).search(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z", "2026-12-14T20:51:00Z"));
    }

    @Test
    public void testRotatedClientSecretIsExplained() {
        server.on("/token", (ex, req) -> LocalHttpServer.send(ex, 401, "application/json",
                "{\"error\":\"invalid_client\",\"error_description\":\"Invalid client credentials\"}"));
        try {
            client("offline+tok/=").download(hit(), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(MaapBiomassOrbitAccess.CLIENT_SECRET_PROPERTY));
        }
    }

    @Test
    public void testAssetSizeIsEnforced() throws Exception {
        final String withSize = feature(ID, "2026-12-14T20:47:40Z", "2026-12-14T21:01:58Z", "2026-12-15T16:45:29Z", true)
                .replace("\"type\":\"text/xml\",\"roles\":[\"data\"]}}", "\"type\":\"text/xml\",\"roles\":[\"data\"],\"file:size\":9999}}");
        catalogue(withSize);
        final MaapBiomassOrbitAccess.Result r = client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z");
        assertEquals(9999L, r.size);
        server.on("/data/" + ID + "/data/orbit.xml", (ex, req) -> LocalHttpServer.send(ex, 200, "text/xml", ORBIT_XML));
        try {
            client("offline+tok/=").download(r, tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
        }
    }

    // ------------------------------------------------------------------ round 3

    @Test
    public void testSearchFollowsNextPages() throws Exception {
        final String page2 = server.url("/catalogue/page2");
        server.on("/catalogue/collections/BiomassAux/items", (ex, req) -> LocalHttpServer.send(ex, 200,
                "application/geo+json", "{\"features\":[" + feature("OLD", "2026-12-14T20:47:00Z",
                        "2026-12-14T21:01:00Z", "2026-12-15T10:00:00Z", true)
                        + "],\"links\":[{\"rel\":\"self\",\"href\":\"x\"},{\"rel\":\"next\",\"href\":\"" + page2 + "\"}]}"));
        server.on("/catalogue/page2", (ex, req) -> LocalHttpServer.send(ex, 200, "application/geo+json",
                "{\"features\":[" + feature("NEWEST", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z",
                        "2026-12-16T10:00:00Z", true) + "],\"links\":[{\"rel\":\"next\",\"href\":\""
                        + server.otherHostUrl("/catalogue/page3") + "\"}]}"));
        final MaapBiomassOrbitAccess.Result r = client(null).searchByTime(MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB,
                "2026-12-14T20:50:00Z");
        assertEquals("the newest reprocessing on page 2 wins", "NEWEST", r.id);
        assertTrue("next link to another host is not followed", server.requestsTo("/catalogue/page3").isEmpty());
    }

    private static MaapBiomassOrbitAccess.Result item(String id, String start, String end, String processed) {
        final MaapBiomassOrbitAccess.Result r = new MaapBiomassOrbitAccess.Result(id, "https://x/" + id);
        r.validityStart = java.time.Instant.parse(start);
        r.validityEnd = java.time.Instant.parse(end);
        r.processed = processed == null ? null : java.time.Instant.parse(processed);
        return r;
    }

    private static List<String> ids(List<MaapBiomassOrbitAccess.Result> rs) {
        final List<String> out = new java.util.ArrayList<>();
        for (MaapBiomassOrbitAccess.Result r : rs) {
            out.add(r.id);
        }
        return out;
    }

    @Test
    public void testSelectCover() {
        final java.time.Instant s = java.time.Instant.parse("2026-12-14T20:58:00Z");
        final java.time.Instant e = java.time.Instant.parse("2026-12-14T21:05:00Z");
        final List<MaapBiomassOrbitAccess.Result> items = List.of(
                item("A", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z", "2026-12-15T00:00:00Z"),
                item("A2", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z", "2026-12-16T00:00:00Z"),
                item("B", "2026-12-14T21:00:30Z", "2026-12-14T21:14:00Z", null),
                item("FAR", "2026-12-14T22:00:00Z", "2026-12-14T22:14:00Z", null));
        assertEquals("chain of the two items, newest reprocessing first",
                List.of("A2", "B"), ids(MaapBiomassOrbitAccess.selectCover(items, s, e)));
        assertEquals("one item covers", List.of("B"), ids(MaapBiomassOrbitAccess.selectCover(items,
                java.time.Instant.parse("2026-12-14T21:02:00Z"), java.time.Instant.parse("2026-12-14T21:03:00Z"))));
        assertTrue(MaapBiomassOrbitAccess.selectCover(items, java.time.Instant.parse("2026-12-14T23:00:00Z"),
                java.time.Instant.parse("2026-12-14T23:01:00Z")).isEmpty());
        // a gap in the catalogue: both sides are returned, the caller detects the gap in the vectors
        final List<MaapBiomassOrbitAccess.Result> gap = List.of(
                item("C", "2026-12-14T20:00:00Z", "2026-12-14T20:10:00Z", null),
                item("D", "2026-12-14T20:12:00Z", "2026-12-14T20:20:00Z", null));
        assertEquals(List.of("C", "D"), ids(MaapBiomassOrbitAccess.selectCover(gap,
                java.time.Instant.parse("2026-12-14T20:05:00Z"), java.time.Instant.parse("2026-12-14T20:15:00Z"))));
    }

    @Test
    public void testSearchCoveringDownloadsAChain() throws Exception {
        catalogue(feature("FIRST", "2026-12-14T20:47:00Z", "2026-12-14T21:01:00Z", "2026-12-15T10:00:00Z", true),
                feature("SECOND", "2026-12-14T21:00:30Z", "2026-12-14T21:14:00Z", "2026-12-15T10:00:00Z", true));
        final List<MaapBiomassOrbitAccess.Result> chain = client(null).searchCovering(
                MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, "2026-12-14T20:59:00Z", "2026-12-14T21:03:00Z");
        assertEquals(List.of("FIRST", "SECOND"), ids(chain));
    }

    @Test
    public void testItemWithOnlyDatetime() {
        final org.json.simple.JSONObject f = (org.json.simple.JSONObject) org.json.simple.JSONValue.parse(
                "{\"id\":\"X\",\"properties\":{\"datetime\":\"2026-12-14T20:00:00Z\"},\"assets\":{\"enclosure_xml\":"
                        + "{\"href\":\"https://x/o.xml\",\"type\":\"text/xml\",\"roles\":[\"data\"]}}}");
        final MaapBiomassOrbitAccess.Result r = MaapBiomassOrbitAccess.toResult(f);
        assertEquals(java.time.Instant.parse("2026-12-14T20:00:00Z"), r.validityStart);
        assertEquals(r.validityStart, r.validityEnd);
        assertNull(r.processed);
        assertEquals(-1, r.size);
    }

    @Test
    public void testClientSecretAndTokenFromProperties() throws Exception {
        final String oldSecret = System.getProperty(MaapBiomassOrbitAccess.CLIENT_SECRET_PROPERTY);
        System.setProperty(MaapBiomassOrbitAccess.CLIENT_SECRET_PROPERTY, "rotated-secret");
        try {
            server.on("/data/" + ID + "/data/orbit.xml", (ex, req) -> LocalHttpServer.send(ex, 200, "text/xml", ORBIT_XML));
            client("offline+tok/=").download(hit(), tmp.getRoot());
            assertEquals("rotated-secret", server.requestsTo("/token").get(0).param("client_secret"));
        } finally {
            if (oldSecret == null) {
                System.clearProperty(MaapBiomassOrbitAccess.CLIENT_SECRET_PROPERTY);
            } else {
                System.setProperty(MaapBiomassOrbitAccess.CLIENT_SECRET_PROPERTY, oldSecret);
            }
        }
    }
}
