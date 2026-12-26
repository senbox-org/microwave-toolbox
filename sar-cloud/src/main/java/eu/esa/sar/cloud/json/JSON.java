/*
 * Copyright (C) 2021 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.cloud.json;

import org.json.simple.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * JSON helpers producing and consuming json-simple types ({@link JSONObject}, {@code JSONArray},
 * String, Boolean, null, Long / BigInteger for integers, Double for decimals).
 * <p>
 * Files are accessed through {@link File#toPath()}, so VFS-backed files work for reading and writing.
 * Non-finite doubles (NaN, ±Infinity) are written as the strings {@code "NaN"},
 * {@code "Infinity"}, {@code "-Infinity"} (JSON has no literal for them); {@link #getDouble}
 * reads them back as the corresponding double.
 */
public interface JSON {

    /** Parse the JSON file {@code file} (UTF-8, UTF-16 or UTF-32, detected; optional byte-order mark). */
    static Object loadJSON(final File file) throws IOException {
        return loadJSON(file.toPath());
    }

    /** Parse the JSON file at {@code path}, on any NIO file system. */
    static Object loadJSON(final Path path) throws IOException {
        try (InputStream is = Files.newInputStream(path)) {
            return JSONSupport.read(is, path.toString());
        }
    }

    /** Parse a JSON document. */
    static Object parse(final String str) throws IOException {
        if (str == null) {
            throw new IOException("Invalid JSON: null input");
        }
        return JSONSupport.read(str, "string");
    }

    static String prettyPrint(final Object json) throws IOException {
        return JSONSupport.prettyPrint(json);
    }

    /**
     * Write {@code json} pretty-printed (UTF-8) to {@code file}, creating parent directories.
     * The file is replaced atomically: on failure any previous content is left untouched. One
     * exception on Windows: a target held open by another process is overwritten in place,
     * which is not atomic (see {@link JSONSupport#write}).
     */
    static void write(final Object json, final File file) throws IOException {
        write(json, file.toPath());
    }

    static void write(final Object json, final Path path) throws IOException {
        JSONSupport.write(json, path);
    }

    /**
     * @return true if {@code jsonStr} is a JSON object structurally equal to {@code obj1}
     * (see {@link #equals(JSONObject, JSONObject)}); false if it is any other JSON value
     * @throws IOException if {@code jsonStr} is not valid JSON
     */
    static boolean equals(final JSONObject obj1, final String jsonStr) throws IOException {
        final Object obj2 = parse(jsonStr);
        return obj2 instanceof JSONObject && equals(obj1, (JSONObject) obj2);
    }

    /**
     * Structural equality: member order is ignored, numbers compare by value
     * (1 == 1L == 1.0), NaN equals NaN.
     */
    static boolean equals(final JSONObject obj1, final JSONObject obj2) {
        return JSONSupport.structurallyEqual(obj1, obj2);
    }

    /**
     * @return {@code o} as boolean: a Boolean, the string "true"/"false" (case-insensitive), or a
     * number (non-zero = true)
     * @throws IllegalArgumentException for null or any other value
     */
    static boolean getBoolean(final Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        } else if (o instanceof String) {
            final String s = ((String) o).trim();
            if (s.equalsIgnoreCase("true")) {
                return true;
            } else if (s.equalsIgnoreCase("false")) {
                return false;
            }
            throw new IllegalArgumentException("Not a JSON boolean: \"" + o + "\"");
        } else if (o instanceof Number) {
            final double d = ((Number) o).doubleValue();
            if (Double.isNaN(d)) {
                throw new IllegalArgumentException("NaN is not a JSON boolean");
            }
            return d != 0;
        }
        throw unsupported(o, "boolean");
    }

    /**
     * @return {@code o} as int; decimals are truncated toward zero
     * @throws ArithmeticException      if the value does not fit an int (no silent wrap-around)
     * @throws NumberFormatException    for a non-numeric string
     * @throws IllegalArgumentException for null or a non-numeric type
     */
    static int getInt(final Object o) {
        final long v = getLong(o);
        if (v < Integer.MIN_VALUE || v > Integer.MAX_VALUE) {
            throw new ArithmeticException("JSON value " + o + " does not fit an int");
        }
        return (int) v;
    }

    /**
     * @return {@code o} as long; decimals (numbers or decimal text) are truncated toward zero
     * @throws ArithmeticException      if the value does not fit a long, or is NaN/infinite
     * @throws NumberFormatException    for a non-numeric string
     * @throws IllegalArgumentException for null or a non-numeric type
     */
    static long getLong(final Object o) {
        if (o instanceof Long || o instanceof Integer || o instanceof Short || o instanceof Byte) {
            return ((Number) o).longValue();
        } else if (o instanceof BigInteger) {
            return ((BigInteger) o).longValueExact();
        } else if (o instanceof BigDecimal) {
            return truncateToLong((BigDecimal) o, o);
        } else if (o instanceof Double || o instanceof Float) {
            final double d = ((Number) o).doubleValue();
            if (Double.isNaN(d) || d >= 0x1p63 || d < -0x1p63) {
                throw new ArithmeticException("JSON value " + o + " does not fit a long");
            }
            return (long) d;
        } else if (o instanceof String) {
            final String s = ((String) o).trim();
            try {
                return Long.parseLong(s);
            } catch (NumberFormatException e) {
                // decimal text ("1.5", "1e3") is truncated like a decimal number; garbage still fails
                if (!JSONSupport.DECIMAL.matcher(s).matches()) {
                    throw e;
                }
                return truncateToLong(new BigDecimal(s), o);
            }
        }
        throw unsupported(o, "integer");
    }

    /**
     * Truncate toward zero without materialising huge values: "1e10000000" would otherwise take
     * seconds of CPU in {@link BigDecimal#toBigInteger()}.
     */
    private static long truncateToLong(final BigDecimal bd, final Object original) {
        if (bd.signum() == 0) {
            return 0;
        }
        final long integerDigits = (long) bd.precision() - bd.scale();
        if (integerDigits <= 0) {
            return 0;       // |value| < 1
        }
        if (integerDigits > 19) {
            throw new ArithmeticException("JSON value " + original + " does not fit a long");
        }
        return bd.toBigInteger().longValueExact();
    }

    /**
     * @return {@code o} as double; any number type is converted exactly as {@link Number#doubleValue()}
     * (no truncation), strings are parsed as decimal numbers or "NaN", "Infinity", "-Infinity"
     * @throws NumberFormatException    for any other string (also Java-only forms such as "1f" or "0x1p3")
     * @throws IllegalArgumentException for null or a non-numeric type
     */
    static double getDouble(final Object o) {
        if (o instanceof Number) {
            return ((Number) o).doubleValue();
        } else if (o instanceof String) {
            final String s = ((String) o).trim();
            if (!JSONSupport.DECIMAL.matcher(s).matches() && !s.matches("[+-]?(NaN|Infinity)")) {
                throw new NumberFormatException("Not a number: \"" + o + "\"");
            }
            return Double.parseDouble(s);
        }
        throw unsupported(o, "number");
    }

    private static IllegalArgumentException unsupported(final Object o, final String expected) {
        return new IllegalArgumentException(o == null ? "JSON value is null, expected a " + expected
                : "JSON value of type " + o.getClass().getSimpleName() + " (" + o + ") is not a " + expected);
    }
}
