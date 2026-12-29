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
package eu.esa.sar.iogdal.iceye;

import com.bc.ceres.multilevel.MultiLevelImage;
import com.bc.ceres.multilevel.support.AbstractMultiLevelSource;
import com.bc.ceres.multilevel.support.DefaultMultiLevelImage;

import javax.media.jai.ImageLayout;
import javax.media.jai.PointOpImage;
import javax.media.jai.PlanarImage;
import java.awt.Rectangle;
import java.awt.image.DataBuffer;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.awt.image.WritableRaster;

/**
 * How ICEYE stored the amplitude: {@code DN * SCALE + OFFSET = (scale * amplitude) ^ exponent}, with
 * scale and exponent from the {@code iceye:amplitude_mapping} property. Most products use 1 and 1;
 * some spotlight SLCs store the fourth root of the amplitude, which a band's linear scaling cannot
 * express.
 */
final class IceyeAmplitudeMapping {

    static final IceyeAmplitudeMapping LINEAR = new IceyeAmplitudeMapping(1, 1);

    final double scale;
    final double exponent;

    IceyeAmplitudeMapping(final double scale, final double exponent) {
        if (!(scale > 0) || !(exponent > 0)) {
            throw new IllegalArgumentException("ICEYE amplitude mapping with scale " + scale
                    + " and exponent " + exponent);
        }
        this.scale = scale;
        this.exponent = exponent;
    }

    boolean isLinear() {
        return scale == 1 && exponent == 1;
    }

    double toAmplitude(final double stored) {
        return Math.pow(Math.max(stored, 0), 1 / exponent) / scale;
    }

    /** The amplitude image of a DN image; a DN of 0 is ICEYE's fill and stays 0. */
    MultiLevelImage apply(final MultiLevelImage dnImage, final double gain, final double offset) {
        return new DefaultMultiLevelImage(new AbstractMultiLevelSource(dnImage.getModel()) {
            @Override
            protected RenderedImage createImage(final int level) {
                return new AmplitudeOpImage(dnImage.getImage(level), gain, offset);
            }
        });
    }

    private final class AmplitudeOpImage extends PointOpImage {
        private final double gain;
        private final double offset;

        AmplitudeOpImage(final RenderedImage dn, final double gain, final double offset) {
            super(dn, floatLayout(dn), null, true);
            this.gain = gain;
            this.offset = offset;
        }

        @Override
        protected void computeRect(final Raster[] sources, final WritableRaster dest, final Rectangle rect) {
            final float[] row = new float[rect.width];
            for (int y = rect.y; y < rect.y + rect.height; ++y) {
                sources[0].getSamples(rect.x, y, rect.width, 1, 0, row);
                for (int i = 0; i < row.length; ++i) {
                    row[i] = row[i] == 0 ? 0 : (float) toAmplitude(row[i] * gain + offset);
                }
                dest.setSamples(rect.x, y, rect.width, 1, 0, row);
            }
        }
    }

    private static ImageLayout floatLayout(final RenderedImage image) {
        final ImageLayout layout = new ImageLayout(image);
        final SampleModel model = new PixelInterleavedSampleModel(DataBuffer.TYPE_FLOAT,
                image.getTileWidth(), image.getTileHeight(), 1, image.getTileWidth(), new int[]{0});
        layout.setSampleModel(model);
        layout.setColorModel(PlanarImage.createColorModel(model));
        return layout;
    }
}
