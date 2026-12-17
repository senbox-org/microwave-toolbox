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

import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;

import static org.junit.Assert.*;

public class TestJSON {

    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private JSONObject sampleJson;

    @Before
    public void setUp() {
        sampleJson = new JSONObject();
        sampleJson.put("name", "test");
        sampleJson.put("value", 42L);
        sampleJson.put("enabled", true);
    }

    // --- parse ---

    @Test
    public void testParse() throws Exception {
        String jsonStr = "{\"key\":\"value\"}";
        Object result = JSON.parse(jsonStr);
        assertNotNull(result);
        assertTrue(result instanceof JSONObject);
        assertEquals("value", ((JSONObject) result).get("key"));
    }

    @Test
    public void testParseEmptyObject() throws Exception {
        Object result = JSON.parse("{}");
        assertNotNull(result);
        assertTrue(result instanceof JSONObject);
    }

    @Test(expected = Exception.class)
    public void testParseInvalidJson() throws Exception {
        JSON.parse("not valid json");
    }

    // --- loadJSON ---

    @Test
    public void testLoadJSON() throws Exception {
        File file = tempFolder.newFile("test.json");
        Files.write(file.toPath(), "{\"name\":\"test\",\"count\":10}".getBytes(StandardCharsets.UTF_8));

        Object result = JSON.loadJSON(file);
        assertNotNull(result);
        assertTrue(result instanceof JSONObject);
        JSONObject obj = (JSONObject) result;
        assertEquals("test", obj.get("name"));
        assertEquals(10L, obj.get("count"));
    }

    @Test(expected = Exception.class)
    public void testLoadJSONNonExistentFile() throws Exception {
        JSON.loadJSON(new File("/nonexistent/path/file.json"));
    }

    // --- write and prettyPrint ---

    @Test
    public void testWriteAndReadBack() throws Exception {
        File file = new File(tempFolder.getRoot(), "output.json");
        sampleJson.put("unicode", "Zürich – 東京 ✓");
        sampleJson.put("nested", JSON.parse("{\"a\":[1,2.5,null,true,\"x\"]}"));

        JSON.write(sampleJson, file);
        assertTrue(file.exists());

        Object readBack = JSON.loadJSON(file);
        assertTrue(readBack instanceof JSONObject);
        assertEquals(sampleJson, readBack);
        assertTrue(JSON.equals(sampleJson, (JSONObject) readBack));
    }

    @Test
    public void testWriteCreatesParentDirectories() throws Exception {
        File file = new File(tempFolder.getRoot(), "sub/dir/output.json");

        JSON.write(sampleJson, file);
        assertTrue(file.exists());
        assertTrue(file.getParentFile().exists());
    }

    @Test
    public void testPrettyPrint() throws Exception {
        String prettyStr = JSON.prettyPrint(sampleJson);
        assertNotNull(prettyStr);
        assertTrue(prettyStr.contains("\n"));
    }

    // --- equals ---

    @Test
    public void testEqualsIdenticalObjects() throws Exception {
        JSONObject obj1 = new JSONObject();
        obj1.put("a", "1");
        obj1.put("b", "2");

        JSONObject obj2 = new JSONObject();
        obj2.put("a", "1");
        obj2.put("b", "2");

        assertTrue(JSON.equals(obj1, obj2));
    }

    @Test
    public void testEqualsDifferentObjects() throws Exception {
        JSONObject obj1 = new JSONObject();
        obj1.put("a", "1");

        JSONObject obj2 = new JSONObject();
        obj2.put("a", "2");

        assertFalse(JSON.equals(obj1, obj2));
    }

    @Test
    public void testEqualsWithString() throws Exception {
        JSONObject obj1 = new JSONObject();
        obj1.put("a", "1");
        obj1.put("b", "2");

        assertTrue(JSON.equals(obj1, "{\"a\":\"1\",\"b\":\"2\"}"));
    }

    @Test
    public void testEqualsWithStringDifferent() throws Exception {
        JSONObject obj1 = new JSONObject();
        obj1.put("a", "1");

        assertFalse(JSON.equals(obj1, "{\"a\":\"999\"}"));
    }

