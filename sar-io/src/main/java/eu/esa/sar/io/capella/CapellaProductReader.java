/*
 * Copyright (C) 2021 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.capella;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.GeoTiffCacheSupport;
import eu.esa.sar.commons.io.ImageIOFile;
import eu.esa.sar.commons.io.SARProductReaderPlugIn;
import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.io.DataCache;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;

import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import java.awt.*;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;


/**
 * The product reader for Capella products.
 */
public class CapellaProductReader extends SARReader {

    private CapellaProductDirectory dataDir;
    private final DataCache cache;
    private final GeoTiffCacheSupport cacheSupport = new GeoTiffCacheSupport();
    private final SARProductReaderPlugIn readerPlugIn;

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    public CapellaProductReader(final SARProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
        this.cache = new DataCache();
        this.readerPlugIn = readerPlugIn;
    }

    @Override
    public void close() throws IOException {
        cacheSupport.dispose();
        if (dataDir != null) {
            dataDir.close();
            dataDir = null;
        }
        super.close();
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     *
     * @throws IOException if an I/O error occurs
     */
    @Override
    protected Product readProductNodesImpl() throws IOException {
        try {
            Object input = getInput();
            if (input instanceof InputStream) {
                throw new IOException("InputStream not supported");
            }

            final Path path = getPathFromInput(input);
            File metadataFile = readerPlugIn.findMetadataFile(path);

            dataDir = new CapellaProductDirectory(metadataFile);
            dataDir.readProductDirectory();
            final Product product = dataDir.createProduct();

            addCommonSARMetadata(product);
            product.getGcpGroup();
            product.setFileLocation(metadataFile);
            product.setProductReader(this);

            registerCacheBands(product);

            return product;
        } catch (Throwable e) {
            handleReaderException(e);
        }
        return null;
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY,
                                          int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY,
                                          Band destBand,
                                          int destOffsetX, int destOffsetY,
                                          int destWidth, int destHeight,
                                          ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        if (dataDir == null) {
            return;
        }

        if (cacheSupport.isActive() && sourceStepX == 1 && sourceStepY == 1) {
            cacheSupport.readFromCache(destBand.getName(), destOffsetX, destOffsetY,
                    destWidth, destHeight, destBuffer);
            return;
        }

        final int[] srcArray;
        final ImageIOFile.BandInfo bandInfo = dataDir.getBandInfo(destBand);

        final Rectangle destRect = new Rectangle(destOffsetX, destOffsetY, destWidth, destHeight);
        // keyed per sample (I and Q differ), full resolution only: a key without the step returned the full-resolution
        // tile for a stepped read of the same rectangle
        final DataCache.DataKey datakey = sourceStepX == 1 && sourceStepY == 1
                ? new DataCache.DataKey(bandInfo.img, destRect, bandInfo.bandSampleOffset) : null;
        DataCache.Data cachedData = datakey == null ? null : cache.get(datakey);
        if (cachedData != null && cachedData.valid) {
            srcArray = cachedData.intArray;
        } else {
            cachedData = readRect(datakey, bandInfo, sourceOffsetX, sourceOffsetY, sourceStepX, sourceStepY, destRect);

            srcArray = cachedData.intArray;
        }

        final boolean isSLC = dataDir.isSLC();
        final boolean isImaginary = destBand.getUnit().contains(Unit.IMAGINARY);
        final float nodatavalue = (float)destBand.getNoDataValue();
        final double scaleFactor = dataDir.getScaleFactor();
        final float[] elems = (float[]) destBuffer.getElems();
        final int numElems = elems.length;

        if (isSLC) {
            for (int i = 0; i < numElems; ++i) {

                // little-endian CInt16 sample packed as one int: I in the low 16 bits, Q in the high 16 bits
                // (same layout as Sentinel-1; review B1)
                if (isImaginary) {
                    elems[i] = (float) ((short) (srcArray[i] >> 16) * scaleFactor);
                } else {
                    elems[i] = (float) ((short) (srcArray[i] & 0xffff) * scaleFactor);
                }
            }
        } else {
            for (int i = 0; i < numElems; ++i) {
                if (srcArray[i] != nodatavalue) {
                    final double scaledDN = srcArray[i] * scaleFactor;
                    elems[i] = (float) (scaledDN * scaledDN);
                } else {
                    elems[i] = nodatavalue;
                }
            }
        }
    }

    private void registerCacheBands(final Product product) throws IOException {
        final boolean isSLC = dataDir.isSLC();
        final double scaleFactor = dataDir.getScaleFactor();

        for (Band band : product.getBands()) {
            final ImageIOFile.BandInfo bandInfo = dataDir.getBandInfo(band);
            if (bandInfo == null) {
                continue;
            }
            final float nodata = (float) band.getNoDataValue();
            final GeoTiffCacheSupport.TileDecoder decoder;
            if (isSLC) {
                final boolean isImaginary = band.getUnit() != null && band.getUnit().contains(Unit.IMAGINARY);
                decoder = (raw, n, dest) -> {
                    final float[] elems = (float[]) dest.getElems();
                    // I = low 16 bits, Q = high 16 bits (see readBandRasterDataImpl)
                    if (isImaginary) {
                        for (int i = 0; i < n; ++i) {
                            elems[i] = (float) ((short) (raw[i] >> 16) * scaleFactor);
                        }
                    } else {
                        for (int i = 0; i < n; ++i) {
                            elems[i] = (float) ((short) (raw[i] & 0xffff) * scaleFactor);
                        }
                    }
                };
            } else {
                decoder = (raw, n, dest) -> {
                    final float[] elems = (float[]) dest.getElems();
                    for (int i = 0; i < n; ++i) {
                        if (raw[i] != nodata) {
                            final double scaledDN = raw[i] * scaleFactor;
                            elems[i] = (float) (scaledDN * scaledDN);
                        } else {
                            elems[i] = nodata;
                        }
                    }
                };
            }
            cacheSupport.registerBand(band.getName(), bandInfo.img, bandInfo.imageID,
                    bandInfo.bandSampleOffset, decoder);
        }
        cacheSupport.init(product);
    }

    private synchronized DataCache.Data readRect(final DataCache.DataKey datakey, final ImageIOFile.BandInfo bandInfo,
                                                 int sourceOffsetX, int sourceOffsetY, int sourceStepX, int sourceStepY,
                                                 final Rectangle destRect) throws IOException {
        try {
            final ImageReader imageReader = bandInfo.img.getReader();
            final ImageReadParam readParam = imageReader.getDefaultReadParam();
            if (sourceStepX == 1 && sourceStepY == 1) {
                readParam.setSourceRegion(destRect);
            }
            readParam.setSourceSubsampling(sourceStepX, sourceStepY, sourceOffsetX % sourceStepX, sourceOffsetY % sourceStepY);
            final RenderedImage subsampledImage = imageReader.readAsRenderedImage(0, readParam);

            final Raster data = subsampledImage.getData(destRect);

            final SampleModel sampleModel = data.getSampleModel();
            final int destWidth = Math.min((int) destRect.getWidth(), sampleModel.getWidth());
            final int destHeight = Math.min((int) destRect.getHeight(), sampleModel.getHeight());

            final int length = destWidth * destHeight;
            final int[] srcArray = new int[length];
            sampleModel.getSamples(0, 0, destWidth, destHeight, bandInfo.bandSampleOffset, srcArray, data.getDataBuffer());

            DataCache.Data cachedData = new DataCache.Data(srcArray);
            if (datakey != null) {
                cache.put(datakey, cachedData);
            }
            return cachedData;
        } catch (Exception e) {
            // review X3: a zero array was returned (and cached as valid for Spacety/Gaofen-3)
            throw new IOException("Error reading " + bandInfo.img.getName() + " at " + destRect + ": " + e, e);
        }
    }
}
