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

import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.dataio.ProductReaderPlugIn;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks which registered reader plug-in {@code ProductIO} would choose for an input (review X4).
 * <p>
 * {@code ProductIO.getProductReaderForInput} takes the first INTENDED plug-in in service-registry
 * order, otherwise the last SUITABLE one, so two plug-ins claiming the same input give an
 * installation-dependent result. Plug-ins are identified by class name so tests do not need
 * compile-time access to every reader module.
 */
public final class PluginSelection {

    private PluginSelection() {
    }

    /** Qualification of every registered plug-in that does not answer UNABLE, in registry order. */
    public static Map<String, DecodeQualification> qualifications(final Object input) {
        final Map<String, DecodeQualification> result = new LinkedHashMap<>();
        final Iterator<ProductReaderPlugIn> it = ProductIOPlugInManager.getInstance().getAllReaderPlugIns();
        while (it.hasNext()) {
            final ProductReaderPlugIn plugIn = it.next();
            DecodeQualification q;
            try {
                q = plugIn.getDecodeQualification(input);
            } catch (Exception e) {
                q = DecodeQualification.UNABLE;
            }
            if (q != DecodeQualification.UNABLE) {
                result.put(plugIn.getClass().getName(), q);
            }
        }
        return result;
    }

    /** The plug-in class name ProductIO would select, or null. */
    public static String selected(final Object input) {
        String selected = null;
        for (Map.Entry<String, DecodeQualification> e : qualifications(input).entrySet()) {
            if (e.getValue() == DecodeQualification.INTENDED) {
                return e.getKey();
            }
            selected = e.getKey();
        }
        return selected;
    }

    /**
     * Requires exactly one INTENDED plug-in, of the expected class (simple or fully qualified name).
     */
    public static void assertSelected(final Object input, final String expectedPlugIn) {
        final Map<String, DecodeQualification> q = qualifications(input);
        final List<String> intended = intended(q);
        if (intended.size() != 1 || !matches(intended.get(0), expectedPlugIn)) {
            throw new AssertionError("Expected exactly one INTENDED reader (" + expectedPlugIn + ") for " + input
                    + " but qualifications were " + q);
        }
    }

    /** Requires that no plug-in answers INTENDED or SUITABLE. */
    public static void assertUnclaimed(final Object input) {
        final Map<String, DecodeQualification> q = qualifications(input);
        if (!q.isEmpty()) {
            throw new AssertionError("Expected no reader to claim " + input + " but qualifications were " + q);
        }
    }

    /** Requires that the given plug-in does not claim the input (UNABLE). */
    public static void assertNotClaimedBy(final Object input, final String plugIn) {
        for (Map.Entry<String, DecodeQualification> e : qualifications(input).entrySet()) {
            if (matches(e.getKey(), plugIn)) {
                throw new AssertionError(plugIn + " claims " + input + " as " + e.getValue());
            }
        }
    }

    private static List<String> intended(final Map<String, DecodeQualification> q) {
        final List<String> list = new ArrayList<>();
        for (Map.Entry<String, DecodeQualification> e : q.entrySet()) {
            if (e.getValue() == DecodeQualification.INTENDED) {
                list.add(e.getKey());
            }
        }
        return list;
    }

    private static boolean matches(final String className, final String expected) {
        return className.equals(expected) || className.endsWith("." + expected);
    }
}
