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
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import com.networknt.schema.resource.AllowSchemaLoader;
import org.esa.snap.core.util.SystemUtils;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Validates JSON documents against JSON schemas stored as classpath resources.
 * <p>
 * Schemas without a {@code $schema} keyword are interpreted as draft-07; a declared {@code $schema}
 * selects its dialect. A schema is first checked against its dialect's meta-schema (bundled with
 * the validator library, loaded from the classpath), so a typo such as {@code "type": "strng"}
 * fails when the schema is loaded instead of rejecting every document later.
 * <p>
 * Schemas are compiled without a base IRI, so relative {@code $ref}s to sibling files cannot be
 * used; use {@code classpath:} IRIs. {@code $ref}s may only point to classpath resources: remote
 * ({@code http:}, {@code file:} ...) references are refused, so a schema can never trigger network
 * or local-file access.
 * <p>
 * Compiled schemas are immutable and thread-safe and are cached by resource name, so repeated
 * validation does not re-parse them; resource names must therefore be unique across modules. A
 * schema that fails to load is not cached: the next call tries again.
 */
public class SchemaValidator {

    private static final JsonSchemaFactory schemaFactory = JsonSchemaFactory
            .builder(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7))
            .schemaLoaders(loaders -> loaders.add(new AllowSchemaLoader(iri -> {
                final String s = iri.toString().toLowerCase(Locale.ROOT);
                return s.startsWith("classpath:") || s.startsWith("resource:");
            })))
            .build();

    private static final Map<String, JsonSchema> schemaCache = new ConcurrentHashMap<>();
    private static final Map<String, JsonSchema> metaSchemaCache = new ConcurrentHashMap<>();
    private static final String DEFAULT_DIALECT = "http://json-schema.org/draft-07/schema";

    /** Thrown by {@link #validate} when a document violates its schema. */
    public static class ValidationException extends Exception {
        private final Set<ValidationMessage> errors;

        ValidationException(final String schemaPath, final Set<ValidationMessage> errors) {
            super(errors.size() + " schema validation error(s) against " + schemaPath + ":\n" + format(errors));
            this.errors = Collections.unmodifiableSet(errors);
        }

        public Set<ValidationMessage> getErrors() {
            return errors;
        }
    }

    public SchemaValidator() {
    }

    /**
     * Validate {@code json} (any json-simple value) against the classpath schema {@code schemaPath}.
     *
     * @throws ValidationException      if the document is invalid
     * @throws IllegalArgumentException if the schema resource does not exist
     */
    public void validate(final String schemaPath, final Object json) throws Exception {
        validate(schemaPath, json, false);
    }

    /**
     * @param silent if true, violations are logged (warning) and returned instead of thrown
     * @return the violations; empty if the document is valid
     * @throws ValidationException      if the document is invalid and {@code silent} is false
     * @throws IllegalArgumentException if the schema resource does not exist
     */
    public Set<ValidationMessage> validate(final String schemaPath, final Object json, final boolean silent)
            throws Exception {
        final JsonSchema schema = getJsonSchemaFromClasspath(schemaPath);
        final JsonNode node = JSONSupport.MAPPER.valueToTree(json);
        final Set<ValidationMessage> errors = schema.validate(node);
        if (errors.isEmpty()) {
            return errors;
        }
        if (!silent) {
            throw new ValidationException(schemaPath, errors);
        }
        SystemUtils.LOG.warning(errors.size() + " schema validation error(s) against " + schemaPath + ":\n" + format(errors));
        return errors;
    }

    private static String format(final Set<ValidationMessage> errors) {
        final StringBuilder sb = new StringBuilder();
        for (ValidationMessage msg : errors) {
            sb.append("  ").append(msg).append('\n');
        }
        return sb.toString();
    }

    protected JsonNode getJsonNodeFromClasspath(final String name) throws IOException {
        try (InputStream is = openResource(name)) {
            return JSONSupport.MAPPER.readTree(is);
        }
    }

    protected JsonNode getJsonNodeFromStringContent(final String content) throws IOException {
        return JSONSupport.MAPPER.readTree(content);
    }

    /**
     * Compiled schema for the classpath resource {@code name}, cached.
     *
     * @throws IllegalArgumentException if the resource does not exist or is not a valid schema
     */
    protected JsonSchema getJsonSchemaFromClasspath(final String name) {
        final JsonSchema cached = schemaCache.get(name);
        if (cached != null) {
            return cached;
        }
        // compiled outside the map: loading may be slow and must not block lookups of other names;
        // two threads racing on the same name compile twice and keep the first result
        final JsonNode node;
        try (InputStream in = openResource(name)) {     // IllegalArgumentException if missing
            node = JSONSupport.MAPPER.readTree(in);
        } catch (IOException e) {
            throw new IllegalArgumentException("Cannot read JSON schema " + name + ": " + e.getMessage(), e);
        }
        final JsonSchema schema = compile(node, name);
        final JsonSchema previous = schemaCache.putIfAbsent(name, schema);
        return previous != null ? previous : schema;
    }

    /** @throws IllegalArgumentException if the schema or one of its $refs is invalid or not allowed */
    protected JsonSchema getJsonSchemaFromStringContent(final String schemaContent) {
        final JsonNode node;
        try {
            node = JSONSupport.MAPPER.readTree(schemaContent);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid JSON schema: " + e.getMessage(), e);
        }
        return compile(node, "schema");
    }

    /** @throws IllegalArgumentException if the schema or one of its $refs is invalid or not allowed */
    protected JsonSchema getJsonSchemaFromJsonNode(final JsonNode jsonNode) {
        return compile(jsonNode, "schema");
    }

    /**
     * Check {@code node} against its meta-schema, compile it and resolve all $refs now: a refused
     * or broken reference fails here, typed and once, instead of lazily inside the first
     * validate() (and racing between threads).
     */
    private static JsonSchema compile(final JsonNode node, final String what) {
        if (node == null || !(node.isObject() || node.isBoolean())) {
            throw new IllegalArgumentException("Invalid JSON schema " + what + ": not a JSON object");
        }
        final JsonSchema meta = metaSchema(node);
        if (meta != null) {
            final Set<ValidationMessage> problems = meta.validate(node);
            if (!problems.isEmpty()) {
                throw new IllegalArgumentException("Invalid JSON schema " + what + ":\n" + format(problems));
            }
        }
        try {
            final JsonSchema schema = schemaFactory.getSchema(node);
            schema.initializeValidators();
            return schema;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid JSON schema " + what + ": " + e.getMessage(), e);
        }
    }

    /** The meta-schema of the schema's dialect, or null if it is not one bundled with the library. */
    private static JsonSchema metaSchema(final JsonNode schema) {
        final JsonNode declared = schema.isObject() ? schema.get("$schema") : null;
        String dialect = declared != null && declared.isTextual() ? declared.asText() : DEFAULT_DIALECT;
        if (dialect.endsWith("#")) {
            dialect = dialect.substring(0, dialect.length() - 1);
        }
        final JsonSchema cached = metaSchemaCache.get(dialect);
        if (cached != null) {
            return cached;
        }
        try {
            final JsonSchema meta = schemaFactory.getSchema(SchemaLocation.of(dialect));
            meta.initializeValidators();
            metaSchemaCache.putIfAbsent(dialect, meta);
            return meta;
        } catch (RuntimeException e) {
            // unknown or custom dialect: no meta-schema check; compiling the schema still validates it
            SystemUtils.LOG.fine("No meta-schema for dialect " + dialect + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Look the resource up through the thread context class loader first (in SNAP's module system
     * it sees every enabled module, i.e. also schemas shipped by the calling reader module), then
     * through this module's own class loader.
     */
    private static InputStream openResource(final String name) {
        InputStream is = null;
        final ClassLoader context = Thread.currentThread().getContextClassLoader();
        if (context != null) {
            is = context.getResourceAsStream(name);
        }
        if (is == null) {
            is = SchemaValidator.class.getClassLoader().getResourceAsStream(name);
        }
        if (is == null) {
            throw new IllegalArgumentException("JSON schema resource not found on the classpath: " + name);
        }
        return is;
    }
}
