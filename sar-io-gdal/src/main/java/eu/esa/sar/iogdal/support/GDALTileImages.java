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
package eu.esa.sar.iogdal.support;

import com.bc.ceres.multilevel.MultiLevelImage;
import com.bc.ceres.multilevel.MultiLevelModel;
import com.bc.ceres.multilevel.support.AbstractMultiLevelSource;
import com.bc.ceres.multilevel.support.DefaultMultiLevelImage;
import com.bc.ceres.multilevel.support.DefaultMultiLevelModel;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.image.ImageManager;
import org.esa.snap.core.image.ResolutionLevel;
import org.esa.snap.core.image.SingleBandedOpImage;
import org.esa.snap.core.util.ImageUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConst;
import org.esa.snap.dataio.gdal.drivers.GDALConstConstants;
import org.geotools.referencing.CRS;
import org.opengis.referencing.FactoryException;
import org.opengis.referencing.crs.CoordinateReferenceSystem;
import org.opengis.referencing.operation.TransformException;

import javax.media.jai.PlanarImage;
import java.awt.Dimension;
import java.awt.Rectangle;
import java.awt.image.RenderedImage;
import java.awt.image.WritableRaster;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/**
 * The bands of a GDAL raster as images that read each tile straight from the file.
 * <p>
 * The GDAL product reader's own images are a JAI mosaic of one image per file tile, built when the product is opened,
 * and the mosaic visits every one of them for each tile it computes. An ICEYE SLC has about 7000 tiles per band: opening
 * took 3.6 GB of heap and every tile 8 to 11 s. That reader also writes overviews next to a large file without any.
 * <p>
 * All images share one open dataset, which GDAL does not allow to be read concurrently; {@link #close()} releases it.
 */
public class GDALTileImages implements Closeable {

    private static final int DEFAULT_TILE_SIZE = 512;

    /** Pixels above which an image needs pyramid levels to be displayed, as in the GDAL product reader. */
    private static final long LARGE_IMAGE = 200_000_000L;

    private final File file;
    private final int width;
    private final int height;
    private final List<BandInfo> bands = new ArrayList<>();
    private Dataset dataset;

    private record BandInfo(int dataType, int gdalType, double noDataValue, int numLevels, Dimension tileSize) {
    }

