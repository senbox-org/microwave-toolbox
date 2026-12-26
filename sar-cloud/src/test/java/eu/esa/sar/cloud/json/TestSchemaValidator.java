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

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.ValidationMessage;
import com.sun.net.httpserver.HttpServer;
import org.json.simple.JSONObject;
import org.junit.Before;
import org.junit.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class TestSchemaValidator {

    private SchemaValidator validator;

    private static final String VALID_SCHEMA = "{\n" +
            "  \"$schema\": \"http://json-schema.org/draft-07/schema#\",\n" +
            "  \"type\": \"object\",\n" +
            "  \"properties\": {\n" +
            "    \"name\": { \"type\": \"string\" },\n" +
            "    \"age\": { \"type\": \"integer\", \"minimum\": 0 }\n" +
            "  },\n" +
            "  \"required\": [\"name\", \"age\"]\n" +
            "}";

    @Before
    public void setUp() {
        validator = new SchemaValidator();
    }

    // --- validate with classpath schema ---

    @Test
    public void testValidateValidJson() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", 30);

        // Should not throw
        validator.validate("test-schema.json", json);
    }

    @Test
    public void testValidateInvalidJsonMissingRequired() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        assertInvalid(json, "age");
    }

    @Test
    public void testValidateInvalidJsonWrongType() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", "not_a_number");
        assertInvalid(json, "integer");
    }

    @Test
    public void testValidateSilentModeReturnsErrors() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        // missing required "age" — silent mode reports instead of throwing
        Set<ValidationMessage> errors = validator.validate("test-schema.json", json, true);
        assertEquals(1, errors.size());
        assertTrue(errors.iterator().next().getMessage().contains("age"));
    }

    @Test
    public void testValidReturnsNoErrors() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", 30L);
        assertTrue(validator.validate("test-schema.json", json, false).isEmpty());
    }

    private void assertInvalid(JSONObject json, String expectedInMessage) throws Exception {
        try {
            validator.validate("test-schema.json", json);
            fail("expected ValidationException");
        } catch (SchemaValidator.ValidationException e) {
            assertFalse(e.getErrors().isEmpty());
            assertTrue(e.getMessage(), e.getMessage().contains(expectedInMessage));
            assertTrue(e.getMessage(), e.getMessage().contains("test-schema.json"));
        }
    }

    @Test
    public void testMissingSchemaNamesTheResource() throws Exception {
        try {
            validator.validate("does/not/exist.json", new JSONObject());
            fail("expected IllegalArgumentException");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("does/not/exist.json"));
        }
    }

    @Test
    public void testSchemaIsCompiledOnce() {
        assertSame(validator.getJsonSchemaFromClasspath("test-schema.json"),
                new SchemaValidator().getJsonSchemaFromClasspath("test-schema.json"));
    }

    @Test
    public void testLargeIntegerIsAnInteger() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", 5_000_000_000L);
        assertTrue(validator.validate("test-schema.json", json, true).isEmpty());
    }

    @Test
    public void testRemoteRefIsNeverFetched() throws Exception {
        final AtomicInteger hits = new AtomicInteger();
        final HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", ex -> {
            hits.incrementAndGet();
            final byte[] body = "{\"type\":\"string\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            final String schema = "{\"$schema\":\"http://json-schema.org/draft-07/schema#\",\"type\":\"object\","
                    + "\"properties\":{\"a\":{\"$ref\":\"http://127.0.0.1:" + server.getAddress().getPort() + "/evil.json\"},"
                    + "\"b\":{\"$ref\":\"file:///etc/passwd\"}}}";
            try {
                final JsonSchema compiled = validator.getJsonSchemaFromStringContent(schema);
                compiled.validate(validator.getJsonNodeFromStringContent("{\"a\":\"x\",\"b\":\"y\"}"));
                fail("remote $ref must be refused");
            } catch (RuntimeException expected) {
                // refused by the loader
            }
            assertEquals("no request may reach the remote schema host", 0, hits.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void testValidateWithOptionalField() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", 30);
        json.put("email", "john@example.com");

        validator.validate("test-schema.json", json);
    }

    // --- getJsonNodeFromStringContent ---

    @Test
    public void testGetJsonNodeFromStringContent() throws Exception {
        String content = "{\"key\":\"value\",\"num\":42}";
        JsonNode node = validator.getJsonNodeFromStringContent(content);

        assertNotNull(node);
        assertEquals("value", node.get("key").asText());
        assertEquals(42, node.get("num").asInt());
    }

    @Test
    public void testGetJsonNodeFromStringContentEmptyObject() throws Exception {
        JsonNode node = validator.getJsonNodeFromStringContent("{}");
        assertNotNull(node);
        assertTrue(node.isObject());
        assertEquals(0, node.size());
    }

    @Test(expected = java.io.IOException.class)
    public void testGetJsonNodeFromStringContentInvalid() throws Exception {
        validator.getJsonNodeFromStringContent("not valid json");
    }

    // --- getJsonNodeFromClasspath ---

    @Test
    public void testGetJsonNodeFromClasspath() throws Exception {
        JsonNode node = validator.getJsonNodeFromClasspath("test-schema.json");
        assertNotNull(node);
        assertTrue(node.has("$schema"));
        assertTrue(node.has("properties"));
        assertTrue(node.has("required"));
    }

    // --- getJsonSchemaFromStringContent ---

    @Test
    public void testGetJsonSchemaFromStringContent() {
        JsonSchema schema = validator.getJsonSchemaFromStringContent(VALID_SCHEMA);
        assertNotNull(schema);
    }

    // --- getJsonSchemaFromClasspath ---

    @Test
    public void testGetJsonSchemaFromClasspath() {
        JsonSchema schema = validator.getJsonSchemaFromClasspath("test-schema.json");
        assertNotNull(schema);
    }

    // --- getJsonSchemaFromJsonNode ---

    @Test
    public void testGetJsonSchemaFromJsonNode() throws Exception {
        JsonNode node = validator.getJsonNodeFromStringContent(VALID_SCHEMA);
        JsonSchema schema = validator.getJsonSchemaFromJsonNode(node);
        assertNotNull(schema);
    }

    // --- validate with negative age (violates minimum constraint) ---

    @Test
    public void testValidateNegativeAge() throws Exception {
        JSONObject json = new JSONObject();
        json.put("name", "John");
        json.put("age", -1);
        assertInvalid(json, "minimum");
    }

    // --- validate empty object ---

    @Test
    public void testValidateEmptyObject() throws Exception {
        JSONObject json = new JSONObject();

        assertInvalid(json, "name");
    }

    // --- round 2 ---

    @Test
    public void testFileRefIsRefusedTyped() {
        try {
            validator.getJsonSchemaFromStringContent("{\"type\":\"object\",\"properties\":{\"b\":{\"$ref\":\"file:///etc/passwd\"}}}");
            fail("file: $ref must be refused");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("not allowed"));
        }
    }

    @Test
    public void testClasspathRefAndNewerDialectsWork() throws Exception {
        final JsonSchema s = validator.getJsonSchemaFromStringContent("{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\","
                + "\"type\":\"object\",\"properties\":{\"p\":{\"$ref\":\"classpath:test-schema.json\"}}}");
        assertTrue(s.validate(validator.getJsonNodeFromStringContent("{\"p\":{\"name\":\"n\",\"age\":1}}")).isEmpty());
        assertFalse(s.validate(validator.getJsonNodeFromStringContent("{\"p\":{\"name\":\"n\"}}")).isEmpty());
    }

    @Test
    public void testMissingSchemaMessageIsDirect() {
        try {
            validator.getJsonSchemaFromClasspath("nope.json");
            fail();
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("JSON schema resource not found"));
        }
    }

    // --- round 3 ---

    @Test
    public void testSchemaIsCheckedAgainstItsMetaSchema() {
        for (String schema : new String[]{"{\"type\":\"bogus\"}",
                "{\"$schema\":\"https://json-schema.org/draft/2020-12/schema\",\"type\":\"strng\"}",
                "{\"properties\":{\"a\":{\"minimum\":\"zero\"}}}"}) {
            try {
                validator.getJsonSchemaFromStringContent(schema);
                fail("invalid schema accepted: " + schema);
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage(), e.getMessage().startsWith("Invalid JSON schema"));
            }
        }
    }

    @Test
    public void testBrokenClasspathSchemaFailsEveryTimeAndIsNotCached() {
        for (int i = 0; i < 2; i++) {
            try {
                validator.getJsonSchemaFromClasspath("broken-schema.json");
                fail("broken schema must fail on every call");
            } catch (IllegalArgumentException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("broken-schema.json"));
            }
        }
    }

    @Test
    public void testValidationErrorsAreImmutable() throws Exception {
        final JSONObject doc = new JSONObject();
        doc.put("name", "n");
        try {
            validator.validate("test-schema.json", doc);
            fail();
        } catch (SchemaValidator.ValidationException e) {
            assertFalse(e.getErrors().isEmpty());
            try {
                e.getErrors().clear();
                fail("errors must be unmodifiable");
            } catch (UnsupportedOperationException expected) {
                // ok
            }
        }
    }

    @Test
    public void testConcurrentLoadsYieldOneCachedSchema() throws Exception {
        final java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            final java.util.List<java.util.concurrent.Future<JsonSchema>> f = new java.util.ArrayList<>();
            for (int i = 0; i < 16; i++) {
                f.add(pool.submit(() -> validator.getJsonSchemaFromClasspath("test-schema.json")));
            }
            final JsonSchema first = f.get(0).get();
            for (java.util.concurrent.Future<JsonSchema> x : f) {
                assertSame(first, x.get());
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
