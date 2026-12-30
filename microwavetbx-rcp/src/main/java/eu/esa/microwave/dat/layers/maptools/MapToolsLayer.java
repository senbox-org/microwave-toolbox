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

import com.bc.ceres.binding.PropertySet;
import com.bc.ceres.glayer.Layer;
import com.bc.ceres.glayer.LayerFilter;
import com.bc.ceres.glayer.LayerType;
import com.bc.ceres.glayer.support.AbstractLayerListener;
import com.bc.ceres.glayer.support.LayerUtils;
import com.bc.ceres.grender.Rendering;
import eu.esa.microwave.dat.layers.LayerSelection;
import eu.esa.microwave.dat.layers.ScreenPixelConverter;
import eu.esa.microwave.dat.layers.maptools.components.*;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.rcp.SnapApp;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.beans.PropertyChangeEvent;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Level;
import javax.swing.SwingUtilities;
import org.esa.snap.core.util.SystemUtils;

/**

 */
public class MapToolsLayer extends Layer implements LayerSelection {

    public final static String PREFERENCE_KEY_MAP_TOOLS_LAYER_SHOWN = "layers.maptoolslayer.shown";

    private final RasterDataNode raster;
    private final MapToolsOptions options;

    /** Replaced whole, never changed: the view may draw while an option is changed. */
    private volatile List<MapToolsComponent> components = Collections.emptyList();
    private final LayerListener layerListener = new LayerListener();
    private Layer listenedParent = null;

    public MapToolsLayer(LayerType layerType, PropertySet configuration) {
        super(layerType, configuration);
        setName("Mapping Tools");
        raster = (RasterDataNode) configuration.getValue("raster");
        if (raster == null) {
            throw new IllegalArgumentException("The map tools layer needs a raster");
        }
        options = MapToolsOptions.from(configuration);
        options.setLayer(this);
        regenerate();
    }

    /** An option changed: it is stored in the configuration (saved with the session) and the layer redrawn. */
    void optionsChanged() {
        options.writeTo(getConfiguration());
        regenerate();
    }

    /**
     * Regenerates the layer. May be called to update the layer data.
     * The default implementation does nothing.
     */
    @Override
    public void regenerate() {
        final List<MapToolsComponent> list = new ArrayList<>(5);
        if (options.showNorthArrow()) {
            add(list, "north arrow", () -> new NorthArrowComponent(raster));
        }
        if (options.showLookDirection()) {
            add(list, "look direction", () -> new LookDirectionComponent(raster));
        }
        if (options.showInfo()) {
            add(list, "product info", () -> new InfoComponent(raster));
        }
        if (options.showScale()) {
            add(list, "scale", () -> new ScaleComponent(raster));
        }
        if (options.showLogo()) {
            add(list, "logo", () -> new LogoComponent(raster));
        }
        components = Collections.unmodifiableList(list);
        // the view was not told, and a changed option showed at the next pan or zoom only
        fireLayerDataChanged(null);
    }

    /** One component; a failing one is left out: an exception stopped the view from opening. */
    private void add(final List<MapToolsComponent> list, final String what,
                     final java.util.function.Supplier<MapToolsComponent> factory) {
        try {
            list.add(factory.get());
        } catch (RuntimeException e) {
            SystemUtils.LOG.log(Level.WARNING, "Map tools: no " + what + " for " + raster.getName(), e);
        }
    }

    /** For tests: the components drawn. */
    List<MapToolsComponent> getComponents() {
        return components;
    }

    @Override
    protected void renderLayer(final Rendering rendering) {

        // the logo needs no geocoding; the other components check the raster's own (a band of a multi-size
        // product can have another than the scene)
        final ScreenPixelConverter screenPixel = new ScreenPixelConverter(rendering.getViewport(), raster);
        if (!screenPixel.withInBounds()) {
            return;
        }

        final Graphics2D graphics = rendering.getGraphics();

        for (MapToolsComponent component : components) {
            component.render(graphics, screenPixel);
        }
    }

    public void selectRectangle(final Rectangle rect) {
    }

    public void selectPoint(final int x, final int y) {
    }

    public static Layer findMapToolsLayer(final Layer rootLayer) {
        return LayerUtils.getChildLayer(rootLayer, LayerUtils.SearchMode.DEEP, new LayerFilter() {
            @Override
            public boolean accept(Layer layer) {
                return layer.getLayerType() instanceof MapToolsLayerType;
            }
        });
    }

    public MapToolsOptions getMapToolsOptions() {
        return options;
    }

    @Override
    public void setVisible(boolean visible) {
        super.setVisible(visible);
        final Layer parent = getParent();
        if (visible && parent != null && parent != listenedParent) {
            // once per parent: each show added another listener
            if (listenedParent != null) {
                listenedParent.removeListener(layerListener);
            }
            parent.addListener(layerListener);
            listenedParent = parent;
        }
        rememberShown(visible);
    }

    private static void rememberShown(final boolean shown) {
        if (SnapApp.getDefault() != null) {
            SnapApp.getDefault().getPreferences().putBoolean(PREFERENCE_KEY_MAP_TOOLS_LAYER_SHOWN, shown);
        }
    }

    private class LayerListener extends AbstractLayerListener {

        @Override
        public void handleLayerPropertyChanged(Layer layer, PropertyChangeEvent event) {
        }

        @Override
        public void handleLayerDataChanged(Layer layer, Rectangle2D modelRegion) {
        }

        @Override
        public void handleLayersAdded(Layer parentLayer, Layer[] childLayers) {
        }

        @Override
        public void handleLayersRemoved(Layer parentLayer, Layer[] childLayers) {
            // only its own removal: any layer removed from the view switched the map tools off for new views
            for (Layer child : childLayers) {
                if (child == MapToolsLayer.this) {
                    // Move Up/Down remove the layer and add it again: it is gone only when it is still out after
                    // the event
                    SwingUtilities.invokeLater(() -> {
                        if (getParent() == null) {
                            rememberShown(false);
                            parentLayer.removeListener(this);
                            if (listenedParent == parentLayer) {
                                listenedParent = null;
                            }
                        }
                    });
                    return;
                }
            }
        }
    }
}