    @Test
    public void testEqualsDifferentKeyOrder() throws Exception {
        JSONObject obj1 = new JSONObject();
        obj1.put("a", "1");
        obj1.put("b", "2");

        // Jackson tree comparison is order-independent for objects
        assertTrue(JSON.equals(obj1, "{\"b\":\"2\",\"a\":\"1\"}"));
    }

    // --- getBoolean ---

    @Test
    public void testGetBooleanFromBoolean() {
        assertTrue(JSON.getBoolean(Boolean.TRUE));
        assertFalse(JSON.getBoolean(Boolean.FALSE));
    }

    @Test
    public void testGetBooleanFromString() {
        assertTrue(JSON.getBoolean("true"));
        assertFalse(JSON.getBoolean("false"));
    }

    // --- getInt ---

    @Test
    public void testGetIntFromLong() {
        assertEquals(42, JSON.getInt(42L));
    }

    @Test
    public void testGetIntFromInteger() {
        assertEquals(42, JSON.getInt(42));
    }

    @Test
    public void testGetIntFromDouble() {
        assertEquals(42, JSON.getInt(42.9));
    }

    @Test
    public void testGetIntFromFloat() {
        assertEquals(42, JSON.getInt(42.7f));
    }

    @Test
    public void testGetIntFromString() {
        assertEquals(42, JSON.getInt("42"));
    }

    @Test(expected = NumberFormatException.class)
    public void testGetIntFromInvalidString() {
        JSON.getInt("not_a_number");
    }

    // --- getLong ---

    @Test
    public void testGetLongFromLong() {
        assertEquals(100L, JSON.getLong(100L));
    }

    @Test
    public void testGetLongFromInteger() {
        assertEquals(100L, JSON.getLong(100));
    }

    @Test
    public void testGetLongFromDouble() {
        assertEquals(100L, JSON.getLong(100.9));
    }

    @Test
    public void testGetLongFromFloat() {
        assertEquals(100L, JSON.getLong(100.7f));
    }

    @Test
    public void testGetLongFromString() {
        assertEquals(100L, JSON.getLong("100"));
    }

    @Test(expected = NumberFormatException.class)
    public void testGetLongFromInvalidString() {
        JSON.getLong("not_a_number");
    }

    // --- getDouble ---

    @Test
    public void testGetDoubleFromDouble() {
        assertEquals(3.14, JSON.getDouble(3.14), 0.001);
    }

    @Test
    public void testGetDoubleFromFloat() {
        assertEquals(3.14f, JSON.getDouble(3.14f), 0.01);
    }

    @Test
    public void testGetDoubleFromLong() {
        assertEquals(42.0, JSON.getDouble(42L), 0.001);
    }

    @Test
    public void testGetDoubleFromInteger() {
        assertEquals(42.0, JSON.getDouble(42), 0.001);
    }

