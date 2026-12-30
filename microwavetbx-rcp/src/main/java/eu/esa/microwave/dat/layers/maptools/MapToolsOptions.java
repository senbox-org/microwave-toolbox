/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.microwave.dat.layers.maptools;

import com.bc.ceres.binding.Property;
import com.bc.ceres.binding.PropertySet;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;

import javax.swing.*;
import java.awt.*;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * map tools options. Plain booleans, kept in the layer configuration under {@link #KEYS}: the check boxes were
 * the options, so a session held Swing components and the choices were not saved with it.
 */
public class MapToolsOptions {

    public static final String NORTH_ARROW = "showNorthArrow";
    public static final String LOOK_DIRECTION = "showLookDirection";
    public static final String INFO = "showInfo";
    public static final String SCALE = "showScale";
    public static final String LOGO = "showLogo";
    static final String[] KEYS = {NORTH_ARROW, LOOK_DIRECTION, INFO, SCALE, LOGO};

    private final Map<String, Boolean> values = new LinkedHashMap<>();
    private MapToolsLayer layer = null;

    public MapToolsOptions() {
        values.put(NORTH_ARROW, true);
        values.put(LOOK_DIRECTION, false);
        values.put(INFO, false);
        values.put(SCALE, true);
        values.put(LOGO, true);
    }

    /** The options of a layer configuration; a missing value keeps its default. */
    static MapToolsOptions from(final PropertySet configuration) {
        final MapToolsOptions options = new MapToolsOptions();
        for (String key : KEYS) {
            final Property p = configuration.getProperty(key);
            if (p != null && p.getValue() instanceof Boolean) {
                options.values.put(key, (Boolean) p.getValue());
            }
        }
        return options;
    }

    /**
     * Writes the options into a layer configuration, adding the properties it lacks: the layer a new view makes
     * has the raster only, and its options were not saved with the session.
     */
    void writeTo(final PropertySet configuration) {
        for (String key : KEYS) {
            if (configuration.getProperty(key) == null) {
                configuration.addProperty(Property.create(key, Boolean.class, values.get(key), false));
            } else {
                configuration.setValue(key, values.get(key));
            }
        }
    }

    public void setLayer(MapToolsLayer layer) {
        this.layer = layer;
    }

    public boolean get(final String key) {
        return Boolean.TRUE.equals(values.get(key));
    }

    public void set(final String key, final boolean value) {
        if (!values.containsKey(key)) {
            throw new IllegalArgumentException("No map tools option " + key);
        }
        if (values.put(key, value) != value && layer != null) {
            layer.optionsChanged();
        }
    }

    public boolean showNorthArrow() {
        return get(NORTH_ARROW);
    }

    public boolean showLookDirection() {
        return get(LOOK_DIRECTION);
    }

    public boolean showInfo() {
        return get(INFO);
    }

    public boolean showScale() {
        return get(SCALE);
    }

    public boolean showLogo() {
        return get(LOGO);
    }

    /** Check boxes for the options; each panel shows the current values (the editor and the wizard share none). */
    public JPanel createPanel() {
        final JPanel panel = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();
        addCheckBox(panel, gbc, "Show North Arrow", NORTH_ARROW);
        addCheckBox(panel, gbc, "Show Look Direction", LOOK_DIRECTION);
        addCheckBox(panel, gbc, "Show Product Info", INFO);
        addCheckBox(panel, gbc, "Show Scale", SCALE);
        addCheckBox(panel, gbc, "Show Logo", LOGO);
        return panel;
    }

    private void addCheckBox(final JPanel panel, final GridBagConstraints gbc, final String label, final String key) {
        final JCheckBox box = new JCheckBox(label, get(key));
        box.addActionListener(e -> set(key, box.isSelected()));
        panel.add(box, gbc);
        gbc.gridy++;
    }
}
