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
import org.esa.snap.core.util.io.SnapFileFilter;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The ReaderPlugIn for Umbra products
 */
public class UmbraReaderPlugIn implements SARProductReaderPlugIn {

    private final static String[] FORMAT_NAMES = {"Umbra"};
    private final static String[] FORMAT_FILE_EXTENSIONS = {"metadata.json"};
    private final static String   PLUGIN_DESCRIPTION = "Umbra";
    private final static String[] PRODUCT_METADATA_PREFIX = {"UMBRA"};
    private final static String[] EXCLUDED_EXTENSIONS = {"CPHD", "NITF"};
    private final static String   PRODUCT_METADATA_EXT = "METADATA.JSON";
    private final Class[] VALID_INPUT_TYPES = new Class[]{Path.class, File.class, String.class};

    /**
     * Checks whether the given object is an acceptable input for this product reader and if so, the method checks if it
     * is capable of decoding the input's content.
     *
     * @param input any input object
     * @return DecodeQualification.INTENDED if this product reader can decode the given input, otherwise false.
     */
    public DecodeQualification getDecodeQualification(final Object input) {

        final Path path = ReaderUtils.getPathFromInput(input);
        if (path != null) {
            if (findMetadataFile(path.toFile()) != null || findMetadataFileInZIP(path.toFile()) != null) {
                return DecodeQualification.INTENDED;
            }
        }
        return DecodeQualification.UNABLE;
    }

    public static File findMetadataFile(final File folder) {

        if (folder.isDirectory()) {
            final File[] fileList = folder.listFiles();
            if (fileList != null) {
                for (File f : fileList) {
                    if (isValidProductName(f.getName())) {
                        return f;
                    }
                }
            }

        } else {
            String ext = folder.getName().substring(folder.getName().lastIndexOf('.') + 1);
            for(String excluded : EXCLUDED_EXTENSIONS) {
                if (excluded.equalsIgnoreCase(ext)) {
                    return null;
                }
            }
            if (isValidProductName(folder.getName())) {
                return folder;
            }
            File parent = folder.getParentFile();
            if(parent != null) {
                return findMetadataFile(parent);
            }
        }
        return null;
    }

    public static InputStream findMetadataFileInZIP(final File zipFile) {
        if (!(ZipUtils.isZip(zipFile))) {
            return null;
        }
        try (ZipFile productZip = new ZipFile(zipFile)) {
            final Enumeration<? extends ZipEntry> entries = productZip.entries();

            while (entries.hasMoreElements()) {
                final ZipEntry zipEntry = entries.nextElement();
                if (isValidProductName(zipEntry.getName())) {
                    return productZip.getInputStream(zipEntry);
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }

        return null;
    }

    public static boolean isValidProductName(final String name) {
        final String filename = name.toUpperCase();
        for (String prefix : PRODUCT_METADATA_PREFIX) {
            if (filename.contains(prefix) && filename.endsWith(PRODUCT_METADATA_EXT)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns an array containing the classes that represent valid input types for this reader.
     * <p>
     * <p> Intances of the classes returned in this array are valid objects for the <code>setInput</code> method of the
     * <code>ProductReader</code> interface (the method will not throw an <code>InvalidArgumentException</code> in this
     * case).
     *
     * @return an array containing valid input types, never <code>null</code>
     */
    public Class[] getInputTypes() {
        return VALID_INPUT_TYPES;
    }

    /**
     * Creates an instance of the actual product reader class. This method should never return <code>null</code>.
     *
     * @return a new reader instance, never <code>null</code>
     */
    public ProductReader createReaderInstance() {
        return new UmbraProductReader(this);
    }

    public SnapFileFilter getProductFileFilter() {
        return new SARFileFilter(this);
    }

    /**
     * Gets the names of the product formats handled by this product I/O plug-in.
     *
     * @return the names of the product formats handled by this product I/O plug-in, never <code>null</code>
     */
    public String[] getFormatNames() {
        return FORMAT_NAMES;
    }

    /**
     * Gets the default file extensions associated with each of the format names returned by the <code>{@link
     * #getFormatNames}</code> method. <p>The string array returned shall always have the same length as the array
     * returned by the <code>{@link #getFormatNames}</code> method. <p>The extensions returned in the string array shall
     * always include a leading colon ('.') character, e.g. <code>".hdf"</code>
     *
     * @return the default file extensions for this product I/O plug-in, never <code>null</code>
     */
    public String[] getDefaultFileExtensions() {
        return FORMAT_FILE_EXTENSIONS;
    }

    /**
     * Gets a short description of this plug-in. If the given locale is set to <code>null</code> the default locale is
     * used.
     * <p>
     * <p> In a GUI, the description returned could be used as tool-tip text.
     *
     * @param locale the local for the given decription string, if <code>null</code> the default locale is used
     * @return a textual description of this product reader/writer
     */
    public String getDescription(final Locale locale) {
        return PLUGIN_DESCRIPTION;
    }

    @Override
    public String[] getProductMetadataFileExtensions() {
        return new String[] {PRODUCT_METADATA_EXT};
    }

    @Override
    public String[] getProductMetadataFilePrefixes() {
        return PRODUCT_METADATA_PREFIX;
    }

    @Override
    public boolean isPrimaryMetadataFileName(final String metadataFileName) {
        final String filename = metadataFileName.toUpperCase();
        for(String ext : getProductMetadataFileExtensions()) {
            if (filename.endsWith(ext.toUpperCase())) {
                final String[] prefixes = getProductMetadataFilePrefixes();
                if (prefixes == null || prefixes.length == 0) {
                    return true;
                }
                for (String prefix : prefixes) {
                    if (filename.contains(prefix.toUpperCase())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }
}