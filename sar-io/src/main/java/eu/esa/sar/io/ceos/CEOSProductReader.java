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
package eu.esa.sar.io.ceos;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.VirtualDir;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.io.IOException;
import java.nio.file.Path;

/**
 * The product reader for Radarsat products.
 */
public abstract class CEOSProductReader extends SARReader {

    private VirtualDir productDir = null;
    protected CEOSProductDirectory dataDir = null;

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    protected CEOSProductReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    protected abstract CEOSProductDirectory createProductDirectory(final VirtualDir productDir);

    /**
     * Closes the access to all currently opened resources such as file input streams and all resources of this children
     * directly owned by this reader. Its primary use is to allow the garbage collector to perform a vanilla job.
     * <p/>
     * <p>This method should be called only if it is for sure that this object instance will never be used again. The
     * results of referencing an instance of this class after a call to <code>close()</code> are undefined.
     * <p/>
     * <p>Overrides of this method should always call <code>super.close();</code> after disposing this instance.
     *
     * @throws java.io.IOException if an I/O error occurs
     */
    @Override
    public void close() throws IOException {
        try {
            releaseFiles();
        } finally {
            super.close();
        }
    }

    /**
     * Closes the image files and the product's VirtualDir (an open ZipFile for a zipped product), which close() used
     * to leave open (review X6). Safe on a partly built directory.
     */
    private void releaseFiles() throws IOException {
        IOException failure = null;
        if (dataDir != null) {
            try {
                dataDir.close();
            } catch (IOException e) {
                failure = e;
            } catch (RuntimeException e) {
                failure = new IOException(e); // a directory that failed before its image files were created
            }
            dataDir = null;
        }
        if (productDir != null) {
            productDir.close();
            productDir = null;
        }
        if (failure != null) {
            throw failure;
        }
    }

    /** Recorded so that close() releases it (an open ZipFile for a zipped product), also after a qualification check. */
    protected VirtualDir createProductDir(final Path inputPath) {
        if (productDir != null) {
            productDir.close();
        }
        productDir = ProductUtils.getProductVirtualDir(inputPath);
        return productDir;
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p/>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     *
     * @throws java.io.IOException if an I/O error occurs
     */
    @Override
    protected Product readProductNodesImpl() throws IOException {
        final Path inputPath = ReaderUtils.getPathFromInput(getInput());

        createProductDir(inputPath);

        Product product = null;
        try {
            dataDir = createProductDirectory(productDir);
            dataDir.readProductDirectory();
            product = dataDir.createProduct();
            product.setFileLocation(inputPath.toFile());

            setQuicklookBandName(product);
            addQuicklooks(product, productDir);

            product.getGcpGroup();
            product.setProductReader(this);
            product.setModified(false);
        } catch (Exception e) {
            try {
                releaseFiles(); // a failed open must not keep the product's files open (review X6)
            } catch (IOException | RuntimeException closeError) {
                e.addSuppressed(closeError);
            }
            handleReaderException(e);
        }

        return product;
    }

    protected void addQuicklooks(final Product product, final VirtualDir productDir) throws IOException {
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        try {
            final CEOSImageFile imageFile = dataDir.getImageFile(destBand);
            final int bitsPerSample = imageFile.getBitsPerSample();
            if (bitsPerSample == 8) {
                if (dataDir.isSLC()) {
                    boolean oneOf2 = destBand.getUnit().equals(Unit.REAL) || !destBand.getName().startsWith("q");

                    imageFile.readBandRasterDataSLCByte(sourceOffsetX, sourceOffsetY,
                            sourceWidth, sourceHeight,
                            sourceStepX, sourceStepY,
                            destWidth,
                            destBuffer, oneOf2, pm);

                } else {
                    imageFile.readBandRasterDataByte(sourceOffsetX, sourceOffsetY,
                            sourceWidth, sourceHeight,
                            sourceStepX, sourceStepY,
                            destWidth,
                            destBuffer, pm);
                }
            } else {
                if (dataDir.isSLC()) {
                    final boolean oneOf2 = destBand.getUnit().equals(Unit.REAL) || !destBand.getName().startsWith("q");
                    final int samplesPerGroup = imageFile.getSamplesPerDataGroup();
                    final int elemSize = (samplesPerGroup * ProductData.getElemSize(destBuffer.getType()));

                    imageFile.readBandRasterDataSLC(sourceOffsetX, sourceOffsetY,
                            sourceWidth, sourceHeight,
                            sourceStepX, sourceStepY,
                            destWidth,
                            destBuffer, oneOf2, elemSize);

                } else {
                    imageFile.readBandRasterDataShort(sourceOffsetX, sourceOffsetY,
                            sourceWidth, sourceHeight,
                            sourceStepX, sourceStepY,
                            destWidth,
                            destBuffer, pm);
                }
            }

        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // review B21: swallowed, every read error became an all-zero tile
            throw new IOException("CEOS read of " + destBand.getName() + " failed: " + e, e);
        }
    }
}
