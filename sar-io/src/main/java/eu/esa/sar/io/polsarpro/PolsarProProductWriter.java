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
package eu.esa.sar.io.polsarpro;

import eu.esa.sar.commons.io.FileImageOutputStreamExtImpl;
import eu.esa.sar.commons.polsar.PolBandUtils;
import org.esa.snap.core.dataio.ProductWriterPlugIn;
import org.esa.snap.core.dataio.dimap.EnviHeader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.envi.EnviProductWriter;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;

import javax.imageio.stream.ImageOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteOrder;

/**
 * The product writer for PolSARPro products.
 */
public class PolsarProProductWriter extends EnviProductWriter {

    private final static String BIN_EXTENSION = ".bin";

    /**
     * Construct a new instance of a product writer for the given ENVI product writer plug-in.
     *
     * @param writerPlugIn the given ENVI product writer plug-in, must not be <code>null</code>
     */
    public PolsarProProductWriter(final ProductWriterPlugIn writerPlugIn) {
        super(writerPlugIn);
    }

    /**
     * Writes the in-memory representation of a data product. This method was called by <code>writeProductNodes(product,
     * output)</code> of the AbstractProductWriter.
     *
     * @throws IllegalArgumentException if <code>output</code> type is not one of the supported output sources.
     * @throws java.io.IOException      if an I/O error occurs
     */
    @Override
    protected void writeProductNodesImpl() throws IOException {
        super.writeProductNodesImpl();

        writeConfigFile(getSourceProduct(), getOutputDir());

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(getSourceProduct());
        if (absRoot != null) { // a product without abstracted metadata was an NPE here (review 3b)
            AbstractMetadataIO.saveExternalMetadata(getSourceProduct(), absRoot, new File(getOutputDir(), "metadata.xml"));
        }
    }

    protected void writeEnviHeader(Band band) throws IOException {
        EnviHeader.createPhysicalFile(getEnviHeaderFile(band),
                                      band,
                                      band.getRasterWidth(),
                                      band.getRasterHeight(), 0);
    }

    protected ImageOutputStream createImageOutputStream(Band band) throws IOException {
        final ImageOutputStream out = new FileImageOutputStreamExtImpl(getValidImageFile(band));
        out.setByteOrder(ByteOrder.LITTLE_ENDIAN);
        return out;
    }

    /**
     * Initializes all the internal file and directory elements from the given output file. This method only must be
     * called if the product writer should write the given data to raw data files without calling of writeProductNodes.
     * This may be at the time when a dimap product was opened and the data shold be continously changed in the same
     * product file without an previous call to the saveProductNodes to this product writer.
     *
     * @param outputFileLocation the dimap header file location.
     */
    protected void initDirs(final File outputFileLocation) {
        super.initDirs(outputFileLocation);

        final PolBandUtils.MATRIX matrixType = PolBandUtils.getSourceProductType(getSourceProduct());
        String folder = "";
        if (matrixType.equals(PolBandUtils.MATRIX.C3)) {
            folder = "C3";
        } else if (matrixType.equals(PolBandUtils.MATRIX.T3)) {
            folder = "T3";
        } else if (matrixType.equals(PolBandUtils.MATRIX.C4)) {
            folder = "C4";
        } else if (matrixType.equals(PolBandUtils.MATRIX.T4)) {
            folder = "T4";
        } else if (matrixType.equals(PolBandUtils.MATRIX.C2)) {
            folder = "C2"; // was written to the top folder, where PolSARpro does not look for it
        }
        if (!folder.isEmpty()) {
            outputDir = new File(outputDir, folder);
            if (!outputDir.exists() && !outputDir.mkdirs()) {
                SystemUtils.LOG.severe("Unable to create folders in " + outputDir);
            }
            outputFile = new File(outputDir, outputFile.getName());
        }
    }

    protected void ensureNamingConvention() {
    }

    protected String createImageFilename(Band band) {
        return band.getName() + BIN_EXTENSION;
    }

    protected String createEnviHeaderFilename(Band band) {
        return band.getName() + BIN_EXTENSION + EnviHeader.FILE_EXTENSION;
    }

    /** PolSARpro cannot read the export without config.txt: a failure raises (was printed to stdout, review 3b). */
    private static void writeConfigFile(final Product srcProduct, final File folder) throws IOException {
        final File file = new File(folder, "config.txt");
        try (PrintStream p = new PrintStream(new FileOutputStream(file))) {
            p.println("Nrow");
            p.println(srcProduct.getSceneRasterHeight());
            p.println("---------");

            p.println("Ncol");
            p.println(srcProduct.getSceneRasterWidth());
            p.println("---------");

            p.println("PolarCase");
            p.println(getPolarCase(srcProduct));
            p.println("---------");

            p.println("PolarType");
            p.println(getPolarType(srcProduct));
            p.println("---------");

            if (p.checkError()) { // PrintStream swallows I/O errors
                throw new IOException("PolSARpro writer: unable to write " + file);
            }
        }
    }

    /**
     * PolSARpro's PolarType: "full", or for dual polarisation the channel pair, pp1 (HH, HV), pp2 (VV, VH) or
     * pp3 (HH, VV). "dual", written before, is not a PolSARpro value. A dual-pol product whose pair cannot be told
     * (compact polarimetry, missing polarisation metadata) is refused rather than written with an invalid config.
     */
    static String getPolarType(final Product srcProduct) throws IOException {
        final PolBandUtils.MATRIX matrixType = PolBandUtils.getSourceProductType(srcProduct);
        switch (matrixType) {
            case DUAL_HH_HV:
                return "pp1";
            case DUAL_VH_VV:
                return "pp2";
            case DUAL_HH_VV:
                return "pp3";
            case C2:
                return dualPairFromMetadata(srcProduct);
            case LCHCP:
            case RCHCP:
                throw new IOException("PolSARpro writer: compact polarimetric products are not supported");
            default:
                return PolBandUtils.getPolarType(srcProduct);
        }
    }

    private static String dualPairFromMetadata(final Product srcProduct) throws IOException {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(srcProduct);
        final java.util.Set<String> pols = new java.util.HashSet<>();
        if (absRoot != null) {
            for (String key : new String[]{AbstractMetadata.mds1_tx_rx_polar, AbstractMetadata.mds2_tx_rx_polar}) {
                if (!AbstractMetadata.isNoData(absRoot, key)) {
                    pols.add(absRoot.getAttributeString(key).toUpperCase());
                }
            }
        }
        if (pols.contains("HH") && pols.contains("HV")) {
            return "pp1";
        } else if (pols.contains("VH") && pols.contains("VV")) {
            return "pp2";
        } else if (pols.contains("HH") && pols.contains("VV")) {
            return "pp3";
        }
        throw new IOException("PolSARpro writer: cannot tell the dual-polarisation pair of the C2 matrix from "
                + pols + " (compact polarimetry is not supported)");
    }

    private static String getPolarCase(final Product srcProduct) {
        final PolBandUtils.MATRIX matrixType = PolBandUtils.getSourceProductType(srcProduct);
        if (matrixType.equals(PolBandUtils.MATRIX.C4) || matrixType.equals(PolBandUtils.MATRIX.T4)) {
            return "bistatic";
        }
        return "monostatic";
    }

}
