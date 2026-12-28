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

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.cloud.utils.CredentialsManager;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.esa.snap.core.util.SystemUtils;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.json.simple.parser.ParseException;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Search and download from the Copernicus Data Space Ecosystem (CDSE) OData catalogue.
 * <p>
 * Credentials come from the SNAP Product Library repository "Copernicus DataSpace" (or are passed
 * in). Construction performs no network access: the catalogue search is anonymous, and the
 * access token needed for downloads is obtained on first use and renewed when it expires.
 */
public class DataSpaces {

    public static final String COPERNICUS_REPO = "Copernicus DataSpace";

    static final String DEFAULT_CATALOGUE_URL = "https://catalogue.dataspace.copernicus.eu/odata/v1/Products";
    static final String DEFAULT_DOWNLOAD_URL = "https://download.dataspace.copernicus.eu/odata/v1/Products";
    static final String DEFAULT_TOKEN_URL =
            "https://identity.dataspace.copernicus.eu/auth/realms/CDSE/protocol/openid-connect/token";
    private static final String CLIENT_ID = "cdse-public";
    /** CDSE redirects downloads between its own hosts (download. -> zipper.); the token may follow only those. */
    private static final Predicate<String> TOKEN_HOSTS = HttpSupport.hostOrSubdomainOf("dataspace.copernicus.eu");

    static final int PAGE_SIZE = 100;
    static final int MAX_RESULTS = 1000;
    private static final long DEFAULT_TOKEN_LIFETIME_S = 600;
    private static final long TOKEN_RENEW_MARGIN_MS = 60_000;

