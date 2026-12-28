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

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.FileImageOutputStreamExtImpl;
import eu.esa.sar.commons.polsar.PolBandUtils;
import org.esa.snap.core.dataio.ProductWriterPlugIn;
import org.esa.snap.core.dataio.dimap.EnviHeader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.ProductNode;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.envi.EnviConstants;
import org.esa.snap.dataio.envi.EnviProductWriter;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;

import javax.imageio.stream.ImageOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The product writer for PolSARPro products.
 */
public class PolsarProProductWriter extends EnviProductWriter {

    private final static String BIN_EXTENSION = ".bin";

    /**
     * Channel files of PolSARpro's S2 (Sinclair matrix) format. Its indices are receive, transmit, while polarisations
     * here are transmit, receive: HV is s21. So PolarType pp1 (HH, HV) is s11 and s21, pp2 (VV, VH) s22 and s12.
     */
    static final Map<String, String> S2_CHANNELS = Map.of("HH", "s11", "VH", "s12", "HV", "s21", "VV", "s22");

    private static final int COMPLEX_FLOAT_SIZE = 8;

    /** Empty unless the product is written as S2. By band name: the file and the offset of its part in a sample. */
    private Map<String, S2Part> s2Parts = Map.of();
    private final Map<String, RandomAccessFile> s2Files = new HashMap<>();

    private record S2Part(String channel, int offset) {
    }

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
        final Product product = getSourceProduct();
        getPolarType(product); // refuses what PolSARpro cannot read before anything is created
        s2Parts = getS2Parts(product);

        super.writeProductNodesImpl();

