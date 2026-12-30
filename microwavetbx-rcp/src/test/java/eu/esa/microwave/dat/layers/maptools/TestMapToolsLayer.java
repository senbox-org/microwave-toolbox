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
package eu.esa.microwave.dat.layers.maptools;

import com.bc.ceres.binding.PropertySet;
import com.bc.ceres.glayer.Layer;
import com.bc.ceres.glayer.support.AbstractLayerListener;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.awt.geom.Rectangle2D;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** The options of the map tools layer: kept in its configuration, and a change redraws it. */
public class TestMapToolsLayer {

    private static RasterDataNode createRaster() throws Exception {
        final Product product = new Product("p", "t", 100, 100);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, 100, 100, 10, 1, 0.001, 0.001));
        return product.addBand("b", ProductData.TYPE_FLOAT32);
    }

    /** The options were Swing check boxes in the configuration; a session could not save them. */
    @Test
    public void theOptionsArePlainValuesOfTheConfiguration() throws Exception {
        final MapToolsLayerType type = new MapToolsLayerType();
        final PropertySet config = type.createLayerConfig(null);
        config.setValue("raster", createRaster());
        for (String key : MapToolsOptions.KEYS) {
            assertTrue(key, config.getProperty(key).getType() == Boolean.class);
        }
        config.setValue(MapToolsOptions.LOGO, false);
        final MapToolsLayer layer = new MapToolsLayer(type, config);
        final int before = layer.getComponents().size();
        assertFalse(layer.getMapToolsOptions().showLogo());

        final boolean[] redrawn = {false};
        layer.addListener(new AbstractLayerListener() {
            @Override
            public void handleLayerDataChanged(Layer l, Rectangle2D modelRegion) {
                redrawn[0] = true;
            }
        });
        layer.getMapToolsOptions().set(MapToolsOptions.LOOK_DIRECTION, true);
        assertEquals(Boolean.TRUE, config.getValue(MapToolsOptions.LOOK_DIRECTION));
        assertEquals(before + 1, layer.getComponents().size());
        assertTrue("the view was not told", redrawn[0]);
    }

    /** A configuration without the options (a view's default layers) has the defaults, and gets them on a change. */
    @Test
    public void aConfigurationWithoutOptionsHasTheDefaults() throws Exception {
        final com.bc.ceres.binding.PropertyContainer config = new com.bc.ceres.binding.PropertyContainer();
        config.addProperty(com.bc.ceres.binding.Property.create("raster", createRaster()));
        final MapToolsLayer layer = new MapToolsLayer(new MapToolsLayerType(), config);
        assertTrue(layer.getMapToolsOptions().showNorthArrow());
        assertTrue(layer.getMapToolsOptions().showScale());
        assertFalse(layer.getMapToolsOptions().showLookDirection());
        // the layer a new view makes: its options were not saved with the session
        layer.getMapToolsOptions().set(MapToolsOptions.INFO, true);
        assertEquals(Boolean.TRUE, config.getValue(MapToolsOptions.INFO));
        assertEquals(Boolean.TRUE, config.getValue(MapToolsOptions.NORTH_ARROW));
    }

    /** Each show added another listener to the parent. */
    @Test
    public void showingTheLayerAgainAddsNoListener() throws Exception {
        final MapToolsLayerType type = new MapToolsLayerType();
        final PropertySet config = type.createLayerConfig(null);
        config.setValue("raster", createRaster());
        final MapToolsLayer layer = new MapToolsLayer(type, config);
        final Layer root = new com.bc.ceres.glayer.CollectionLayer();
        root.getChildren().add(layer);
        final int listeners = root.getListeners().length;
        layer.setVisible(true);
        layer.setVisible(false);
        layer.setVisible(true);
        assertEquals(listeners + 1, root.getListeners().length);
        // Move Up/Down remove the layer and add it again: it stays listened to
        root.getChildren().remove(layer);
        root.getChildren().add(0, layer);
        javax.swing.SwingUtilities.invokeAndWait(() -> { });
        assertEquals(listeners + 1, root.getListeners().length);
        // removed for good: the listener goes (after the event, on the EDT)
        root.getChildren().remove(layer);
        javax.swing.SwingUtilities.invokeAndWait(() -> { });
        assertEquals(listeners, root.getListeners().length);
    }
}
