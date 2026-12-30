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
package eu.esa.sar.utilities.gpf;

import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.SubProgressMonitor;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductIOPlugInManager;
import org.esa.snap.core.dataio.ProductSubsetBuilder;
import org.esa.snap.core.dataio.ProductSubsetDef;
import org.esa.snap.core.dataio.ProductWriter;
import org.esa.snap.core.dataio.ProductWriterPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.subset.PixelSubsetRegion;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.io.FileUtils;

import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Splits a product into pieces, each written to a file of its own: file_1, file_2, ... row by row. The pieces cover
 * the whole scene; with an overlap each reaches that many pixels into its neighbours, within the scene.
 * <p>
 * The pieces are written one after the other when the operator is executed (in gpt, and in a graph before its tiles
 * are computed), each as a subset of the source with all its bands, tie-point grids, masks and metadata. Only one
 * writer is open at a time, and each piece reads only its own part of the source. The target product passes the
 * source's bands through, so that another node may follow.
 */
@OperatorMetadata(alias = "TileWriter",
        authors = "Jun Lu, Luis Veci",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        version = "1.0",
        description = "Writes a data product in pieces, each to a file of its own.",
        autoWriteDisabled = true,
        category = "Tools")
public class TileWriterOp extends Operator {

    @TargetProduct
    private Product targetProduct;

    @SourceProduct(alias = "source", description = "The source product to be written.")
    private Product sourceProduct;

    @Parameter(description = "The output file to which the data product is written; the pieces are named after it.",
            notNull = true)
    private File file;

    @Parameter(defaultValue = ProductIO.DEFAULT_FORMAT_NAME, notNull = true,
            description = "The name of the output file format.")
    private String formatName;

    @Parameter(defaultValue = "Tiles", valueSet = {"Tiles", "Pixels"}, label = "Division by",
            description = "How to divide the tiles")
    private String divisionBy = "Tiles";

    @Parameter(defaultValue = "4", valueSet = {"2", "4", "9", "16", "36", "64", "100", "256"},
            description = "The number of output tiles")
    private String numberOfTiles = "4";

    @Parameter(description = "Tile pixel width", label = "Pixel width", defaultValue = "200", interval = "[1, *)")
    private int pixelSizeX = 200;

    @Parameter(description = "Tile pixel height", label = "Pixel height", defaultValue = "200", interval = "[1, *)")
    private int pixelSizeY = 200;

    @Parameter(description = "Pixels each piece reaches into its neighbours", label = "Overlap", defaultValue = "0",
            interval = "[0, *)")
    private int overlap = 0;

    /** The most pieces: a pixel size of 1 asked for one product per pixel. */
    static final int MAX_PIECES = 10000;

    private List<Rectangle> regions;
    private String extension;
    private String baseName;
    private boolean written;

