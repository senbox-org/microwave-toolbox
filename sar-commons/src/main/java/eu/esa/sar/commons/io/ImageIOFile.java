/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.commons.io;

import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.util.ZipUtils;
import org.esa.snap.runtime.Config;

import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.*;
import java.awt.image.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Iterator;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Reader for ImageIO File
 */
public class ImageIOFile {

    private final String name;
    private int sceneWidth = 0;
    private int sceneHeight = 0;
    private int dataType;
    private int numImages;
    private int numBands;
    private ImageInfo imageInfo = null;
    private IndexCoding indexCoding = null;
    private boolean isIndexed = false;
    private final File productInputFile;

    private ImageInputStream stream;
    private ImageReader reader;

    private static final boolean useFileCache = Config.instance().preferences().getBoolean("s1tbx.readers.useFileCache", false);

    public ImageIOFile(final File inputFile, final ImageReader iioReader,
                       final File productInputFile) throws IOException {
        this(inputFile.getName(), ImageIO.createImageInputStream(inputFile), iioReader, productInputFile);
    }

    public ImageIOFile(final String name, final ImageInputStream inputStream, final ImageReader iioReader,
                       final File productInputFile) throws IOException {

        this.name = name;
        this.stream = inputStream;
        if (stream == null)
            throw new IOException("Unable to open " + name);
        this.productInputFile = productInputFile;
        try {
            TiffDataExtent.check(stream, name); // a truncated TIFF reads as zeros otherwise (review N5)
            createReader(iioReader);
        } catch (IOException | RuntimeException e) {
            closeOnFailure(stream, e);
            throw e;
        }
    }

    public ImageIOFile(final String name, final ImageInputStream inputStream, final ImageReader iioReader,
                       final int numImages, final int numBands, final int dataType,
                       final File productInputFile) throws IOException {

        this.name = name;
        this.stream = inputStream;
        if (stream == null)
            throw new IOException("Unable to open " + name);
        try {
            TiffDataExtent.check(stream, name);
            reader = iioReader;
            initReader();
        } catch (IOException | RuntimeException e) {
            closeOnFailure(stream, e);
            throw e;
        }

        this.numImages = numImages;
        this.numBands = numBands;
        this.dataType = dataType;
        this.productInputFile = productInputFile;
    }

    /**
     * The stream is owned by this file from the constructor on: closed when the file is refused (truncated TIFF,
     * review N5) or the reader cannot be set up on it, which used to leave it open (adversarial review).
     */
    private static void closeOnFailure(final ImageInputStream stream, final Exception failure) {
        try {
            stream.close();
        } catch (IOException closeError) {
            failure.addSuppressed(closeError);
        }
    }

    public void initReader() {
        if (reader != null) {
            reader.setInput(stream, false, true);
        }
    }

    private synchronized void createReader(final ImageReader iioReader) throws IOException {

        reader = iioReader;
        initReader();

        numImages = reader.getNumImages(!reader.isSeekForwardOnly());
        if(numImages < 0)
            numImages = 1;
        numBands = 3;

        dataType = ProductData.TYPE_INT32;
        final ImageTypeSpecifier its = reader.getRawImageType(0);
        if (its != null) {
            numBands = reader.getRawImageType(0).getNumBands();
            dataType = bufferImageTypeToProductType(its.getBufferedImageType());

            if (its.getBufferedImageType() == BufferedImage.TYPE_BYTE_INDEXED) {
                isIndexed = true;
                createIndexedImageInfo(its.getColorModel());
            }
        }
    }

    public String getName() {
        return name;
    }

    public ImageInputStream getStream() {
        return stream;
    }

    public static ImageReader getIIOReader(final File inputFile) throws IOException {
        // We only need the reader, not the stream — the caller will open its own stream
        // and call reader.setInput(...). Close the probing stream so it doesn't leak
        // when reader selection fails (or even when it succeeds).
        final ImageInputStream stream = ImageIO.createImageInputStream(inputFile);
        if (stream == null)
            throw new IOException("Unable to open " + inputFile.toString());

        try {
            final Iterator<ImageReader> imageReaders = ImageIO.getImageReaders(stream);
            if (!imageReaders.hasNext())
                throw new IOException("No ImageIO reader found for " + inputFile.toString());

            return imageReaders.next();
        } finally {
            try { stream.close(); } catch (IOException ignored) { }
        }
    }

    public ImageReader getReader() throws IOException {
        if (reader == null) {
            throw new IOException("no reader created");
        }
        return reader;
    }

