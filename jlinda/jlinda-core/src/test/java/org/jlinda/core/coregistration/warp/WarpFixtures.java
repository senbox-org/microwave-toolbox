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
package org.jlinda.core.coregistration.warp;

import org.jlinda.core.coregistration.SimpleLUT;

import javax.media.jai.InterpolationTable;
import javax.media.jai.JAI;
import javax.media.jai.RasterFactory;
import javax.media.jai.RenderedOp;
import javax.media.jai.TiledImage;
import javax.media.jai.Warp;
import javax.media.jai.WarpPolynomial;
import java.awt.Rectangle;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.awt.image.renderable.ParameterBlock;
import java.util.Random;
import java.util.function.Function;

/**
 * Synthetic inputs for the plain-Java warp tests: a tiled speckle image, polynomial warps fitted to synthetic
 * GCPs, the LUT interpolation tables exactly as {@code WarpOp.constructInterpolationTable} builds them,
 * and the JAI reference.
 */
public final class WarpFixtures {

    public static final int W = 300;
    public static final int H = 260;
    public static final int JAI_TILE = 64;
    public static final String[] LUT_METHODS = {SimpleLUT.CC4P, SimpleLUT.CC6P, SimpleLUT.TS6P, SimpleLUT.TS8P,
                                                SimpleLUT.TS16P};

    private WarpFixtures() {
    }

    /** As WarpOp.constructInterpolationTable. */
    public static InterpolationTable table(String method) {
        final SimpleLUT lut = new SimpleLUT(method);
        lut.constructLUT();
        final int kernelLength = lut.getKernelLength();
        final double[] d = lut.getKernelAsArray();
        final float[] f = new float[d.length];
        for (int i = 0; i < d.length; i++) {
            f[i] = (float) d[i];
        }
        return new InterpolationTable(kernelLength / 2 - 1, kernelLength, 7, 32, f);
    }

    public static TiledImage floatImage(long seed) {
        final SampleModel sm = RasterFactory.createBandedSampleModel(DataBuffer.TYPE_FLOAT, JAI_TILE, JAI_TILE, 1);
        final TiledImage image = new TiledImage(0, 0, W, H, 0, 0, sm, TiledImage.createColorModel(sm));
        final Random r = new Random(seed);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                final double e = -Math.log(1.0 - r.nextDouble());
                image.setSample(x, y, 0, (float) (100.0 * e * (1.0 + 0.5 * Math.sin(x * 0.07) * Math.cos(y * 0.05))));
            }
        }
        return image;
    }

    public static TiledImage shortImage(long seed) {
        final SampleModel sm = RasterFactory.createBandedSampleModel(DataBuffer.TYPE_SHORT, JAI_TILE, JAI_TILE, 1);
        final TiledImage image = new TiledImage(0, 0, W, H, 0, 0, sm, TiledImage.createColorModel(sm));
        final Random r = new Random(seed);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                image.setSample(x, y, 0, (int) Math.round(r.nextGaussian() * 4000.0) % 12000);
            }
        }
        return image;
    }

    /**
     * A warp mapping target (reference) to source (secondary): src = dst * (1 + 0.002) + shift, plus for
     * order 2 a small quadratic term, fitted by JAI to a 3x3 grid of synthetic GCPs (5x5 for order 2).
     */
    public static WarpPolynomial warp(int order, double shiftX, double shiftY) {
        final int n = order == 1 ? 3 : 5;
        final float[] src = new float[2 * n * n];
        final float[] dst = new float[2 * n * n];
        int k = 0;
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < n; j++) {
                final double x = j * (W - 1.0) / (n - 1);
                final double y = i * (H - 1.0) / (n - 1);
                double sx = x * 1.002 + shiftX;
                double sy = y * 1.002 + shiftY;
                if (order == 2) {
                    sx += 2.0e-5 * x * y;
                    sy += 1.5e-5 * x * x;
                }
                dst[k] = (float) x;
                src[k] = (float) sx;
                dst[k + 1] = (float) y;
                src[k + 1] = (float) sy;
                k += 2;
            }
        }
        return WarpPolynomial.createWarp(src, 0, dst, 0, src.length, 1f, 1f, 1f, 1f, order);
    }

    /** The JAI warp image exactly as WarpOp's JAI path builds it: cast to float, then warp with the table. */
    public static RenderedOp jaiImage(Warp warp, RenderedImage source, InterpolationTable table) {
        final ParameterBlock format = new ParameterBlock();
        format.addSource(source);
        format.add(DataBuffer.TYPE_FLOAT);
        final ParameterBlock pb = new ParameterBlock();
        pb.addSource(JAI.create("format", format));
        pb.add(warp);
        pb.add(table);
        return JAI.create("warp", pb);
    }

    public static float[] jai(RenderedOp jaiImage, Rectangle target) {
        return jaiImage.getData(target).getSamples(target.x, target.y, target.width, target.height, 0,
                                                  (float[]) null);
    }

    /** Reads a box of the source cast to float, as JAI's format operation does. */
    public static Function<Rectangle, float[]> reader(RenderedImage source) {
        return box -> {
            final Raster data = source.getData(box);
            return data.getSamples(box.x, box.y, box.width, box.height, 0, (float[]) null);
        };
    }

    public static WarpTile plan(Warp warp, RenderedImage source, InterpolationTable table,
                                Rectangle target) {
        final RenderedOp jaiImage = jaiImage(warp, source, table);
        return WarpTablePlanner.plan(warp, jaiImage, new Rectangle(source.getMinX(), source.getMinY(),
                                                                   source.getWidth(), source.getHeight()),
                                     table, target, reader(source));
    }

    public static float[] mirror(Warp warp, RenderedImage source, InterpolationTable table,
                                 Rectangle target) {
        final WarpTile tile = plan(warp, source, table, target);
        WarpTableMath.run(tile);
        return tile.output();
    }
}
