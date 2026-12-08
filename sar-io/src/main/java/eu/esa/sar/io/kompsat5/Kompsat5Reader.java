/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.io.kompsat5;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.runtime.internal.IOHelper;
import eu.esa.sar.commons.io.AbstractProductDirectory;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.quicklooks.Quicklook;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;

/**
 */
public class Kompsat5Reader extends SARReader {

    private final Kompsat5ReaderPlugIn readerPlugIn;

    private enum Formats {HDF, GEOTIFF}

    private Formats format;
    private K5Format k5Reader;

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    public Kompsat5Reader(final Kompsat5ReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
        this.readerPlugIn = readerPlugIn;
    }

    private static Formats determineFormat(final Path inputFile) {
        final String name = inputFile.getFileName().toString().toLowerCase();
        if (name.endsWith(".h5"))
            return Formats.HDF;
        if(name.endsWith(".tif"))
            return Formats.GEOTIFF;

        final Collection<Path> files = IOHelper.listFiles(inputFile.getParent());
        if(files != null) {
            for(Path file : files) {
                String filename = file.getFileName().toString().toLowerCase();
                if(filename.endsWith(".h5"))
                    return Formats.HDF;
                if(filename.endsWith(".tif"))
                    return Formats.GEOTIFF;
            }
        }
        return Formats.GEOTIFF;
    }

    private static Path findProductFile(final Formats format, final Path inputFile) {
        final String name = inputFile.getFileName().toString().toLowerCase();
        if (format.equals(Formats.HDF) && name.endsWith(".h5"))
            return inputFile;
        if(format.equals(Formats.GEOTIFF) && name.endsWith(".tif"))
            return inputFile;

        final Collection<Path> files = IOHelper.listFiles(inputFile.getParent());
        if(files != null) {
            for(Path file : files) {
                String filename = file.getFileName().toString().toLowerCase();
                if(format.equals(Formats.HDF) && filename.endsWith(".h5"))
                    return file;
                if(format.equals(Formats.GEOTIFF) && filename.endsWith(".tif"))
                    return file;
            }
        }
        return inputFile;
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
            Path inputFile = getPathFromInput(getInput());

            if(Files.isDirectory(inputFile)) {
                inputFile = readerPlugIn.findMetadataFile(inputFile);
            }

            format = determineFormat(inputFile);
            inputFile = findProductFile(format, inputFile);

            if (format.equals(Formats.HDF)) {
                k5Reader = new K5HDF(readerPlugIn, this);
            } else {
                k5Reader = new K5GeoTiff(readerPlugIn, this);
            }

            final Product product = k5Reader.open(inputFile);
            setQuicklookBandName(product);
            if (product.getFileLocation() == null){
                product.setFileLocation(inputFile);
            }
            addQuicklook(product, Quicklook.DEFAULT_QUICKLOOK_NAME, getQuicklookFile(product));

            product.getGcpGroup();
            product.setModified(false);
            product.setProductReader(this);

            AbstractProductDirectory.updateProduct(product, null);

            return product;
        } catch (Exception e) {
            handleReaderException(e);
        }
        return null;
    }

    @Override
    public void close() throws IOException {
        k5Reader.close();
        super.close();
    }

    private static Path getQuicklookFile(final Product product) {
        final Path folder = product.getFileLocation().getParent();
        final Collection<Path> files = IOHelper.listFiles(folder);
        if(files != null) {
            for (Path file : files) {
                String name = file.getFileName().toString().toLowerCase();
                if (name.startsWith("k5_") && name.endsWith("ql.png")) {
                    return file;
                }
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

        k5Reader.readBandRasterDataImpl(sourceOffsetX, sourceOffsetY, sourceWidth, sourceHeight,
                                        sourceStepX, sourceStepY, destBand, destOffsetX,
                                        destOffsetY, destWidth, destHeight, destBuffer, pm);
    }
}