    @Test
    public void testGetDoubleFromString() {
        assertEquals(3.14, JSON.getDouble("3.14"), 0.001);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetDoubleFromNull() {
        JSON.getDouble(null);
    }

    @Test(expected = NumberFormatException.class)
    public void testGetDoubleFromInvalidString() {
        JSON.getDouble("not_a_number");
    }

    // --- edge cases for numeric conversions ---

    @Test
    public void testGetIntFromZero() {
        assertEquals(0, JSON.getInt(0L));
        assertEquals(0, JSON.getInt(0));
        assertEquals(0, JSON.getInt(0.0));
        assertEquals(0, JSON.getInt("0"));
    }

    @Test
    public void testGetIntFromNegative() {
        assertEquals(-5, JSON.getInt(-5L));
        assertEquals(-5, JSON.getInt(-5));
        assertEquals(-5, JSON.getInt(-5.0));
        assertEquals(-5, JSON.getInt("-5"));
    }

    @Test
    public void testGetLongFromLargeValue() {
        long largeValue = Long.MAX_VALUE;
        assertEquals(largeValue, JSON.getLong(largeValue));
    }

    @Test
    public void testGetLongFromNegative() {
        assertEquals(-100L, JSON.getLong(-100L));
        assertEquals(-100L, JSON.getLong(-100));
        assertEquals(-100L, JSON.getLong("-100"));
    }

    // --- VFS (non-default file system) ---

    /** Stand-in for SNAP's NioFile: a File whose toPath() lives on another file system. */
    private static File vfsFile(Path path) {
        return new File(path.toString()) {
            @Override
            public Path toPath() {
                return path;
            }

            @Override
            public File getParentFile() {
                return path.getParent() == null ? null : vfsFile(path.getParent());
            }

            @Override
            public boolean mkdirs() {
                try {
                    Files.createDirectories(path);
                    return true;
                } catch (IOException e) {
                    return false;
                }
            }
        };
    }

    @Test
    public void testWriteAndLoadOnNonDefaultFileSystem() throws Exception {
        final Path zip = tempFolder.getRoot().toPath().resolve("vfs.zip");
        try (FileSystem fs = FileSystems.newFileSystem(URI.create("jar:" + zip.toUri()),
                Collections.singletonMap("create", "true"))) {
            final Path target = fs.getPath("/sub/dir/out.json");

            JSON.write(sampleJson, vfsFile(target));
            assertTrue("written into the VFS", Files.exists(target));
            assertFalse("not onto the local disk", new File("/sub/dir/out.json").exists());
            assertEquals(sampleJson, JSON.loadJSON(vfsFile(target)));

            JSON.write(Collections.singletonMap("k", "v2"), target);
            assertEquals("v2", ((JSONObject) JSON.loadJSON(target)).get("k"));
            try (java.util.stream.Stream<Path> files = Files.list(target.getParent())) {
                assertEquals("no temp file left behind", 1, files.count());
            }
        }
    }

    // --- atomic write ---

    @Test
    public void testFailedWriteLeavesPreviousContent() throws Exception {
        final File file = new File(tempFolder.getRoot(), "keep.json");
        JSON.write(sampleJson, file);
        final JSONObject bad = new JSONObject();
        bad.put("unserializable", new Object());
        try {
            JSON.write(bad, file);
            fail("expected IOException");
        } catch (IOException expected) {
            // ok
        }
        assertEquals(sampleJson, JSON.loadJSON(file));
        assertEquals("no temp file left behind", 1, tempFolder.getRoot().list().length);
    }

    @Test
    public void testWriteOverwrites() throws Exception {
        final File file = new File(tempFolder.getRoot(), "over.json");
        JSON.write(sampleJson, file);
        JSON.write(Collections.singletonMap("a", 1L), file);
        assertEquals(1L, ((JSONObject) JSON.loadJSON(file)).get("a"));
    }

    // --- parsing edge cases ---

    @Test
    public void testParseTypes() throws Exception {
        final JSONObject o = (JSONObject) JSON.parse(
                "{\"i\":1,\"max\":9223372036854775807,\"big\":9223372036854775808,\"d\":2.5,\"e\":1E3,"
                        + "\"t\":true,\"n\":null,\"s\":\"x\",\"a\":[]}");
        assertEquals(1L, o.get("i"));
        assertEquals(Long.MAX_VALUE, o.get("max"));
        assertEquals(new BigInteger("9223372036854775808"), o.get("big"));
        assertEquals(2.5, o.get("d"));
        assertEquals(1000.0, o.get("e"));
        assertEquals(Boolean.TRUE, o.get("t"));
        assertTrue(o.containsKey("n"));
        assertNull(o.get("n"));
        assertEquals("x", o.get("s"));
        assertTrue(o.get("a") instanceof JSONArray);
    }

    @Test
    public void testParseTopLevelArrayAndScalars() throws Exception {
        assertTrue(JSON.parse("[1,2]") instanceof JSONArray);
        assertEquals("s", JSON.parse("\"s\""));
        assertNull(JSON.parse("null"));
    }

    @Test
    public void testParseErrorsAreIOExceptionsWithPosition() {
        for (String bad : new String[]{"", "   ", "{\"a\":1} trailing", "{\"a\":", "[1,2", "{\"a\" 1}", "not valid json"}) {
            try {
                JSON.parse(bad);
                fail("expected IOException for: " + bad);
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().startsWith("Invalid JSON") || e.getMessage().startsWith("Unexpected")
                        || e.getMessage().startsWith("Malformed") || e.getMessage().startsWith("Unterminated"));
            }
        }
    }

