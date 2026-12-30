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
package eu.esa.sar.utilities.gpf;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Tile;

import java.awt.Rectangle;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;

/**
 * The geophysical samples of a source tile and which are valid, read once per tile.
 * <p>
 * Tile.getSamplesDouble() and Tile.isSampleValid() look the valid mask up pixel by pixel, a tile fetch each, and
 * turn no-data into NaN; here the raw samples are compared with the no-data value directly, and a valid-pixel
 * expression is read once for the whole tile.
 */
final class Samples {

    /** Geophysical values, row by row over the tile's rectangle. */
    final double[] values;
    /** Not NaN, not the no-data value (when that is checked) and inside the valid-pixel expression. */
    final boolean[] valid;
    /** The raw value is the no-data value, when the band uses one. */
    final boolean[] noData;

    private Samples(final int size) {
        values = new double[size];
        valid = new boolean[size];
        noData = new boolean[size];
    }

    /**
     * @param checkNoData whether a no-data sample is invalid; a complex part is no-data only with its other part
     */
    static Samples read(final Tile tile, final Band band, final boolean checkNoData) {
        final Rectangle rect = tile.getRectangle();
        final ProductData raw = tile.getRawSamples();
        final int size = rect.width * rect.height;
        final Samples samples = new Samples(size);
        final boolean scaled = band.isScalingApplied();
        final boolean noDataUsed = band.isNoDataValueUsed();
        final double rawNoData = band.getNoDataValue();
        for (int i = 0; i < size; i++) {
            final double r = raw.getElemDoubleAt(i);
            final double v = scaled ? band.scale(r) : r;
            samples.values[i] = v;
            samples.noData[i] = noDataUsed && (r == rawNoData || (Double.isNaN(rawNoData) && Double.isNaN(r)));
            samples.valid[i] = !Double.isNaN(v) && !(checkNoData && samples.noData[i]);
        }
        final String expression = band.getValidPixelExpression();
        if (expression != null && !expression.trim().isEmpty()) {
            final RenderedImage mask = band.getValidMaskImage();
            if (mask != null) {
                final Raster data = mask.getData(rect);
                int i = 0;
                for (int y = rect.y; y < rect.y + rect.height; y++) {
                    for (int x = rect.x; x < rect.x + rect.width; x++, i++) {
                        // the mask also holds the no-data value: only for bands where that is checked
                        if (data.getSample(x, y, 0) == 0 && (checkNoData || !samples.noData[i])) {
                            samples.valid[i] = false;
                        }
                    }
                }
            }
        }
        return samples;
    }
}
