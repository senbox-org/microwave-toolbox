/*
 * Copyright (C) 2024 Skywatch Space Applications Inc. https://www.skywatch.com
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

import eu.esa.sar.commons.io.SARFileFilter;
import eu.esa.sar.commons.io.SARProductReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The ReaderPlugIn for Umbra detected / geocoded products: the GEC, MM and CSI GeoTIFFs of a delivery, described by
 * a {@code *_METADATA.json} (schemas 1.0.0, 1.2.0, 2.0.0), a {@code *_MM.json} (3.x) or, failing both, the
 * {@code *.stac.v2.json} STAC item. A delivery can be opened from any of those files, from its folder or from its zip.
 * <p>
 * SICD NITFs go to {@link UmbraSICDNativeReaderPlugIn}, SIDD / CSI-SIDD NITFs to {@link UmbraSICDReaderPlugIn};
 * CPHD is not supported by any Umbra reader.
 */
public class UmbraReaderPlugIn implements SARProductReaderPlugIn {

    private final static String[] FORMAT_NAMES = {"Umbra"};
    private final static String PLUGIN_DESCRIPTION = "Umbra";
    private final static String[] PRODUCT_METADATA_PREFIX = {"UMBRA"};
    private final static String[] PRODUCT_METADATA_EXT = {"METADATA.JSON", "MM.JSON", ".STAC.V2.JSON"};
    private final Class[] VALID_INPUT_TYPES = new Class[]{Path.class, File.class, String.class};

    public DecodeQualification getDecodeQualification(final Object input) {
        final Path path = ReaderUtils.getPathFromInput(input);
        if (path == null) {
            return DecodeQualification.UNABLE;
        }
        final File file = path.toFile();
        if (ZipUtils.isZip(file)) {
            return getZipQualification(file);
        }
        final File metadataFile = findMetadataFile(file);
        if (metadataFile == null) {
            return DecodeQualification.UNABLE;
        }
        // INTENDED only with a detected GeoTIFF of the collect to read: the METADATA.json of a SICD-only delivery was
        // claimed too, and the open failed with "no GEC / MM / CSI GeoTIFF". SUITABLE keeps that explanation, as for
        // a zip, and lets the SICD reader take the delivery.
        if (isImageName(file.getName())) {
            return DecodeQualification.INTENDED;
        }
        final File folder = metadataFile.getAbsoluteFile().getParentFile();
        final String[] names = folder == null ? null : folder.list();
        final boolean hasImage = names != null && selectImage(java.util.Arrays.asList(names),
                collectPrefix(metadataFile.getName())) != null;   // as UmbraProductDirectory selects it
        return hasImage ? DecodeQualification.INTENDED : DecodeQualification.SUITABLE;
    }

    /**
     * INTENDED for a zip holding Umbra metadata and a GeoTIFF. A zip with other Umbra content (a SICD, a SIDD, a
     * GeoTIFF without metadata) is SUITABLE so that opening it ends in an explanation rather than "no reader found".
     */
    private static DecodeQualification getZipQualification(final File zip) {
        final List<String> entries = listZip(zip);
        if (entries.isEmpty()) {
            return DecodeQualification.UNABLE;
        }
        if (selectMetadata(entries, null) != null && selectImage(entries, null) != null) {
            return DecodeQualification.INTENDED;
        }
        for (String e : entries) {
            final String n = e.toUpperCase(Locale.ROOT);
            if (!isJunk(e) && n.contains("UMBRA") && (n.endsWith(".TIF") || n.endsWith(".NITF") || n.endsWith(".JSON"))) {
                return DecodeQualification.SUITABLE;
            }
        }
        return DecodeQualification.UNABLE;
    }

