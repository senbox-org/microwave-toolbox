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
package eu.esa.microwave.io.generic;

import org.esa.snap.core.datamodel.ProductData;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Properties;
import java.util.prefs.Preferences;

/**
 * The layout of a raw binary raster: what the Generic Binary and Generic Complex dialogs ask for.
 * <p>
 * Outside the Desktop (gpt, the Read operator) the readers take it from a properties file beside the data,
 * {@code <file>.properties}, with the keys {@code width}, {@code height}, {@code bands}, {@code dataType}
 * (int8, uint8, int16, uint16, int32, uint32, float32, float64), {@code headerBytes} and {@code byteOrder}
 * (little or big). Without it the readers gave a 0 x 0 product, and no error.
 */
public final class GenericBinaryParameters {

    public int width;
    public int height;
    public int numBands = 1;
    public int dataType = ProductData.TYPE_INT16;
    public long headerBytes;
    public ByteOrder byteOrder = ByteOrder.LITTLE_ENDIAN;

    public GenericBinaryParameters() {
    }

    public GenericBinaryParameters(final int width, final int height, final int numBands, final int dataType,
                                   final long headerBytes, final ByteOrder byteOrder) {
        this.width = width;
        this.height = height;
        this.numBands = numBands;
        this.dataType = dataType;
        this.headerBytes = headerBytes;
        this.byteOrder = byteOrder;
    }

    public GenericBinaryParameters copy() {
        return new GenericBinaryParameters(width, height, numBands, dataType, headerBytes, byteOrder);
    }

    /** The bytes of one sample: twice the element for complex (i, q) data. */
    public int bytesPerPixel(final boolean complex) {
        return ProductData.getElemSize(dataType) * (complex ? 2 : 1);
    }

    /** The bytes the layout needs, header included. */
    public long requiredBytes(final boolean complex) {
        // complex data is one i/q band: the bands value is not used for it
        return headerBytes + (long) width * height * (complex ? 1 : numBands) * bytesPerPixel(complex);
    }

    /**
     * Refuses a layout that cannot be read from the file: a short file failed with an EOFException in some
     * tile, and a negative header with an IndexOutOfBoundsException.
     */
    public void validate(final File file, final boolean complex) throws IOException {
        if (width <= 0 || height <= 0) {
            throw new IOException("The width and height must be positive: " + width + " x " + height);
        }
        if (!complex && numBands <= 0) {
            throw new IOException("The number of bands must be positive: " + numBands);
        }
        if (headerBytes < 0) {
            throw new IOException("The header bytes must be 0 or more: " + headerBytes);
        }
        if (!isSupported(dataType)) { // int64 opened and then failed in every tile
            throw new IOException("Unsupported data type " + ProductData.getTypeString(dataType));
        }
        if (complex && dataType != ProductData.TYPE_INT16 && dataType != ProductData.TYPE_INT32
                && dataType != ProductData.TYPE_FLOAT32 && dataType != ProductData.TYPE_FLOAT64) {
            throw new IOException("Complex data must be int16, int32, float32 or float64, not "
                    + ProductData.getTypeString(dataType));
        }
        final long required = requiredBytes(complex);
        final long length = file.length();
        if (required > length) {
            throw new IOException(String.format(Locale.ENGLISH,
                    "%s holds %d bytes, but %d x %d x %d %s%s samples after a %d-byte header need %d",
                    file.getName(), length, width, height, numBands, complex ? "complex " : "",
                    ProductData.getTypeString(dataType), headerBytes, required));
        }
    }

    static boolean isSupported(final int dataType) {
        switch (dataType) {
            case ProductData.TYPE_INT8:
            case ProductData.TYPE_UINT8:
            case ProductData.TYPE_INT16:
            case ProductData.TYPE_UINT16:
            case ProductData.TYPE_INT32:
            case ProductData.TYPE_UINT32:
            case ProductData.TYPE_FLOAT32:
            case ProductData.TYPE_FLOAT64:
                return true;
            default:
                return false;
        }
    }