    private static int bufferImageTypeToProductType(int biType) {
        switch (biType) {
            case BufferedImage.TYPE_CUSTOM:
            case BufferedImage.TYPE_INT_RGB:
            case BufferedImage.TYPE_INT_ARGB:
            case BufferedImage.TYPE_INT_ARGB_PRE:
            case BufferedImage.TYPE_INT_BGR:
                return ProductData.TYPE_INT32;
            case BufferedImage.TYPE_3BYTE_BGR:
            case BufferedImage.TYPE_4BYTE_ABGR:
            case BufferedImage.TYPE_4BYTE_ABGR_PRE:
                return ProductData.TYPE_INT16;
            case BufferedImage.TYPE_USHORT_565_RGB:
            case BufferedImage.TYPE_USHORT_555_RGB:
            case BufferedImage.TYPE_USHORT_GRAY:
                return ProductData.TYPE_UINT16;
            case BufferedImage.TYPE_BYTE_GRAY:
            case BufferedImage.TYPE_BYTE_BINARY:
            case BufferedImage.TYPE_BYTE_INDEXED:
                return ProductData.TYPE_INT8;
        }
        return ProductData.TYPE_UNDEFINED;
    }

    final void createIndexedImageInfo(ColorModel colorModel) {
        final IndexColorModel indexColorModel = (IndexColorModel) colorModel;
        indexCoding = new IndexCoding("color_map");
        final int colorCount = indexColorModel.getMapSize();
        final ColorPaletteDef.Point[] points = new ColorPaletteDef.Point[colorCount];
        for (int j = 0; j < colorCount; j++) {
            final String name = "I%3d";
            indexCoding.addIndex(String.format(name, j), j, "");
            points[j] = new ColorPaletteDef.Point(j, new Color(indexColorModel.getRGB(j)), name);
        }

        imageInfo = new ImageInfo(new ColorPaletteDef(points, points.length));
    }

    public boolean isIndexed() {
        return isIndexed;
    }

    public IndexCoding getIndexCoding() {
        return indexCoding;
    }

    public ImageInfo getImageInfo() {
        return imageInfo;
    }

    public void close() throws IOException {
        if (stream != null)
            stream.close();
        if (reader != null)
            reader.dispose();
    }

    public int getSceneWidth() throws IOException {
        if (sceneWidth == 0) {
            sceneWidth = reader.getWidth(0);
        }
        return sceneWidth;
    }

    public int getSceneHeight() throws IOException {
        if (sceneHeight == 0) {
            sceneHeight = reader.getHeight(0);
        }
        return sceneHeight;
    }

    public int getDataType() {
        return dataType;
    }

    public void setDataType(final int dataType) {
        this.dataType = dataType;
    }

    public int getNumImages() {
        return numImages;
    }

    public int getNumBands() {
        return numBands;
    }

    public void readImageIORasterBand(final int sourceOffsetX, final int sourceOffsetY,
                                      final int sourceStepX, final int sourceStepY,
                                      final ProductData destBuffer,
                                      final int destOffsetX, final int destOffsetY,
                                      final int destWidth, final int destHeight,
                                      final int imageID,
                                      final int bandSampleOffset) throws IOException {
        // Read only the required region, in source coordinates; the subsampling grid starts at the region origin
        // (review X2: the region was built from destination coordinates, so step > 1 read the wrong pixels)
        final ImageReadParam param = reader.getDefaultReadParam();
        param.setSourceRegion(new Rectangle(sourceOffsetX, sourceOffsetY,
                (destWidth - 1) * sourceStepX + 1, (destHeight - 1) * sourceStepY + 1));
        param.setSourceSubsampling(sourceStepX, sourceStepY, 0, 0);

        final Raster data;
        synchronized (reader) {
            data = getData(param, destWidth, destHeight);
        }

        final DataBuffer dataBuffer = data.getDataBuffer();
        final SampleModel sampleModel = data.getSampleModel();
        final int dataBufferType = dataBuffer.getDataType();
        final int sampleOffset = imageID + bandSampleOffset;
        final Object dest = destBuffer.getElems();

        try {
            // Use direct buffer access when possible
            if (dest instanceof int[] && (dataBufferType == DataBuffer.TYPE_USHORT || dataBufferType == DataBuffer.TYPE_SHORT
                    || dataBufferType == DataBuffer.TYPE_INT)) {
                sampleModel.getSamples(0, 0, destWidth, destHeight, sampleOffset, (int[]) dest, dataBuffer);
            } else if (dataBufferType == DataBuffer.TYPE_FLOAT && dest instanceof float[]) {
                sampleModel.getSamples(0, 0, destWidth, destHeight, sampleOffset, (float[]) dest, dataBuffer);
            } else if (dataBufferType == DataBuffer.TYPE_DOUBLE && dest instanceof double[]) {
                sampleModel.getSamples(0, 0, destWidth, destHeight, sampleOffset, (double[]) dest, dataBuffer);
            } else {
                // Fallback to using a temporary array
                final double[] dArray = new double[destWidth * destHeight];
                sampleModel.getSamples(0, 0, destWidth, destHeight, sampleOffset, dArray, dataBuffer);

                if (dest instanceof double[]) {
                    System.arraycopy(dArray, 0, dest, 0, dArray.length);
                } else {
                    for (int i = 0; i < dArray.length; i++) {
                        destBuffer.setElemDoubleAt(i, dArray[i]);
                    }
                }
            }
        } catch (RuntimeException e) {
            // was a warning and a zero-filled tile, i.e. silently wrong pixels (review X3), e.g. a band sample offset
            // past the image's bands
            throw new IOException("Error unpacking image data of " + name + " (band sample " + sampleOffset + "): "
                    + e, e);
        }
    }

