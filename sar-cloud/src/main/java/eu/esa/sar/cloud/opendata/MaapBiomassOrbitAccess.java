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

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.cloud.utils.CredentialsManager;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.runtime.Config;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.io.File;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Access to BIOMASS auxiliary products (notably AUX_ORB___ precise orbit files) hosted on the
 * ESA MAAP STAC catalogue. The catalogue search is anonymous; downloading needs the long-lasting
 * (90-day) offline token issued by https://portal.maap.eo.esa.int/, taken from
 * <ol>
 * <li>a SNAP Product Library credential under the repository name {@value #MAAP_REPO} (password = token), or</li>
 * <li>the SNAP configuration property {@value #OFFLINE_TOKEN_PROPERTY} (snap.properties or {@code -D}).</li>
 * </ol>
 * The offline token is exchanged for a short-lived access token on first download and again when
 * that expires. Construction performs no network access.
 * <p>
 * Catalogue layout (observed 2026-12): item ids look like
 * {@code BIO_AUX_ORB____20261214T204741_20261214T210159_01_E2GRVT}, items carry
 * {@code start_datetime}/{@code end_datetime} (~14 min each), and the orbit itself is the
 * {@code text/xml} data asset {@code enclosure_xml}; the {@code product} asset is a ZIP of the
 * whole product. All data assets require the bearer token.
 */
public class MaapBiomassOrbitAccess {

    public static final String MAAP_REPO = "ESA MAAP";
    public static final String OFFLINE_TOKEN_PROPERTY = "snap.maap.offlineToken";
    public static final String COLLECTION_AUX = "BiomassAux";
    public static final String PRODUCT_TYPE_AUX_ORB = "AUX_ORB___";

    static final String DEFAULT_TOKEN_URL = "https://iam.maap.eo.esa.int/realms/esa-maap/protocol/openid-connect/token";
    static final String DEFAULT_STAC_URL = "https://catalog.maap.eo.esa.int/catalogue/";
    private static final String OIDC_CLIENT_ID = "offline-token";
    /**
     * Client secret of MAAP's {@code offline-token} OIDC client. It ships in source, so it must be
     * one ESA intends to be public for this client; overridable via {@value #CLIENT_SECRET_PROPERTY}
     * (snap.properties or -D) should ESA rotate it.
     */
    private static final String DEFAULT_OIDC_CLIENT_SECRET = "p1eL7uonXs6MDxtGbgKdPVRAmnGxHpVE";
    public static final String CLIENT_SECRET_PROPERTY = "snap.maap.oidc.clientSecret";
    private static final Predicate<String> TOKEN_HOSTS = HttpSupport.hostOrSubdomainOf("maap.eo.esa.int");

    static final int SEARCH_LIMIT = 50;
    /** Pages followed per search; reprocessed versions of many items must not hide the newest one. */
    static final int MAX_PAGES = 10;
    private static final long DEFAULT_TOKEN_LIFETIME_S = 300;
    private static final long TOKEN_RENEW_MARGIN_MS = 30_000;

    /** The catalogue accepts at most millisecond precision (microseconds -> HTTP 400). */
    private static final Pattern STAC_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d{1,3})?Z");
    private static final DateTimeFormatter STAC_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC);

    private final String offlineToken;
    private final IOException credentialsError;
    private final String stacUrl;
    private final String tokenUrl;
    private final HttpSupport http;
    private final Predicate<String> tokenHosts;

    private String accessToken;         // guarded by this
    private long accessTokenExpiresAt;  // guarded by this

    public MaapBiomassOrbitAccess() {
        this(readStoredToken(), DEFAULT_STAC_URL, DEFAULT_TOKEN_URL, HttpSupport.defaults(), TOKEN_HOSTS);
    }

    /** @param credentials Product Library style credentials whose password is the MAAP offline token */
    public MaapBiomassOrbitAccess(final UsernamePasswordCredentials credentials) {
        this(new StoredToken(credentials == null ? null : credentials.getPassword(), null),
                DEFAULT_STAC_URL, DEFAULT_TOKEN_URL, HttpSupport.defaults(), TOKEN_HOSTS);
    }

    MaapBiomassOrbitAccess(final String offlineToken, final String stacUrl, final String tokenUrl, final HttpSupport http,
                           final Predicate<String> tokenHosts) {
        this(new StoredToken(offlineToken, null), stacUrl, tokenUrl, http, tokenHosts);
    }

    private MaapBiomassOrbitAccess(final StoredToken t, final String stacUrl, final String tokenUrl, final HttpSupport http,
                                   final Predicate<String> tokenHosts) {
        this.offlineToken = t.token == null || t.token.isEmpty() ? null : t.token;
        this.credentialsError = t.error;
        this.stacUrl = stacUrl.endsWith("/") ? stacUrl : stacUrl + "/";
        this.tokenUrl = tokenUrl;
        this.http = http;
        this.tokenHosts = tokenHosts;
    }

    private record StoredToken(String token, IOException error) {
    }

    private static StoredToken readStoredToken() {
        IOException storeError = null;
        try {
            final UsernamePasswordCredentials c = CredentialsManager.productLibraryCredentials(MAAP_REPO);
            if (c != null && c.getPassword() != null && !c.getPassword().isEmpty()) {
                return new StoredToken(c.getPassword(), null);
            }
        } catch (IOException e) {
            storeError = e;
        } catch (RuntimeException e) {
            // e.g. the SNAP user directory cannot be resolved
            storeError = new IOException(e.toString(), e);
        }
        final String property = config(OFFLINE_TOKEN_PROPERTY, null);
        if (property != null && !property.isEmpty()) {
            if (storeError != null) {
                SystemUtils.LOG.warning("Ignoring unreadable ESA MAAP Product Library credential ("
                        + storeError.getMessage() + "); using " + OFFLINE_TOKEN_PROPERTY);
            }
            return new StoredToken(property, null);
        }
        return new StoredToken(null, storeError);
    }

    /** SNAP configuration (snap.properties) value, falling back to a JVM system property. */
    private static String config(final String key, final String def) {
        final String v = Config.instance().preferences().get(key, null);
        return v != null ? v : System.getProperty(key, def);
    }

    /** The error raised while reading configured credentials, or null. Downloads report it. */
    public IOException getCredentialsError() {
        return credentialsError;
    }

    /** True if an offline token is configured (needed for downloads, not for searching). */
    public boolean hasCredentials() {
        return offlineToken != null;
    }

    /** @deprecated the access token is obtained lazily on first download; this returns {@link #hasCredentials()}. */
    @Deprecated
    public boolean hasToken() {
        return hasCredentials();
    }

    /**
     * Format {@code utc} for the catalogue: whole seconds, UTC, e.g. 2026-12-14T20:50:00Z.
     * Sub-second parts are dropped ({@code roundUp == false}) or rounded up to the next second, so
     * a window built as (start rounded down, end rounded up) always contains the original one.
     */
    public static String toStacTime(final ProductData.UTC utc, final boolean roundUp) {
        final long ms = utc.getAsDate().getTime();
        final boolean hasFraction = utc.getMicroSecondsFraction() != 0 || ms % 1000 != 0;
        long seconds = Math.floorDiv(ms, 1000L);
        if (roundUp && hasFraction) {
            seconds++;
        }
        return STAC_FORMAT.format(Instant.ofEpochSecond(seconds));
    }

    /**
     * Search for the item of {@code productType} valid at {@code timeInstantISO}.
     *
     * @return the best item, or {@code null} if none matches
     */
    public Result searchByTime(final String productType, final String timeInstantISO) throws IOException {
        return search(productType, timeInstantISO, timeInstantISO);
    }

    /**
     * Search for the item of {@code productType} that best covers [{@code startISO}, {@code endISO}]
     * (UTC, at most millisecond precision, e.g. 2026-12-14T20:50:00Z). An item whose validity
     * contains the whole window is preferred (the most recently processed one if several do);
     * otherwise the one with the largest overlap is returned and a warning is logged.
     *
     * @return the best item, or {@code null} if no item overlaps the window (for an instant
     * search: none contains it)
     */
    public Result search(final String productType, final String startISO, final String endISO) throws IOException {
        final Instant start = parseStacTime(startISO, "start");
        final Instant end = parseStacTime(endISO, "end");
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("end " + endISO + " is before start " + startISO);
        }
        return selectBest(findItems(productType, startISO, endISO), start, end);
    }

    /**
     * Items of {@code productType} that together cover [{@code startISO}, {@code endISO}]: one item
     * if a single one covers the window, else a chain of consecutive items (MAAP orbit items are
     * short and an acquisition can straddle two). The chain is ordered by time; gaps between
     * items, if the catalogue has any, are left for the caller to detect.
     *
     * @return the items, empty if none overlaps the window
     */
    public List<Result> searchCovering(final String productType, final String startISO, final String endISO)
            throws IOException {
        final Instant start = parseStacTime(startISO, "start");
        final Instant end = parseStacTime(endISO, "end");
        if (end.isBefore(start)) {
            throw new IllegalArgumentException("end " + endISO + " is before start " + startISO);
        }
        return selectCover(findItems(productType, startISO, endISO), start, end);
    }

    /** All items of {@code productType} intersecting the window, following "next" pages (bounded). */
    private List<Result> findItems(final String productType, final String startISO, final String endISO)
            throws IOException {
        final String datetime = startISO.equals(endISO) ? startISO : startISO + "/" + endISO;
        final String filter = "product:type='" + productType.replace("'", "''") + "'";
        String query = stacUrl + "collections/" + COLLECTION_AUX + "/items"
                + "?datetime=" + enc(datetime)
                + "&filter-lang=cql2-text"
                + "&filter=" + enc(filter)
                + "&limit=" + SEARCH_LIMIT;
        final String catalogueHost = hostOf(stacUrl);
        final List<Result> candidates = new ArrayList<>();
        for (int page = 0; query != null; page++) {
            if (page >= MAX_PAGES) {
                SystemUtils.LOG.warning("MAAP search: stopped after " + page + " pages of " + SEARCH_LIMIT + " items");
                break;
            }
            final JSONObject json = DataSpaces.parseObject(http.getString(query, "application/geo+json", null, null),
                    "MAAP catalogue answer");
            final Object features = json.get("features");
            if (!(features instanceof JSONArray)) {
                throw new IOException("Unexpected MAAP catalogue answer (no 'features'): "
                        + DataSpaces.abbreviate(json.toJSONString()));
            }
            for (Object o : (JSONArray) features) {
                if (o instanceof JSONObject) {
                    final Result r = toResult((JSONObject) o);
                    if (r != null) {
                        candidates.add(r);
                    }
                }
            }
            query = ((JSONArray) features).isEmpty() ? null : nextLink(json.get("links"));
            if (query != null && !catalogueHost.equals(hostOf(query))) {
                SystemUtils.LOG.warning("Ignoring MAAP 'next' link to another host: " + HttpSupport.describe(query));
                query = null;
            }
        }
        return candidates;
    }

    /** href of a GET {@code rel=next} link, or null. */
    private static String nextLink(final Object links) {
        if (!(links instanceof JSONArray)) {
            return null;
        }
        for (Object o : (JSONArray) links) {
            if (o instanceof JSONObject) {
                final JSONObject link = (JSONObject) o;
                final Object method = link.get("method");
                if ("next".equals(link.get("rel")) && link.get("href") instanceof String
                        && (method == null || "GET".equalsIgnoreCase(String.valueOf(method)))) {
                    return (String) link.get("href");
                }
            }
        }
        return null;
    }

    private static String hostOf(final String url) {
        try {
            final String host = java.net.URI.create(url).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (IllegalArgumentException e) {
            return "";
        }
    }

    /**
     * Greedy cover of [start, end]: repeatedly take, among the items valid at the point reached so
     * far, the one reaching furthest (the newest processing on ties); if none is valid there (a gap
     * in the catalogue), continue with the next item that starts later.
     */
    static List<Result> selectCover(final List<Result> candidates, final Instant start, final Instant end) {
        final Result single = selectBest(candidates, start, end);
        if (single == null) {
            return new ArrayList<>();
        }
        if (!single.validityStart.isAfter(start) && !single.validityEnd.isBefore(end)) {
            return new ArrayList<>(List.of(single));
        }
        final Comparator<Result> newestFirst = Comparator
                .comparing((Result r) -> r.processed == null ? Instant.MIN : r.processed)
                .thenComparing(r -> r.id)
                .reversed();
        final List<Result> chain = new ArrayList<>();
        Instant reached = start;
        while (reached.isBefore(end)) {
            Result pick = null;         // valid at 'reached', reaching furthest
            Result afterGap = null;     // else: the earliest starting later
            for (Result r : candidates) {
                if (r.validityStart == null || r.validityEnd == null || !r.validityEnd.isAfter(reached)) {
                    continue;
                }
                if (!r.validityStart.isAfter(reached)) {
                    if (pick == null || r.validityEnd.isAfter(pick.validityEnd)
                            || r.validityEnd.equals(pick.validityEnd) && newestFirst.compare(r, pick) < 0) {
                        pick = r;
                    }
                } else if (r.validityStart.isBefore(end)) {
                    if (afterGap == null || r.validityStart.isBefore(afterGap.validityStart)
                            || r.validityStart.equals(afterGap.validityStart) && r.validityEnd.isAfter(afterGap.validityEnd)) {
                        afterGap = r;
                    }
                }
            }
            if (pick == null) {
                pick = afterGap;
            }
            if (pick == null) {
                break;
            }
            chain.add(pick);
            reached = pick.validityEnd;
        }
        return chain;
    }

    static Result selectBest(final List<Result> candidates, final Instant start, final Instant end) {
        final Comparator<Result> newestFirst = Comparator
                .comparing((Result r) -> r.processed == null ? Instant.MIN : r.processed)
                .thenComparing(r -> r.id)
                .reversed();
        final List<Result> covering = new ArrayList<>();
        for (Result r : candidates) {
            if (r.validityStart != null && r.validityEnd != null
                    && !r.validityStart.isAfter(start) && !r.validityEnd.isBefore(end)) {
                covering.add(r);
            }
        }
        if (!covering.isEmpty()) {
            covering.sort(newestFirst);
            return covering.get(0);
        }
        Result best = null;
        long bestOverlap = 0;       // only items that really overlap the window qualify
        for (Result r : candidates) {
            if (r.validityStart == null || r.validityEnd == null) {
                continue;
            }
            final long overlap = Math.min(end.toEpochMilli(), r.validityEnd.toEpochMilli())
                    - Math.max(start.toEpochMilli(), r.validityStart.toEpochMilli());
            if (overlap > bestOverlap || (overlap == bestOverlap && overlap > 0 && best != null
                    && newestFirst.compare(r, best) < 0)) {
                bestOverlap = overlap;
                best = r;
            }
        }
        if (best != null) {
            SystemUtils.LOG.warning("No BIOMASS orbit item covers " + start + " - " + end + " entirely; using "
                    + best.id + " (" + best.validityStart + " - " + best.validityEnd + ")");
        }
        return best;
    }

    /** Null if the feature has no usable id or no orbit data asset. */
    static Result toResult(final JSONObject feature) {
        final Object id = feature.get("id");
        if (!(id instanceof String) || ((String) id).isEmpty()) {
            return null;
        }
        final Object props = feature.get("properties");
        final JSONObject p = props instanceof JSONObject ? (JSONObject) props : new JSONObject();
        final JSONObject asset = selectOrbitAsset(feature.get("assets"));
        final String href = asset == null ? null : (String) asset.get("href");
        if (href == null) {
            SystemUtils.LOG.warning("MAAP item " + id + " has no orbit XML data asset; skipped");
            return null;
        }
        final Result r = new Result((String) id, href);
        r.validityStart = parseInstant(p.get("start_datetime"), p.get("datetime"));
        r.validityEnd = parseInstant(p.get("end_datetime"), p.get("datetime"));
        r.processed = parseInstant(p.get("processing:datetime"), p.get("updated"));
        final Object size = asset.get("file:size");
        r.size = size instanceof Number ? ((Number) size).longValue() : -1;
        return r;
    }

    /**
     * The orbit XML: a data asset with an XML media type or an .xml/.eof href, excluding schemas
     * (.xsd) and catalogue metadata records. {@code enclosure_xml} wins if present; otherwise the
     * first match in key order, so the choice is deterministic.
     */
    static JSONObject selectOrbitAsset(final Object assetsObj) {
        if (!(assetsObj instanceof JSONObject)) {
            return null;
        }
        final Map<String, JSONObject> assets = new TreeMap<>();
        for (Object k : ((JSONObject) assetsObj).keySet()) {
            final Object a = ((JSONObject) assetsObj).get(k);
            if (a instanceof JSONObject) {
                assets.put(String.valueOf(k), (JSONObject) a);
            }
        }
        final JSONObject preferred = assets.get("enclosure_xml");
        if (preferred != null && isOrbitXmlAsset(preferred)) {
            return preferred;
        }
        for (JSONObject a : assets.values()) {
            if (isOrbitXmlAsset(a)) {
                return a;
            }
        }
        return null;
    }

    private static boolean isOrbitXmlAsset(final JSONObject asset) {
        final Object hrefObj = asset.get("href");
        if (!(hrefObj instanceof String)) {
            return false;
        }
        final String href = ((String) hrefObj).toLowerCase(Locale.ROOT);
        final String path = href.contains("?") ? href.substring(0, href.indexOf('?')) : href;
        if (path.endsWith(".xsd")) {
            return false;
        }
        final Object roles = asset.get("roles");
        final boolean dataRole = roles instanceof JSONArray && ((JSONArray) roles).contains("data");
        if (!dataRole) {
            return false;
        }
        final Object type = asset.get("type");
        final boolean xmlType = type instanceof String && ((String) type).toLowerCase(Locale.ROOT).startsWith("text/xml");
        return xmlType || path.endsWith(".xml") || path.endsWith(".eof");
    }

    private static Instant parseInstant(final Object primary, final Object fallback) {
        for (Object o : new Object[]{primary, fallback}) {
            if (o instanceof String) {
                try {
                    return Instant.parse((String) o);
                } catch (DateTimeParseException ignored) {
                    // try the fallback
                }
            }
        }
        return null;
    }

    private static Instant parseStacTime(final String iso, final String what) {
        if (iso == null || !STAC_TIME.matcher(iso).matches()) {
            throw new IllegalArgumentException(what + " time must be UTC like 2026-12-14T20:50:00Z (at most "
                    + "millisecond precision), got: " + iso + ". Use toStacTime(ProductData.UTC, boolean).");
        }
        return Instant.parse(iso);
    }

    private static String enc(final String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /**
     * True if {@code file} can be an orbit file: non-empty, and XML that is not an HTML page
     * (or, for a {@code .zip}, a ZIP archive). Use before reusing a cached file.
     */
    public static boolean isPlausibleOrbitFile(final File file) {
        if (file == null || !file.isFile() || file.length() == 0) {
            return false;
        }
        return file.getName().toLowerCase(Locale.ROOT).endsWith(".zip")
                ? HttpSupport.looksLikeZip(file.toPath()) : HttpSupport.looksLikeXml(file.toPath());
    }

    public File download(final Result result, final File outputFolder) throws IOException {
        return download(result, outputFolder, ProgressMonitor.NULL);
    }

    /**
     * Download the orbit XML of {@code result} into {@code outputFolder} as {@code <id>.EOF}.
     * A cached file is reused only if it is non-empty XML. The download is verified and appears
     * under its final name only when complete, so an HTTP error page is never cached as an orbit.
     */
    public File download(final Result result, final File outputFolder, final ProgressMonitor pm) throws IOException {
        if (result == null || result.href == null) {
            throw new IOException("No MAAP asset URL to download");
        }
        final String id = HttpSupport.safeFileName(result.id);
        final String filename = id.toUpperCase(Locale.ROOT).endsWith(".EOF") ? id : id + ".EOF";
        final Path target = outputFolder.toPath().resolve(filename);
        final HttpSupport.Expectation expect = new HttpSupport.Expectation();
        expect.length = result.size;
        expect.contentCheck = HttpSupport::looksLikeXml;
        expect.contentDescription = "an orbit XML file";
        if (HttpSupport.isValidCachedFile(target, expect)) {
            return target.toFile();
        }
        getAccessToken();   // fail fast on missing/expired token, before any transfer
        SystemUtils.LOG.info("Downloading BIOMASS orbit " + result.id + " from ESA MAAP");
        http.download(result.href, this::getAccessToken, tokenHosts, target, expect, pm);
        SystemUtils.LOG.info("Downloaded " + target);
        return target.toFile();
    }

    synchronized String getAccessToken() throws IOException {
        if (credentialsError != null) {
            throw new IOException("ESA MAAP credentials could not be read: " + credentialsError.getMessage(), credentialsError);
        }
        if (offlineToken == null) {
            throw new IOException("ESA MAAP offline token not configured. Get one at "
                    + "https://portal.maap.eo.esa.int/ini/services/auth/token/90dToken.php and either add a SNAP "
                    + "Product Library credential under repository \"" + MAAP_REPO + "\" with the token as password, "
                    + "or set " + OFFLINE_TOKEN_PROPERTY + " in snap.properties.");
        }
        if (accessToken != null && System.currentTimeMillis() < accessTokenExpiresAt - TOKEN_RENEW_MARGIN_MS) {
            return accessToken;
        }
        final Map<String, String> form = new LinkedHashMap<>();
        form.put("client_id", OIDC_CLIENT_ID);
        form.put("client_secret", config(CLIENT_SECRET_PROPERTY, DEFAULT_OIDC_CLIENT_SECRET));
        form.put("grant_type", "refresh_token");
        form.put("scope", "offline_access openid");
        form.put("refresh_token", offlineToken);
        final String body;
        try {
            body = http.postForm(tokenUrl, form);
        } catch (HttpSupport.HttpStatusException e) {
            if (String.valueOf(e.getMessage()).contains("invalid_client")) {
                throw new IOException("ESA MAAP rejected SNAP's OIDC client (HTTP " + e.statusCode + "); the client "
                        + "secret may have been rotated: set " + CLIENT_SECRET_PROPERTY, e);
            }
            if (e.statusCode == 400 || e.statusCode == 401) {
                throw new IOException("ESA MAAP rejected the offline token (HTTP " + e.statusCode + "). Offline "
                        + "tokens expire after 90 days; generate a new one at "
                        + "https://portal.maap.eo.esa.int/ini/services/auth/token/90dToken.php", e);
            }
            throw new IOException("ESA MAAP token exchange failed: " + e.getMessage(), e);
        }
        final JSONObject json = DataSpaces.parseObject(body, "MAAP token answer");
        final Object token = json.get("access_token");
        if (!(token instanceof String) || ((String) token).isEmpty()) {
            throw new IOException("ESA MAAP token answer has no access_token");
        }
        final Object expiresIn = json.get("expires_in");
        final long lifetimeS = expiresIn instanceof Number ? ((Number) expiresIn).longValue() : DEFAULT_TOKEN_LIFETIME_S;
        accessToken = "Bearer " + token;
        accessTokenExpiresAt = System.currentTimeMillis() + lifetimeS * 1000L;
        return accessToken;
    }

    public static class Result {
        public final String id;
        public final String href;
        /** Validity of the orbit file (STAC start_datetime / end_datetime); null if unknown. */
        Instant validityStart;
        Instant validityEnd;
        /** processing:datetime (or updated); used to prefer the most recent reprocessing. */
        Instant processed;
        /** STAC file:size of the orbit asset, or -1. */
        long size = -1;

        public Result(final String id, final String href) {
            this.id = id;
            this.href = href;
        }

        public Instant getValidityStart() {
            return validityStart;
        }

        public Instant getValidityEnd() {
            return validityEnd;
        }
    }
}
