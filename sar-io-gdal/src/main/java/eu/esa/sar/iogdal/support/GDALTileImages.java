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

import org.esa.snap.dataio.gdal.GDALLoader;
import org.esa.snap.core.dataop.maptransf.Datum;
import org.esa.snap.core.datamodel.GcpDescriptor;
import org.esa.snap.core.datamodel.GcpGeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Placemark;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.dataio.gdal.drivers.GCP;
import java.util.ArrayList;
import java.util.List;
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
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;

/**
 * The bands of a GDAL raster as images that read each tile straight from the file.
 * <p>
 * The GDAL product reader's own images are a JAI mosaic of one image per file tile, built when the product is opened,
 * and the mosaic visits every one of them for each tile it computes. An ICEYE SLC has about 7000 tiles per band: opening
 * took 3.6 GB of heap and every tile 8 to 11 s. That reader also writes overviews next to a large file without any.
 * <p>
 * A GDAL dataset may not be read by two threads at once, so the images share a small pool of datasets on the file: up
 * to {@link #MAX_DATASETS} tiles are read in parallel. {@link #close()} waits for reads in progress and releases them.
 */
public class GDALTileImages implements Closeable {

    private static final int DEFAULT_TILE_SIZE = 512;
    /** Wider strip-organised files keep square tiles: a tile of whole rows would be too large. */
    private static final int MAX_STRIP_TILE_WIDTH = 65536;
    /** What GDAL returns for a file without a geotransform. */
    private static final double[] NO_GEO_TRANSFORM = {0, 1, 0, 0, 0, 1};

    /** Pixels above which an image needs pyramid levels to be displayed, as in the GDAL product reader. */
    private static final long LARGE_IMAGE = 200_000_000L;

    /** for messages */
    private final File file;
    /** as GDAL opens it: a file, or a GDAL virtual path such as /vsizip/archive.zip/entry */
    private final String gdalPath;
    private final int width;
    private final int height;
    private final List<BandInfo> bands = new ArrayList<>();
    /** Datasets not being read; all are closed once {@link #closed}. */
    private final Deque<Dataset> idle = new ArrayDeque<>();
    private int openDatasets;
    private boolean closed;

