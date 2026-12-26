/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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

import com.bc.ceres.core.NullProgressMonitor;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.*;

/**
 * Offline tests of {@link DataSpaces} against a loopback HTTP server: no credentials or network needed.
 * The live end-to-end test is {@link TestDataSpacesLongTest}.
 */
public class TestDataSpaces {

    private static final String PASSWORD = "p&ss+w%rd=#é ?";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private LocalHttpServer server;
    private final AtomicInteger tokenCalls = new AtomicInteger();
    private volatile long tokenLifetime = 600;

    @Before
    public void setUp() throws IOException {
        server = new LocalHttpServer();
        server.on("/token", (ex, req) -> {
            tokenCalls.incrementAndGet();
            if ("user".equals(req.param("username")) && PASSWORD.equals(req.param("password"))
                    && "password".equals(req.param("grant_type")) && "cdse-public".equals(req.param("client_id"))) {
                LocalHttpServer.send(ex, 200, "application/json",
                        "{\"access_token\":\"tok" + tokenCalls.get() + "\",\"expires_in\":" + tokenLifetime + "}");
            } else {
                LocalHttpServer.send(ex, 401, "application/json", "{\"error\":\"invalid_grant\"}");
            }
        });
    }

    @After
    public void tearDown() {
        server.close();
    }

    private DataSpaces client(String user, String password) {
        return new DataSpaces(user, password, null, server.url("/catalogue"), server.url("/download"),
                server.url("/token"), new HttpSupport(3, 1), LOOPBACK);
    }

    /** The token may go to the loopback test server only (never to "localhost", the foreign host). */
    static final java.util.function.Predicate<String> LOOPBACK = h -> h.equals("127.0.0.1");

