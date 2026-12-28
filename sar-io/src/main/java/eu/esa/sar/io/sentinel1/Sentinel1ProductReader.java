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
package eu.esa.sar.io.sentinel1;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.GeoTiffCacheSupport;
import eu.esa.sar.commons.io.ImageIOFile;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.quicklooks.Quicklook;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;

import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import java.awt.Rectangle;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.SampleModel;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The product reader for Sentinel1 products.
 */
public class Sentinel1ProductReader extends SARReader {

    protected Sentinel1Directory dataDir = null;
    private final GeoTiffCacheSupport cacheSupport = new GeoTiffCacheSupport();

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    public Sentinel1ProductReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    /**
     * Closes the access to all currently opened resources such as file input streams and all resources of this children
     * directly owned by this reader. Its primary use is to allow the garbage collector to perform a vanilla job.
     * <p>
     * <p>This method should be called only if it is for sure that this object instance will never be used again. The
     * results of referencing an instance of this class after a call to <code>close()</code> are undefined.
     * <p>
     * <p>Overrides of this method should always call <code>super.close();</code> after disposing this instance.
     *
     * @throws java.io.IOException if an I/O error occurs
     */
    @Override
    public void close() throws IOException {
        cacheSupport.dispose();
        super.close();
        if (dataDir != null) {
            dataDir.close();
            dataDir = null;
        }
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     *
     * @throws java.io.IOException if an I/O error occurs
     */
    @Override
    protected Product readProductNodesImpl() throws IOException {

        try {
            Path inputPath = getPathFromInput(getInput());
            if(Files.isDirectory(inputPath)) {
                inputPath = inputPath.resolve(Sentinel1ProductReaderPlugIn.PRODUCT_HEADER_NAME);
            }
            if(!Files.exists(inputPath)) {
                throw new IOException(inputPath + " not found");
            }

            if (Sentinel1ProductReaderPlugIn.isLevel2(inputPath)) {
                dataDir = new Sentinel1Level2Directory(inputPath.toFile());
            } else if (Sentinel1ProductReaderPlugIn.isLevel1(inputPath)) {
                dataDir = new Sentinel1Level1Directory(inputPath.toFile());
            } else if (Sentinel1ProductReaderPlugIn.isLevel0(inputPath)) {
                dataDir = new Sentinel1Level0Directory(inputPath.toFile());
            }
            if (dataDir == null) {
                // Throws for a malformed product; if it doesn't, the level could not be
                // determined - fail cleanly instead of NPEing on dataDir below.
                Sentinel1ProductReaderPlugIn.validateInput(inputPath);
                throw new IOException("Unable to determine Sentinel-1 product level for " + inputPath);
            }
            dataDir.readProductDirectory();
            final Product product = dataDir.createProduct();
            product.setFileLocation(inputPath.toFile());
            product.setProductReader(this);
            if (dataDir instanceof Sentinel1Level2Directory) {
                ((Sentinel1Level2Directory) dataDir).addGeoCodingToBands(product);
            }
            addCommonSARMetadata(product);

            setQuicklookBandName(product);
            addQuicklook(product, Quicklook.DEFAULT_QUICKLOOK_NAME, getQuicklookFile());
            setBandGrouping(product);

            registerCacheBands(product);

            product.setModified(false);
            return product;
        } catch (Exception e) {
            handleReaderException(e);
        }

        return null;
    }

    private void setBandGrouping(final Product product) {
        MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        String mode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE);
        String productType = product.getProductType();
        if (productType.equals("SLC") && mode != null) {
            switch (mode) {
                case "IW":
                    product.setAutoGrouping("IW1:IW2:IW3");
                    break;
                case "EW":
                    product.setAutoGrouping("EW1:EW2:EW3:EW4:EW5");
                    break;
                case "WV":
                    product.setAutoGrouping("WV1:WV2");
                    break;
            }
        } else if(productType.equals("OCN")) {
            product.setAutoGrouping("owi:osw:rvl");
        }
    }