    /** The keys of a properties file; any other is an error (a misspelled key took its default silently). */
    static final java.util.List<String> KEYS =
            java.util.Arrays.asList("width", "height", "bands", "dataType", "headerBytes", "byteOrder");

    /** The properties file beside the data that describes it, or null. */
    public static File sidecarOf(final File file) {
        final File sidecar = new File(file.getPath() + ".properties");
        return sidecar.isFile() ? sidecar : null;
    }

    public static GenericBinaryParameters read(final File propertiesFile) throws IOException {
        final Properties p = new Properties();
        try (InputStream in = Files.newInputStream(propertiesFile.toPath())) {
            p.load(in);
        }
        for (String key : p.stringPropertyNames()) {
            if (!KEYS.contains(key)) {
                throw new IOException(propertiesFile.getName() + ": unknown key " + key + " (the keys are " + KEYS
                        + ", case sensitive)");
            }
        }
        try {
            final GenericBinaryParameters params = new GenericBinaryParameters();
            params.width = Integer.parseInt(required(p, "width"));
            params.height = Integer.parseInt(required(p, "height"));
            params.numBands = Integer.parseInt(p.getProperty("bands", "1").trim());
            params.dataType = parseDataType(p.getProperty("dataType", "int16"));
            params.headerBytes = Long.parseLong(p.getProperty("headerBytes", "0").trim());
            params.byteOrder = parseByteOrder(p.getProperty("byteOrder", "little"));
            return params;
        } catch (IllegalArgumentException e) {
            throw new IOException(propertiesFile.getName() + ": " + e.getMessage(), e);
        }
    }

    private static String required(final Properties p, final String key) {
        final String value = p.getProperty(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("no " + key);
        }
        return value.trim();
    }

    static int parseDataType(final String name) {
        final int type = ProductData.getType(name.trim().toLowerCase(Locale.ENGLISH));
        if (!isSupported(type)) {
            throw new IllegalArgumentException("unsupported data type " + name
                    + " (int8, uint8, int16, uint16, int32, uint32, float32 or float64)");
        }
        return type;
    }

    static ByteOrder parseByteOrder(final String name) {
        final String n = name.trim().toLowerCase(Locale.ENGLISH).replace(' ', '_');
        if (n.equals("little") || n.equals("little_endian")) {
            return ByteOrder.LITTLE_ENDIAN;
        }
        if (n.equals("big") || n.equals("big_endian")) {
            return ByteOrder.BIG_ENDIAN;
        }
        throw new IllegalArgumentException("unknown byte order " + name + " (little or big)");
    }

    /** The values last used, by key prefix: they were System properties for the session, and the byte order none. */
    public static GenericBinaryParameters load(final Preferences prefs, final String prefix,
                                               final GenericBinaryParameters defaults) {
        final GenericBinaryParameters p = defaults.copy();
        if (prefs == null) {
            return p;
        }
        p.width = prefs.getInt(prefix + "width", p.width);
        p.height = prefs.getInt(prefix + "height", p.height);
        p.numBands = prefs.getInt(prefix + "bands", p.numBands);
        p.headerBytes = prefs.getLong(prefix + "headerBytes", p.headerBytes);
        // each on its own: a bad stored type also dropped the byte order
        try {
            p.dataType = parseDataType(prefs.get(prefix + "dataType", ProductData.getTypeString(p.dataType)));
        } catch (IllegalArgumentException e) {
            // a stored value of an older version: the default
        }
        try {
            p.byteOrder = parseByteOrder(prefs.get(prefix + "byteOrder", p.byteOrder.toString()));
        } catch (IllegalArgumentException e) {
            // the default
        }
        return p;
    }

    public void save(final Preferences prefs, final String prefix) {
        if (prefs == null) {
            return;
        }
        prefs.putInt(prefix + "width", width);
        prefs.putInt(prefix + "height", height);
        prefs.putInt(prefix + "bands", numBands);
        prefs.putLong(prefix + "headerBytes", headerBytes);
        prefs.put(prefix + "dataType", ProductData.getTypeString(dataType));
        prefs.put(prefix + "byteOrder", byteOrder.toString());
    }
}