    private static byte[] zipBytes(int payloadSize) throws IOException {
        final ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            zos.putNextEntry(new ZipEntry("manifest.safe"));
            // incompressible, so the archive really is about payloadSize bytes
            final byte[] payload = new byte[payloadSize];
            new java.util.Random(42).nextBytes(payload);
            zos.write(payload);
            zos.closeEntry();
        }
        return bos.toByteArray();
    }

    private static String md5Hex(byte[] data) throws Exception {
        final java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
        final StringBuilder sb = new StringBuilder();
        for (byte b : md.digest(data)) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }

    private DataSpaces.Result result(String name, long length, String md5) {
        final DataSpaces.Result r = new DataSpaces.Result(server.url("/download(abc)/$value"), name,
                "2024-05-03T00:50:00.000Z", "2024-05-03T00:51:00.000Z", new JSONObject());
        r.contentLength = length;
        r.md5 = md5;
        return r;
    }

    // ------------------------------------------------------------------ constructQuery

    @Test
    public void testConstructQuery() {
        final String query = client(null, null).constructQuery("SENTINEL-1", "IW_ETA__AX",
                "2024-05-03T00:50:00.000Z", "2024-05-03T00:51:00.000Z");
        assertTrue(query.contains("Collection/Name eq 'SENTINEL-1'"));
        assertTrue(query.contains("att/OData.CSC.StringAttribute/Value eq 'IW_ETA__AX'"));
        // Temporal OVERLAP, not containment (see DataSpaces.constructQuery); each clause with its date
        // so a swapped pair also fails.
        assertTrue(query.contains("ContentDate/Start lt 2024-05-03T00:51:00.000Z"));
        assertTrue(query.contains("ContentDate/End gt 2024-05-03T00:50:00.000Z"));
    }

    @Test
    public void testConstructQueryEscapesQuotes() {
        final String query = client(null, null).constructQuery("O'Brien", "X",
                "2024-01-01T00:00:00Z", "2024-01-02T00:00:00Z");
        assertTrue(query.contains("Collection/Name eq 'O''Brien'"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testConstructQueryRejectsNonIsoDate() {
        // ProductData.UTC.format() style must not reach the server
        client(null, null).constructQuery("SENTINEL-1", "IW_ETA__AX",
                "03-MAY-2024 00:50:00.000000", "2024-05-03T00:51:00.000Z");
    }

    @Test
    public void testConstructorDoesNoNetworkAccess() {
        final DataSpaces ds = client("user", PASSWORD);
        assertTrue(ds.hasCredentials());
        assertTrue(ds.hasToken());
        assertTrue(server.requests.isEmpty());
        assertFalse(client(null, null).hasCredentials());
    }

    // ------------------------------------------------------------------ getResults

    @Test
    public void testGetResultsEmptyAndNull() {
        final DataSpaces ds = client(null, null);
        final JSONObject response = new JSONObject();
        response.put("value", new JSONArray());
        assertEquals(0, ds.getResults(response).length);
        assertEquals(0, ds.getResults(null).length);
        assertEquals(0, ds.getResults(new JSONObject()).length);
    }

    @Test
    public void testGetResultsParsesSizeAndChecksum() throws Exception {
        final String json = "{\"value\":[{\"Id\":\"abc-123\",\"Name\":\"S1A_IW_ETA__AX_20240503\","
                + "\"ContentLength\":12345,"
                + "\"Checksum\":[{\"Value\":\"b3\",\"Algorithm\":\"BLAKE3\"},{\"Value\":\"0123abcd\",\"Algorithm\":\"MD5\"}],"
                + "\"GeoFootprint\":{\"type\":\"Polygon\"},"
                + "\"ContentDate\":{\"Start\":\"2024-05-03T00:50:00.000Z\",\"End\":\"2024-05-03T00:51:00.000Z\"}}]}";
        final DataSpaces.Result[] results = client(null, null).getResults(DataSpaces.parseObject(json, "test"));
        assertEquals(1, results.length);
        assertEquals("S1A_IW_ETA__AX_20240503", results[0].getName());
        assertEquals("2024-05-03T00:50:00.000Z", results[0].getStartTime());
        assertEquals("2024-05-03T00:51:00.000Z", results[0].getEndTime());
        assertEquals(12345L, results[0].getContentLength());
        assertEquals("0123abcd", results[0].md5);
        assertNotNull(results[0].footprint);
        assertTrue(results[0].getUrl().endsWith("/download(abc-123)/$value"));
    }

    @Test
    public void testGetResultsSkipsMalformedEntries() {
        final JSONArray features = new JSONArray();
        final JSONObject noDates = new JSONObject();
        noDates.put("Id", "x");
        noDates.put("Name", "no-dates");
        features.add(noDates);
        features.add("not an object");
        final JSONObject good = new JSONObject();
        good.put("Id", "id-1");
        good.put("Name", "product-1");
        good.put("ContentDate", new JSONObject());
        features.add(good);
        final JSONObject response = new JSONObject();
        response.put("value", features);

        final DataSpaces.Result[] results = client(null, null).getResults(response);
        assertEquals(1, results.length);
        assertEquals("product-1", results[0].getName());
        assertEquals(-1L, results[0].getContentLength());
        assertNull(results[0].md5);
    }

    // ------------------------------------------------------------------ query

    @Test
    public void testQueryFollowsPagesAnonymously() throws Exception {
        server.on("/catalogue", (ex, req) -> {
            if (req.rawQuery.contains("page=2")) {
                LocalHttpServer.send(ex, 200, "application/json", "{\"value\":[{\"Id\":\"2\"}]}");
            } else {
                LocalHttpServer.send(ex, 200, "application/json", "{\"value\":[{\"Id\":\"1\"}],"
                        + "\"@odata.nextLink\":\"" + server.url("/catalogue") + "?page=2\"}");
            }
        });
        final JSONObject result = client("user", PASSWORD).query("Collection/Name eq 'SENTINEL-1'");
        assertEquals(2, ((JSONArray) result.get("value")).size());

        final List<LocalHttpServer.Request> reqs = server.requestsTo("/catalogue");
        assertEquals(2, reqs.size());
        assertEquals("Collection/Name eq 'SENTINEL-1'", reqs.get(0).param("$filter"));
        assertEquals(String.valueOf(DataSpaces.PAGE_SIZE), reqs.get(0).param("$top"));
        assertEquals("ContentDate/Start asc", reqs.get(0).param("$orderby"));
        assertNull("catalogue search is anonymous", reqs.get(0).header("Authorization"));
        assertEquals("no login needed for searching", 0, tokenCalls.get());
    }

    @Test
    public void testQueryRetriesTransientErrors() throws Exception {
        final AtomicInteger calls = new AtomicInteger();
        server.on("/catalogue", (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                LocalHttpServer.send(ex, 503, "text/plain", "busy");
            } else {
                LocalHttpServer.send(ex, 200, "application/json", "{\"value\":[]}");
            }
        });
        client(null, null).query("x");
        assertEquals(2, calls.get());
    }

    @Test
    public void testQueryHttpErrorIsReported() {
        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 400, "application/json",
                "{\"detail\":\"Invalid filter\"}"));
        try {
            client(null, null).query("bad filter");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP 400"));
            assertTrue(e.getMessage(), e.getMessage().contains("Invalid filter"));
        }
        assertEquals("4xx is not retried", 1, server.requestsTo("/catalogue").size());
    }

    @Test
    public void testQueryUnparseableAnswer() {
        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 200, "text/html", "<html>maintenance</html>"));
        try {
            client(null, null).query("x");
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("maintenance"));
        }
    }

    // ------------------------------------------------------------------ login

    @Test
    public void testLoginEncodesSpecialCharactersAndCachesToken() throws Exception {
        final DataSpaces ds = client("user", PASSWORD);
        assertEquals("Bearer tok1", ds.getAccessToken());
        assertEquals("Bearer tok1", ds.getAccessToken());
        assertEquals("token reused while valid", 1, tokenCalls.get());
        final LocalHttpServer.Request req = server.requestsTo("/token").get(0);
        assertEquals("POST", req.method);
        assertTrue(req.header("Content-Type").startsWith("application/x-www-form-urlencoded"));
    }

    @Test
    public void testExpiredTokenIsRenewed() throws Exception {
        tokenLifetime = 1;      // below the renewal margin: every use renews
        final DataSpaces ds = client("user", PASSWORD);
        assertEquals("Bearer tok1", ds.getAccessToken());
        assertEquals("Bearer tok2", ds.getAccessToken());
    }

    @Test
    public void testWrongPasswordIsReportedAsSuch() {
        try {
            client("user", "wrong").getAccessToken();
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("login rejected"));
            assertTrue(e.getMessage(), e.getMessage().contains("401"));
            assertFalse("never echo the password", e.getMessage().contains("wrong"));
        }
        assertEquals("401 is not retried", 1, tokenCalls.get());
    }

    @Test
    public void testMissingCredentialsDownloadFailsWithoutNetwork() throws Exception {
        try {
            client(null, null).download(result("p", -1, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Product Library"));
        }
        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void testUnreadableStoredCredentialsAreRaised() {
        final IOException stored = new IOException("cannot be decrypted");
        final DataSpaces ds = new DataSpaces(null, null, stored, server.url("/catalogue"), server.url("/download"),
                server.url("/token"), new HttpSupport(1, 1), LOOPBACK);
        try {
            ds.getAccessToken();
            fail("expected IOException");
        } catch (IOException e) {
            assertSame(stored, e.getCause());
        }
    }

    // ------------------------------------------------------------------ download

    @Test
    public void testDownloadVerifiesAndPlacesFile() throws Exception {
        final byte[] zip = zipBytes(200_000);
        server.on("/download(abc)/$value", (ex, req) -> {
            assertEquals("Bearer tok1", req.header("Authorization"));
            LocalHttpServer.send(ex, 200, "application/zip", zip);
        });
        final File out = client("user", PASSWORD).download(result("P1", zip.length, md5Hex(zip)), tmp.getRoot());
        assertEquals(new File(tmp.getRoot(), "P1.zip"), out);
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        assertFalse(new File(tmp.getRoot(), "P1.zip.part").exists());
    }

    @Test
    public void testHttpErrorIsNotCached() throws Exception {
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 404, "application/json",
                "{\"detail\":\"Product not found\"}"));
        try {
            client("user", PASSWORD).download(result("P2", -1, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP 404"));
        }
        assertFalse(new File(tmp.getRoot(), "P2.zip").exists());
        assertFalse(new File(tmp.getRoot(), "P2.zip.part").exists());
    }

    @Test
    public void testErrorPageWith200IsRejected() throws Exception {
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "text/html",
                "<html>Service temporarily unavailable</html>"));
        try {
            client("user", PASSWORD).download(result("P3", -1, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("ZIP"));
        }
        assertFalse(new File(tmp.getRoot(), "P3.zip").exists());
    }

    @Test
    public void testChecksumMismatchIsRejected() throws Exception {
        final byte[] zip = zipBytes(1000);
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        try {
            client("user", PASSWORD).download(result("P4", zip.length, "00000000000000000000000000000000"), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("MD5"));
        }
        assertFalse(new File(tmp.getRoot(), "P4.zip").exists());
    }

    @Test
    public void testTruncatedTransferIsResumedWithRange() throws Exception {
        final byte[] zip = zipBytes(300_000);
        final int cut = zip.length / 3;
        final AtomicInteger calls = new AtomicInteger();
        server.on("/download(abc)/$value", (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                // announce the full length, send a third, drop the connection
                ex.sendResponseHeaders(200, zip.length);
                final OutputStream os = ex.getResponseBody();
                os.write(zip, 0, cut);
                os.flush();
                throw new IOException("simulated connection drop");
            }
            ex.getResponseHeaders().set("Content-Range", "bytes " + cut + "-" + (zip.length - 1) + "/" + zip.length);
            final byte[] rest = java.util.Arrays.copyOfRange(zip, cut, zip.length);
            LocalHttpServer.send(ex, 206, "application/zip", rest);
        });
        final File out = client("user", PASSWORD).download(result("P5", zip.length, md5Hex(zip)), tmp.getRoot());
        assertEquals(2, calls.get());
        assertEquals("bytes=" + cut + "-", server.requestsTo("/download(abc)/$value").get(1).header("Range"));
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
    }

    @Test
    public void testServerIgnoringRangeRestartsFromScratch() throws Exception {
        final byte[] zip = zipBytes(100_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on("/download(abc)/$value", (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                ex.sendResponseHeaders(200, zip.length);
                ex.getResponseBody().write(zip, 0, 1000);
                ex.getResponseBody().flush();
                throw new IOException("simulated connection drop");
            }
            LocalHttpServer.send(ex, 200, "application/zip", zip);    // ignores Range
        });
        final File out = client("user", PASSWORD).download(result("P6", zip.length, md5Hex(zip)), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
    }

    @Test
    public void testIncompleteDownloadFailsAfterRetries() throws Exception {
        final byte[] zip = zipBytes(1000);
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        try {
            client("user", PASSWORD).download(result("P7", zip.length + 10, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("incomplete"));
        }
        assertFalse(new File(tmp.getRoot(), "P7.zip").exists());
    }

    @Test
    public void testValidCachedFileIsReusedWithoutNetwork() throws Exception {
        final byte[] zip = zipBytes(500);
        Files.write(new File(tmp.getRoot(), "P8.zip").toPath(), zip);
        final File out = client(null, null).download(result("P8", zip.length, null), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        assertTrue("no login and no download for a valid cached file", server.requests.isEmpty());
    }

    @Test
    public void testInvalidCachedFilesAreReplaced() throws Exception {
        final byte[] zip = zipBytes(500);
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        final DataSpaces ds = client("user", PASSWORD);
        final File cached = new File(tmp.getRoot(), "P9.zip");

        // empty file left by an old failed download
        assertTrue(cached.createNewFile());
        assertArrayEquals(zip, Files.readAllBytes(ds.download(result("P9", -1, null), tmp.getRoot()).toPath()));

        // an error page cached by the old code
        Files.write(cached.toPath(), "{\"detail\":\"Expired signature!\"}".getBytes(StandardCharsets.UTF_8));
        assertArrayEquals(zip, Files.readAllBytes(ds.download(result("P9", -1, null), tmp.getRoot()).toPath()));

        // a truncated zip (wrong size)
        Files.write(cached.toPath(), java.util.Arrays.copyOf(zip, 100));
        assertArrayEquals(zip, Files.readAllBytes(ds.download(result("P9", zip.length, null), tmp.getRoot()).toPath()));
        assertEquals(3, server.requestsTo("/download(abc)/$value").size());
    }

    @Test
    public void testTokenNotForwardedToForeignRedirectHost() throws Exception {
        final byte[] zip = zipBytes(500);
        server.on("/download(abc)/$value", (ex, req) -> {
            ex.getResponseHeaders().set("Location", server.otherHostUrl("/bucket/object?X-Signature=secret"));
            LocalHttpServer.send(ex, 302, "text/plain", "");
        });
        server.on("/bucket/object", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        client("user", PASSWORD).download(result("P10", zip.length, null), tmp.getRoot());

        assertEquals("Bearer tok1", server.requestsTo("/download(abc)/$value").get(0).header("Authorization"));
        final LocalHttpServer.Request redirected = server.requestsTo("/bucket/object").get(0);
        assertNull("bearer token must not leak to another host", redirected.header("Authorization"));
        assertEquals("localhost", redirected.header("Host").replaceAll(":.*", ""));
    }

    @Test
    public void testTokenKeptOnSameHostRedirect() throws Exception {
        final byte[] zip = zipBytes(500);
        server.on("/download(abc)/$value", (ex, req) -> {
            ex.getResponseHeaders().set("Location", "/zipper/abc");
            LocalHttpServer.send(ex, 307, "text/plain", "");
        });
        server.on("/zipper/abc", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        client("user", PASSWORD).download(result("P11", zip.length, null), tmp.getRoot());
        assertEquals("Bearer tok1", server.requestsTo("/zipper/abc").get(0).header("Authorization"));
    }

    @Test
    public void testCancelledDownloadIsNotRetriedAndLeavesNothing() throws Exception {
        final byte[] zip = zipBytes(300_000);
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        final NullProgressMonitor cancelled = new NullProgressMonitor();
        cancelled.setCanceled(true);
        try {
            client("user", PASSWORD).download(result("P12", zip.length, null), tmp.getRoot(), cancelled);
            fail("expected cancellation");
        } catch (HttpSupport.CancelledDownloadException expected) {
            // ok
        }
        assertEquals(1, server.requestsTo("/download(abc)/$value").size());
        assertFalse(new File(tmp.getRoot(), "P12.zip").exists());
        assertFalse(new File(tmp.getRoot(), "P12.zip.part").exists());
    }

    @Test
    public void testUnsafeProductNameIsRefused() {
        try {
            client("user", PASSWORD).download(result("../../evil", -1, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("unsafe"));
        }
        assertTrue(server.requests.isEmpty());
    }

    @Test
    public void testConcurrentDownloadsOfSameProductTransferOnce() throws Exception {
        final byte[] zip = zipBytes(200_000);
        server.on("/download(abc)/$value", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        final DataSpaces ds = client("user", PASSWORD);
        final ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            final List<Future<File>> futures = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                futures.add(pool.submit(() -> ds.download(result("P13", zip.length, null), tmp.getRoot())));
            }
            for (Future<File> f : futures) {
                assertArrayEquals(zip, Files.readAllBytes(f.get().toPath()));
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, server.requestsTo("/download(abc)/$value").size());
    }

    // ------------------------------------------------------------------ round 2

    @Test
    public void testTokenNotSentToUntrustedFirstHost() throws Exception {
        final byte[] zip = zipBytes(500);
        server.on("/elsewhere", (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        final DataSpaces.Result r = new DataSpaces.Result(server.otherHostUrl("/elsewhere"), "P20",
                "2024-05-03T00:50:00.000Z", "2024-05-03T00:51:00.000Z", null);
        client("user", PASSWORD).download(r, tmp.getRoot());
        assertNull(server.requestsTo("/elsewhere").get(0).header("Authorization"));
    }

    @Test(timeout = 20_000)
    public void testCancelAbortsWithoutDrainingTheBody() throws Exception {
        // announces 2 GB and trickles data: draining it on close would never finish within the timeout
        server.on("/download(abc)/$value", (ex, req) -> {
            ex.getResponseHeaders().set("Content-Type", "application/zip");
            ex.sendResponseHeaders(200, 2L << 30);
            final OutputStream os = ex.getResponseBody();
            final byte[] chunk = new byte[64 * 1024];
            chunk[0] = 'P';
            chunk[1] = 'K';
            chunk[2] = 3;
            chunk[3] = 4;
            for (int i = 0; i < 2000; i++) {
                os.write(chunk);
                os.flush();
                try {
                    Thread.sleep(20);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        final com.bc.ceres.core.NullProgressMonitor pm = new com.bc.ceres.core.NullProgressMonitor() {
            int calls;

            @Override
            public boolean isCanceled() {
                return ++calls > 3;     // cancel after a few chunks
            }
        };
        final long t0 = System.currentTimeMillis();
        try {
            client("user", PASSWORD).download(result("P21", 2L << 30, null), tmp.getRoot(), pm);
            fail("expected cancellation");
        } catch (HttpSupport.CancelledDownloadException expected) {
            // ok
        }
        assertTrue("cancel must not wait for the body", System.currentTimeMillis() - t0 < 10_000);
        assertFalse(new File(tmp.getRoot(), "P21.zip.part").exists());
    }

    @Test
    public void testTokenRenewalFailureDuringDownloadIsNotRetriedTwice() throws Exception {
        tokenLifetime = 1;      // every use renews
        final AtomicInteger downloads = new AtomicInteger();
        server.on("/download(abc)/$value", (ex, req) -> {
            downloads.incrementAndGet();
            LocalHttpServer.send(ex, 503, "text/plain", "busy");
        });
        // the first two token calls work (fail-fast check + attempt 1), then the IdP is down
        server.on("/token", (ex, req) -> {
            if (tokenCalls.incrementAndGet() <= 2) {
                LocalHttpServer.send(ex, 200, "application/json", "{\"access_token\":\"t\",\"expires_in\":1}");
            } else {
                LocalHttpServer.send(ex, 503, "text/plain", "idp down");
            }
        });
        try {
            client("user", PASSWORD).download(result("P22", -1, null), tmp.getRoot());
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("login failed"));
        }
        assertEquals(1, downloads.get());
        assertEquals("2 good + 3 attempts of one renewal, not nested 3x3", 5, tokenCalls.get());
    }

    @Test
    public void testWrongContentRangeRestartsCleanly() throws Exception {
        final byte[] zip = zipBytes(400_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on("/download(abc)/$value", (ex, req) -> {
            final int n = calls.incrementAndGet();
            if (n == 1) {
                ex.sendResponseHeaders(200, zip.length);
                ex.getResponseBody().write(zip, 0, 200_000);   // large enough to leave the server's buffers
                ex.getResponseBody().flush();
                throw new IOException("drop");
            } else if (n == 2) {
                // 206 starting at the wrong offset
                ex.getResponseHeaders().set("Content-Range", "bytes 0-" + (zip.length - 1) + "/" + zip.length);
                LocalHttpServer.send(ex, 206, "application/zip", zip);
            } else {
                LocalHttpServer.send(ex, 200, "application/zip", zip);
            }
        });
        final File out = client("user", PASSWORD).download(result("P23", zip.length, md5Hex(zip)), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        assertEquals(3, calls.get());
        final List<LocalHttpServer.Request> reqs = server.requestsTo("/download(abc)/$value");
        assertEquals("attempt 2 resumed", "bytes=200000-", reqs.get(1).header("Range"));
        assertNull("attempt 3 restarted from scratch", reqs.get(2).header("Range"));
    }

    @Test
    public void testResumeSendsIfRange() throws Exception {
        final byte[] zip = zipBytes(400_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on("/download(abc)/$value", (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                ex.getResponseHeaders().set("ETag", "\"v1\"");
                ex.sendResponseHeaders(200, zip.length);
                ex.getResponseBody().write(zip, 0, 200_000);
                ex.getResponseBody().flush();
                throw new IOException("drop");
            }
            // object changed: a server honouring If-Range answers 200 with the full new body
            LocalHttpServer.send(ex, 200, "application/zip", zip);
        });
        final File out = client("user", PASSWORD).download(result("P24", zip.length, null), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        final List<LocalHttpServer.Request> reqs = server.requestsTo("/download(abc)/$value");
        assertEquals(2, reqs.size());
        assertEquals("bytes=200000-", reqs.get(1).header("Range"));
        assertEquals("\"v1\"", reqs.get(1).header("If-Range"));
    }

    @Test
    public void testNextLinkToForeignHostIsIgnoredAndEmptyPageStops() throws Exception {
        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 200, "application/json",
                "{\"value\":[{\"Id\":\"1\"}],\"@odata.nextLink\":\"" + server.otherHostUrl("/catalogue") + "?page=2\"}"));
        assertEquals(1, ((JSONArray) client(null, null).query("x").get("value")).size());
        assertEquals(1, server.requestsTo("/catalogue").size());

        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 200, "application/json",
                "{\"value\":[],\"@odata.nextLink\":\"" + server.url("/catalogue") + "?again\"}"));
        assertEquals(0, ((JSONArray) client(null, null).query("x").get("value")).size());
        assertEquals("an empty page ends paging", 2, server.requestsTo("/catalogue").size());
    }

    @Test
    public void testQueryStopsAtMaxResults() throws Exception {
        final StringBuilder page = new StringBuilder("{\"value\":[");
        for (int i = 0; i < DataSpaces.PAGE_SIZE; i++) {
            page.append(i == 0 ? "" : ",").append("{\"Id\":\"").append(i).append("\"}");
        }
        page.append("],\"@odata.nextLink\":\"").append(server.url("/catalogue")).append("?more\"}");
        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 200, "application/json", page.toString()));
        assertEquals(DataSpaces.MAX_RESULTS, ((JSONArray) client(null, null).query("x").get("value")).size());
    }

    @Test
    public void testBadRequestOtherThanInvalidGrantIsNotBlamedOnPassword() {
        server.on("/token", (ex, req) -> LocalHttpServer.send(ex, 400, "application/json",
                "{\"error\":\"unsupported_grant_type\"}"));
        try {
            client("user", PASSWORD).getAccessToken();
            fail("expected IOException");
        } catch (IOException e) {
            assertFalse(e.getMessage(), e.getMessage().contains("check the user name"));
            assertTrue(e.getMessage(), e.getMessage().contains("unsupported_grant_type"));
        }
    }

    @Test
    public void testContentChecks() throws Exception {
        final File xml = tmp.newFile("a.EOF");
        Files.write(xml.toPath(), "﻿<?xml version=\"1.0\"?>\n<Earth_Explorer_File/>".getBytes(StandardCharsets.UTF_8));
        assertTrue(HttpSupport.looksLikeXml(xml.toPath()));
        for (String html : new String[]{"<!DOCTYPE html><html><body>Login</body></html>",
                "<html>maintenance</html>", "<?xml version=\"1.0\"?><!-- c --><html xmlns=\"x\"></html>",
                "  <HTML>", "{\"a\":1}", ""}) {
            Files.write(xml.toPath(), html.getBytes(StandardCharsets.UTF_8));
            assertFalse(html, HttpSupport.looksLikeXml(xml.toPath()));
        }
    }

    // ------------------------------------------------------------------ round 3

    private static final String DL = "/download(abc)/$value";

    /** HttpSupport whose watchdog checks every 50 ms, so time-bound tests run fast. */
    private static HttpSupport fastHttp(int attempts) {
        final HttpSupport h = new HttpSupport(attempts, 1);
        h.watchdogPeriodMs = 50;
        return h;
    }

    private DataSpaces client(HttpSupport h) {
        return new DataSpaces("user", PASSWORD, null, server.url("/catalogue"), server.url("/download"),
                server.url("/token"), h, LOOPBACK);
    }

    /** Announce {@code announced} bytes and send them slowly; returns once the client goes away. */
    private static void trickle(com.sun.net.httpserver.HttpExchange ex, int code, long announced, int chunk,
                                long pauseMs) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/zip");
        ex.sendResponseHeaders(code, announced);
        final OutputStream os = ex.getResponseBody();
        final byte[] b = new byte[chunk];
        for (long sent = 0; sent < announced; sent += chunk) {
            os.write(b, 0, (int) Math.min(chunk, announced - sent));
            os.flush();
            try {
                Thread.sleep(pauseMs);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A progress monitor that reports "cancelled" from {@code ms} milliseconds after creation. */
    private static NullProgressMonitor cancelAfter(long ms) {
        final long at = System.currentTimeMillis() + ms;
        return new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return System.currentTimeMillis() >= at;
            }
        };
    }

    @Test(timeout = 30_000)
    public void testRetryableErrorBodyIsNotDrained() {
        // 50 MB at ~3 MB/s: reading it to the end would take ~16 s per attempt
        server.on("/catalogue", (ex, req) -> trickle(ex, 503, 50L << 20, 64 * 1024, 20));
        final long t0 = System.currentTimeMillis();
        try {
            client(null, null).query("x");
            fail("expected HTTP 503");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("HTTP 503"));
        }
        assertTrue("error bodies must not be drained", System.currentTimeMillis() - t0 < 8_000);
        assertEquals(3, server.requestsTo("/catalogue").size());
    }

    @Test(timeout = 30_000)
    public void testDownloadErrorBodyIsNotDrained() throws Exception {
        server.on(DL, (ex, req) -> trickle(ex, 403, 50L << 20, 64 * 1024, 20));
        final long t0 = System.currentTimeMillis();
        try {
            client("user", PASSWORD).download(result("P39", -1, null), tmp.getRoot());
            fail("expected HTTP 403");
        } catch (HttpSupport.HttpStatusException e) {
            assertEquals(403, e.statusCode);
        }
        assertTrue("error bodies must not be drained", System.currentTimeMillis() - t0 < 8_000);
    }

    @Test
    public void testDownloadsAreNotTransparentlyDecompressed() throws Exception {
        final byte[] zip = zipBytes(1000);
        server.on(DL, (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        client("user", PASSWORD).download(result("P40", zip.length, null), tmp.getRoot());
        final String acceptEncoding = server.requestsTo(DL).get(0).header("Accept-Encoding");
        assertTrue(String.valueOf(acceptEncoding), acceptEncoding == null || !acceptEncoding.contains("gzip"));
    }

    @Test
    public void testCompleteFileWhoseStreamWasCutIsFinishedBy416() throws Exception {
        final byte[] zip = zipBytes(300_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on(DL, (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                ex.getResponseHeaders().set("ETag", "\"v1\"");
                ex.sendResponseHeaders(200, zip.length + 10);   // announces more than it sends
                ex.getResponseBody().write(zip);
                ex.getResponseBody().flush();
                throw new IOException("drop");
            }
            ex.getResponseHeaders().set("Content-Range", "bytes */" + zip.length);
            ex.sendResponseHeaders(416, -1);
        });
        final File out = client("user", PASSWORD).download(result("P41", zip.length, md5Hex(zip)), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        assertEquals(2, calls.get());
        assertEquals("bytes=" + zip.length + "-", server.requestsTo(DL).get(1).header("Range"));
    }

    @Test
    public void testUnsatisfiableRangeRestartsFromScratch() throws Exception {
        final byte[] zip = zipBytes(400_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on(DL, (ex, req) -> {
            final int n = calls.incrementAndGet();
            if (n == 1) {
                ex.getResponseHeaders().set("ETag", "\"v1\"");
                ex.sendResponseHeaders(200, zip.length);
                ex.getResponseBody().write(zip, 0, 200_000);
                ex.getResponseBody().flush();
                throw new IOException("drop");
            } else if (n == 2) {
                ex.getResponseHeaders().set("Content-Range", "bytes */999");
                ex.sendResponseHeaders(416, -1);
            } else {
                LocalHttpServer.send(ex, 200, "application/zip", zip);
            }
        });
        final File out = client("user", PASSWORD).download(result("P42", zip.length, md5Hex(zip)), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        final List<LocalHttpServer.Request> reqs = server.requestsTo(DL);
        assertEquals(3, reqs.size());
        assertEquals("bytes=200000-", reqs.get(1).header("Range"));
        assertNull("restarted from byte 0", reqs.get(2).header("Range"));
    }

    @Test
    public void testNoResumeWithoutValidatorOrChecksum() throws Exception {
        final byte[] zip = zipBytes(400_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on(DL, (ex, req) -> {
            if (calls.incrementAndGet() == 1) {
                ex.sendResponseHeaders(200, zip.length);       // neither ETag nor Last-Modified
                ex.getResponseBody().write(zip, 0, 200_000);
                ex.getResponseBody().flush();
                throw new IOException("drop");
            }
            LocalHttpServer.send(ex, 200, "application/zip", zip);
        });
        client("user", PASSWORD).download(result("P43", zip.length, null), tmp.getRoot());
        assertNull("nothing could detect a changed object: no resume",
                server.requestsTo(DL).get(1).header("Range"));
    }

    @Test
    public void testValidatorOfARestartedTransferIsUsed() throws Exception {
        final byte[] zip = zipBytes(400_000);
        final AtomicInteger calls = new AtomicInteger();
        server.on(DL, (ex, req) -> {
            final int n = calls.incrementAndGet();
            if (n <= 2) {
                // attempt 2: the object changed, a server honouring If-Range sends it whole, new ETag
                ex.getResponseHeaders().set("ETag", n == 1 ? "\"v1\"" : "\"v2\"");
                ex.sendResponseHeaders(200, zip.length);
                ex.getResponseBody().write(zip, 0, 200_000);
                ex.getResponseBody().flush();
                throw new IOException("drop");
            }
            ex.getResponseHeaders().set("Content-Range", "bytes 200000-" + (zip.length - 1) + "/" + zip.length);
            final byte[] rest = java.util.Arrays.copyOfRange(zip, 200_000, zip.length);
            LocalHttpServer.send(ex, 206, "application/zip", rest);
        });
        final File out = client("user", PASSWORD).download(result("P44", zip.length, md5Hex(zip)), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        final List<LocalHttpServer.Request> reqs = server.requestsTo(DL);
        assertEquals("\"v1\"", reqs.get(1).header("If-Range"));
        assertEquals("\"v2\"", reqs.get(2).header("If-Range"));
    }

    @Test(timeout = 30_000)
    public void testTricklingDownloadIsAbortedAsStalled() {
        server.on(DL, (ex, req) -> trickle(ex, 200, 10_000_000, 1, 100));     // 10 bytes/s
        final HttpSupport h = fastHttp(2);
        h.stallWindowMs = 500;
        h.stallMinBytes = 10_000;
        try {
            client(h).download(result("P45", 10_000_000, null), tmp.getRoot());
            fail("expected a stall");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("stalled"));
        }
        assertEquals(2, server.requestsTo(DL).size());
        assertFalse(new File(tmp.getRoot(), "P45.zip.part").exists());
    }

    @Test(timeout = 30_000)
    public void testSlowCatalogueAnswerHitsTheRequestDeadline() {
        server.on("/catalogue", (ex, req) -> {
            sleepQuietly(5_000);
            LocalHttpServer.send(ex, 200, "application/json", "{\"value\":[]}");
        });
        final HttpSupport h = fastHttp(2);
        h.requestDeadlineMs = 300;
        final long t0 = System.currentTimeMillis();
        try {
            client(h).query("x");
            fail("expected a timeout");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("timed out"));
        }
        assertTrue(System.currentTimeMillis() - t0 < 4_000);
    }

    @Test(timeout = 30_000)
    public void testCancelInterruptsABlockedRead() throws Exception {
        server.on(DL, (ex, req) -> {
            ex.sendResponseHeaders(200, 1_000_000);
            ex.getResponseBody().write(new byte[]{'P', 'K', 3, 4});
            ex.getResponseBody().flush();
            sleepQuietly(20_000);       // the client blocks in read() meanwhile
        });
        final long t0 = System.currentTimeMillis();
        try {
            client(fastHttp(3)).download(result("P46", 1_000_000, null), tmp.getRoot(), cancelAfter(500));
            fail("expected cancellation");
        } catch (HttpSupport.CancelledDownloadException expected) {
            // ok
        }
        assertTrue("cancel must not wait for the socket timeout", System.currentTimeMillis() - t0 < 5_000);
        assertEquals(1, server.requestsTo(DL).size());
    }

    @Test(timeout = 30_000)
    public void testCancelWhileWaitingForTheDownloadLock() throws Exception {
        final java.nio.file.Path lockFile = tmp.getRoot().toPath().toRealPath().resolve("P47.zip.lock");
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(lockFile,
                java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE);
             java.nio.channels.FileLock held = ch.lock()) {
            assertTrue(held.isValid());
            try {
                client("user", PASSWORD).download(result("P47", -1, null), tmp.getRoot(), cancelAfter(500));
                fail("expected cancellation");
            } catch (HttpSupport.CancelledDownloadException expected) {
                // ok
            }
        }
        assertTrue(server.requestsTo(DL).isEmpty());
    }

    @Test
    public void testDownloadWorksWithoutFileLockingAndLeavesNoLockEntries() throws Exception {
        final byte[] zip = zipBytes(1000);
        server.on(DL, (ex, req) -> LocalHttpServer.send(ex, 200, "application/zip", zip));
        final HttpSupport noLocks = new HttpSupport(3, 1) {
            @Override
            java.nio.channels.FileLock lockFile(java.nio.channels.FileChannel channel,
                                                com.bc.ceres.core.ProgressMonitor monitor, String name)
                    throws IOException {
                throw new IOException("file locks not supported here");
            }
        };
        final File out = client(noLocks).download(result("P48", zip.length, null), tmp.getRoot());
        assertArrayEquals(zip, Files.readAllBytes(out.toPath()));
        assertEquals(0, HttpSupport.inProcessLockCount());
    }

    @Test(timeout = 30_000)
    public void testUntrustedCertificateIsNotRetried() throws Exception {
        final java.security.KeyStore ks = java.security.KeyStore.getInstance("PKCS12");
        try (java.io.InputStream in = getClass().getResourceAsStream("/selfsigned.p12")) {
            ks.load(in, "changeit".toCharArray());
        }
        final javax.net.ssl.KeyManagerFactory kmf =
                javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        final javax.net.ssl.SSLContext ctx = javax.net.ssl.SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        final com.sun.net.httpserver.HttpsServer https = com.sun.net.httpserver.HttpsServer.create(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0), 0);
        final AtomicInteger connections = new AtomicInteger();
        https.setHttpsConfigurator(new com.sun.net.httpserver.HttpsConfigurator(ctx) {
            @Override
            public void configure(com.sun.net.httpserver.HttpsParameters params) {
                connections.incrementAndGet();
                super.configure(params);
            }
        });
        https.createContext("/", ex -> LocalHttpServer.send(ex, 200, "application/json", "{\"value\":[]}"));
        https.start();
        try {
            final String url = "https://127.0.0.1:" + https.getAddress().getPort() + "/catalogue";
            final DataSpaces ds = new DataSpaces(null, null, null, url, url, url, new HttpSupport(3, 1), LOOPBACK);
            try {
                ds.query("x");
                fail("a self-signed certificate must be refused");
            } catch (javax.net.ssl.SSLHandshakeException expected) {
                // ok
            }
            assertEquals("certificate failures are not retried", 1, connections.get());
        } finally {
            https.stop(0);
        }
    }

    @Test
    public void testMayAuthorize() {
        final java.util.function.Predicate<String> trusted = HttpSupport.hostOrSubdomainOf("dataspace.copernicus.eu");
        assertTrue(HttpSupport.mayAuthorize(java.net.URI.create("https://zipper.dataspace.copernicus.eu/x"), trusted, true));
        assertTrue(HttpSupport.mayAuthorize(java.net.URI.create("https://dataspace.copernicus.eu/x"), trusted, false));
        assertFalse("never in clear text", HttpSupport.mayAuthorize(
                java.net.URI.create("http://zipper.dataspace.copernicus.eu/x"), trusted, false));
        assertFalse("never after a downgrade", HttpSupport.mayAuthorize(
                java.net.URI.create("http://zipper.dataspace.copernicus.eu/x"), trusted, true));
        assertFalse(HttpSupport.mayAuthorize(java.net.URI.create("https://evil-dataspace.copernicus.eu.example/x"), trusted, true));
        assertFalse(HttpSupport.mayAuthorize(java.net.URI.create("https://s3.amazonaws.com/x"), trusted, true));
        assertFalse(HttpSupport.mayAuthorize(java.net.URI.create("https://dataspace.copernicus.eu/x"), null, true));
        assertTrue("local test servers", HttpSupport.mayAuthorize(java.net.URI.create("http://127.0.0.1:8080/x"), LOOPBACK, false));
    }

    @Test
    public void testXmlRootDetection() throws Exception {
        final File f = tmp.newFile("x.xml");
        final String[][] cases = {
                {"<?xml version=\"1.0\"?><!--" + "c".repeat(5000) + "--><html><body/></html>", "false"},
                {"<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Error><Code>AccessDenied</Code></Error>", "false"},
                {"<ErrorResponse xmlns=\"x\"/>", "false"},
                {"<!DOCTYPE html PUBLIC \"-//W3C//DTD XHTML 1.0//EN\" \"x\"><html/>", "false"},
                {"<?xml version=\"1.0\"?>\n<!DOCTYPE Earth_Explorer_File [ <!ENTITY a \"b\"> ]>\n<Earth_Explorer_File/>", "true"},
                {"<?xml version=\"1.0\"?><?pi data?><!-- x --><eop:Earth_Explorer_File xmlns:eop=\"e\">", "true"},
                {"\uFEFF<Earth_Explorer_File>", "true"},
                {"<!-- unterminated", "false"},
                {"plain text", "false"},
        };
        for (String[] c : cases) {
            Files.write(f.toPath(), c[0].getBytes(StandardCharsets.UTF_8));
            assertEquals(c[0].substring(0, Math.min(60, c[0].length())), Boolean.parseBoolean(c[1]),
                    HttpSupport.looksLikeXml(f.toPath()));
        }
    }

    @Test
    public void testRedact() {
        final String jwt = "eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0dXJl";
        final String[] secrets = {
                "{\"access_token\":\"" + jwt + "\",\"expires_in\":600}",
                "{\"refresh_token\": \"opaque-refresh-value\"}",
                "<Error><AWSAccessKeyId>AKIAEXAMPLEKEY</AWSAccessKeyId><StringToSign>AWS4 x</StringToSign></Error>",
                "https://bucket/x?X-Amz-Credential=AKIAEXAMPLEKEY%2F2026&X-Amz-Signature=deadbeef&a=1",
                "Bearer " + jwt,
        };
        for (String s : secrets) {
            final String r = HttpSupport.redact(s);
            for (String leak : new String[]{"eyJhbGci", "opaque-refresh-value", "AKIAEXAMPLEKEY", "deadbeef"}) {
                assertFalse(r, r.contains(leak));
            }
        }
        assertEquals("{\"error\":\"invalid_grant\"}", HttpSupport.redact("{\"error\":\"invalid_grant\"}"));
    }

    @Test
    public void testTruncatedTokenAnswerDoesNotLeakTheToken() {
        server.on("/token", (ex, req) -> LocalHttpServer.send(ex, 200, "application/json",
                "{\"access_token\":\"eyJhbGciOiJSUzI1NiJ9.eyJzdWIiOiJ4In0.c2lnbmF0"));
        try {
            client("user", PASSWORD).getAccessToken();
            fail("expected IOException");
        } catch (IOException e) {
            assertFalse(e.getMessage(), e.getMessage().contains("eyJhbGci"));
        }
    }

    @Test
    public void testServerIgnoringTopIsCappedAtMaxResults() throws Exception {
        final StringBuilder page = new StringBuilder("{\"value\":[");
        for (int i = 0; i < DataSpaces.PAGE_SIZE * 7; i++) {
            page.append(i == 0 ? "" : ",").append("{\"Id\":\"").append(i).append("\"}");
        }
        page.append("],\"@odata.nextLink\":\"").append(server.url("/catalogue")).append("?more\"}");
        server.on("/catalogue", (ex, req) -> LocalHttpServer.send(ex, 200, "application/json", page.toString()));
        assertEquals(DataSpaces.MAX_RESULTS, ((JSONArray) client(null, null).query("x").get("value")).size());
    }

    @Test
    public void testMoveIntoPlaceRetriesWhileTargetIsHeld() throws Exception {
        final java.nio.file.Path part = tmp.newFile("m.part").toPath();
        final java.nio.file.Path target = tmp.newFile("m").toPath();
        Files.write(part, "new".getBytes(StandardCharsets.UTF_8));
        Files.write(target, "old".getBytes(StandardCharsets.UTF_8));
        final java.io.FileInputStream held = new java.io.FileInputStream(target.toFile());
        final Thread releaser = new Thread(() -> {
            sleepQuietly(500);
            try {
                held.close();
            } catch (IOException ignored) {
                // test cleanup
            }
        });
        releaser.start();
        HttpSupport.moveIntoPlace(part, target);    // on Windows: fails while held, then succeeds
        releaser.join();
        assertEquals("new", new String(Files.readAllBytes(target), StandardCharsets.UTF_8));
    }
}