    private File getQuicklookFile() {
        if (dataDir instanceof Sentinel1Level1Directory) {
            Sentinel1Level1Directory level1Directory = (Sentinel1Level1Directory) dataDir;
            try {
                if(level1Directory.exists(level1Directory.getRootFolder() + "preview/quick-look.png")) {
                    return level1Directory.getFile(level1Directory.getRootFolder() + "preview/quick-look.png");
                }
            } catch (IOException e) {
                SystemUtils.LOG.severe("Unable to load quicklook " + level1Directory.getProductName());
            }
        }
        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {

        final ImageIOFile.BandInfo bandInfo = dataDir.getBandInfo(destBand);
        if (bandInfo != null && bandInfo.img != null) {
            if (cacheSupport.isActive() && sourceStepX == 1 && sourceStepY == 1) {
                cacheSupport.readFromCache(destBand.getName(), destOffsetX, destOffsetY,
                        destWidth, destHeight, destBuffer);
                return;
            }
            if (dataDir.isSLC()) {

                readSLCRasterBand(sourceOffsetX, sourceOffsetY, sourceStepX, sourceStepY,
                                  destBuffer, destOffsetX, destOffsetY, destWidth, destHeight, bandInfo);
            } else {
                bandInfo.img.readImageIORasterBand(sourceOffsetX, sourceOffsetY, sourceStepX, sourceStepY,
                                                   destBuffer, destOffsetX, destOffsetY, destWidth, destHeight,
                                                   bandInfo.imageID, bandInfo.bandSampleOffset);
            }
        } else if (dataDir instanceof Sentinel1Level2Directory) {

            final Sentinel1Level2Directory s1L1Dir = (Sentinel1Level2Directory) dataDir;
            if (s1L1Dir.getOCNReader() == null) {
                throw new IOException("Sentinel1OCNReader not found");
            }

            s1L1Dir.getOCNReader().readData(sourceOffsetX, sourceOffsetY, sourceWidth, sourceHeight,
                                            sourceStepX, sourceStepY, destBand, destOffsetX,
                                            destOffsetY, destWidth, destHeight, destBuffer);
        }
    }

    private void readSLCRasterBand(final int sourceOffsetX, final int sourceOffsetY,
                                  final int sourceStepX, final int sourceStepY,
                                  final ProductData destBuffer,
                                  final int destOffsetX, final int destOffsetY,
                                  int destWidth, int destHeight,
                                  final ImageIOFile.BandInfo bandInfo) throws IOException {

        final int length = destWidth * destHeight;
        final int[] srcArray;
        final Rectangle destRect = new Rectangle(destOffsetX, destOffsetY, destWidth, destHeight);

        final ImageReader imageReader = bandInfo.img.getReader();
        synchronized (imageReader) {
            srcArray = readRect(imageReader, sourceOffsetX, sourceOffsetY, sourceStepX, sourceStepY, destRect, length);
        }

        if (destBuffer.getElemSize() > 2) {
            final int[] destArray = (int[]) destBuffer.getElems();
            if (!bandInfo.isImaginary) {
                for (int i = 0; i < length; i++) {
                    destArray[i] = (short) srcArray[i];
                }
            } else {
                for (int i = 0; i < length; i++) {
                    destArray[i] = (short) (srcArray[i] >> 16);
                }
            }
        } else {
            final short[] destArray = (short[]) destBuffer.getElems();
            if (!bandInfo.isImaginary) {
                for (int i = 0; i < length; i++) {
                    destArray[i] = (short) srcArray[i];
                }
            } else {
                for (int i = 0; i < length; i++) {
                    destArray[i] = (short) (srcArray[i] >> 16);
                }
            }
        }
    }

    private static int[] readRect(final ImageReader imageReader,
                           int sourceOffsetX, int sourceOffsetY, int sourceStepX, int sourceStepY,
                           final Rectangle destRect, final int expectedLength) throws IOException {
        try {
            final ImageReadParam param = imageReader.getDefaultReadParam();
            param.setSourceSubsampling(sourceStepX, sourceStepY,
                    sourceOffsetX % sourceStepX,
                    sourceOffsetY % sourceStepY);
            param.setSourceRegion(destRect);

            final RenderedImage image = imageReader.readAsRenderedImage(0, param);
            final Raster data = image.getData(destRect);

            final DataBuffer dataBuffer = data.getDataBuffer();
            final SampleModel sampleModel = data.getSampleModel();
            final int w = data.getWidth();
            final int h = data.getHeight();
            final int[] srcArray = new int[w * h];
            sampleModel.getSamples(0, 0, w, h, 0, srcArray, dataBuffer);
            if (srcArray.length < expectedLength) {
                throw new IOException("short SLC read: " + w + " x " + h + " for " + destRect);
            }

            return srcArray;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // review X3: logged and returned zeros, so a failed read became a valid-looking black tile
            throw new IOException("Error reading SLC raster data at " + destRect + ": " + e, e);
        }
    }

    private void registerCacheBands(final Product product) throws IOException {
        if (!GeoTiffCacheSupport.USE_PRODUCT_CACHE) {
            // Cache disabled - skip the per-band registration and scene-dim probing.
            return;
        }
        if (dataDir instanceof Sentinel1Level2Directory) {
            return;
        }
        final boolean isSLC = dataDir.isSLC();

        for (Band band : product.getBands()) {
            final ImageIOFile.BandInfo bandInfo = dataDir.getBandInfo(band);
            if (bandInfo == null || bandInfo.img == null) {
                continue;
            }

            final GeoTiffCacheSupport.TileDecoder decoder;
            final int sampleOffset;
            if (isSLC) {
                // SLC reads one int32 sample at offset 0; I/Q split via bit shift.
                // Sharing offset 0 lets I and Q reuse the same cached tile.
                sampleOffset = 0;
                final boolean isImaginary = bandInfo.isImaginary;
                decoder = (raw, n, dest) -> {
                    final Object elems = dest.getElems();
                    if (elems instanceof int[]) {
                        final int[] out = (int[]) elems;
                        if (isImaginary) {
                            for (int i = 0; i < n; ++i) out[i] = (short) (raw[i] >> 16);
                        } else {
                            for (int i = 0; i < n; ++i) out[i] = (short) raw[i];
                        }
                    } else if (elems instanceof short[]) {
                        final short[] out = (short[]) elems;
                        if (isImaginary) {
                            for (int i = 0; i < n; ++i) out[i] = (short) (raw[i] >> 16);
                        } else {
                            for (int i = 0; i < n; ++i) out[i] = (short) raw[i];
                        }
                    }
                };
            } else {
                sampleOffset = bandInfo.bandSampleOffset;
                decoder = (raw, n, dest) -> {
                    final Object elems = dest.getElems();
                    if (elems instanceof int[]) {
                        System.arraycopy(raw, 0, elems, 0, n);
                    } else if (elems instanceof short[]) {
                        final short[] out = (short[]) elems;
                        for (int i = 0; i < n; ++i) out[i] = (short) raw[i];
                    } else if (elems instanceof float[]) {
                        final float[] out = (float[]) elems;
                        for (int i = 0; i < n; ++i) out[i] = raw[i];
                    } else if (elems instanceof double[]) {
                        final double[] out = (double[]) elems;
                        for (int i = 0; i < n; ++i) out[i] = raw[i];
                    } else {
                        for (int i = 0; i < n; ++i) dest.setElemDoubleAt(i, raw[i]);
                    }
                };
            }
            // SLC's existing readRect hardcodes sampleOffset=0, so force imageID=0
            // to keep I/Q sharing a single cached tile.
            final int effectiveImageID = isSLC ? 0 : bandInfo.imageID;
            cacheSupport.registerBand(band.getName(), bandInfo.img, effectiveImageID,
                    sampleOffset, decoder);
        }
        cacheSupport.init(product);
    }
}