    private Raster getData(final ImageReadParam param, final int destWidth, final int destHeight) throws IOException {
        try {
            final Raster raster = reader.read(0, param).getData();
            if (raster.getWidth() < destWidth || raster.getHeight() < destHeight) {
                throw new IOException("short read from " + productInputFile + ": " + raster.getWidth() + 'x'
                        + raster.getHeight() + " instead of " + destWidth + 'x' + destHeight);
            }
            return raster;
        } catch (Exception e) {
            if(ZipUtils.isZip(productInputFile) && !ZipUtils.isValid(productInputFile)) {
                throw new IOException("Zip file is corrupt "+productInputFile.getName());
            }
            throw e;
        }
    }

    public static class BandInfo {
        public final int imageID;
        public final int bandSampleOffset;
        public final ImageIOFile img;
        public final boolean isImaginary;
        public boolean isComplexSample;
        public Band realBand, imaginaryBand;

        public BandInfo(final Band band, final ImageIOFile imgFile, final int id, final int offset) {
            img = imgFile;
            imageID = id;
            bandSampleOffset = offset;
            isImaginary = band.getUnit() != null && band.getUnit().equals(Unit.IMAGINARY);
            isComplexSample = false;
            if(isImaginary) {
                imaginaryBand = band;
            } else {
                realBand = band;
            }
        }

        public void setComplexSample(final boolean isComplexSample) {
            this.isComplexSample = isComplexSample;
        }

        public void setRealBand(final Band band) {
            this.realBand = band;
        }

        public void setImaginaryBand(final Band band) {
            this.imaginaryBand = band;
        }
    }

    public static File createCacheDir() throws IOException {
        return createCacheDir(new File(SystemUtils.getCacheDir(), "temp"));
    }

    /** Directories already swept for stale cache files in this JVM. */
    private static final Set<String> SWEPT_CACHE_DIRS = ConcurrentHashMap.newKeySet();
    /** Age after which a leftover cache file is assumed orphaned by a killed JVM. */
    static final long STALE_CACHE_FILE_AGE_MS = TimeUnit.DAYS.toMillis(1);

    static File createCacheDir(final File cacheDir) throws IOException {
        if (!cacheDir.isDirectory() && !cacheDir.mkdirs() && !cacheDir.isDirectory()) {
            throw new IOException("Failed to create directory '" + cacheDir + "'"
                    + (cacheDir.exists() ? " (a file of that name exists)" : "") + '.');
        }
        if (SWEPT_CACHE_DIRS.add(cacheDir.getAbsolutePath())) {
            TempFileImageInputStream.deleteStaleCacheFiles(cacheDir, STALE_CACHE_FILE_AGE_MS, System.currentTimeMillis());
        }
        return cacheDir;
    }

    /**
     * Wrap a sequential {@code InputStream} (typically a zip entry) in a seekable ImageIO stream.
     * <p>
     * A {@link MemoryCacheImageInputStream} keeps every byte it has read in 8 KiB heap blocks and
     * frees them only on {@code flushBefore()}, which the TIFF readers never call. Most SAR
     * GeoTIFFs keep their IFD at the end of the file, so the first read pulls the whole raster
     * through the cache and the heap then holds the entire band for the life of the product: an
     * S1 IW GRD band from a DEFLATED SAFE zip is 855 MB, i.e. 104,397 {@code byte[8192]} per band
     * (heap dump of the grd_tc efficiency run). Bands that are not small are therefore cached in a
     * temporary file instead ({@link TempFileImageInputStream}: same bytes, a 256 KiB heap buffer).
     * <p>
     * The returned stream owns {@code inStream}: closing it closes the source too (the JDK cache streams do not, which
     * left a zip entry or file handle open until GC).
     */
    public static ImageInputStream createImageInputStream(final InputStream inStream, final Dimension bandDimensions) throws IOException {
        return createImageInputStream(inStream, bandDimensions, null, false);
    }