    private static final Pattern ISO_UTC = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,9})?Z");

    private final String username;
    private final String password;
    private final IOException credentialsError;
    private final String catalogueUrl;
    private final String downloadUrl;
    private final String tokenUrl;
    private final HttpSupport http;
    private final Predicate<String> tokenHosts;

    private String accessToken;         // guarded by this
    private long accessTokenExpiresAt;  // guarded by this, epoch ms

    public DataSpaces(final String username, final String password) {
        this(username, password, null, DEFAULT_CATALOGUE_URL, DEFAULT_DOWNLOAD_URL, DEFAULT_TOKEN_URL,
                HttpSupport.defaults(), TOKEN_HOSTS);
    }

    /** Uses the Product Library credentials of repository {@value #COPERNICUS_REPO}, if configured. */
    public DataSpaces() {
        this(readProductLibraryCredentials(), DEFAULT_CATALOGUE_URL, DEFAULT_DOWNLOAD_URL, DEFAULT_TOKEN_URL,
                HttpSupport.defaults(), TOKEN_HOSTS);
    }

    private DataSpaces(final StoredCredentials c, final String catalogueUrl, final String downloadUrl,
                       final String tokenUrl, final HttpSupport http, final Predicate<String> tokenHosts) {
        this(c.username, c.password, c.error, catalogueUrl, downloadUrl, tokenUrl, http, tokenHosts);
    }

    DataSpaces(final String username, final String password, final IOException credentialsError,
               final String catalogueUrl, final String downloadUrl, final String tokenUrl, final HttpSupport http,
               final Predicate<String> tokenHosts) {
        this.username = username;
        this.password = password;
        this.credentialsError = credentialsError;
        this.catalogueUrl = catalogueUrl;
        this.downloadUrl = downloadUrl;
        this.tokenUrl = tokenUrl;
        this.http = http;
        this.tokenHosts = tokenHosts;
    }

    /** A failure to read configured credentials is kept and raised on first use, not swallowed. */
    private record StoredCredentials(String username, String password, IOException error) {
    }

    private static StoredCredentials readProductLibraryCredentials() {
        try {
            final UsernamePasswordCredentials c = CredentialsManager.productLibraryCredentials(COPERNICUS_REPO);
            return c == null ? new StoredCredentials(null, null, null)
                    : new StoredCredentials(c.getUserName(), c.getPassword(), null);
        } catch (IOException e) {
            return new StoredCredentials(null, null, e);
        } catch (RuntimeException e) {
            // e.g. the SNAP user directory cannot be resolved
            return new StoredCredentials(null, null, new IOException(e.toString(), e));
        }
    }

    /** True if credentials are available. The catalogue search works without them; downloads need them. */
    public boolean hasCredentials() {
        return username != null && password != null;
    }

    /**
     * @deprecated the access token is now obtained lazily on first download; this returns
     * {@link #hasCredentials()}. A wrong password is reported by the download itself.
     */
    @Deprecated
    public boolean hasToken() {
        return hasCredentials();
    }

    /**
     * OData filter for products of {@code productType} in {@code collection} whose acquisition
     * overlaps [{@code startDate}, {@code endDate}] (ISO-8601 UTC, e.g. 2024-05-03T00:50:00.000Z).
     */
    public String constructQuery(final String collection, final String productType,
                                 final String startDate, final String endDate) {
        requireIsoUtc(startDate, "startDate");
        requireIsoUtc(endDate, "endDate");
        String query = "Collection/Name eq '" + odataString(collection) + "'";
        query += " and Attributes/OData.CSC.StringAttribute/any(att:att/Name eq 'productType' and att/OData.CSC.StringAttribute/Value eq '"
                + odataString(productType) + "')";
        // Temporal OVERLAP, not containment.
        //
        // This previously read "Start gt startDate and End lt endDate", i.e. the auxiliary product had
        // to fit ENTIRELY INSIDE the requested window. That holds only when the caller's window is at
        // least as long as the product it is looking for. For a BURST-SUBSET source it is not: three
        // IW bursts span ~9 s (window 22:50:59-22:51:08 measured on S1A IW3 bursts 4-6) while the
        // parent ETAD product spans the full ~30 s frame, so nothing matched and S1-ETAD-Correction
        // failed with "ETAD product not found" -- indistinguishable from genuinely missing data.
        //
        // Overlap is the correct relation for "find the auxiliary product covering my data": it still
        // matches every case containment did (containment implies overlap), and additionally matches a
        // parent frame when the source is a subset of it.
        query += " and ContentDate/Start lt " + endDate + " and ContentDate/End gt " + startDate;
        return query;
    }

    private static void requireIsoUtc(final String value, final String what) {
        if (value == null || !ISO_UTC.matcher(value).matches()) {
            throw new IllegalArgumentException(what + " must be ISO-8601 UTC like 2024-05-03T00:50:00.000Z, got: " + value);
        }
    }

    /** OData string literal escaping: a single quote is written as two. */
    private static String odataString(final String s) {
        if (s == null) {
            throw new IllegalArgumentException("query value must not be null");
        }
        return s.replace("'", "''");
    }

    /**
     * Run an OData {@code $filter} query against the catalogue (anonymous). Results are ordered by
     * acquisition start and all pages are collected (up to {@value #MAX_RESULTS} products) into
     * the returned object's {@code value} array.
     *
     * @throws IOException on HTTP errors or an unparseable answer
     */
    public JSONObject query(final String filter) throws IOException {
        String url = catalogueUrl + "?$filter=" + URLEncoder.encode(filter, StandardCharsets.UTF_8)
                + "&$orderby=" + URLEncoder.encode("ContentDate/Start asc", StandardCharsets.UTF_8)
                + "&$top=" + PAGE_SIZE;
        final JSONArray all = new JSONArray();
        final String catalogueHost = hostOf(catalogueUrl);
        final int maxPages = MAX_RESULTS / PAGE_SIZE + 1;
        for (int pages = 0; url != null; pages++) {
            if (pages >= maxPages) {
                SystemUtils.LOG.warning("Copernicus DataSpace query: stopped after " + pages + " pages");
                break;
            }
            final JSONObject page = parseObject(http.getString(url, "application/json", null, null), "catalogue answer");
            final Object value = page.get("value");
            if (!(value instanceof JSONArray)) {
                throw new IOException("Unexpected catalogue answer (no 'value' array): " + abbreviate(page.toJSONString()));
            }
            all.addAll((JSONArray) value);
            if (all.size() > MAX_RESULTS) {
                // the server ignored $top: never return more than promised
                all.subList(MAX_RESULTS, all.size()).clear();
            }
            final Object next = page.get("@odata.nextLink");
            url = next instanceof String && !((String) next).isEmpty() && !((JSONArray) value).isEmpty()
                    ? (String) next : null;
            if (url != null && !catalogueHost.equals(hostOf(url))) {
                SystemUtils.LOG.warning("Ignoring @odata.nextLink to another host: " + HttpSupport.describe(url));
                url = null;
            }
            if (url != null && all.size() >= MAX_RESULTS) {
                SystemUtils.LOG.warning("Copernicus DataSpace query matched more than " + MAX_RESULTS
                        + " products; only the first " + all.size() + " are returned");
                break;
            }
        }
        final JSONObject result = new JSONObject();
        result.put("value", all);
        return result;
    }

    private static String hostOf(final String url) {
        try {
            final String h = new java.net.URI(url).getHost();
            return h == null ? "" : h.toLowerCase(java.util.Locale.ROOT);
        } catch (java.net.URISyntaxException e) {
            return "";
        }
    }

    /** Convert a {@link #query} answer into results. Malformed entries are skipped with a warning. */
    public Result[] getResults(final JSONObject json) {
        final List<Result> results = new ArrayList<>();
        final Object value = json == null ? null : json.get("value");
        if (!(value instanceof JSONArray)) {
            return new Result[0];
        }
        for (Object o : (JSONArray) value) {
            if (!(o instanceof JSONObject)) {
                continue;
            }
            final JSONObject feature = (JSONObject) o;
            final Object id = feature.get("Id");
            final Object name = feature.get("Name");
            final Object contentDate = feature.get("ContentDate");
            if (!(id instanceof String) || !(name instanceof String) || !(contentDate instanceof JSONObject)) {
                SystemUtils.LOG.warning("Skipping malformed Copernicus DataSpace entry: " + abbreviate(feature.toJSONString()));
                continue;
            }
            final JSONObject dates = (JSONObject) contentDate;
            final Object footprint = feature.get("GeoFootprint");
            final String fileUrl = downloadUrl + "(" + id + ")/$value";
            final Result r = new Result(fileUrl, (String) name, (String) dates.get("Start"), (String) dates.get("End"),
                    footprint instanceof JSONObject ? (JSONObject) footprint : null);
            final Object length = feature.get("ContentLength");
            r.contentLength = length instanceof Number ? ((Number) length).longValue() : -1;
            r.md5 = findChecksum(feature.get("Checksum"), "MD5");
            results.add(r);
        }
        return results.toArray(new Result[0]);
    }

    private static String findChecksum(final Object checksums, final String algorithm) {
        if (!(checksums instanceof JSONArray)) {
            return null;
        }
        for (Object c : (JSONArray) checksums) {
            if (c instanceof JSONObject && algorithm.equalsIgnoreCase(String.valueOf(((JSONObject) c).get("Algorithm")))) {
                final Object v = ((JSONObject) c).get("Value");
                return v instanceof String && !((String) v).isEmpty() ? (String) v : null;
            }
        }
        return null;
    }

    public File download(final Result result, final File outputFolder) throws IOException {
        return download(result, outputFolder, ProgressMonitor.NULL);
    }

    /**
     * Download {@code result} as {@code <name>.zip} into {@code outputFolder}. A previously
     * downloaded file is reused only if it has the expected size and is a ZIP archive; anything
     * else is downloaded again. The download is resumable, verified (size, MD5 when the catalogue
     * provides it, ZIP signature) and appears under its final name only when complete.
     */
    public File download(final Result result, final File outputFolder, final ProgressMonitor pm) throws IOException {
        if (result == null || result.url == null) {
            throw new IOException("Nothing to download");
        }
        final Path target = outputFolder.toPath().resolve(HttpSupport.safeFileName(result.name) + ".zip");
        final HttpSupport.Expectation expect = new HttpSupport.Expectation();
        expect.length = result.contentLength;
        expect.md5 = result.md5;
        expect.contentCheck = HttpSupport::looksLikeZip;
        expect.contentDescription = "a ZIP archive";
        if (HttpSupport.isValidCachedFile(target, expect)) {
            return target.toFile();
        }
        getAccessToken();   // fail fast on missing/wrong credentials, before any transfer
        SystemUtils.LOG.info("Downloading " + result.name + " from Copernicus DataSpace");
        http.download(result.url, this::getAccessToken, tokenHosts, target, expect, pm);
        SystemUtils.LOG.info("Downloaded " + target);
        return target.toFile();
    }

    /** Current bearer header value; logs in (again) when there is no token or it is about to expire. */
    synchronized String getAccessToken() throws IOException {
        if (credentialsError != null) {
            throw new IOException("Credentials for " + COPERNICUS_REPO + " could not be read: "
                    + credentialsError.getMessage(), credentialsError);
        }
        if (!hasCredentials()) {
            throw new IOException("Credentials for " + COPERNICUS_REPO + " not found. Add them in the SNAP "
                    + "Product Library under the repository \"" + COPERNICUS_REPO + "\".");
        }
        if (accessToken != null && System.currentTimeMillis() < accessTokenExpiresAt - TOKEN_RENEW_MARGIN_MS) {
            return accessToken;
        }
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", CLIENT_ID);
        form.put("username", username);
        form.put("password", password);
        form.put("grant_type", "password");
        final String body;
        try {
            body = http.postForm(tokenUrl, form);
        } catch (HttpSupport.HttpStatusException e) {
            if (e.statusCode == 401 || (e.statusCode == 400 && String.valueOf(e.getMessage()).contains("invalid_grant"))) {
                throw new IOException(COPERNICUS_REPO + " login rejected (HTTP " + e.statusCode
                        + "): check the user name and password in the Product Library", e);
            }
            throw new IOException(COPERNICUS_REPO + " login failed: " + e.getMessage(), e);
        }
        final JSONObject json = parseObject(body, "token answer");
        final Object token = json.get("access_token");
        if (!(token instanceof String) || ((String) token).isEmpty()) {
            throw new IOException(COPERNICUS_REPO + " login answer has no access_token");
        }
        final Object expiresIn = json.get("expires_in");
        final long lifetimeS = expiresIn instanceof Number ? ((Number) expiresIn).longValue() : DEFAULT_TOKEN_LIFETIME_S;
        accessToken = "Bearer " + token;
        accessTokenExpiresAt = System.currentTimeMillis() + lifetimeS * 1000L;
        return accessToken;
    }

    static JSONObject parseObject(final String body, final String what) throws IOException {
        final Object parsed;
        try {
            parsed = new JSONParser().parse(body);
        } catch (ParseException | RuntimeException e) {
            throw new IOException("Unparseable " + what + ": " + abbreviate(body), e);
        }
        if (!(parsed instanceof JSONObject)) {
            throw new IOException("Unexpected " + what + " (not a JSON object): " + abbreviate(body));
        }
        return (JSONObject) parsed;
    }

    /** Bounded, redacted excerpt for messages: answers (e.g. a token answer) may carry secrets. */
    static String abbreviate(final String s) {
        if (s == null) {
            return "";
        }
        final String r = HttpSupport.redact(s);
        return r.length() > 300 ? r.substring(0, 300) + "..." : r;
    }

    public static class Result {
        String url;
        String name;
        String startTime;
        String endTime;
        JSONObject footprint;
        long contentLength = -1;
        String md5;

        public Result(String url, String name, String startTime, String endTime, JSONObject footprint) {
            this.url = url;
            this.name = name;
            this.startTime = startTime;
            this.endTime = endTime;
            this.footprint = footprint;
        }

        public String getName() {
            return name;
        }

        public String getUrl() {
            return url;
        }

        /** ContentDate/Start, ISO-8601 with trailing 'Z' (e.g. 2026-06-24T22:49:32.492Z). */
        public String getStartTime() {
            return startTime;
        }

        /** ContentDate/End, same format as {@link #getStartTime()}. */
        public String getEndTime() {
            return endTime;
        }

        /** Size in bytes from the catalogue, or -1 if unknown. */
        public long getContentLength() {
            return contentLength;
        }
    }
}
