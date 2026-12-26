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
package eu.esa.sar.cloud.json;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.json.JsonReadFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.file.AccessDeniedException;
import java.io.InputStream;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;
import org.esa.snap.core.util.SystemUtils;
import java.math.BigInteger;
import java.util.Objects;
import java.util.Map;
import java.util.List;
import java.util.Deque;
import java.util.ArrayDeque;
import java.nio.charset.Charset;
import java.io.BufferedInputStream;

/**
 * Implementation details of {@link JSON}: one shared, thread-safe {@link ObjectMapper}, a
 * streaming parser that builds json-simple objects directly (no intermediate tree or String),
 * and atomic, VFS-aware writing.
 */
final class JSONSupport {

    static final ObjectMapper MAPPER = new ObjectMapper();
    static final ObjectWriter PRETTY = MAPPER.writerWithDefaultPrettyPrinter();

    /** Decimal number text as in JSON (sign allowed): no hex, no type suffixes, no NaN. */
    static final java.util.regex.Pattern DECIMAL = java.util.regex.Pattern.compile("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)([eE][+-]?\\d+)?");

    /** Max nesting of arrays/objects; equals Jackson's write limit, so whatever is read can be written back. */
    static final int MAX_NESTING_DEPTH = 1_000;

    /**
     * Parser factory for reading. As lenient as json-simple 1.1.1 was where real-world files
     * deviate from strict JSON (trailing commas, leading zeros, raw control characters in strings),
     * and without Jackson's default 20M-character string limit, which metadata with embedded blobs
     * can exceed. Numbers keep Jackson's default limit of 1000 digits: parsing longer ones is
     * quadratic (a crafted file could pin a CPU for minutes), and json-simple could not read
     * integers beyond 19 digits at all.
     * <p>
     * Remaining differences to json-simple, all for malformed input: empty elements
     * ({@code [1,,2]}), a missing comma ({@code [1 2]}) and unknown escapes ({@code "\x"}) are
     * rejected, where json-simple skipped or kept them.
     */
    private static final JsonFactory READ_FACTORY = JsonFactory.builder()
            .enable(JsonReadFeature.ALLOW_TRAILING_COMMA)
            .enable(JsonReadFeature.ALLOW_LEADING_ZEROS_FOR_NUMBERS)
            .enable(JsonReadFeature.ALLOW_UNESCAPED_CONTROL_CHARS)
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxStringLength(Integer.MAX_VALUE)
                    .maxNumberLength(1_000)
                    .maxNestingDepth(MAX_NESTING_DEPTH)
                    .build())
            .build();

    private JSONSupport() {
    }

    /**
     * Parse one JSON document into json-simple types: {@link JSONObject}, {@link JSONArray},
     * String, Boolean, null, Long for integers (BigInteger beyond the long range) and Double for
     * decimals. The encoding is UTF-8, UTF-16 or UTF-32, detected from a byte-order mark or, without
     * one, from the pattern of zero bytes (RFC 4627); malformed bytes (e.g. a Latin-1 file read as
     * UTF-8) become U+FFFD instead of failing the whole product, as with json-simple.
     */
    static Object read(final InputStream in, final String source) throws IOException {
        final BufferedInputStream bin = new BufferedInputStream(in);
        bin.mark(4);
        final byte[] head = bin.readNBytes(4);
        bin.reset();
        final Charset charset = detectCharset(head);
        bin.skipNBytes(bomLength(head));
        final Reader reader = new BufferedReader(new InputStreamReader(bin, charset));
        try (JsonParser p = READ_FACTORY.createParser(reader)) {
            return readDocument(p, source);
        }
    }

    static Charset detectCharset(final byte[] b) {
        final int n = b.length;
        final int b0 = n > 0 ? b[0] & 0xFF : -1;
        final int b1 = n > 1 ? b[1] & 0xFF : -1;
        final int b2 = n > 2 ? b[2] & 0xFF : -1;
        final int b3 = n > 3 ? b[3] & 0xFF : -1;
        if (b0 == 0x00 && b1 == 0x00 && (b2 == 0xFE && b3 == 0xFF || b2 == 0x00 && b3 > 0)) {
            return Charset.forName("UTF-32BE");
        }
        if (b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00 || b0 > 0 && b1 == 0x00 && b2 == 0x00 && b3 == 0x00) {
            return Charset.forName("UTF-32LE");
        }
        if (b0 == 0xFE && b1 == 0xFF || b0 == 0x00 && b1 > 0) {
            return StandardCharsets.UTF_16BE;
        }
        if (b0 == 0xFF && b1 == 0xFE || b0 > 0 && b1 == 0x00) {
            return StandardCharsets.UTF_16LE;
        }
        return StandardCharsets.UTF_8;
    }

    private static int bomLength(final byte[] b) {
        final int n = b.length;
        if (n >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return 3;
        }
        if (n >= 4 && (b[0] == 0 && b[1] == 0 && (b[2] & 0xFF) == 0xFE && (b[3] & 0xFF) == 0xFF
                || (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE && b[2] == 0 && b[3] == 0)) {
            return 4;
        }
        if (n >= 2 && ((b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF || (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE)) {
            return 2;
        }
        return 0;
    }

    static Object read(final String content, final String source) throws IOException {
        final String text = content.startsWith("\uFEFF") ? content.substring(1) : content;
        try (JsonParser p = READ_FACTORY.createParser(text)) {
            return readDocument(p, source);
        }
    }

    private static Object readDocument(final JsonParser p, final String source) throws IOException {
        try {
            final JsonToken first = p.nextToken();
            if (first == null) {
                throw new IOException("Invalid JSON in " + source + ": empty document");
            }
            final Object value = readValue(p, first, source);
            final JsonToken trailing = p.nextToken();
            if (trailing != null) {
                throw new IOException("Invalid JSON in " + source + " at " + where(p.currentLocation())
                        + ": unexpected content after the end of the document");
            }
            return value;
        } catch (JsonProcessingException e) {
            final JsonLocation loc = e.getLocation() != null ? e.getLocation() : p.currentLocation();
            throw new IOException("Invalid JSON in " + source + " at " + where(loc) + ": "
                    + e.getOriginalMessage(), e);
        }
    }

    private static String where(final JsonLocation loc) {
        return loc == null ? "unknown position" : "line " + loc.getLineNr() + ", column " + loc.getColumnNr();
    }

    /**
     * Read the value starting at {@code token}. Iterative (explicit stack), so deeply nested input
     * cannot overflow the thread stack - GPF worker threads may have small ones.
     */
    @SuppressWarnings("unchecked")
    private static Object readValue(final JsonParser p, final JsonToken token, final String source) throws IOException {
        if (token != JsonToken.START_OBJECT && token != JsonToken.START_ARRAY) {
            return readScalar(p, token, source);
        }
        final Deque<Object> stack = new ArrayDeque<>();     // open JSONObject / JSONArray containers
        final Deque<String> names = new ArrayDeque<>();     // pending member name per open object
        Object root = null;
        JsonToken t = token;
        while (true) {
            if (t == null) {
                throw new IOException("Unexpected end of JSON in " + source + " at " + where(p.currentLocation()));
            }
            Object completed = null;
            boolean hasValue = true;
            switch (t) {
                case START_OBJECT:
                case START_ARRAY: {
                    final Object container = t == JsonToken.START_OBJECT ? new JSONObject() : new JSONArray();
                    if (root == null) {
                        root = container;
                    } else {
                        add(stack.peek(), names, container);
                    }
                    stack.push(container);
                    hasValue = false;
                    break;
                }
                case END_OBJECT:
                case END_ARRAY:
                    stack.pop();
                    if (stack.isEmpty()) {
                        return root;
                    }
                    hasValue = false;
                    break;
                case FIELD_NAME:
                    names.push(p.currentName());
                    hasValue = false;
                    break;
                default:
                    completed = readScalar(p, t, source);
            }
            if (hasValue) {
                add(stack.peek(), names, completed);
            }
            t = p.nextToken();
        }
    }

    @SuppressWarnings("unchecked")
    private static void add(final Object container, final Deque<String> names, final Object value) {
        if (container instanceof JSONObject) {
            ((JSONObject) container).put(names.pop(), value);
        } else {
            ((JSONArray) container).add(value);
        }
    }

    private static Object readScalar(final JsonParser p, final JsonToken token, final String source) throws IOException {
        if (token == null) {
            throw new IOException("Unexpected end of JSON in " + source + " at " + where(p.currentLocation()));
        }
        switch (token) {
            case VALUE_STRING:
                return p.getText();
            case VALUE_NUMBER_INT:
                if (p.getNumberType() == JsonParser.NumberType.BIG_INTEGER) {
                    return p.getBigIntegerValue();
                }
                return p.getLongValue();
            case VALUE_NUMBER_FLOAT:
                return p.getDoubleValue();
            case VALUE_TRUE:
                return Boolean.TRUE;
            case VALUE_FALSE:
                return Boolean.FALSE;
            case VALUE_NULL:
                return null;
            default:
                throw new IOException("Unexpected JSON token " + token + " in " + source + " at "
                        + where(p.currentLocation()));
        }
    }

    /** Pretty-printed JSON text; a document nested too deeply for the thread stack is an IOException. */
    static String prettyPrint(final Object json) throws IOException {
        try {
            return PRETTY.writeValueAsString(json);
        } catch (StackOverflowError e) {
            throw new IOException("JSON document is nested too deeply to write", e);
        }
    }

    /**
     * Write {@code json} pretty-printed as UTF-8 to a temporary sibling, then move it over
     * {@code path}, so readers never see a half-written file and a failed write leaves any previous
     * file intact. Works on any NIO file system (VFS).
     * <p>
     * Exception, Windows only: when another process holds the target open, the move is refused and
     * the content is copied over the target in place instead. That copy is not atomic; should it
     * fail, the new content is kept in the temporary file, whose path the exception names.
     */
    static void write(final Object json, final Path path) throws IOException {
        final Path absolute = resolveWriteTarget(path);
        final Path parent = absolute.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        final Path tmp = absolute.resolveSibling(absolute.getFileName() + "." + UUID.randomUUID() + ".tmp");
        boolean keepTmp = false;
        try {
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                PRETTY.writeValue(w, json);
            } catch (StackOverflowError e) {
                throw new IOException("JSON document is nested too deeply to write", e);
            }
            try {
                Files.move(tmp, absolute, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING);
            } catch (AccessDeniedException e) {
                // Windows refuses to replace a file another process holds open (without
                // FILE_SHARE_DELETE); fall back to overwriting its content in place.
                try (OutputStream out = Files.newOutputStream(absolute)) {
                    Files.copy(tmp, out);
                } catch (IOException copyFailure) {
                    keepTmp = true;
                    throw new IOException("Could not replace " + absolute + " (in use): " + copyFailure.getMessage()
                            + "; the new content is in " + tmp, copyFailure);
                }
            }
        } finally {
            if (!keepTmp) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    // the target was written; a leftover temporary file is not a failure
                    SystemUtils.LOG.warning("Could not delete temporary file " + tmp + ": " + e.getMessage());
                }
            }
        }
    }

    /** The file to write: the target of a symbolic link (even a dangling one), else the absolute path. */
    private static Path resolveWriteTarget(final Path path) throws IOException {
        Path p = path.toAbsolutePath();
        for (int hops = 0; Files.isSymbolicLink(p); hops++) {
            if (hops > 40) {
                throw new IOException("Too many levels of symbolic links: " + path);
            }
            final Path link = Files.readSymbolicLink(p);
            p = p.resolveSibling(link).normalize();
        }
        return p;
    }

    /**
     * Structural equality where numbers compare by value (1 == 1L == 1.0) and NaN equals NaN;
     * object member order is irrelevant. Iterative, so any nesting depth is safe.
     */
    static boolean structurallyEqual(final Object a, final Object b) {
        final Deque<Object[]> todo = new ArrayDeque<>();
        todo.push(new Object[]{a, b});
        while (!todo.isEmpty()) {
            final Object[] pair = todo.pop();
            final Object x = pair[0];
            final Object y = pair[1];
            if (x instanceof Map && y instanceof Map) {
                final Map<?, ?> mx = (Map<?, ?>) x;
                final Map<?, ?> my = (Map<?, ?>) y;
                if (mx.size() != my.size()) {
                    return false;
                }
                for (Map.Entry<?, ?> e : mx.entrySet()) {
                    if (!my.containsKey(e.getKey())) {
                        return false;
                    }
                    todo.push(new Object[]{e.getValue(), my.get(e.getKey())});
                }
            } else if (x instanceof List && y instanceof List) {
                final List<?> lx = (List<?>) x;
                final List<?> ly = (List<?>) y;
                if (lx.size() != ly.size()) {
                    return false;
                }
                for (int i = 0; i < lx.size(); i++) {
                    todo.push(new Object[]{lx.get(i), ly.get(i)});
                }
            } else if (x instanceof Number && y instanceof Number) {
                if (!numbersEqual((Number) x, (Number) y)) {
                    return false;
                }
            } else if (!Objects.equals(x, y)) {
                return false;
            }
        }
        return true;
    }

    private static boolean numbersEqual(final Number x, final Number y) {
        final double dx = x.doubleValue();
        final double dy = y.doubleValue();
        if (Double.isNaN(dx) || Double.isNaN(dy) || Double.isInfinite(dx) || Double.isInfinite(dy)) {
            return Double.compare(dx, dy) == 0;
        }
        return toBigDecimal(x).compareTo(toBigDecimal(y)) == 0;
    }

    private static BigDecimal toBigDecimal(final Number n) {
        if (n instanceof BigDecimal) {
            return (BigDecimal) n;
        } else if (n instanceof BigInteger) {
            return new BigDecimal((BigInteger) n);
        } else if (n instanceof Long || n instanceof Integer || n instanceof Short || n instanceof Byte) {
            return BigDecimal.valueOf(n.longValue());
        }
        return new BigDecimal(n.doubleValue());     // exact binary value: 0.1f != 0.1d, as before
    }
}