    public GDALTileImages(final File file) throws IOException {
        this.file = file;
        this.dataset = GDAL.open(file.getPath(), GDALConst.gaReadonly());
        if (dataset == null) {
            throw new IOException("GDAL could not open " + file);
        }
        try {
            this.width = dataset.getRasterXSize();
            this.height = dataset.getRasterYSize();
            for (int i = 1; i <= dataset.getRasterCount(); i++) {
                try (org.esa.snap.dataio.gdal.drivers.Band band = dataset.getRasterBand(i)) {
                    bands.add(readInfo(band));
                }
            }
        } catch (IOException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private BandInfo readInfo(final org.esa.snap.dataio.gdal.drivers.Band band) throws IOException {
        final int gdalType = band.getDataType();
        final int dataType;
        if (gdalType == GDALConstConstants.gdtFloat32()) {
            dataType = ProductData.TYPE_FLOAT32;
        } else if (gdalType == GDALConstConstants.gdtUint16()) {
            dataType = ProductData.TYPE_UINT16;
        } else if (gdalType == GDALConstConstants.gdtInt16()) {
            dataType = ProductData.TYPE_INT16;
        } else if (gdalType == GDALConstConstants.gdtByte()) {
            dataType = ProductData.TYPE_UINT8;
        } else {
            throw new IOException("Unsupported sample type " + GDAL.getDataTypeName(gdalType) + " in " + file);
        }
        final Double[] noDataValue = new Double[1];
        band.getNoDataValue(noDataValue);

        final int numOverviews = band.getOverviewCount();
        final int numLevels;
        if (numOverviews == 0 && (long) width * height > LARGE_IMAGE) {
            numLevels = DefaultMultiLevelModel.getLevelCount(width, height); // decimated from full resolution
        } else {
            numLevels = numOverviews + 1;
        }

        final int blockWidth = band.getBlockXSize();
        final int blockHeight = band.getBlockYSize();
        final boolean tiled = blockWidth >= 128 && blockWidth <= 2048 && blockHeight >= 128 && blockHeight <= 2048;
        return new BandInfo(dataType, gdalType, noDataValue[0] == null ? 0.0 : noDataValue[0], numLevels,
                tiled ? new Dimension(blockWidth, blockHeight) : new Dimension(DEFAULT_TILE_SIZE, DEFAULT_TILE_SIZE));
    }

    public int getNumBands() {
        return bands.size();
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    /**
     * The map geocoding the file has, as the GDAL product reader builds it.
     *
     * @return null for a file without a coordinate reference system, or with one that cannot be used
     */
    public synchronized GeoCoding getMapGeoCoding() throws IOException {
        if (dataset == null) {
            throw new IOException(file + " is closed");
        }
        final String wkt = dataset.getProjectionRef();
        if (wkt == null || wkt.isBlank()) {
            return null;
        }
        final double[] transform = new double[6];
        dataset.getGeoTransform(transform);
        if (transform[2] != 0 || transform[4] != 0) {
            SystemUtils.LOG.warning(file.getName() + ": a rotated map grid is not supported");
            return null;
        }
        try {
            // easting first, whatever axis order the definition states
            final CoordinateReferenceSystem crs =
                    CRS.parseWKT(wkt.replaceAll(",?(AXIS\\[\"([A-Za-z]*?)\",[A-Z]*?])", ""));
            return ImageUtils.buildCrsGeoCoding(transform[0], transform[3], transform[1], Math.abs(transform[5]),
                    width, height, crs, null);
        } catch (FactoryException | TransformException e) {
            SystemUtils.LOG.warning(file.getName() + ": no geocoding from its coordinate reference system: "
                    + e.getMessage());
            return null;
        }
    }

    /** @return the {@link ProductData} type of the zero-based band */
    public int getDataType(final int bandIndex) {
        return bands.get(bandIndex).dataType();
    }

    public double getNoDataValue(final int bandIndex) {
        return bands.get(bandIndex).noDataValue();
    }

    public MultiLevelImage getImage(final int bandIndex) {
        return getImage(bandIndex, null);
    }

    /**
     * @param geoCoding the band's map geocoding, or null. A band takes its position in the scene from its image: without
     *                  the map's transform its pixels were taken for map coordinates.
     */
    public MultiLevelImage getImage(final int bandIndex, final GeoCoding geoCoding) {
        final BandInfo info = bands.get(bandIndex);
        final MultiLevelModel model = new DefaultMultiLevelModel(info.numLevels(),
                Product.findImageToModelTransform(geoCoding), width, height);
        return new DefaultMultiLevelImage(new AbstractMultiLevelSource(model) {
            @Override
            protected RenderedImage createImage(final int level) {
                return new TileImage(bandIndex, info, ResolutionLevel.create(model, level));
            }
        });
    }

    private synchronized void read(final int bandIndex, final Rectangle source, final int width, final int height,
                                      final int gdalType, final ByteBuffer buffer) throws IOException {
        if (dataset == null) {
            // not an empty tile: 0 is no-data, so an export would have ended with holes and no error
            throw new IOException("Unable to read " + source + " of " + file + ": the product is closed");
        }
        try (org.esa.snap.dataio.gdal.drivers.Band band = dataset.getRasterBand(bandIndex + 1)) {
            // when source is larger than width x height GDAL decimates, from the nearest overview
            final Integer result = band.readRasterDirect(source.x, source.y, source.width, source.height,
                    width, height, gdalType, buffer);
            if (result == null || !result.equals(GDALConstConstants.ceNone())) {
                throw new IOException("Unable to read " + source + " of band " + (bandIndex + 1) + " in " + file
                        + ": " + GDAL.getLastErrorMsg());
            }
        }
    }

    @Override
    public synchronized void close() throws IOException {
        if (dataset != null) {
            dataset.close();
            dataset = null;
        }
    }

    private final class TileImage extends SingleBandedOpImage {

        private final int bandIndex;
        private final int gdalType;
        private final int dataType;

        TileImage(final int bandIndex, final BandInfo info, final ResolutionLevel level) {
            super(ImageManager.getDataBufferType(info.dataType()), GDALTileImages.this.width, GDALTileImages.this.height,
                    info.tileSize(), null, level);
            this.bandIndex = bandIndex;
            this.gdalType = info.gdalType();
            this.dataType = info.dataType();
        }

        @Override
        protected void computeRect(final PlanarImage[] sources, final WritableRaster dest, final Rectangle rect) {
            final int step = (int) Math.round(getScale());
            final int x = rect.x * step;
            final int y = rect.y * step;
            final Rectangle source = new Rectangle(x, y,
                    Math.min(rect.width * step, GDALTileImages.this.width - x), Math.min(rect.height * step, GDALTileImages.this.height - y));

            final int numPixels = rect.width * rect.height;
            final ByteBuffer buffer = ByteBuffer.allocateDirect(numPixels * ProductData.getElemSize(dataType))
                    .order(ByteOrder.nativeOrder());
            try {
                read(bandIndex, source, rect.width, rect.height, gdalType, buffer);
            } catch (IOException e) {
                throw new IllegalStateException(e.getMessage(), e);
            }

            final Object samples;
            if (dataType == ProductData.TYPE_FLOAT32) {
                final float[] values = new float[numPixels];
                buffer.asFloatBuffer().get(values);
                samples = values;
            } else if (dataType == ProductData.TYPE_UINT8) {
                final byte[] values = new byte[numPixels];
                buffer.get(values);
                samples = values;
            } else {
                final short[] values = new short[numPixels];
                buffer.asShortBuffer().get(values);
                samples = values;
            }
            dest.setDataElements(rect.x, rect.y, rect.width, rect.height, samples);
        }
    }
}
