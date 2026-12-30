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
package eu.esa.sar.fex.gpf;

import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.Tile;

import javax.media.jai.PlanarImage;
import java.awt.Rectangle;
import java.awt.image.Raster;

/**
 * The samples of one source band or tie-point grid in one tile, with every unusable sample as NaN: no-data, excluded
 * by the valid-pixel expression, NaN or infinite.
 * <p>
 * The valid mask is fetched once per tile. {@link RasterDataNode#isPixelValid(int, int)} fetches it from the JAI tile
 * cache for every pixel, and parallel threads then wait for each other.
 */
public final class SampleReader {

    private final Tile tile;
    private final Raster validMask; // null if all samples are valid

    public SampleReader(final Operator operator, final RasterDataNode node, final Rectangle rectangle) {
        tile = operator.getSourceTile(node, rectangle);
        final PlanarImage maskImage = node.isValidMaskUsed() ? node.getValidMaskImage() : null;
        validMask = maskImage != null ? maskImage.getData(rectangle) : null;
    }

    /** The sample, or NaN if it is unusable. */
    public double read(final int x, final int y) {
        if (validMask != null && validMask.getSample(x, y, 0) == 0) {
            return Double.NaN;
        }
        final double sample = tile.getSampleDouble(x, y);
        return Double.isFinite(sample) ? sample : Double.NaN;
    }

    /** For mask bands: true if the sample is usable and rounds to a value other than 0. */
    public boolean isSet(final int x, final int y) {
        return Math.round(read(x, y)) != 0; // NaN rounds to 0
    }
}