    /** Entry names of a zip, or an empty list if it cannot be read. The zip is always closed. */
    static List<String> listZip(final File zip) {
        final List<String> names = new ArrayList<>();
        if (!zip.isFile()) {
            return names;
        }
        try (ZipFile z = new ZipFile(zip)) {
            final Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry e = entries.nextElement();
                if (!e.isDirectory()) {
                    names.add(e.getName());
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.fine("Umbra: cannot list " + zip + ": " + e.getMessage());
        }
        return names;
    }

    /**
     * The Umbra metadata file describing the input, or null.
     * <ul>
     *     <li>folder: its best metadata file (METADATA.json, then MM.json, then STAC item)</li>
     *     <li>metadata json: itself, except that a STAC item defers to a METADATA.json / MM.json of the same collect</li>
     *     <li>Umbra GeoTIFF: the best metadata file of the same collect in its folder</li>
     * </ul>
     */
    public static File findMetadataFile(final File input) {
        if (input.isDirectory()) {
            return bestMetadataFile(input, null);
        }
        final String name = input.getName();
        if (isMetadataFileName(name)) {
            if (isStacName(name) && input.getParentFile() != null) {
                final File better = bestMetadataFile(input.getParentFile(), collectPrefix(name));
                if (better != null && !isStacName(better.getName())) {
                    return better;
                }
            }
            return input;
        }
        if (isImageName(name) && input.getParentFile() != null) {
            return bestMetadataFile(input.getParentFile(), collectPrefix(name));
        }
        return null;
    }

    /** Best metadata file (METADATA.json, MM.json, STAC item) of the collect of any file of a delivery, or null. */
    static File findCollectMetadataFile(final File anyFile) {
        final File parent = anyFile.getAbsoluteFile().getParentFile();
        return parent == null ? null : bestMetadataFile(parent, collectPrefix(anyFile.getName()));
    }

    /** STAC item of the same collect sitting next to a METADATA.json / MM.json, or null. */
    static File findStacSibling(final File metadataFile) {
        final File parent = metadataFile.getAbsoluteFile().getParentFile();
        final File[] files = parent == null ? null : parent.listFiles();
        if (files == null) {
            return null;
        }
        final String prefix = collectPrefix(metadataFile.getName());
        for (File f : files) {
            if (isStacName(f.getName()) && !f.equals(metadataFile) && samePrefix(prefix, f.getName())) {
                return f;
            }
        }
        return null;
    }

    private static File bestMetadataFile(final File folder, final String prefix) {
        final File[] files = folder.listFiles();
        if (files == null) {
            return null;
        }
        final List<String> names = new ArrayList<>();
        for (File f : files) {
            if (f.isFile() && samePrefix(prefix, f.getName())) {
                names.add(f.getName());
            }
        }
        final String best = selectMetadata(names, null);
        return best == null ? null : new File(folder, best);
    }

    /** Best Umbra metadata name among the given names (zip entries or file names), or null. */
    static String selectMetadata(final Collection<String> names, final String prefix) {
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (String n : names) {
            final int rank = metadataRank(n);
            if (rank < bestRank && samePrefix(prefix, baseName(n))) {
                best = n;
                bestRank = rank;
            }
        }
        return best;
    }

    /** STAC item name among the given names, or null. */
    static String selectStac(final Collection<String> names, final String prefix) {
        for (String n : names) {
            if (!isJunk(n) && isStacName(n) && samePrefix(prefix, baseName(n))) {
                return n;
            }
        }
        return null;
    }

    /**
     * Default image of a delivery: the GEC GeoTIFF, else the MM GeoTIFF, else any other detected Umbra GeoTIFF
     * (e.g. {@code *_GEC_sm.tif} or an un-suffixed {@code *_UMBRA-05.tif}), else the CSI GeoTIFF.
     */
    static String selectImage(final Collection<String> names, final String prefix) {
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        for (String n : names) {
            final int rank = imageRank(n);
            if (rank < bestRank && samePrefix(prefix, baseName(n))) {
                best = n;
                bestRank = rank;
            }
        }
        return best;
    }

    private static int metadataRank(final String name) {
        if (isJunk(name)) {
            return Integer.MAX_VALUE;
        }
        final String n = baseName(name).toUpperCase(Locale.ROOT);
        if (!n.contains("UMBRA") || !n.endsWith(".JSON")) {
            return Integer.MAX_VALUE;
        }
        if (n.endsWith("METADATA.JSON")) {
            return 0;
        }
        if (n.endsWith("MM.JSON")) {
            return 1;
        }
        if (isStacName(n)) {
            return 3;
        }
        return 2; // a plain <collect>.json, as found in some archive deliveries
    }

    private static int imageRank(final String name) {
        if (!isImageName(name)) {
            return Integer.MAX_VALUE;
        }
        final String n = baseName(name).toUpperCase(Locale.ROOT);
        if (n.contains("_CSI")) {
            return 3;
        }
        if (n.contains("_GEC")) {
            return 0;
        }
        if (n.contains("_MM")) {
            return 1;
        }
        return 2;
    }

    static boolean isMetadataFileName(final String name) {
        final String n = baseName(name).toUpperCase(Locale.ROOT);
        if (isJunk(name) || !n.contains("UMBRA")) {
            return false;
        }
        for (String ext : PRODUCT_METADATA_EXT) {
            if (n.endsWith(ext) || (ext.startsWith(".STAC") && isStacName(n))) {
                return true;
            }
        }
        return false;
    }

    /** Matches "x.stac.v2.json" and the renamed "x.stac.v2 (1).json". */
    static boolean isStacName(final String name) {
        final String n = baseName(name).toUpperCase(Locale.ROOT);
        return n.contains(".STAC") && n.endsWith(".JSON");
    }

    static boolean isImageName(final String name) {
        final String n = baseName(name).toUpperCase(Locale.ROOT);
        return !isJunk(name) && n.contains("UMBRA") && (n.endsWith(".TIF") || n.endsWith(".TIFF"));
    }

    static boolean isCsiName(final String name) {
        return baseName(name).toUpperCase(Locale.ROOT).contains("_CSI");
    }

    /** macOS resource-fork entries (__MACOSX/, ._name) that archive tools leave in zips. */
    static boolean isJunk(final String name) {
        return name.startsWith("__MACOSX") || baseName(name).startsWith("._");
    }

    static String baseName(final String name) {
        final int i = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        return i < 0 ? name : name.substring(i + 1);
    }

    /** "2023-04-01-02-38-30_UMBRA-05" from any file name of that collect, or null. */
    static String collectPrefix(final String name) {
        final String b = baseName(name);
        final int i = b.toUpperCase(Locale.ROOT).indexOf("UMBRA-");
        if (i < 0) {
            return null;
        }
        int end = i + "UMBRA-".length();
        while (end < b.length() && Character.isDigit(b.charAt(end))) {
            end++;
        }
        return b.substring(0, end);
    }

    private static boolean samePrefix(final String prefix, final String name) {
        return prefix == null || name.startsWith(prefix);
    }

    public Class[] getInputTypes() {
        return VALID_INPUT_TYPES;
    }

    public ProductReader createReaderInstance() {
        return new UmbraProductReader(this);
    }

    public SnapFileFilter getProductFileFilter() {
        return new SARFileFilter(this);
    }

    public String[] getFormatNames() {
        return FORMAT_NAMES;
    }

    public String[] getDefaultFileExtensions() {
        return new String[]{".json", ".tif", ".zip"};
    }

    public String getDescription(final Locale locale) {
        return PLUGIN_DESCRIPTION;
    }

    @Override
    public String[] getProductMetadataFileExtensions() {
        return PRODUCT_METADATA_EXT;
    }

    @Override
    public String[] getProductMetadataFilePrefixes() {
        return PRODUCT_METADATA_PREFIX;
    }

    @Override
    public File findMetadataFile(final Path path) {
        final File file = path.toFile();
        if (ZipUtils.isZip(file)) {
            return getZipQualification(file) != DecodeQualification.UNABLE ? file : null;
        }
        return findMetadataFile(file);
    }

    @Override
    public boolean isPrimaryMetadataFileName(final String metadataFileName) {
        return isMetadataFileName(metadataFileName);
    }
}