    /**
     * As {@link #createImageInputStream(InputStream, Dimension)}; {@code name} is only used in log
     * messages, and {@code preferFileCache} asks for the temporary-file cache whatever the band size.
     */
    public static ImageInputStream createImageInputStream(final InputStream inStream, final Dimension bandDimensions,
                                                          final String name, final boolean preferFileCache) throws IOException {
        final Runtime rt = Runtime.getRuntime();
        final long available = rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
        return createImageInputStream(inStream, bandDimensions, name, preferFileCache, rt.maxMemory(), available,
                ImageIOFile::createCacheDir);
    }

    /** Supplies the cache directory; package-private so tests can use a temp folder or fail. */
    interface CacheDirProvider {
        File get() throws IOException;
    }

    static ImageInputStream createImageInputStream(final InputStream inStream, final Dimension bandDimensions,
                                                   final String name, final boolean preferFileCache,
                                                   final long maxMemoryBytes, final long availableMemoryBytes,
                                                   final CacheDirProvider cacheDirProvider) throws IOException {
        if (preferFileCache || useFileCache(bandDimensions, maxMemoryBytes, availableMemoryBytes)) {
            final String label = (name != null ? name : "image stream") + " (estimated "
                    + estimatedBytes(bandDimensions) / MB + " MB)";
            try {
                final File cacheDir = cacheDirProvider.get();
                final long usable = cacheDir.getUsableSpace();
                if (enoughDiskSpace(usable, estimatedBytes(bandDimensions))) {
                    final TempFileImageInputStream fileCached =
                            new TempFileImageInputStream(inStream, cacheDir).closingSource(); // owns the source
                    SystemUtils.LOG.info("Caching " + label + " in temporary file " + fileCached.getCacheFile());
                    return fileCached;
                }
                SystemUtils.LOG.warning("Only " + usable / MB + " MB free in " + cacheDir + ": caching " + label
                        + " in memory");
            } catch (IOException | IllegalArgumentException e) {
                SystemUtils.LOG.warning("Temporary image cache file unavailable (" + e.getMessage()
                        + "): caching " + label + " in memory");
            }
        }
        return new MemoryCacheImageInputStream(inStream) {
            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    inStream.close(); // the JDK cache leaves its source open: a file handle until GC (review)
                }
            }
        };
    }

    private static final long MB = 1024L * 1024L;
    /** Largest share of the max heap a single band may occupy in a MemoryCacheImageInputStream. */
    static final int MEMORY_CACHE_HEAP_FRACTION = 16;
    /**
     * Largest band kept in a MemoryCacheImageInputStream whatever the heap: the cache is never
     * freed while the product is open and duplicates what the tile cache already holds decoded,
     * while reading through the temp file costs ~12% more time on the first pass over an S1 GRD band.
     */
    static final long MAX_MEMORY_CACHE_BYTES = 256 * MB;
    /** Free space kept on the cache disk on top of the band's estimated size. */
    static final long DISK_SPACE_MARGIN_BYTES = 256 * MB;
    /** Bytes per pixel assumed when the sample type is not yet known (complex int16 / float32). */
    private static final long ASSUMED_BYTES_PER_PIXEL = 4L;

    static long estimatedBytes(final Dimension bandDimensions) {
        return bandDimensions == null ? 0L
                : (long) bandDimensions.width * bandDimensions.height * ASSUMED_BYTES_PER_PIXEL;
    }

    /**
     * True when a band of the given dimensions should be cached on disk rather than in heap:
     * always when {@code s1tbx.readers.useFileCache} is set or less than 100 MB of the max heap is
     * available, otherwise when its estimated size exceeds 1/{@value #MEMORY_CACHE_HEAP_FRACTION}
     * of the max heap or {@link #MAX_MEMORY_CACHE_BYTES}.
     */
    static boolean useFileCache(final Dimension bandDimensions, final long maxMemoryBytes,
                                final long availableMemoryBytes) {
        if (useFileCache || availableMemoryBytes < 100L * MB) {
            return true;
        }
        if (bandDimensions == null) {
            return false;
        }
        return estimatedBytes(bandDimensions) > Math.min(maxMemoryBytes / MEMORY_CACHE_HEAP_FRACTION,
                MAX_MEMORY_CACHE_BYTES);
    }

    static boolean enoughDiskSpace(final long usableBytes, final long estimatedBytes) {
        return usableBytes >= estimatedBytes + DISK_SPACE_MARGIN_BYTES;
    }
}