    @Test
    public void testLoadErrorNamesTheFile() throws Exception {
        final File file = tempFolder.newFile("broken.json");
        Files.write(file.toPath(), "{\"a\":\n  oops}".getBytes(StandardCharsets.UTF_8));
        try {
            JSON.loadJSON(file);
            fail("expected IOException");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("broken.json"));
            assertTrue(e.getMessage(), e.getMessage().contains("line 2"));
        }
    }

    @Test
    public void testLoadAcceptsUtf8ByteOrderMark() throws Exception {
        final File file = tempFolder.newFile("bom.json");
        final byte[] body = "{\"a\":\"é\"}".getBytes(StandardCharsets.UTF_8);
        final byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        Files.write(file.toPath(), withBom);
        assertEquals("é", ((JSONObject) JSON.loadJSON(file)).get("a"));
    }

    @Test
    public void testNonFiniteDoublesRoundTripThroughGetDouble() throws Exception {
        final File file = new File(tempFolder.getRoot(), "nan.json");
        final JSONObject o = new JSONObject();
        o.put("nan", Double.NaN);
        o.put("inf", Double.POSITIVE_INFINITY);
        JSON.write(o, file);
        final JSONObject back = (JSONObject) JSON.loadJSON(file);
        assertTrue(Double.isNaN(JSON.getDouble(back.get("nan"))));
        assertEquals(Double.POSITIVE_INFINITY, JSON.getDouble(back.get("inf")), 0);
    }

    // --- equals semantics ---

    @Test
    public void testEqualsComparesNumbersByValue() throws Exception {
        final JSONObject o = new JSONObject();
        o.put("a", 1);              // Integer
        o.put("b", 2.0);
        assertTrue(JSON.equals(o, "{\"a\":1,\"b\":2}"));
        assertTrue(JSON.equals(o, "{\"a\":1.0,\"b\":2.0}"));
        assertFalse(JSON.equals(o, "{\"a\":1,\"b\":2.5}"));
    }

    @Test
    public void testEqualsNaN() {
        final JSONObject a = new JSONObject();
        a.put("x", Double.NaN);
        final JSONObject b = new JSONObject();
        b.put("x", Double.NaN);
        final JSONObject c = new JSONObject();
        c.put("x", null);
        assertTrue(JSON.equals(a, b));
        assertFalse("NaN is not null", JSON.equals(a, c));
    }

    @Test
    public void testEqualsWithNonObjectString() throws Exception {
        assertFalse(JSON.equals(sampleJson, "[1]"));
    }

    // --- getter contracts ---

    @Test
    public void testGetDoubleDoesNotTruncateLongs() {
        assertEquals(5_000_000_000.0, JSON.getDouble(5_000_000_000L), 0);
        assertEquals(1e20, JSON.getDouble(new BigInteger("100000000000000000000")), 0);
        assertEquals(0.5, JSON.getDouble(new BigDecimal("0.5")), 0);
    }

    @Test(expected = ArithmeticException.class)
    public void testGetIntOverflowThrows() {
        JSON.getInt(3_000_000_000L);
    }

    @Test(expected = ArithmeticException.class)
    public void testGetIntDoubleOverflowThrows() {
        JSON.getInt(3e9);
    }

    @Test(expected = ArithmeticException.class)
    public void testGetLongBigIntegerOverflowThrows() {
        JSON.getLong(new BigInteger("9223372036854775808"));
    }

    @Test(expected = ArithmeticException.class)
    public void testGetLongNaNThrows() {
        JSON.getLong(Double.NaN);
    }

    @Test
    public void testGetIntOtherNumberTypes() {
        assertEquals(7, JSON.getInt(new BigDecimal("7.9")));
        assertEquals(7, JSON.getInt(BigInteger.valueOf(7)));
        assertEquals(-7, JSON.getInt(-7.9));
        assertEquals(42, JSON.getInt(" 42 "));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetIntNullThrows() {
        JSON.getInt(null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetLongNullThrows() {
        JSON.getLong(null);
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetIntWrongTypeThrows() {
        JSON.getInt(new JSONArray());
    }

    @Test
    public void testGetBooleanVariants() {
        assertTrue(JSON.getBoolean("TRUE"));
        assertFalse(JSON.getBoolean(" false "));
        assertTrue(JSON.getBoolean(1L));
        assertFalse(JSON.getBoolean(0L));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetBooleanRejectsOtherStrings() {
        JSON.getBoolean("yes");
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetBooleanRejectsNull() {
        JSON.getBoolean(null);
    }

    // --- round 2: json-simple compatible leniency ---

    @Test
    public void testLenientLikeJsonSimple() throws Exception {
        assertEquals(2, ((JSONArray) JSON.parse("[1,2,]")).size());
        assertEquals(1L, ((JSONObject) JSON.parse("{\"a\":1,}")).get("a"));
        assertEquals(7L, ((JSONObject) JSON.parse("{\"a\":007}")).get("a"));
        assertEquals("a\tb", ((JSONObject) JSON.parse("{\"s\":\"a\tb\"}")).get("s"));
        assertEquals(1L, ((JSONObject) JSON.parse("\uFEFF{\"a\":1}")).get("a"));
    }

    @Test
    public void testNonUtf8BytesAreReplacedNotFatal() throws Exception {
        final File file = tempFolder.newFile("latin1.json");
        Files.write(file.toPath(), "{\"place\":\"Z\u00fcrich\"}".getBytes(StandardCharsets.ISO_8859_1));
        assertEquals("Z\uFFFDrich", ((JSONObject) JSON.loadJSON(file)).get("place"));
    }

    @Test
    public void testLongStringBeyondJacksonDefaultLimit() throws Exception {
        final String big = "x".repeat(21_000_000);
        assertEquals(big.length(), ((String) ((JSONObject) JSON.parse("{\"s\":\"" + big + "\"}")).get("s")).length());
    }

    @Test
    public void testGetLongFromDecimalText() {
        assertEquals(1L, JSON.getLong("1.5"));
        assertEquals(1000L, JSON.getLong("1e3"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void testGetBooleanNaNThrows() {
        JSON.getBoolean(Double.NaN);
    }

    // --- round 3: limits, stack safety, encodings, getters, write fallback ---

    private static String nested(final int depth) {
        return "[".repeat(depth) + "]".repeat(depth);
    }

    @Test
    public void testNumberLengthLimit() throws Exception {
        final String digits1000 = "1".repeat(1000);
        assertEquals(new BigInteger(digits1000), JSON.parse("[" + digits1000 + "]") instanceof JSONArray
                ? ((JSONArray) JSON.parse("[" + digits1000 + "]")).get(0) : null);
        try {
            JSON.parse("[" + "1".repeat(1001) + "]");
            fail("a 1001-digit number must be refused (quadratic parse cost)");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("Number value length"));
        }
    }

    @Test
    public void testNestingLimitMatchesWriteLimit() throws Exception {
        final Object deep = JSON.parse(nested(JSONSupport.MAX_NESTING_DEPTH));
        JSON.prettyPrint(deep);                           // what can be read can be written
        JSON.write(deep, tempFolder.getRoot().toPath().resolve("deep.json"));
        try {
            JSON.parse(nested(JSONSupport.MAX_NESTING_DEPTH + 1));
            fail("nesting beyond the limit must be refused");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("nesting depth"));
        }
    }

    /** GPF worker threads may have small stacks: deep input must not throw StackOverflowError. */
    @Test
    public void testDeepNestingOnSmallStack() throws Throwable {
        final File file = tempFolder.newFile("deep-file.json");
        Files.write(file.toPath(), nested(JSONSupport.MAX_NESTING_DEPTH).getBytes(StandardCharsets.UTF_8));
        final Throwable[] failure = new Throwable[1];
        final Thread t = new Thread(null, () -> {
            try {
                final Object a = JSON.parse(nested(JSONSupport.MAX_NESTING_DEPTH));
                final Object b = JSON.loadJSON(file);
                final JSONObject oa = new JSONObject();
                oa.put("x", a);
                final JSONObject ob = new JSONObject();
                ob.put("x", b);
                assertTrue(JSON.equals(oa, ob));
                try {
                    JSON.prettyPrint(a);
                } catch (IOException e) {
                    // acceptable: reported as an I/O error, not a StackOverflowError
                }
            } catch (Throwable e) {
                failure[0] = e;
            }
        }, "small-stack", 256 * 1024);
        t.start();
        t.join();
        if (failure[0] != null) {
            throw failure[0];
        }
    }

    @Test
    public void testUtf16AndUtf32Files() throws Exception {
        final String json = "{\"place\":\"Zürich 中\"}";
        final String[][] variants = {{"UTF-16LE", ""}, {"UTF-16BE", ""}, {"UTF-16LE", "﻿"}, {"UTF-16BE", "﻿"},
                {"UTF-32LE", ""}, {"UTF-32BE", ""}, {"UTF-32BE", "﻿"}, {"UTF-8", "﻿"}};
        for (String[] v : variants) {
            final File f = tempFolder.newFile("enc-" + v[0] + (v[1].isEmpty() ? "" : "-bom") + ".json");
            Files.write(f.toPath(), (v[1] + json).getBytes(java.nio.charset.Charset.forName(v[0])));
            assertEquals(v[0] + v[1].length(), "Zürich 中", ((JSONObject) JSON.loadJSON(f)).get("place"));
        }
    }

    @Test
    public void testLenientFileParsing() throws Exception {
        final File f = tempFolder.newFile("lenient.json");
        Files.write(f.toPath(), "{\"a\":[1,2,],\"b\":007,}".getBytes(StandardCharsets.UTF_8));
        final JSONObject o = (JSONObject) JSON.loadJSON(f);
        assertEquals(2, ((JSONArray) o.get("a")).size());
        assertEquals(7L, o.get("b"));
    }

    @Test
    public void testParseErrorNamesTheFile() throws Exception {
        final File f = tempFolder.newFile("broken.json");
        Files.write(f.toPath(), "{\"a\":".getBytes(StandardCharsets.UTF_8));
        try {
            JSON.loadJSON(f);
            fail();
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("broken.json"));
        }
    }

    @Test(timeout = 5_000)
    public void testGetLongHugeExponentsAreCheap() {
        try {
            JSON.getLong("1e10000000");
            fail();
        } catch (ArithmeticException expected) {
            // ok, and fast
        }
        assertEquals(0L, JSON.getLong("1e-10000000"));
        assertEquals(-1L, JSON.getLong("-1.9"));
        assertEquals(0L, JSON.getLong(new BigDecimal("1e-999999999")));
    }

    @Test
    public void testGetDoubleAcceptsOnlyJsonStyleNumbers() {
        assertEquals(1.5, JSON.getDouble(" 1.5 "), 0);
        assertTrue(Double.isNaN(JSON.getDouble("NaN")));
        assertEquals(Double.NEGATIVE_INFINITY, JSON.getDouble("-Infinity"), 0);
        for (String s : new String[]{"1f", "1d", "0x1p3", "1_000", "", "abc"}) {
            try {
                JSON.getDouble(s);
                fail(s);
            } catch (NumberFormatException expected) {
                // ok
            }
        }
        for (String s : new String[]{"0x10", "1f", "NaN"}) {
            try {
                JSON.getLong(s);
                fail(s);
            } catch (NumberFormatException expected) {
                // ok
            }
        }
    }

    @Test
    public void testGetIntOverflowNamesTheValue() {
        try {
            JSON.getInt("1e10");
            fail();
        } catch (ArithmeticException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("1e10"));
        }
    }

    /** On Windows a target held open by another reader cannot be replaced: the in-place fallback writes it. */
    @Test
    public void testWriteOverFileHeldOpen() throws Exception {
        final File f = tempFolder.newFile("held.json");
        JSON.write(sampleJson, f);
        final JSONObject updated = new JSONObject();
        updated.put("v", 2L);
        try (java.io.FileInputStream held = new java.io.FileInputStream(f)) {
            JSON.write(updated, f);
        }
        assertEquals(2L, ((JSONObject) JSON.loadJSON(f)).get("v"));
        final String[] leftovers = tempFolder.getRoot().list((d, n) -> n.endsWith(".tmp"));
        assertEquals(0, leftovers == null ? 0 : leftovers.length);
    }

    @Test
    public void testCharsetDetection() {
        assertEquals(StandardCharsets.UTF_8, JSONSupport.detectCharset(new byte[0]));
        assertEquals(StandardCharsets.UTF_8, JSONSupport.detectCharset("{}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(StandardCharsets.UTF_8, JSONSupport.detectCharset("1".getBytes(StandardCharsets.UTF_8)));
        assertEquals(StandardCharsets.UTF_16LE, JSONSupport.detectCharset(new byte[]{'1', 0}));
    }
}
