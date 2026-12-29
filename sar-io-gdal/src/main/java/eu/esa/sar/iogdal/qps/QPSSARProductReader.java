/*
 * Copyright (C) 2025 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.qps;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.util.SystemUtils;
import eu.esa.sar.iogdal.support.GDALTileImages;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.text.DateFormat;

/**
 * Product reader for iQPS QPS-SAR GeoTIFF products.
 *
 * Supports all iQPS product levels:
 * - Level 1.1: SLC (complex), SLA (single-look amplitude), MLA (multi-look amplitude)
 * - Level 1.2: Ground range projected (SLA/MLA)
 * - Level 1.3: Orthorectified (SLA/MLA)
 *
 * Reads the raster tile by tile through {@link eu.esa.sar.iogdal.support.GDALTileImages}.
 */
public class QPSSARProductReader extends SARReader {

    /** read tile by tile: the GDAL product reader built a JAI mosaic and wrote .ovr files beside large inputs */
    private GDALTileImages images = null;

    public QPSSARProductReader(final ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    @Override
    public void close() throws IOException {
        if (images != null) {
            images.close();
            images = null;
        }
        super.close();
    }

    @Override
    protected Product readProductNodesImpl() throws IOException {
        try {
            final Path inputPath = ReaderUtils.getPathFromInput(getInput());
            if (inputPath == null) {
                throw new IOException("Unable to read input: " + getInput());
            }

            File inputFile = inputPath.toFile();
            String fileName = inputFile.getName().toLowerCase();

            // If given XML or JSON metadata file, find the associated TIFF
            if (fileName.endsWith(".xml") || fileName.endsWith(".json")) {
                inputFile = findTiffFile(inputFile);
                if (inputFile == null) {
                    throw new IOException("No GeoTIFF file found for metadata: " + inputPath);
                }
                fileName = inputFile.getName().toLowerCase();
            }

            if (!fileName.endsWith(".tif") && !fileName.endsWith(".tiff")) {
                throw new IOException("Expected GeoTIFF file, got: " + fileName);
            }

            // Open via GDAL for raster data
            images = new GDALTileImages(inputFile);
            final int width = images.getWidth();
            final int height = images.getHeight();

            // Determine product type from filename
            final ProductInfo info = parseProductInfo(inputFile.getName());

            final Product product = new Product(info.productName, info.productType, width, height);
            product.setFileLocation(inputFile);
            product.setProductReader(this);
            product.setDescription("iQPS " + info.satellite + " " + info.productType + " " + info.mode);

            // Add metadata
            addMetadata(product, info, images);

            // Add bands based on product type
            // the GDAL product reader's geocoding: the map grid of a geocoded product, else the GCPs
            final GeoCoding mapGeoCoding = info.isComplex ? null : images.getMapGeoCoding();
            addBands(product, images, info, mapGeoCoding);
            final GeoCoding geoCoding = mapGeoCoding != null ? mapGeoCoding : images.getGcpGeoCoding(product);
            if (geoCoding != null) {
                product.setSceneGeoCoding(geoCoding);
            } else {
                SystemUtils.LOG.warning("QPS-SAR: " + inputFile.getName() + " has neither a map grid nor ground "
                        + "control points; the product is not geocoded");
            }

            addCommonSARMetadata(product);
            product.setModified(false);

            return product;
        } catch (Throwable e) {
            handleReaderException(e);
        }
        return null;
    }

    /**
     * Find GeoTIFF file associated with a metadata file.
     */
    private File findTiffFile(File metadataFile) {
        File dir = metadataFile.getParentFile();
        String baseName = metadataFile.getName();
        baseName = baseName.substring(0, baseName.lastIndexOf('.'));

        // Try exact base name match
        for (String ext : new String[]{".tif", ".tiff"}) {
            File tif = new File(dir, baseName + ext);
            if (tif.exists()) return tif;
        }

        // no other QPS tif of the folder: an .xml whose own image was missing opened another product's raster
        return null;
    }

    /**
     * Parse product information from the filename.
     */
    static ProductInfo parseProductInfo(String fileName) {
        ProductInfo info = new ProductInfo();
        String upper = fileName.toUpperCase();

        // Extract satellite ID
        if (upper.contains("QPSSAR1") || upper.contains("QPS-SAR-1") || upper.contains("QPS_SAR_1")) {
            info.satellite = "QPS-SAR-1";
        } else if (upper.contains("QPSSAR2") || upper.contains("QPS-SAR-2") || upper.contains("QPS_SAR_2")) {
            info.satellite = "QPS-SAR-2";
        } else if (upper.contains("QPSSAR3") || upper.contains("QPS-SAR-3") || upper.contains("QPS_SAR_3")) {
            info.satellite = "QPS-SAR-3";
        } else if (upper.contains("QPSSAR4") || upper.contains("QPS-SAR-4") || upper.contains("QPS_SAR_4")) {
            info.satellite = "QPS-SAR-4";
        } else if (upper.contains("QPSSAR5") || upper.contains("QPS-SAR-5") || upper.contains("QPS_SAR_5")) {
            info.satellite = "QPS-SAR-5";
        } else if (upper.contains("QPSSAR6") || upper.contains("QPS-SAR-6") || upper.contains("QPS_SAR_6")) {
            info.satellite = "QPS-SAR-6";
        } else {
            // Generic — extract number if present
            info.satellite = "QPS-SAR";
        }

        // matched on the name's tokens: substrings took every SLC for a spotlight ("SL") and every GRD for level 1.2
        // ("GR"), whatever the name said
        final java.util.Set<String> tokens = new java.util.HashSet<>(java.util.Arrays.asList(
                upper.substring(0, Math.max(0, upper.lastIndexOf('.') < 0 ? upper.length() : upper.lastIndexOf('.')))
                        .split("[_\\-\\s]+")));

        if (tokens.contains("SLC")) {
            info.productType = "SLC";
            info.isComplex = true;
        } else if (tokens.contains("SLA")) {
            info.productType = "SLA";
        } else if (tokens.contains("MLA")) {
            info.productType = "MLA";
        } else {
            info.productType = "GRD";
        }

        if (tokens.contains("L1.3") || tokens.contains("L13") || tokens.contains("ORTHO")) {
            info.level = "1.3";
        } else if (tokens.contains("L1.2") || tokens.contains("L12") || tokens.contains("GRD")) {
            info.level = "1.2";
        } else {
            info.level = "1.1";
        }

        if (tokens.contains("SL") || tokens.contains("SPOT") || tokens.contains("SPOTLIGHT")) {
            info.mode = "Spotlight";
        } else {
            info.mode = "Stripmap";
        }

        info.productName = fileName.substring(0, fileName.lastIndexOf('.')).replace(" ", "_");

        return info;
    }

    private void addMetadata(Product product, ProductInfo info, GDALTileImages gdalImages) throws IOException {
        final MetadataElement root = product.getMetadataRoot();
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origProdRoot = AbstractMetadata.addOriginalProductMetadata(root);

        // the GeoTIFF's own metadata items (TIFFTAG_*, the GDAL metadata domain)
        final java.util.SortedMap<String, String> items = gdalImages.getMetadata(null);
        if (!items.isEmpty()) {
            final MetadataElement gdalElem = new MetadataElement("GDAL Metadata");
            items.forEach(gdalElem::setAttributeString);
            origProdRoot.addElement(gdalElem);
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, info.productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, info.productType);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "QPS-SAR");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, info.mode);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, info.isComplex ? "COMPLEX" : "DETECTED");

        // X-band radar frequency (~9.65 GHz)
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency, 9650.0); // MHz

        // Image dimensions
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, gdalImages.getWidth());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, gdalImages.getHeight());

        // Polarization — QPS-SAR is VV only
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, "VV");
        // the look side is not in the file name and was set to "right" whatever it was: only a sidecar can say

        // SRGR flag
        if (info.level.equals("1.1") && !info.isComplex) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.srgr_flag, 0);
        } else if (!info.level.equals("1.1")) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.srgr_flag, 1);
        }


        // Look for XML sidecar metadata
        File inputFile = product.getFileLocation();
        if (inputFile != null) {
            loadSidecarMetadata(origProdRoot, absRoot, inputFile);
        }
    }

    /**
     * Look for XML or JSON sidecar metadata files alongside the TIFF.
     */
    private void loadSidecarMetadata(MetadataElement origProdRoot, MetadataElement absRoot, File tiffFile) {
        String baseName = tiffFile.getName();
        baseName = baseName.substring(0, baseName.lastIndexOf('.'));
        File dir = tiffFile.getParentFile();

        // Try XML sidecar
        File xmlFile = new File(dir, baseName + ".xml");
        if (xmlFile.exists()) {
            try {
                final org.jdom2.Document xmlDoc = org.esa.snap.core.dataop.downloadable.XMLSupport.LoadXML(xmlFile.getAbsolutePath());
                final org.jdom2.Element rootElement = xmlDoc.getRootElement();
                org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO.AddXMLMetadata(rootElement, origProdRoot);
                SystemUtils.LOG.info("QPS-SAR: Loaded XML metadata from " + xmlFile.getName());
                final String lookSide = findLookSide(rootElement);
                if (lookSide != null) {
                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, lookSide);
                }
            } catch (Exception e) {
                SystemUtils.LOG.fine("Unable to read XML sidecar: " + e.getMessage());
            }
        }

        // JSON sidecar metadata could be added here when format is confirmed
        if (AbstractMetadata.NO_METADATA_STRING.equals(absRoot.getAttributeString(AbstractMetadata.antenna_pointing,
                AbstractMetadata.NO_METADATA_STRING))) {
            SystemUtils.LOG.warning("QPS-SAR: no look side in the metadata of " + tiffFile.getName());
        }
    }

    /** "left" / "right" from an element whose name says look side or direction, anywhere in the sidecar. */
    static String findLookSide(final org.jdom2.Element element) {
        final String name = element.getName().toLowerCase().replace("_", "");
        if (name.contains("lookside") || name.contains("lookdirection") || name.contains("antennapointing")) {
            final String value = element.getTextTrim().toLowerCase();
            if (value.startsWith("l")) {
                return "left";
            } else if (value.startsWith("r")) {
                return "right";
            }
        }
        for (org.jdom2.Element child : element.getChildren()) {
            final String side = findLookSide(child);
            if (side != null) {
                return side;
            }
        }
        return null;
    }

    private void addBands(Product product, GDALTileImages gdalImages, ProductInfo info, GeoCoding mapGeoCoding)
            throws IOException {
        final String pol = "VV";
        final int width = product.getSceneRasterWidth(), height = product.getSceneRasterHeight();

        if (info.isComplex) {
            // an SLC of one band was read as the amplitude of a detected product
            if (gdalImages.getNumBands() != 2) {
                throw new IOException("QPS-SAR SLC: " + gdalImages.getNumBands()
                        + " bands, not the i and q bands this reader reads");
            }
            final Band iBand = new Band("i_" + pol, gdalImages.getDataType(0), width, height);
            iBand.setUnit(Unit.REAL);
            iBand.setNoDataValue(0);
            iBand.setNoDataValueUsed(true);
            iBand.setSourceImage(gdalImages.getImage(0));
            product.addBand(iBand);

            final Band qBand = new Band("q_" + pol, gdalImages.getDataType(1), width, height);
            qBand.setUnit(Unit.IMAGINARY);
            qBand.setNoDataValue(0);
            qBand.setNoDataValueUsed(true);
            qBand.setSourceImage(gdalImages.getImage(1));
            product.addBand(qBand);

            ReaderUtils.createVirtualIntensityBand(product, iBand, qBand, "_" + pol);

        } else {
            // Detected products: single amplitude band
            final Band ampBand = new Band("Amplitude_" + pol, gdalImages.getDataType(0), width, height);
            ampBand.setUnit(Unit.AMPLITUDE);
            ampBand.setNoDataValue(0);
            ampBand.setNoDataValueUsed(true);
            ampBand.setSourceImage(gdalImages.getImage(0, mapGeoCoding));
            product.addBand(ampBand);

            SARReader.createVirtualIntensityBand(product, ampBand, "_" + pol);
        }
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        // was empty: a band without a source image read as zeros
        throw new IOException("QPS-SAR: " + destBand.getName() + " is read through its source image");
    }

    static class ProductInfo {
        String satellite = "QPS-SAR";
        String productName = "";
        String productType = "GRD";
        String mode = "Stripmap";
        String level = "1.1";
        boolean isComplex = false;
    }
}
