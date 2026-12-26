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

import Jama.Matrix;
import eu.esa.sar.cloud.opendata.MaapBiomassOrbitAccess;
import eu.esa.sar.orbits.io.BaseOrbitFile;
import eu.esa.sar.orbits.io.OrbitFile;
import eu.esa.sar.orbits.io.sentinel1.Sentinel1OrbitFileReader;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Orbits;
import org.esa.snap.engine_utilities.util.Maths;

import java.io.File;
import java.io.FilenameFilter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Tier 1 orbit provider for BIOMASS: pulls AUX_ORB___ (operational precise orbit) from the
 * ESA MAAP STAC catalogue via {@link MaapBiomassOrbitAccess}. Requires an ESA MAAP offline token
 * (Product Library repository "ESA MAAP", password = 90-day offline token, or the
 * {@value MaapBiomassOrbitAccess#OFFLINE_TOKEN_PROPERTY} property).
 * <p>
 * MAAP orbit items are short (about 14 minutes) and an acquisition can straddle two of them, so
 * the items covering the acquisition are chained and their state vectors merged. The vectors
 * must cover the acquisition, up to one vector interval at either end, without gaps.
 * <p>
 * Files are cached under {@code <auxdata>/Orbits/Biomass/AUXORB/<year>/<month>/} (month of the
 * acquisition start) and parsed with {@link Sentinel1OrbitFileReader} (Earth Explorer EOF layout).
 */
public class BiomassPODOrbitFile extends BaseOrbitFile implements OrbitFile {

    public static final String PRECISE = "Biomass Precise (MAAP)";

    /** Minimum extrapolation tolerated at the ends of the merged vectors, in days (10 s). */
    private static final double MIN_EDGE_TOLERANCE_DAYS = 10.0 / 86400.0;
    /** Two consecutive vectors further apart than this many median intervals are a gap. */
    private static final double MAX_GAP_INTERVALS = 3.0;
    private static final double SAME_INSTANT_DAYS = 1e-3 / 86400.0;

    /** Fetches the orbit files covering a window into a folder; replaceable in tests. */
    interface OrbitSource {
        List<File> fetch(ProductData.UTC start, ProductData.UTC end, File folder) throws IOException;
    }

    private final int polyDegree;
    private final OrbitSource source;
    private final File cacheRoot;
    private List<Orbits.OrbitVector> osvList = new ArrayList<>();
    private List<File> orbitFiles = new ArrayList<>();
    private String fileVersion;

    public BiomassPODOrbitFile(final MetadataElement absRoot, final int polyDegree) {
        this(absRoot, polyDegree, BiomassPODOrbitFile::fetchFromMaap, null);
    }

    BiomassPODOrbitFile(final MetadataElement absRoot, final int polyDegree, final OrbitSource source,
                        final File cacheRoot) {
        super(absRoot);
        this.polyDegree = polyDegree;
        this.source = source;
        this.cacheRoot = cacheRoot;
    }

    /**
     * True if an ESA MAAP offline token is configured, or a configured one could not be read
     * (which must then be reported, not ignored). Without either the product's annotation orbit
     * is kept.
     */
    public static boolean isMaapConfigured() {
        final MaapBiomassOrbitAccess maap = new MaapBiomassOrbitAccess();
        return maap.hasCredentials() || maap.getCredentialsError() != null;
    }

    @Override
    public String[] getAvailableOrbitTypes() {
        return new String[]{PRECISE};
    }

    /** An orbit file that cannot be parsed or holds no vectors: the file itself is bad. */
    private static final class UnreadableOrbitException extends IOException {
        final transient File file;

        UnreadableOrbitException(final File file, final String message, final Throwable cause) {
            super(message, cause);
            this.file = file;
        }
    }

    /**
     * Uses the cached files if they cover the acquisition, else fetches them. A cached file is only
     * ever deleted when it is unreadable <em>and</em> a usable replacement has been fetched; a cache
     * that is merely unsuitable (coverage, too few vectors for the polynomial degree) is left alone.
     */
    @Override
    public File retrieveOrbitFile(final String orbitType) throws Exception {
        if (polyDegree < 1) {
            throw new IOException("The polynomial degree must be at least 1 to interpolate BIOMASS orbits, got "
                    + polyDegree);
        }
        final ProductData.UTC[] window = acquisitionWindow(absRoot);
        final ProductData.UTC windowStart = window[0];
        final ProductData.UTC windowEnd = window[1];
        final Calendar calendar = windowStart.getAsCalendar();
        final File localFolder = getDestFolder(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1);

        final Set<File> unreadable = new LinkedHashSet<>();
        IOException cacheError = null;
        while (true) {
            final List<File> cached = findCachedOrbitFiles(localFolder, windowStart, windowEnd, unreadable);
            if (cached.isEmpty()) {
                break;
            }
            try {
                load(cached, windowStart, windowEnd);
                return orbitFile;
            } catch (UnreadableOrbitException e) {
                SystemUtils.LOG.warning("Ignoring cached BIOMASS orbit file: " + e.getMessage());
                cacheError = e;
                unreadable.add(e.file);     // look again without it: another cached file may do
            } catch (IOException e) {
                SystemUtils.LOG.warning("Cached BIOMASS orbit not usable for this acquisition: " + e.getMessage());
                cacheError = e;
                break;
            }
        }

        // out of the way, or the download would reuse an unreadable file of the same name
        final Map<Path, Path> setAside = setAside(unreadable);
        boolean replaced = false;
        try {
            final List<File> fetched = source.fetch(windowStart, windowEnd, localFolder);
            if (fetched == null || fetched.isEmpty()) {
                throw new IOException("No BIOMASS AUX_ORB file found on ESA MAAP for " + windowStart.format()
                        + " - " + windowEnd.format());
            }
            try {
                load(fetched, windowStart, windowEnd);
            } catch (UnreadableOrbitException e) {
                Files.deleteIfExists(e.file.toPath());   // the next run downloads it again
                throw e;
            }
            replaced = true;
            return orbitFile;
        } catch (IOException e) {
            if (cacheError != null && cacheError != e) {
                e.addSuppressed(cacheError);
            }
            throw e;
        } finally {
            for (Map.Entry<Path, Path> entry : setAside.entrySet()) {
                putBackOrDelete(entry.getKey(), entry.getValue(), replaced);
            }
        }
    }

    /**
     * Rename unreadable downloads to {@code <name>.unreadable}; returns original to new path. ZIP
     * archives stay: downloads are always .EOF, so a ZIP was put there by the user and is in
     * nobody's way.
     */
    private static Map<Path, Path> setAside(final Set<File> unreadable) {
        final Map<Path, Path> moved = new LinkedHashMap<>();
        for (File f : unreadable) {
            if (f.getName().toUpperCase(Locale.ROOT).endsWith(".ZIP")) {
                continue;
            }
            final Path original = f.toPath();
            final Path aside = original.resolveSibling(f.getName() + ".unreadable");
            try {
                Files.move(original, aside, StandardCopyOption.REPLACE_EXISTING);
                moved.put(original, aside);
            } catch (IOException e) {
                SystemUtils.LOG.warning("Cannot rename unreadable BIOMASS orbit file " + f + ": " + e);
            }
        }
        return moved;
    }

    private static void putBackOrDelete(final Path original, final Path aside, final boolean replaced) {
        try {
            if (replaced || Files.exists(original)) {
                Files.deleteIfExists(aside);
            } else {
                Files.move(aside, original);
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning("Cannot clean up " + aside + ": " + e);
        }
    }

    /**
     * The time span the orbit must cover: first to last line. Falls back to the state-vector time
     * when the line times are missing (metadata default) or implausible (more than a day apart);
     * fails when neither is usable.
     */
    static ProductData.UTC[] acquisitionWindow(final MetadataElement absRoot) throws IOException {
        final ProductData.UTC none = AbstractMetadata.NO_METADATA_UTC;
        final ProductData.UTC svt = absRoot.getAttributeUTC(AbstractMetadata.STATE_VECTOR_TIME, none);
        final ProductData.UTC first = absRoot.getAttributeUTC(AbstractMetadata.first_line_time, none);
        final ProductData.UTC last = absRoot.getAttributeUTC(AbstractMetadata.last_line_time, none);
        if (isSet(first) && isSet(last)) {
            final ProductData.UTC start = first.getMJD() <= last.getMJD() ? first : last;
            final ProductData.UTC end = first.getMJD() <= last.getMJD() ? last : first;
            if (end.getMJD() - start.getMJD() <= 1.0) {
                if (isSet(svt) && Math.abs(start.getMJD() - svt.getMJD()) > 1.0) {
                    SystemUtils.LOG.warning("BIOMASS state-vector time " + svt.format()
                            + " is far from the line times; using the line times");
                }
                return new ProductData.UTC[]{start, end};
            }
        }
        if (isSet(svt)) {
            return new ProductData.UTC[]{svt, svt};
        }
        throw new IOException("The product has no usable acquisition time (first/last line time or "
                + "state-vector time) to select a BIOMASS orbit file");
    }

    /** Not the metadata default ({@link AbstractMetadata#NO_METADATA_UTC}, 2000-01-01). */
    private static boolean isSet(final ProductData.UTC t) {
        return t != null && t.getMJD() > AbstractMetadata.NO_METADATA_UTC.getMJD() + 1.0;
    }

    private static List<File> fetchFromMaap(final ProductData.UTC start, final ProductData.UTC end,
                                            final File folder) throws IOException {
        final MaapBiomassOrbitAccess maap = new MaapBiomassOrbitAccess();
        // whole seconds, UTC, start rounded down and end rounded up (the catalogue rejects
        // ProductData.UTC.format()'s "dd-MMM-yyyy HH:mm:ss.SSSSSS" and microsecond precision)
        final String startISO = MaapBiomassOrbitAccess.toStacTime(start, false);
        final String endISO = MaapBiomassOrbitAccess.toStacTime(end, true);
        final List<File> files = new ArrayList<>();
        for (MaapBiomassOrbitAccess.Result hit : maap.searchCovering(
                MaapBiomassOrbitAccess.PRODUCT_TYPE_AUX_ORB, startISO, endISO)) {
            files.add(maap.download(hit, folder));
        }
        return files;
    }

    /** Read and merge {@code files}; they must cover the window. Sets orbitFile to the first one. */
    private void load(final List<File> files, final ProductData.UTC start, final ProductData.UTC end)
            throws IOException {
        final List<Orbits.OrbitVector> merged = new ArrayList<>();
        String version = null;
        for (File f : files) {
            final Sentinel1OrbitFileReader reader = new Sentinel1OrbitFileReader(f);
            final List<Orbits.OrbitVector> vectors;
            try {
                reader.read();
                vectors = reader.getOrbitStateVectors();
            } catch (Exception e) {
                throw new UnreadableOrbitException(f, "BIOMASS orbit file " + f.getName()
                        + " could not be read as an Earth Explorer orbit file: " + e, e);
            }
            if (vectors == null || vectors.isEmpty()) {
                throw new UnreadableOrbitException(f, "BIOMASS orbit file " + f.getName()
                        + " holds no state vectors", null);
            }
            merged.addAll(vectors);
            if (version == null) {
                version = reader.getFileVersion();
            }
        }
        merged.sort(Comparator.comparingDouble(v -> v.utcMJD));
        final List<Orbits.OrbitVector> unique = new ArrayList<>();
        for (Orbits.OrbitVector v : merged) {
            // adjacent items may repeat the vectors at their common boundary
            if (unique.isEmpty() || v.utcMJD - unique.get(unique.size() - 1).utcMJD > SAME_INSTANT_DAYS) {
                unique.add(v);
            }
        }
        if (unique.size() < polyDegree + 1) {
            throw new IOException("BIOMASS orbit file(s) " + names(files) + " hold " + unique.size()
                    + " state vectors; at least " + (polyDegree + 1) + " are needed for polynomial degree "
                    + polyDegree);
        }
        checkCoverage(unique, start, end, names(files));
        osvList = unique;
        orbitFiles = new ArrayList<>(files);
        orbitFile = files.get(0);
        fileVersion = version;
    }

    /**
     * The vectors must cover [start, end] - up to one vector interval (at least 10 s) of
     * extrapolation at either end - with no gap larger than {@value #MAX_GAP_INTERVALS} intervals
     * near the acquisition: interpolating across a gap or far past the last vector silently
     * degrades geolocation.
     */
    static void checkCoverage(final List<Orbits.OrbitVector> vectors, final ProductData.UTC start,
                              final ProductData.UTC end, final String what) throws IOException {
        final double interval = medianInterval(vectors);
        final double tolerance = Math.max(interval, MIN_EDGE_TOLERANCE_DAYS);
        final double first = vectors.get(0).utcMJD;
        final double last = vectors.get(vectors.size() - 1).utcMJD;
        if (start.getMJD() < first - tolerance || end.getMJD() > last + tolerance) {
            throw new IOException("BIOMASS orbit " + what + " covers " + new ProductData.UTC(first).format() + " - "
                    + new ProductData.UTC(last).format() + " but the acquisition spans " + start.format() + " - "
                    + end.format());
        }
        final double margin = 4 * tolerance;
        for (int i = 1; i < vectors.size(); i++) {
            final double t0 = vectors.get(i - 1).utcMJD;
            final double t1 = vectors.get(i).utcMJD;
            if (t1 - t0 > MAX_GAP_INTERVALS * interval && t1 >= start.getMJD() - margin && t0 <= end.getMJD() + margin) {
                throw new IOException("BIOMASS orbit " + what + " has a gap from " + new ProductData.UTC(t0).format()
                        + " to " + new ProductData.UTC(t1).format() + " during the acquisition");
            }
        }
    }

    private static double medianInterval(final List<Orbits.OrbitVector> vectors) {
        if (vectors.size() < 2) {
            return 0;
        }
        final double[] d = new double[vectors.size() - 1];
        for (int i = 1; i < vectors.size(); i++) {
            d[i - 1] = vectors.get(i).utcMJD - vectors.get(i - 1).utcMJD;
        }
        Arrays.sort(d);
        return d[d.length / 2];
    }

    private static String names(final List<File> files) {
        final StringBuilder sb = new StringBuilder();
        for (File f : files) {
            sb.append(sb.length() == 0 ? "" : ", ").append(f.getName());
        }
        return sb.toString();
    }

    /** The orbit files whose vectors were merged (one, or a chain of adjacent items). */
    public List<File> getOrbitFiles() {
        return new ArrayList<>(orbitFiles);
    }

    @Override
    public boolean isOrbitAlreadyApplied(final MetadataElement productAbsRoot) {
        if (orbitFile == null) return false;
        final String productSource = productAbsRoot.getAttributeString(AbstractMetadata.VECTOR_SOURCE, null);
        if (productSource == null || productSource.trim().isEmpty()) return false;
        // VECTOR_SOURCE may carry a path, a file name or the identifier: compare identifiers exactly
        final String sourceId = stripExtension(new File(productSource.trim()).getName());
        for (File f : orbitFiles) {
            if (stripExtension(f.getName()).equalsIgnoreCase(sourceId)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public String getVersion() {
        return fileVersion;
    }

    @Override
    public Orbits.OrbitVector getOrbitData(final double utc) {
        final int numVectors = osvList.size();
        final double t0 = osvList.get(0).utcMJD;

        final int numVecPolyFit = polyDegree + 1;
        final int[] vectorIndices = new int[numVecPolyFit];

        // index of the last vector at or before utc (merged lists are not exactly uniform)
        int lo = 0;
        int hi = numVectors - 1;
        while (lo < hi) {
            final int mid = (lo + hi + 1) >>> 1;
            if (osvList.get(mid).utcMJD <= utc) {
                lo = mid;
            } else {
                hi = mid - 1;
            }
        }
        final int firstVector = firstFitVector(lo, polyDegree, numVectors);
        for (int i = 0; i < numVecPolyFit; i++) {
            vectorIndices[i] = firstVector + i;
        }

        final double[] timeArray = new double[numVecPolyFit];
        final double[] xPosArray = new double[numVecPolyFit];
        final double[] yPosArray = new double[numVecPolyFit];
        final double[] zPosArray = new double[numVecPolyFit];
        final double[] xVelArray = new double[numVecPolyFit];
        final double[] yVelArray = new double[numVecPolyFit];
        final double[] zVelArray = new double[numVecPolyFit];

        for (int i = 0; i < numVecPolyFit; i++) {
            final Orbits.OrbitVector v = osvList.get(vectorIndices[i]);
            timeArray[i] = v.utcMJD - t0;
            xPosArray[i] = v.xPos;
            yPosArray[i] = v.yPos;
            zPosArray[i] = v.zPos;
            xVelArray[i] = v.xVel;
            yVelArray[i] = v.yVel;
            zVelArray[i] = v.zVel;
        }

        final Matrix A = Maths.createVandermondeMatrix(timeArray, polyDegree);
        final double[] xPosCoeff = Maths.polyFit(A, xPosArray);
        final double[] yPosCoeff = Maths.polyFit(A, yPosArray);
        final double[] zPosCoeff = Maths.polyFit(A, zPosArray);
        final double[] xVelCoeff = Maths.polyFit(A, xVelArray);
        final double[] yVelCoeff = Maths.polyFit(A, yVelArray);
        final double[] zVelCoeff = Maths.polyFit(A, zVelArray);

        final double normalizedTime = utc - t0;
        return new Orbits.OrbitVector(utc,
                Maths.polyVal(normalizedTime, xPosCoeff),
                Maths.polyVal(normalizedTime, yPosCoeff),
                Maths.polyVal(normalizedTime, zPosCoeff),
                Maths.polyVal(normalizedTime, xVelCoeff),
                Maths.polyVal(normalizedTime, yVelCoeff),
                Maths.polyVal(normalizedTime, zVelCoeff));
    }

    private File getDestFolder(final int year, final int month) {
        final Path root = cacheRoot != null ? cacheRoot.toPath()
                : SystemUtils.getAuxDataPath().resolve("Orbits").resolve("Biomass").resolve("AUXORB");
        final File folder = root.resolve(String.valueOf(year)).resolve(StringUtils.padNum(month, 2, '0')).toFile();
        folder.mkdirs();
        return folder;
    }

    /** A cached file and the validity parsed from its name. */
    private static final class Cached {
        final File file;
        final double start;
        final double stop;

        Cached(final File file, final double start, final double stop) {
            this.file = file;
            this.start = start;
            this.stop = stop;
        }
    }

    /**
     * Cached files that together cover [start, end] (by the validity in their names): one file if
     * it covers the window, else a chain of adjacent ones; empty if the cache does not cover it.
     * Files that are not plausible orbit files (empty, HTML error page) or in {@code exclude} are ignored.
     */
    static List<File> findCachedOrbitFiles(final File folder, final ProductData.UTC start, final ProductData.UTC end,
                                           final Set<File> exclude) {
        final List<File> chain = new ArrayList<>();
        final File[] files = folder.exists() ? folder.listFiles(new EofFilter()) : null;
        if (files == null || files.length == 0) {
            return chain;
        }
        // deterministic order; on ties the last name wins (newest version/creation in the name)
        Arrays.sort(files);
        final List<Cached> cached = new ArrayList<>();
        for (File f : files) {
            final double[] validity = validity(f.getName());
            if (validity != null && !exclude.contains(f) && MaapBiomassOrbitAccess.isPlausibleOrbitFile(f)) {
                cached.add(new Cached(f, validity[0], validity[1]));
            }
        }
        double reached = start.getMJD();
        while (true) {
            Cached pick = null;
            for (Cached c : cached) {
                if (c.start <= reached && c.stop > reached && (pick == null || c.stop >= pick.stop)) {
                    pick = c;
                }
            }
            if (pick == null) {
                return new ArrayList<>();       // gap: let the catalogue decide
            }
            chain.add(pick.file);
            if (pick.stop > end.getMJD()) {
                return chain;
            }
            reached = pick.stop;
        }
    }

    /**
     * BIOMASS-aware filename validity check. Two layouts are recognised:
     * <ul>
     * <li>Earth Explorer FFS v3: {@code BIO_<class>_AUX_ORB____<creation>_V<start>_<stop>.EOF}. The 'V'
     * delimiter sits at a different offset than for Sentinel-1 (which adds an extra OPOD_ field), so
     * it is located by searching for the {@code _V<digits>_<digits>} suffix.</li>
     * <li>ESA MAAP catalogue ids (as downloaded by {@link MaapBiomassOrbitAccess}):
     * {@code BIO_AUX_ORB____<start>_<stop>_<version>_<code>.EOF}, e.g.
     * {@code BIO_AUX_ORB____20261214T204741_20261214T210159_01_E2GRVT.EOF}.</li>
     * </ul>
     */
    static boolean isWithinRange(final String filename, final ProductData.UTC stateVectorTime) {
        final double[] validity = validity(filename);
        if (validity == null) {
            return false;
        }
        final double mjd = stateVectorTime.getMJD();
        return mjd >= validity[0] && mjd < validity[1];
    }

    /** {start, stop} MJD from the file name, or null. */
    private static double[] validity(final String filename) {
        Matcher m = VALIDITY_PATTERN.matcher(filename);
        if (!m.find()) {
            m = MAAP_VALIDITY_PATTERN.matcher(filename);
            if (!m.find()) return null;
        }
        try {
            // SimpleDateFormat is not thread-safe: one per call
            final DateFormat format = ProductData.UTC.createDateFormat(VALIDITY_PATTERN_TEXT);
            final double start = ProductData.UTC.parse(toDashTime(m.group(1)), format).getMJD();
            final double stop = ProductData.UTC.parse(toDashTime(m.group(2)), format).getMJD();
            return stop > start ? new double[]{start, stop} : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static final Pattern VALIDITY_PATTERN =
            Pattern.compile("_V(\\d{8}T\\d{6})_(\\d{8}T\\d{6})");
    private static final Pattern MAAP_VALIDITY_PATTERN =
            Pattern.compile("AUX_ORB_+(\\d{8}T\\d{6})_(\\d{8}T\\d{6})");
    private static final String VALIDITY_PATTERN_TEXT = "yyyyMMdd-HHmmss";

    private static String toDashTime(final String compact) {
        return compact.replace("T", "-");
    }

    private static String stripExtension(final String name) {
        if (name == null) return null;
        String n = name;
        if (n.toUpperCase().endsWith(".ZIP")) {
            n = n.substring(0, n.length() - 4);
        }
        final int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    private static class EofFilter implements FilenameFilter {
        @Override
        public boolean accept(File dir, String name) {
            final String u = name.toUpperCase();
            return (u.endsWith(".EOF") || u.endsWith(".ZIP")) && u.startsWith("BIO_");
        }
    }
}