    /** Parallel reads of one file; one lock serialized every tile of every band. */
    static final int MAX_DATASETS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));

    private record BandInfo(int dataType, int gdalType, Double noDataValue, int numLevels, Dimension tileSize) {
    }

    public GDALTileImages(final File file) throws IOException {
        this(file.getPath(), file);
    }

    /**
     * @param gdalPath a path GDAL opens, e.g. {@code /vsizip/C:/data/product.zip/measurement/image.tiff}, which reads a
     *                 zip entry in place instead of extracting it
     * @param file     what to name in messages
     */
    public GDALTileImages(final String gdalPath, final File file) throws IOException {
        this.file = file;
        this.gdalPath = gdalPath;
        final Dataset dataset = openDataset();
        try {
            this.width = dataset.getRasterXSize();
            this.height = dataset.getRasterYSize();
            for (int i = 1; i <= dataset.getRasterCount(); i++) {
                try (org.esa.snap.dataio.gdal.drivers.Band band = dataset.getRasterBand(i)) {
                    bands.add(readInfo(band));
                }
            }
        } catch (IOException | RuntimeException e) {
            dataset.close();
            throw e;
        }
        idle.push(dataset);
        openDatasets = 1;
    }

    private Dataset openDataset() throws IOException {
        // GDAL's first call must be this: a first GDAL.open runs GDAL's static initialiser, which starts the loader,
        // which uses GDAL before that initialiser has set its class: GDAL then stays disabled for the session
        GDALLoader.ensureGDALInitialised();
        final Dataset dataset = GDAL.open(gdalPath, GDALConst.gaReadonly());
        if (dataset == null) {
            throw new IOException("GDAL could not open " + file + ": " + GDAL.getLastErrorMsg());
        }
        return dataset;
    }

    private Dataset acquire(final String what) throws IOException {
        synchronized (this) {
            while (true) {
                if (closed) {
                    // not an empty tile: 0 is no-data, so an export would have ended with holes and no error
                    throw new IOException("Unable to read " + what + " of " + file + ": the product is closed");
                }
                if (!idle.isEmpty()) {
                    return idle.pop();
                }
                if (openDatasets < MAX_DATASETS) {
                    ++openDatasets;
                    break;
                }
                try {
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted reading " + file, e);
                }
            }
        }
        try {
            return openDataset();
        } catch (IOException | RuntimeException e) {
            synchronized (this) {
                --openDatasets;
                notifyAll();
            }
            throw e;
        }
    }

    private synchronized void release(final Dataset dataset) {
        if (closed) {
            try {
                dataset.close();
            } catch (IOException e) {
                SystemUtils.LOG.warning("Unable to close " + file + ": " + e.getMessage());
            }
            --openDatasets;
        } else {
            idle.push(dataset);
        }
        notifyAll();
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
        } else if (gdalType == GDALConstConstants.gdtInt32()) {
            dataType = ProductData.TYPE_INT32;
        } else if (gdalType == GDALConstConstants.gdtUint32()) {
            dataType = ProductData.TYPE_UINT32;
        } else if (gdalType == GDALConstConstants.gdtFloat64()) {
            dataType = ProductData.TYPE_FLOAT64;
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
        return new BandInfo(dataType, gdalType, noDataValue[0], numLevels, tileSize(blockWidth, blockHeight, width));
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
    public GeoCoding getMapGeoCoding() throws IOException {
        final String wkt;
        final double[] transform = new double[6];
        final Dataset dataset = acquire("the geocoding");
        try {
            wkt = dataset.getProjectionRef();
            dataset.getGeoTransform(transform);
        } finally {
            release(dataset);
        }
        if (wkt == null || wkt.isBlank()) {
            return null;
        }
        if (transform[2] != 0 || transform[4] != 0) {
            SystemUtils.LOG.warning(file.getName() + ": a rotated map grid is not supported");
            return null;
        }
        if (Arrays.equals(transform, NO_GEO_TRANSFORM)) {
            SystemUtils.LOG.warning(file.getName() + ": a coordinate reference system but no geotransform");
            return null;
        }
        // abs(transform[5]) took a south-up grid for a north-up one and mirrored it
        if (!(transform[1] > 0) || !(transform[5] < 0)) {
            SystemUtils.LOG.warning(file.getName() + ": only a north-up map grid is supported, the pixel size is "
                    + transform[1] + " x " + transform[5]);
            return null;
        }
        try {
            // easting first, whatever axis order the definition states
            final CoordinateReferenceSystem crs =
                    CRS.parseWKT(wkt.replaceAll(",?(AXIS\\[\"([A-Za-z]*?)\",[A-Z]*?])", ""));
            return ImageUtils.buildCrsGeoCoding(transform[0], transform[3], transform[1], -transform[5],
                    width, height, crs, null);
        } catch (FactoryException | TransformException e) {
            SystemUtils.LOG.warning(file.getName() + ": no geocoding from its coordinate reference system: "
                    + e.getMessage());
            return null;
        }
    }

    /**
     * The geocoding from the file's ground control points, as the GDAL product reader built it (a GcpGeoCoding,
     * polynomial in pixel and line), or null when there are too few. A radar-geometry GeoTIFF carries its
     * georeferencing so; the GCPs are added to the product's GCP group when a product is given.
     */
    public GeoCoding getGcpGeoCoding(final Product product) throws IOException {
        final List<Placemark> placemarks = new ArrayList<>();
        final Dataset dataset = acquire("the ground control points");
        try {
            final int count = dataset.getGCPCount();
            if (count < GcpGeoCoding.Method.POLYNOMIAL1.getTermCountP()) {
                return null;
            }
            if (!isGeographic(dataset.getGCPProjection())) {
                // GCP x / y were taken as longitude / latitude whatever their CRS: UTM metres became degrees
                SystemUtils.LOG.warning(file.getName() + ": ground control points not in geographic coordinates "
                        + "are not supported");
                return null;
            }
            int i = 0;
            for (Object jni : dataset.getGCPs()) {
                try (GCP gcp = new GCP(jni)) {
                    placemarks.add(Placemark.createPointPlacemark(GcpDescriptor.getInstance(), "gcp_" + i,
                            "GCP_" + i++, "", new PixelPos(gcp.getGCPPixel(), gcp.getGCPLine()),
                            new GeoPos(gcp.getGCPY(), gcp.getGCPX()), null));
                }
            }
        } finally {
            release(dataset);
        }
        final GcpGeoCoding.Method method = placemarks.size() >= GcpGeoCoding.Method.POLYNOMIAL2.getTermCountP()
                ? GcpGeoCoding.Method.POLYNOMIAL2 : GcpGeoCoding.Method.POLYNOMIAL1;
        final Placemark[] gcps = placemarks.toArray(new Placemark[0]);
        final GcpGeoCoding geoCoding = new GcpGeoCoding(method, gcps, width, height, Datum.WGS_84);
        if (product != null) {   // once the fit has succeeded: a failed one left them in the product
            for (Placemark gcp : gcps) {
                product.getGcpGroup().add(gcp);
            }
        }
        return geoCoding;
    }

    /** No CRS, as GDAL writes GCPs in WGS 84 by default, or a geographic one. */
    static boolean isGeographic(final String wkt) {
        if (wkt == null || wkt.isBlank()) {
            return true;
        }
        try {
            return CRS.parseWKT(wkt) instanceof org.opengis.referencing.crs.GeographicCRS;
        } catch (FactoryException e) {
            return wkt.trim().toUpperCase(java.util.Locale.ROOT).startsWith("GEOG");   // GEOGCS, or WKT2 GEOGCRS
        }
    }

    /** The dataset's metadata items in a domain (null or "" for the default one), sorted by name; empty if none. */
    public java.util.SortedMap<String, String> getMetadata(final String domain) throws IOException {
        final java.util.SortedMap<String, String> items = new java.util.TreeMap<>();
        final Dataset dataset = acquire("the metadata");
        try {
            final java.util.Hashtable<?, ?> dict = dataset.getMetadataDict(domain == null ? "" : domain);
            if (dict != null) {
                dict.forEach((k, v) -> items.put(String.valueOf(k), String.valueOf(v)));
            }
        } finally {
            release(dataset);
        }
        return items;
    }

    /** @return the {@link ProductData} type of the zero-based band */
    public int getDataType(final int bandIndex) {
        return bands.get(bandIndex).dataType();
    }

    /** @return the band's no-data value, or 0 when it has none (see {@link #hasNoDataValue}) */
    public double getNoDataValue(final int bandIndex) {
        final Double value = bands.get(bandIndex).noDataValue();
        return value == null ? 0.0 : value;
    }

    public boolean hasNoDataValue(final int bandIndex) {
        return bands.get(bandIndex).noDataValue() != null;
    }

    /**
     * The file's blocks when tiled. A strip-organised file (blocks of whole rows, e.g. an ALOS-2 L1.5 GeoTIFF of one row
     * a strip) gets tiles of whole rows: a 512 x 512 tile read 512 full rows, 50 times its own size on a 27000-pixel-wide
     * image, and each tile column read them again.
     */
    static Dimension tileSize(final int blockWidth, final int blockHeight, final int imageWidth) {
        if (blockWidth >= 128 && blockWidth <= 2048 && blockHeight >= 128 && blockHeight <= 2048) {
            return new Dimension(blockWidth, blockHeight);
        }
        if (blockWidth >= imageWidth && imageWidth > DEFAULT_TILE_SIZE && imageWidth <= MAX_STRIP_TILE_WIDTH) {
            final int rows = Math.max(16, Math.min(DEFAULT_TILE_SIZE,
                    DEFAULT_TILE_SIZE * DEFAULT_TILE_SIZE / imageWidth));
            return new Dimension(imageWidth, rows);
        }
        return new Dimension(DEFAULT_TILE_SIZE, DEFAULT_TILE_SIZE);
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

    /**
     * A direct buffer per thread, reused from tile to tile: one allocated per tile was freed only by the garbage
     * collector, and under GPF load direct memory ran out ("Direct buffer memory") or forced System.gc() calls.
     */
    private static final ThreadLocal<ByteBuffer> TILE_BUFFER = new ThreadLocal<>();

    static ByteBuffer tileBuffer(final int bytes) {
        ByteBuffer buffer = TILE_BUFFER.get();
        if (buffer == null || buffer.capacity() < bytes) {
            buffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder());
            TILE_BUFFER.set(buffer);
        }
        buffer.clear().limit(bytes);
        return buffer;
    }

    private void read(final int bandIndex, final Rectangle source, final int width, final int height,
                      final int gdalType, final ByteBuffer buffer) throws IOException {
        final Dataset dataset = acquire(source.toString());
        try (org.esa.snap.dataio.gdal.drivers.Band band = dataset.getRasterBand(bandIndex + 1)) {
            // when source is larger than width x height GDAL decimates, from the nearest overview
            final Integer result = band.readRasterDirect(source.x, source.y, source.width, source.height,
                    width, height, gdalType, buffer);
            if (result == null || !result.equals(GDALConstConstants.ceNone())) {
                throw new IOException("Unable to read " + source + " of band " + (bandIndex + 1) + " in " + file
                        + ": " + GDAL.getLastErrorMsg());
            }
        } finally {
            release(dataset);
        }
    }

    /** Waits for the reads in progress, then closes every dataset. */
    @Override
    public synchronized void close() throws IOException {
        closed = true;
        IOException failure = null;
        while (!idle.isEmpty()) {
            // each one: a close that threw left the rest open and the count wrong, and a second close() hung
            final Dataset dataset = idle.pop();
            --openDatasets;
            try {
                dataset.close();
            } catch (IOException | RuntimeException e) {
                final IOException io = e instanceof IOException ? (IOException) e : new IOException(e);
                if (failure == null) failure = io; else failure.addSuppressed(io);
            }
        }
        while (openDatasets > 0) {
            try {
                wait();   // release() closes each dataset still being read
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted closing " + file, e);
            }
        }
        if (failure != null) {
            throw failure;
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
            final ByteBuffer buffer = tileBuffer(numPixels * ProductData.getElemSize(dataType));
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
            } else if (dataType == ProductData.TYPE_INT32 || dataType == ProductData.TYPE_UINT32) {
                final int[] values = new int[numPixels];
                buffer.asIntBuffer().get(values);
                samples = values;
            } else if (dataType == ProductData.TYPE_FLOAT64) {
                final double[] values = new double[numPixels];
                buffer.asDoubleBuffer().get(values);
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