    @Override
    public void initialize() throws OperatorException {
        if (file == null) {
            throw new OperatorException("No output file is given");
        }
        if (overlap < 0) {
            throw new OperatorException("The overlap must not be negative: " + overlap);
        }
        final ProductWriter writer = ProductIO.getProductWriter(formatName);
        if (writer == null) {
            throw new OperatorException("No data product writer for the '" + formatName + "' format available");
        }
        if (sourceProduct.isMultiSize()) {
            // one pixel region would cut the bands of other sizes wrongly: each piece got all of a smaller band
            throw new OperatorException("TileWriter cannot divide a product with bands of different sizes: "
                    + "resample it to one size first");
        }
        final String[] formatExtensions = writer.getWriterPlugIn().getDefaultFileExtensions();
        extension = extension(file, formatExtensions);
        baseName = baseName(file, formatExtensions);
        regions = regions(sourceProduct.getSceneRasterWidth(), sourceProduct.getSceneRasterHeight());

        // the bands pass through: the target is another product, which the framework may dispose
        targetProduct = new Product(sourceProduct.getName(), sourceProduct.getProductType(),
                sourceProduct.getSceneRasterWidth(), sourceProduct.getSceneRasterHeight());
        for (Band band : sourceProduct.getBands()) {
            ProductUtils.copyBand(band.getName(), sourceProduct, targetProduct, true);
        }
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);
    }

    /** The pieces' regions, row by row, covering the scene; each with the overlap, cut at the scene's edges. */
    List<Rectangle> regions(final int w, final int h) {
        final int cols, rows;
        final boolean byTiles = "Tiles".equals(divisionBy);
        if (byTiles) {
            final int n;
            try {
                n = Integer.parseInt(numberOfTiles.trim());
            } catch (NumberFormatException e) {
                throw new OperatorException("The number of tiles is not a number: " + numberOfTiles);
            }
            if (n < 1) {
                throw new OperatorException("The number of tiles must be positive: " + n);
            }
            // the most square grid of n pieces, the longer side across the longer side of the image
            int small = (int) Math.sqrt(n);
            while (n % small != 0) {
                small--;
            }
            final int large = n / small;
            cols = w >= h ? large : small;
            rows = w >= h ? small : large;
            if (cols > w || rows > h) {
                throw new OperatorException("A " + w + " x " + h + " product cannot be divided into " + n + " tiles");
            }
        } else {
            if (pixelSizeX < 1 || pixelSizeY < 1) {
                throw new OperatorException("The tile size must be positive: " + pixelSizeX + " x " + pixelSizeY);
            }
            cols = (int) ((w + (long) pixelSizeX - 1) / pixelSizeX);
            rows = (int) ((h + (long) pixelSizeY - 1) / pixelSizeY);
        }
        if ((long) rows * cols > MAX_PIECES) {
            throw new OperatorException(String.format(Locale.ROOT, "A %d x %d product would be cut into %d pieces; "
                    + "at most %d are written: choose larger pieces", w, h, (long) rows * cols, MAX_PIECES));
        }
        if (overlap >= Math.max(w, h)) {
            throw new OperatorException("The overlap " + overlap + " is not smaller than the product, " + w + " x " + h);
        }
        final List<Rectangle> list = new ArrayList<>(rows * cols);
        for (int r = 0; r < rows; ++r) {
            final int y0 = byTiles ? (int) ((long) r * h / rows) : (int) Math.min(h, (long) r * pixelSizeY);
            final int y1 = byTiles ? (int) ((long) (r + 1) * h / rows) : (int) Math.min(h, (long) y0 + pixelSizeY);
            for (int c = 0; c < cols; ++c) {
                final int x0 = byTiles ? (int) ((long) c * w / cols) : (int) Math.min(w, (long) c * pixelSizeX);
                final int x1 = byTiles ? (int) ((long) (c + 1) * w / cols) : (int) Math.min(w, (long) x0 + pixelSizeX);
                final int left = Math.max(0, x0 - overlap), top = Math.max(0, y0 - overlap);
                list.add(new Rectangle(left, top, (int) Math.min(w, (long) x1 + overlap) - left,
                        (int) Math.min(h, (long) y1 + overlap) - top));
            }
        }
        return list;
    }

    /** The file's extension when the format writes it, else the format's own: "out" or "out.dim" in GeoTIFF. */
    static String extension(final File file, final String[] formatExtensions) {
        final String own = FileUtils.getExtension(file);
        if (formatExtensions == null || formatExtensions.length == 0) {
            return own == null ? "" : own;
        }
        if (own != null) {
            for (String ext : formatExtensions) {
                if (ext.equalsIgnoreCase(own)) {
                    return own;
                }
            }
        }
        return formatExtensions[0].startsWith(".") ? formatExtensions[0] : '.' + formatExtensions[0];
    }

    /**
     * The file's name without the extension of the format, or of another format's product: "scene.v2" keeps its
     * dot, "out.znap.zip" loses ".znap.zip", "out.dim" written as GeoTIFF loses ".dim".
     */
    static String baseName(final File file, final String[] formatExtensions) {
        final String name = file.getName();
        final List<String> known = new ArrayList<>();
        if (formatExtensions != null) {
            known.addAll(java.util.Arrays.asList(formatExtensions));
        }
        final ProductIOPlugInManager plugIns = ProductIOPlugInManager.getInstance();
        for (String format : plugIns.getAllProductWriterFormatStrings()) {
            for (java.util.Iterator<ProductWriterPlugIn> it = plugIns.getWriterPlugIns(format); it.hasNext(); ) {
                final String[] extensions = it.next().getDefaultFileExtensions();
                if (extensions != null) {
                    known.addAll(java.util.Arrays.asList(extensions));
                }
            }
        }
        known.sort(java.util.Comparator.comparingInt(String::length).reversed());
        final String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : known) {
            final String dotted = ext.startsWith(".") ? ext : '.' + ext;
            if (dotted.length() > 1 && lower.endsWith(dotted.toLowerCase(Locale.ROOT)) && name.length() > dotted.length()) {
                return name.substring(0, name.length() - dotted.length());
            }
        }
        return name;
    }

    File pieceFile(final int n) {
        return new File(file.getAbsoluteFile().getParentFile(), baseName + '_' + n + extension);
    }

    /** Writes the pieces, one after the other; the framework runs this once, before any tile is computed. */
    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        if (written) {
            return;
        }
        final File dir = file.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new OperatorException("Unable to create the output folder " + dir);
        }
        getLogger().info(String.format(Locale.ROOT, "Writing %s in %d pieces to %s", sourceProduct.getName(),
                regions.size(), dir));
        final File next = pieceFile(regions.size() + 1);
        if (pieceFile(1).exists() || next.exists()) {
            // existing pieces are replaced; those beyond this division, of an earlier one, are left
            getLogger().warning("TileWriter: pieces named " + baseName + "_N" + extension + " exist in " + dir
                    + " and are overwritten" + (next.exists() ? "; " + next.getName() + " and later ones are of an "
                    + "earlier run" : ""));
        }
        pm.beginTask("Writing tiles", regions.size());
        try {
            for (int i = 0; i < regions.size(); i++) {
                if (pm.isCanceled()) {
                    throw new OperatorException("Cancelled after " + i + " of " + regions.size() + " pieces");
                }
                try {
                    writePiece(regions.get(i), pieceFile(i + 1), SubProgressMonitor.create(pm, 1));
                } catch (RuntimeException e) {
                    throw new OperatorException("Writing piece " + (i + 1) + " of " + regions.size() + " failed; "
                            + "pieces 1 to " + i + " are written: " + e.getMessage(), e);
                }
            }
        } finally {
            pm.done();
        }
        written = true;
    }

    private void writePiece(final Rectangle region, final File pieceFile, final ProgressMonitor pm) {
        final ProductSubsetDef subsetDef = new ProductSubsetDef(); // all nodes: bands, grids, masks, vectors
        subsetDef.setSubsetRegion(new PixelSubsetRegion(region, 0));
        subsetDef.setSubSampling(1, 1);
        subsetDef.setIgnoreMetadata(false);
        final Product piece;
        try {
            piece = ProductSubsetBuilder.createProductSubset(sourceProduct, subsetDef,
                    FileUtils.getFilenameWithoutExtension(pieceFile), sourceProduct.getDescription());
        } catch (IOException e) {
            throw new OperatorException("Unable to cut " + region + " of " + sourceProduct.getName() + ": "
                    + e.getMessage(), e);
        }
        try {
            GPF.writeProduct(piece, pieceFile, formatName, false, pm);
        } finally {
            piece.dispose();
        }
    }

    public static class Spi extends OperatorSpi {

        public Spi() {
            super(TileWriterOp.class);
        }
    }

}
