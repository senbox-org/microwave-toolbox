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

import com.bc.ceres.core.runtime.internal.IOHelper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.esa.snap.core.util.ProductUtils;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public interface JSON {

    static Object loadJSON(final Path file) throws Exception {
        final JSONParser parser = new JSONParser();
        try (final InputStream is = ProductUtils.getProductInputStream(file);
             final Reader fileReader = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            return parser.parse(fileReader);
        }
    }

    static Object parse(final String str) throws Exception {
        final JSONParser parser = new JSONParser();
        return parser.parse(str);
    }

    static String prettyPrint(final Object json) throws IOException {
        final ObjectMapper mapper = new ObjectMapper();
        return mapper.writerWithDefaultPrettyPrinter().writeValueAsString(json);
    }

    static void write(final Object json, final Path file) throws IOException {
        final Path parent = file.getParent();
        if (parent != null) {
            IOHelper.createDirectories(parent);
        }
        try (final Writer fileWriter = Files.newBufferedWriter(file)) {
            fileWriter.write(prettyPrint(json));
        }
    }

    static boolean equals(final JSONObject obj1, final String jsonStr) throws Exception {
        final JSONParser parser = new JSONParser();
        final JSONObject obj2 = (JSONObject) parser.parse(jsonStr);
        return equals(obj1, obj2);
    }

    static boolean equals(final JSONObject obj1, final JSONObject obj2) throws Exception {
        final ObjectMapper mapper = new ObjectMapper();

        JsonNode tree1 = mapper.readTree(obj1.toString());
        JsonNode tree2 = mapper.readTree(obj2.toString());

        return tree1.equals(tree2);
    }

    static boolean getBoolean(final Object o) {
        if (o instanceof Boolean) {
            return (Boolean) o;
        }
        return Boolean.parseBoolean((String) o);
    }

    static int getInt(final Object o) {
        if (o instanceof Long) {
            return (int) (long) o;
        } else if (o instanceof Integer) {
            return (Integer) o;
        } else if (o instanceof Double) {
            return ((Double) o).intValue();
        } else if (o instanceof Float) {
            return ((Float) o).intValue();
        }
        return Integer.parseInt((String) o);
    }

    static long getLong(final Object o) {
        if (o instanceof Long) {
            return (Long) o;
        } else if (o instanceof Integer) {
            return (Integer) o;
        } else if (o instanceof Double) {
            return ((Double) o).longValue();
        } else if (o instanceof Float) {
            return ((Float) o).longValue();
        }
        return Long.parseLong((String) o);
    }

    static double getDouble(final Object o) {
        if (o instanceof Double) {
            return (Double) o;
        } else if (o instanceof Float) {
            return (Float) o;
        } else if (o instanceof Long || o instanceof Integer) {
            return getInt(o);
        }
        if (o == null) {
            return Double.NEGATIVE_INFINITY;
        }
        return Double.parseDouble((String) o);
    }
}
