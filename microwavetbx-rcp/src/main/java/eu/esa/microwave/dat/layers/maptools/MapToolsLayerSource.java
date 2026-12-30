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

import com.bc.ceres.glayer.LayerContext;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.ui.product.ProductSceneImage;
import org.esa.snap.ui.layer.AbstractLayerSourceAssistantPage;
import org.esa.snap.ui.layer.LayerSource;
import org.esa.snap.ui.layer.LayerSourcePageContext;

/**

 */
public class MapToolsLayerSource implements LayerSource {

    public boolean isApplicable(LayerSourcePageContext pageContext) {
        return true;
    }

    public boolean hasFirstPage() {
        return true;
    }

    public AbstractLayerSourceAssistantPage getFirstPage(LayerSourcePageContext pageContext) {
        return new MapToolsAssistantPage();
    }

    public boolean canFinish(LayerSourcePageContext pageContext) {
        return false;
    }

    public boolean performFinish(LayerSourcePageContext pageContext) {
        return false;
    }

    public void cancel(LayerSourcePageContext pageContext) {
    }

    public static void createLayer(final LayerSourcePageContext pageContext, final MapToolsOptions options) {
        // the raster of the wizard's layer context (that of the selected view)
        final LayerContext layerContext = pageContext.getLayerContext();
        RasterDataNode raster = null;
        if (layerContext instanceof ProductSceneImage && ((ProductSceneImage) layerContext).getRasters().length > 0) {
            raster = ((ProductSceneImage) layerContext).getRasters()[0];
        } else if (SnapApp.getDefault().getSelectedProductSceneView() != null) {
            raster = SnapApp.getDefault().getSelectedProductSceneView().getRaster();
        }
        if (raster == null) {
            return;
        }
        final MapToolsLayer geoLayer = MapToolsLayerType.createLayer(raster, options);
        pageContext.getLayerContext().getRootLayer().getChildren().add(0, geoLayer);
        geoLayer.setVisible(true); // the removal listener and the "shown" preference, as for a view's own layer
    }
}
