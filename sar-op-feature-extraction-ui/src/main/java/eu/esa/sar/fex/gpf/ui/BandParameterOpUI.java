/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.ui;

import com.bc.ceres.binding.Property;
import com.bc.ceres.binding.PropertyDescriptor;
import com.bc.ceres.binding.ValidationException;
import com.bc.ceres.binding.ValueSet;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.graphbuilder.gpf.ui.DefaultUI;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The generated parameter dialog, with the bands of the source product offered for every parameter that names bands
 * ({@code ...BandName} or {@code ...BandNames}). Tie-point grids are offered for the incidence angle.
 */
public class BandParameterOpUI extends DefaultUI {

    private static final String SINGLE = "BandName";
    private static final String MULTIPLE = "BandNames";

    private static final Map<String, List<String>> REQUIRED = Map.of(
            "Burned-Area-Mapping", List.of("preCrossPolBandNames", "postCrossPolBandNames"),
            "Wet-Snow-Mapping", List.of("referenceBandNames"),
            "SAR-Bathymetry", List.of("coastalMaskBandName", "deepWaterRegionBandName"));

    @Override
    public void initParameters() {
        super.initParameters();
        if (propertySet == null) {
            return;
        }
        for (Property property : propertySet.getProperties()) {
            if (!isBandParameter(property)) {
                continue;
            }
            final PropertyDescriptor descriptor = property.getDescriptor();
            final Object requested = paramMap.get(descriptor.getName());

            // the names in use stay selectable, also if this product does not have them: validation reports those
            final Set<String> names = new LinkedHashSet<>();
            if (!descriptor.getType().isArray()) {
                names.add("");
            }
            final ValueSet current = descriptor.getValueSet();
            if (hasUsableSourceProducts()) {
                names.addAll(getAvailableNames(descriptor.getName()));
            } else if (current != null) {
                // the Graph Builder removes the products while the graph has an error; the bands come back later
                names.addAll(toList(current.getItems()));
            }
            names.addAll(toList(requested));
            if (current != null && Arrays.asList(current.getItems()).equals(new ArrayList<>(names))) {
                continue;
            }

            // the bound component reduces the value to what it can show while the value set changes
            descriptor.setValueSet(new ValueSet(names.toArray(new String[0])));
            if (requested != null) {
                paramMap.put(descriptor.getName(), requested);
            }
        }
        showParameters();
    }

    /** "Load parameters" changes the map only; the components learn about it from a property change. */
    private void showParameters() {
        for (Property property : propertySet.getProperties()) {
            final String name = property.getDescriptor().getName();
            final Object value = paramMap.get(name);
            final boolean inMap = paramMap.containsKey(name);
            if (value == null && property.getDescriptor().getType().isPrimitive()) {
                continue; // cannot be empty
            }
            // without a different old value there is no property change
            paramMap.put(name, value == null ? new Object() : null);
            try {
                property.setValue(value);
            } catch (ValidationException | RuntimeException e) {
                SystemUtils.LOG.fine(name + ": " + e.getMessage()); // reported when the parameters are validated
            } finally {
                if (inMap) {
                    paramMap.put(name, value);
                } else {
                    paramMap.remove(name); // not the same as an empty value, which replaces the default
                }
            }
        }
    }

    @Override
    public UIValidation validateParameters() {
        if (propertySet != null && hasUsableSourceProducts()) {
            for (Property property : propertySet.getProperties()) {
                if (!isBandParameter(property)) {
                    continue;
                }
                final PropertyDescriptor descriptor = property.getDescriptor();
                final List<String> missing = toList(paramMap.get(descriptor.getName()));
                missing.removeAll(getAvailableNames(descriptor.getName()));
                if (!missing.isEmpty()) {
                    return new UIValidation(UIValidation.State.ERROR, descriptor.getDisplayName()
                            + ": the source product has no band " + String.join(", ", missing));
                }
                if (isRequired(descriptor.getName()) && toList(paramMap.get(descriptor.getName())).isEmpty()) {
                    return new UIValidation(UIValidation.State.ERROR, descriptor.getDisplayName()
                            + " is required");
                }
            }
        }
        return super.validateParameters();
    }

    private boolean isRequired(final String parameterName) {
        return REQUIRED.getOrDefault(operatorName, List.of()).contains(parameterName);
    }

    private static boolean isBandParameter(final Property property) {
        final String name = property.getDescriptor().getName();
        final Class<?> type = property.getDescriptor().getType();
        return (type == String.class && name.endsWith(SINGLE)) || (type == String[].class && name.endsWith(MULTIPLE));
    }

    private List<String> getAvailableNames(final String parameterName) {
        final List<String> names = new ArrayList<>();
        if (hasUsableSourceProducts()) {
            for (Product product : sourceProducts) {
                names.addAll(Arrays.asList(product.getBandNames()));
                if (parameterName.startsWith("incidenceAngle")) {
                    names.addAll(Arrays.asList(product.getTiePointGridNames()));
                }
            }
        }
        return names;
    }

    private static List<String> toList(final Object value) {
        final List<String> names = new ArrayList<>();
        for (Object name : value instanceof Object[] ? (Object[]) value : new Object[]{value}) {
            if (name != null && !name.toString().isEmpty()) {
                names.add(name.toString());
            }
        }
        return names;
    }
}