        createS2Files(product);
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
        } else if (!s2Parts.isEmpty()) {
            folder = "S2";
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

    /**
     * Finds the i and q band of each polarisation of a complex quad- or dual-pol product. Detected products have none
     * and are written band by band.
     */
    private static Map<String, S2Part> getS2Parts(final Product product) throws IOException {
        final Set<String> channelPols;
        switch (PolBandUtils.getSourceProductType(product)) {
            case FULL:
                channelPols = Set.of("HH", "HV", "VH", "VV");
                break;
            case DUAL_HH_HV:
                channelPols = Set.of("HH", "HV");
                break;
            case DUAL_VH_VV:
                channelPols = Set.of("VH", "VV");
                break;
            case DUAL_HH_VV:
                channelPols = Set.of("HH", "VV");
                break;
            default:
                return Map.of();
        }
        final Map<String, S2Part> parts = new HashMap<>();
        final Map<S2Part, String> found = new HashMap<>();
        for (Band band : product.getBands()) {
            final Unit.UnitType unit = Unit.getUnitType(band);
            if (unit != Unit.UnitType.REAL && unit != Unit.UnitType.IMAGINARY) {
                continue;
            }
            for (String pol : channelPols) {
                if (band.getName().contains('_' + pol)) {
                    final S2Part part = new S2Part(S2_CHANNELS.get(pol), unit == Unit.UnitType.REAL ? 0 : 4);
                    final String other = found.put(part, band.getName());
                    if (other != null) {
                        throw new IOException("PolSARpro writer: " + other + " and " + band.getName() + " are both "
                                + pol + "; split the stack or select one sub-swath first");
                    }
                    parts.put(band.getName(), part);
                }
            }
        }
        if (!found.isEmpty() && found.size() != 2 * channelPols.size()) {
            throw new IOException("PolSARpro writer: a real and an imaginary band are needed for each of "
                    + new TreeSet<>(channelPols) + ", found " + new TreeSet<>(found.values()));
        }
        for (String name : found.values()) {
            final Band band = product.getBand(name);
            if (band.getRasterWidth() != product.getSceneRasterWidth()
                    || band.getRasterHeight() != product.getSceneRasterHeight()) {
                throw new IOException("PolSARpro writer: band " + name + " does not have the size of the product");
            }
        }
        return parts;
    }

    private void createS2Files(final Product product) throws IOException {
        for (Map.Entry<String, S2Part> entry : s2Parts.entrySet()) {
            final String fileName = entry.getValue().channel() + BIN_EXTENSION;
            if (s2Files.containsKey(entry.getValue().channel())) {
                continue;
            }
            final Band band = product.getBand(entry.getKey());
            final RandomAccessFile file = new RandomAccessFile(new File(getOutputDir(), fileName), "rw");
            s2Files.put(entry.getValue().channel(), file);
            file.setLength((long) band.getRasterWidth() * band.getRasterHeight() * COMPLEX_FLOAT_SIZE);

            final File headerFile = new File(getOutputDir(), fileName + EnviHeader.FILE_EXTENSION);
            EnviHeader.createPhysicalFile(headerFile, band, band.getRasterWidth(), band.getRasterHeight(), 0);
            final String header = Files.readString(headerFile.toPath(), StandardCharsets.ISO_8859_1)
                    .replaceAll("(?m)^data type = \\d+", "data type = " + EnviConstants.TYPE_ID_COMPLEXFLOAT32)
                    .replaceAll("(?m)^data (gain|offset) values = .*\\R?", "") // applied to the samples
                    .replaceAll("(?s)band names = \\{.*?}", "band names = { " + fileName + " }");
            Files.writeString(headerFile.toPath(), header, StandardCharsets.ISO_8859_1);
        }
    }

    @Override
    public void writeBandRasterData(final Band sourceBand, final int sourceOffsetX, final int sourceOffsetY,
                                    final int sourceWidth, final int sourceHeight, final ProductData sourceBuffer,
                                    final ProgressMonitor pm) throws IOException {
        final S2Part part = s2Parts.get(sourceBand.getName());
        if (part == null) {
            super.writeBandRasterData(sourceBand, sourceOffsetX, sourceOffsetY, sourceWidth, sourceHeight,
                    sourceBuffer, pm);
            return;
        }
        final RandomAccessFile file = s2Files.get(part.channel());
        if (file == null) {
            throw new IOException("PolSARpro writer: " + part.channel() + BIN_EXTENSION + " is not open");
        }
        // the other half of each sample may be there already: read, set this half, write back
        final byte[] line = new byte[sourceWidth * COMPLEX_FLOAT_SIZE];
        final ByteBuffer samples = ByteBuffer.wrap(line).order(ByteOrder.LITTLE_ENDIAN);
        synchronized (file) {
            for (int y = 0; y < sourceHeight; y++) {
                final long position = ((long) (sourceOffsetY + y) * sourceBand.getRasterWidth() + sourceOffsetX)
                        * COMPLEX_FLOAT_SIZE;
                file.seek(position);
                file.readFully(line);
                for (int x = 0; x < sourceWidth; x++) {
                    final double raw = sourceBuffer.getElemDoubleAt(y * sourceWidth + x);
                    samples.putFloat(x * COMPLEX_FLOAT_SIZE + part.offset(), (float) sourceBand.scale(raw));
                }
                file.seek(position);
                file.write(line);
            }
        }
    }

    /** The i and q bands of an S2 export are always written, also when they are virtual. */
    @Override
    public boolean shouldWrite(final ProductNode node) {
        return isS2Band(node) || super.shouldWrite(node);
    }

    /** The Write operator asks before it calls writeProductNodes, so this cannot rely on s2Parts alone. */
    private boolean isS2Band(final ProductNode node) {
        if (!(node instanceof Band)) {
            return false;
        }
        if (s2Parts.isEmpty() && node.getProduct() != null) {
            try {
                return getS2Parts(node.getProduct()).containsKey(node.getName());
            } catch (IOException e) {
                return false; // writeProductNodes raises it
            }
        }
        return s2Parts.containsKey(node.getName());
    }

    @Override
    public void close() throws IOException {
        try {
            for (RandomAccessFile file : s2Files.values()) {
                file.close();
            }
            s2Files.clear();
        } finally {
            super.close();
        }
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
            case C3:
            case T3:
            case C4:
            case T4:
            case FULL:
                return "full"; // by the bands: PolSARpro's own matrix folders have no polarisation metadata
            case LCHCP:
            case RCHCP:
                throw new IOException("PolSARpro writer: compact polarimetric products are not supported");
            default:
                if (srcProduct.containsBand("T22") && !srcProduct.containsBand("T33")) {
                    return dualPairFromMetadata(srcProduct); // T2
                }
                // derived bands (decompositions) or a single channel: only the metadata can tell
                final String polarType = PolBandUtils.getPolarType(srcProduct);
                if (polarType.equals("full")) {
                    return polarType;
                } else if (polarType.equals("dual")) {
                    return dualPairFromMetadata(srcProduct);
                } else if (isPolarisationUnknown(srcProduct)) {
                    SystemUtils.LOG.warning("PolSARpro writer: the polarisations of " + srcProduct.getName()
                            + " are not known, PolarType is written as full");
                    return "full";
                }
                throw new IOException("PolSARpro writer: a quad- or dual-polarisation product is needed, "
                        + srcProduct.getName() + " is single-pol");
        }
    }

    /** Neither the metadata nor a band name says which polarisation this is. */
    private static boolean isPolarisationUnknown(final Product srcProduct) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(srcProduct);
        if (absRoot != null && !AbstractMetadata.isNoData(absRoot, AbstractMetadata.mds1_tx_rx_polar)) {
            return false;
        }
        for (String name : srcProduct.getBandNames()) {
            for (String pol : S2_CHANNELS.keySet()) {
                if (name.toUpperCase().contains(pol)) {
                    return false;
                }
            }
        }
        return true;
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
        throw new IOException("PolSARpro writer: " + (pols.isEmpty()
                ? "the polarisations of " + srcProduct.getName() + " are not known: set mds1_tx_rx_polar and"
                + " mds2_tx_rx_polar in its abstracted metadata"
                : "cannot tell the dual-polarisation pair from " + pols + " (compact polarimetry is not supported)"));
    }

    private static String getPolarCase(final Product srcProduct) {
        final PolBandUtils.MATRIX matrixType = PolBandUtils.getSourceProductType(srcProduct);
        if (matrixType.equals(PolBandUtils.MATRIX.C4) || matrixType.equals(PolBandUtils.MATRIX.T4)) {
            return "bistatic";
        }
        return "monostatic";
    }

}
