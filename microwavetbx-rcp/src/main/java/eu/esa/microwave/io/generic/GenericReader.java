/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.microwave.io.generic;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.microwave.dat.dialogs.GenericBinaryDialog;
import eu.esa.sar.commons.io.FileImageInputStreamExtImpl;
import org.esa.snap.core.dataio.AbstractProductReader;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.ui.ModalDialog;

import javax.imageio.stream.ImageInputStream;
import java.awt.EventQueue;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Reads a raw binary raster of real samples, band sequential (BSQ), whose layout the user describes.
 * <p>
 * The layout comes, in this order, from {@link #setParameters}, from a {@code <file>.properties} beside the data
 * (see {@link GenericBinaryParameters}), or in the Desktop from the Generic Binary dialog.
 * <p>
 * Fixed here: every band of a multi-band file was read at the offset of band 1; offsets were int products and
 * wrapped past 2^31 samples (a negative seek, or the wrong lines, for files over 2 GB); a 32-bit complex pixel was
 * taken for 4 bytes, not 8; the complex reader's close() threw a NullPointerException and left the file open; with
 * a step in x every sample was its own seek; and outside the Desktop the product was 0 x 0, without an error.
 */
public class GenericReader extends AbstractProductReader {

    static final String PREFERENCES_PREFIX = "generic.binary.";

    private GenericBinaryParameters params;
    private ImageInputStream imageInputStream;

    /** Per band: its index in the file, and its component (0: the real part or the sample, 1: the imaginary). */
    private final Map<Band, int[]> bandLayout = new HashMap<>();

    /** The raw lines of the last region read, kept for the other part of an i/q pair. */
    private RawRegion lastRegion;

    public GenericReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    /** The layout to read with: the dialog and the properties file are then not used. */
    public void setParameters(final GenericBinaryParameters params) {
        this.params = params == null ? null : params.copy();
    }

    protected boolean isComplex() {
        return false;
    }

    protected String getProductType() {
        return "Generic";
    }

    protected String getHelpId() {
        return "importGenericBinary";
    }

    protected String getPreferencesPrefix() {
        return PREFERENCES_PREFIX;
    }

    @Override
    protected Product readProductNodesImpl() throws IOException {
        final Path inputPath = ReaderUtils.getPathFromInput(getInput());
        if (inputPath == null) {
            throw new IOException("The generic binary reader reads a file, not " + getInput());
        }
        final File inputFile = inputPath.toFile();

        if (params == null) {
            params = obtainParameters(inputFile);
        }
        params.validate(inputFile, isComplex());

        final ProductSubsetDef subsetDef = getSubsetDef();
        if (isSubset(subsetDef)) {
            // The product was made full size while the base class added the subset's offsets and steps to every
            // read: a subset (the Read operator's region, Open Product's advanced options) was shifted data. The
            // full product is read by a reader of its own and cut by the subset builder, which owns it.
            final GenericReader fullReader = (GenericReader) getReaderPlugIn().createReaderInstance();
            fullReader.setParameters(params);
            final Product full = fullReader.readProductNodes(getInput(), null);
            try {
                return ProductSubsetBuilder.createProductSubset(full, true, subsetDef, full.getName(),
                        full.getDescription());
            } catch (IOException | RuntimeException e) {
                full.dispose();
                throw e;
            }
        }

        final Product product = new Product(inputPath.getFileName().toString(), getProductType(),
                params.width, params.height);
        product.setFileLocation(inputFile);
        createBands(product);
        addMetaData(product, inputFile);

        imageInputStream = FileImageInputStreamExtImpl.createInputStream(inputFile);
        imageInputStream.setByteOrder(params.byteOrder);

        product.setProductReader(this);
        product.setModified(false);
        return product;
    }

    private static boolean isSubset(final ProductSubsetDef def) {
        return def != null && (def.getSubsetRegion() != null || def.getRegionMap() != null
                || def.getSubSamplingX() > 1 || def.getSubSamplingY() > 1 || def.getNodeNames() != null
                || def.getSubsetPolygon() != null);
    }

    /** The layout from the properties file beside the data, else (in the Desktop) from the dialog. */
    private GenericBinaryParameters obtainParameters(final File file) throws IOException {
        final File sidecar = GenericBinaryParameters.sidecarOf(file);
        if (sidecar != null) {
            return GenericBinaryParameters.read(sidecar);
        }
        if (!isDesktopRunning()) {
            throw new IOException("The layout of " + file.getName() + " is unknown: describe it in "
                    + file.getName() + ".properties (width, height, bands, dataType, headerBytes, byteOrder)");
        }
        final GenericBinaryParameters p = askParameters(file, isComplex(), getHelpId(), getPreferencesPrefix());
        if (p == null) {
            throw new IOException("Import cancelled");
        }
        return p;
    }

    /**
     * A dialog can be shown: the Desktop runs and its window is up. SnapApp.getDefault() is not null in tests and
     * gpt (outside NetBeans it makes a new SnapApp at each call), so the application is looked up, not made.
     */
    static boolean isDesktopRunning() {
        if (java.awt.GraphicsEnvironment.isHeadless()) {
            return false;
        }
        try {
            final SnapApp app = org.openide.util.Lookup.getDefault().lookup(SnapApp.class);
            if (app == null) {
                return false;
            }
            final java.awt.Frame frame = app.getMainFrame();
            return frame != null && frame.isShowing();
        } catch (RuntimeException | LinkageError e) { // gpt without the rcp classes
            return false;
        }
    }

    /**
     * Shows the layout dialog on the event dispatch thread, with the values used last; null when it is cancelled.
     * A Read node of a graph asked from a GPF thread.
     */
    public static GenericBinaryParameters askParameters(final File file, final boolean complex, final String helpId,
                                                        final String prefsPrefix) throws IOException {
        final AtomicReference<GenericBinaryParameters> result = new AtomicReference<>();
        final Runnable ask = () -> {
            final GenericBinaryParameters defaults = new GenericBinaryParameters();
            if (complex) {
                defaults.dataType = ProductData.TYPE_FLOAT32;
            }
            final GenericBinaryParameters last = GenericBinaryParameters.load(
                    SnapApp.getDefault().getPreferences(), prefsPrefix, defaults);
            final GenericBinaryDialog dialog = new GenericBinaryDialog(SnapApp.getDefault().getMainFrame(), helpId,
                    complex, file, last);
            if (dialog.show() == ModalDialog.ID_OK) {
                final GenericBinaryParameters p = dialog.getParameters();
                p.save(SnapApp.getDefault().getPreferences(), prefsPrefix);
                result.set(p);
            }
        };
        if (EventQueue.isDispatchThread()) {
            ask.run();
        } else {
            try {
                EventQueue.invokeAndWait(ask);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Import interrupted", e);
            } catch (InvocationTargetException e) {
                throw new IOException(e.getCause().getMessage(), e.getCause());
            }
        }
        return result.get();
    }

    protected void createBands(final Product product) {
        for (int b = 0; b < params.numBands; ++b) {
            final Band band = new Band("band" + (b + 1), params.dataType, params.width, params.height);
            product.addBand(band);
            bandLayout.put(band, new int[]{b, 0});
        }
    }

    /** Registers a band of the file: its index and its component (0 or, for the imaginary part, 1). */
    protected void addBandLayout(final Band band, final int bandIndex, final int component) {
        bandLayout.put(band, new int[]{bandIndex, component});
    }

    private void addMetaData(final Product product, final File inputFile) throws IOException {
        final MetadataElement root = product.getMetadataRoot();
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);


        // only the metadata of this file: any metadata.xml of the folder was taken, of another product too
        final File metadataFile = new File(FileUtils.exchangeExtension(inputFile.getAbsolutePath(), ".xml"));
        if (metadataFile.isFile() && !metadataFile.equals(inputFile)) {
            if (!AbstractMetadataIO.Load(product, absRoot, metadataFile)) {
                SystemUtils.LOG.warning(metadataFile.getName() + " could not be read: its metadata is not used");
            }
            final int w = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line, AbstractMetadata.NO_METADATA);
            final int h = absRoot.getAttributeInt(AbstractMetadata.num_output_lines, AbstractMetadata.NO_METADATA);
            // the header's 99999 is no size: it was reported as one
            if (w != AbstractMetadata.NO_METADATA && h != AbstractMetadata.NO_METADATA
                    && (w != params.width || h != params.height)) {
                SystemUtils.LOG.warning(metadataFile.getName() + " describes " + w + " x " + h + " pixels, the raster is "
                        + params.width + " x " + params.height + ": the raster size is kept");
            }
        }
        // what the reader knows wins over the XML, which overwrote these when they were set before it
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, product.getName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, product.getProductType());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, isComplex() ? "COMPLEX" : "DETECTED");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, params.width);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, params.height);
    }

    @Override
    public void close() throws IOException {
        synchronized (this) { // readRegion holds the lock: the stream was nulled under a running read
            closeStream();
        }
        super.close();
    }

    private void closeStream() throws IOException {
        try {
            if (imageInputStream != null) {
                imageInputStream.close();
                imageInputStream = null;
            }
        } finally {
            lastRegion = null;
        }
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        final int[] layout = bandLayout.get(destBand);
        if (layout == null) {
            throw new IOException("Band " + destBand.getName() + " is not a band of the file");
        }
        final boolean complex = isComplex();
        final int elemSize = ProductData.getElemSize(params.dataType);
        final int pixelBytes = params.bytesPerPixel(complex);
        final int lineBytes = sourceWidth * pixelBytes;
        final int numLines = (sourceHeight + sourceStepY - 1) / sourceStepY;

        final byte[][] lines = readRegion(layout[0], sourceOffsetX, sourceOffsetY, sourceWidth, sourceStepY,
                numLines, lineBytes, pm);

        final int componentOffset = layout[1] * elemSize;
        int destPos = 0;
        for (int l = 0; l < numLines && l < destHeight; l++) {
            final ByteBuffer buf = ByteBuffer.wrap(lines[l]).order(params.byteOrder);
            for (int x = 0, n = 0; x < sourceWidth && n < destWidth; x += sourceStepX, n++) {
                setElem(destBuffer, destPos++, buf, x * pixelBytes + componentOffset, params.dataType);
            }
        }
    }

    /**
     * The raw lines of a region, one read per line (the whole span, also with a step in x). For complex data the
     * region is kept: the i and q bands of a tile read the same bytes, which were read twice.
     */
    private synchronized byte[][] readRegion(final int bandIndex, final int x0, final int y0, final int width,
                                             final int stepY, final int numLines, final int lineBytes,
                                             final ProgressMonitor pm) throws IOException {
        if (imageInputStream == null) {
            throw new IOException("The reader is closed");
        }
        final RawRegion key = new RawRegion(bandIndex, x0, y0, width, stepY, numLines);
        if (lastRegion != null && lastRegion.sameAs(key)) {
            final byte[][] lines = lastRegion.lines;
            lastRegion = null; // the other part of the pair has it now
            return lines;
        }
        final int pixelBytes = params.bytesPerPixel(isComplex());
        final long bandOffset = params.headerBytes
                + (long) bandIndex * params.width * params.height * pixelBytes;
        final byte[][] lines = new byte[numLines][];
        pm.beginTask("Reading " + numLines + " lines", numLines);
        try {
            for (int l = 0; l < numLines; l++) {
                final long y = y0 + (long) l * stepY;
                imageInputStream.seek(bandOffset + (y * params.width + x0) * pixelBytes);
                lines[l] = new byte[lineBytes];
                imageInputStream.readFully(lines[l], 0, lineBytes);
                pm.worked(1);
            }
        } finally {
            pm.done();
        }
        if (isComplex()) {
            key.lines = lines;
            lastRegion = key;
        }
        return lines;
    }

    private static void setElem(final ProductData dest, final int index, final ByteBuffer buf, final int offset,
                                final int dataType) {
        switch (dataType) {
            case ProductData.TYPE_INT8:
                dest.setElemIntAt(index, buf.get(offset));
                break;
            case ProductData.TYPE_UINT8:
                dest.setElemIntAt(index, buf.get(offset) & 0xFF);
                break;
            case ProductData.TYPE_INT16:
                dest.setElemIntAt(index, buf.getShort(offset));
                break;
            case ProductData.TYPE_UINT16:
                dest.setElemIntAt(index, buf.getShort(offset) & 0xFFFF);
                break;
            case ProductData.TYPE_INT32:
                dest.setElemIntAt(index, buf.getInt(offset));
                break;
            case ProductData.TYPE_UINT32:
                dest.setElemUIntAt(index, buf.getInt(offset) & 0xFFFFFFFFL);
                break;
            case ProductData.TYPE_FLOAT32:
                dest.setElemFloatAt(index, buf.getFloat(offset));
                break;
            case ProductData.TYPE_FLOAT64:
                dest.setElemDoubleAt(index, buf.getDouble(offset));
                break;
            default: // the buffer was left at 0
                throw new IllegalStateException("Unsupported data type " + ProductData.getTypeString(dataType));
        }
    }

    private static final class RawRegion {
        final int[] key;
        byte[][] lines;

        RawRegion(final int... key) {
            this.key = key;
        }

        boolean sameAs(final RawRegion other) {
            return Arrays.equals(key, other.key);
        }
    }

    /** The layout being read; null before the product is read. */
    protected GenericBinaryParameters getLayout() {
        return params;
    }
}
