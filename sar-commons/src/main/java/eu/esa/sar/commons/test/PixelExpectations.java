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
package eu.esa.sar.commons.test;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reference pixel values for a product, decoded independently of the SNAP reader
 * (tifffile / h5py, see {@code tools/golden-pixels}).
 * <p>
 * JSON layout:
 * <pre>
 * {
 *   "description": "...",
 *   "source": "how the values were produced",
 *   "tolerance": 1e-6,            // absolute, optional (default 1e-6)
 *   "relativeTolerance": 0,       // optional
 *   "bands": { "i_HH": [[x, y, value], ...], ... }   // value may be "NaN"
 * }
 * </pre>
 */
public class PixelExpectations {

    public static final class Pixel {
        public final int x;
        public final int y;
        public final double value;

        public Pixel(final int x, final int y, final double value) {
            this.x = x;
            this.y = y;
            this.value = value;
        }
    }

    private final String description;
    private final double tolerance;
    private final double relativeTolerance;
    private final Map<String, List<Pixel>> bands;

    public PixelExpectations(final String description, final double tolerance, final double relativeTolerance,
                             final Map<String, List<Pixel>> bands) {
        this.description = description;
        this.tolerance = tolerance;
        this.relativeTolerance = relativeTolerance;
        this.bands = bands;
    }

    public static PixelExpectations fromResource(final Class<?> anchor, final String resource) throws IOException {
        try (InputStream in = anchor.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("Resource not found: " + resource + " relative to " + anchor.getName());
            }
            return parse(new InputStreamReader(in, StandardCharsets.UTF_8), resource);
        }
    }

    public static PixelExpectations fromFile(final Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parse(reader, file.toString());
        }
    }

    private static PixelExpectations parse(final Reader reader, final String name) throws IOException {
        final JSONObject root;
        try {
            root = (JSONObject) new JSONParser().parse(reader);
        } catch (Exception e) {
            throw new IOException("Cannot parse pixel expectations " + name + ": " + e.getMessage(), e);
        }
        final String description = root.containsKey("description") ? String.valueOf(root.get("description")) : name;
        final double tolerance = root.containsKey("tolerance") ? toDouble(root.get("tolerance")) : 1e-6;
        final double relTolerance = root.containsKey("relativeTolerance") ? toDouble(root.get("relativeTolerance")) : 0.0;

        final JSONObject bandsJson = (JSONObject) root.get("bands");
        if (bandsJson == null || bandsJson.isEmpty()) {
            throw new IOException("Pixel expectations " + name + " has no bands");
        }
        final Map<String, List<Pixel>> bands = new LinkedHashMap<>();
        for (Object key : bandsJson.keySet()) {
            final List<Pixel> pixels = new ArrayList<>();
            for (Object entry : (JSONArray) bandsJson.get(key)) {
                final JSONArray triple = (JSONArray) entry;
                pixels.add(new Pixel(((Number) triple.get(0)).intValue(), ((Number) triple.get(1)).intValue(),
                        toDouble(triple.get(2))));
            }
            bands.put(String.valueOf(key), pixels);
        }
        return new PixelExpectations(description, tolerance, relTolerance, bands);
    }

    private static double toDouble(final Object o) {
        if (o instanceof Number) {
            return ((Number) o).doubleValue();
        }
        return Double.parseDouble(String.valueOf(o));
    }

    public Map<String, List<Pixel>> getBands() {
        return bands;
    }

    /**
     * Reads every expected pixel from the product and throws an {@link AssertionError} listing the
     * mismatches (up to 20).
     */
    public void assertMatches(final Product product) throws IOException {
        final List<String> failures = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        int checked = 0;
        final double[] value = new double[1];
        for (Map.Entry<String, List<Pixel>> entry : bands.entrySet()) {
            final Band band = product.getBand(entry.getKey());
            if (band == null) {
                missing.add(entry.getKey());
                continue;
            }
            for (Pixel p : entry.getValue()) {
                band.readPixels(p.x, p.y, 1, 1, value, ProgressMonitor.NULL);
                checked++;
                if (!matches(p.value, value[0])) {
                    failures.add(entry.getKey() + "(" + p.x + "," + p.y + ") expected " + p.value + " but was " + value[0]);
                }
            }
        }
        if (!failures.isEmpty() || !missing.isEmpty()) {
            final StringBuilder msg = new StringBuilder();
            if (!missing.isEmpty()) {
                msg.append("bands missing from the product: ").append(missing)
                        .append(" (product has ").append(java.util.Arrays.toString(product.getBandNames())).append("); ");
            }
            msg.append(failures.size()).append(" of ").append(checked).append(" reference pixels differ (")
                    .append(description).append(")").append(failures.isEmpty() ? "" : ":");
            for (int i = 0; i < Math.min(20, failures.size()); i++) {
                msg.append("\n  ").append(failures.get(i));
            }
            throw new AssertionError(msg.toString());
        }
    }

    private boolean matches(final double expected, final double actual) {
        if (Double.isNaN(expected) || Double.isNaN(actual)) {
            return Double.isNaN(expected) && Double.isNaN(actual);
        }
        final double diff = Math.abs(expected - actual);
        return diff <= tolerance || diff <= relativeTolerance * Math.abs(expected);
    }
}
