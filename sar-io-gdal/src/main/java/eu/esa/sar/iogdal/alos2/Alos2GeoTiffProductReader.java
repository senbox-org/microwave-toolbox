/*
 * Copyright (C) 2019 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.alos2;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.*;
import eu.esa.sar.iogdal.support.GDALTileImages;
import eu.esa.sar.iogdal.support.JaxaGeoTiff;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.io.*;
import java.nio.file.Path;
import java.text.DateFormat;
import java.util.*;
import java.util.stream.Collectors;

public class Alos2GeoTiffProductReader extends SARReader {

    private Map<String, String> metadataSummary = null;
    private String imageFileName = null;
    private List<File> imageFiles = List.of();
    /** read tile by tile: the GDAL product reader wrote a 600 MB .ovr file next to each image of a full scene */
    private final JaxaGeoTiff images = new JaxaGeoTiff();
    private final DateFormat standardDateFormat = ProductData.UTC.createDateFormat("yyyyMMdd HH:mm:ss");

    public Alos2GeoTiffProductReader(ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    @Override
    public void close() throws IOException {
        images.close();
        super.close();
    }

    @Override
    protected Product readProductNodesImpl() throws IOException {

        final Path inputPath = getPathFromInput(getInput());
        File inputFile = inputPath.toFile();

        final File summaryFile = findSummaryFile(inputFile);
        if (summaryFile == null) {
            throw new IOException("Cannot find the summary.txt of an ALOS-2 GeoTIFF product beside " + inputFile);
        }
        this.metadataSummary = JaxaGeoTiff.readSummary(summaryFile);

        imageFiles = findImageFiles(inputFile);
        if (imageFiles.isEmpty()) {
            throw new IOException("Cannot find any ALOS-2 GeoTIFF image files");
        }
        this.imageFileName = imageFiles.get(0).getName();

        final GDALTileImages first = images.open(imageFiles.get(0));
        final Product product = new Product(getProductName(), getProductType(), first.getWidth(), first.getHeight());
        product.setFileLocation(imageFiles.get(0));
        product.setProductReader(this);

        images.addBands(product, imageFiles);

        addAbstractedMetadata(product);
        addOriginalMetaData(product);
        addGeoCoding(product);
        addCommonSARMetadata(product);

        product.setModified(false);
        return product;
    }

    /** summary.txt, whatever its case: the plug-in accepts SUMMARY.TXT too. */
    private static File findSummaryFile(final File inputFile) {
        final File[] files = inputFile.getAbsoluteFile().getParentFile().listFiles(
                f -> f.getName().equalsIgnoreCase("summary.txt"));
        return files == null || files.length == 0 ? null : files[0];
    }

    private List<File> findImageFiles(File inputFile) {
        List<File> imageFiles = new ArrayList<>();
        final File[] files = inputFile.getAbsoluteFile().getParentFile().listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName().toUpperCase();
                if (name.contains("ALOS2") && (name.endsWith(".TIF") || name.endsWith(".TIFF")) &&
                        name.contains("IMG-") &&
                        (name.contains("-HH-") || name.contains("-HV-") || name.contains("-VH-") || name.contains("-VV-"))) {
                    imageFiles.add(f);
                }
            }
        }
        imageFiles.sort(Comparator.comparing(File::getName));
        return imageFiles;
    }

    private String getProductName() {
        String firstSegment = this.imageFileName;
        String lastSegment = this.imageFileName;
        final String PREFIX = "ALOS2";
        final String ORBIT = "-ORBIT__";
        // Image file names start with IMG-{polarization - HH HV VH VV}, get rid of it
        if (lastSegment.startsWith("IMG-")) {
            lastSegment = lastSegment.substring(4, lastSegment.length() - 1);
            if (lastSegment.startsWith("H") || lastSegment.startsWith("V")) {
                lastSegment = lastSegment.substring(3, lastSegment.length() - 1);
            }
        }
        lastSegment = lastSegment.replace("ALOS-2", "ALOS2");
        String lastPart = this.imageFileName.substring(this.imageFileName.lastIndexOf("-") - 7, this.imageFileName.lastIndexOf("-"));
        lastSegment = lastSegment.substring(0, lastSegment.indexOf("-")) + lastPart;

        firstSegment = firstSegment.replace(".",
                "_").substring(firstSegment.lastIndexOf("-"),
                firstSegment.length() - 4);

        return PREFIX + firstSegment + ORBIT + lastSegment;
    }

    /**
     * True for ALOS-2 PALSAR-2 Level 2.1 products: JAXA defines Level 2.1 as orthorectified from Level 1.1 with a DEM.
     * Level 1.5 is map-projected without terrain correction and is not flagged.
     *
     * @param processLevel the summary.txt Lbi_ProcessLevel value, e.g. "1.5" or "2.1"
     */
    static boolean isTerrainCorrectedLevel(final String processLevel) {
        return processLevel != null && processLevel.trim().equals("2.1");
    }

    private String getProductType() {
        String product = this.imageFileName.substring(0, this.imageFileName.length() - 5);
        if (product.endsWith(".")) {
            product = product.substring(0, product.length() - 2);
        }
        if (product.endsWith("UA")) {
            product = product.substring(0, product.length() - 3);
        }
        product = product.substring(product.lastIndexOf('-') + 1, product.length() - 1);
        return "ALOS2-" + product;
    }

    private float getRangeSpacing() {
        return Float.parseFloat(metadataSummary.get("Pds_PixelSpacing"));
    }

    private float getAzimuthSpacing() {
        return Float.parseFloat(metadataSummary.get("Pds_PixelSpacing"));
    }

    private void addAbstractedMetadata(final Product product) throws IOException {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, getProductName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, getProductType());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "ALOS2");
        // the map projection the image is on: never set, whichever way its CRS was parsed
        if (product.getSceneGeoCoding() != null && product.getSceneGeoCoding().getMapCRS() != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.map_projection,
                    product.getSceneGeoCoding().getMapCRS().getName().getCode());
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, "STANDARD GEOCODED IMAGE");
        if (isTerrainCorrectedLevel(metadataSummary.get("Lbi_ProcessLevel"))) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ProcessingSystemIdentifier,
                metadataSummary.get("Lbi_ProcessFacility"));

        JaxaGeoTiff.setPolarizations(absRoot, imageFiles);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, getRangeSpacing());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, getAzimuthSpacing());

        ProductData.UTC startTime = AbstractMetadata.parseUTC(
                metadataSummary.get("Img_SceneStartDateTime"), standardDateFormat);
        ProductData.UTC endTime = AbstractMetadata.parseUTC(
                metadataSummary.get("Img_SceneEndDateTime"), standardDateFormat);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, endTime);

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines,
                Integer.parseInt(metadataSummary.get("Pdi_NoOfLines_0")));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line,
                Integer.parseInt(metadataSummary.get("Pdi_NoOfPixels_0")));

        // from the product ID, e.g. UBDL1.5GUA: left looking, ascending. Right looking and a fixed PRF and radar
        // frequency were written for every product; the summary has neither PRF nor frequency
        final String productId = metadataSummary.get("Pds_ProductID");
        final String lookSide = JaxaGeoTiff.lookSide(productId);
        if (lookSide != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, lookSide);
        }
        final String pass = JaxaGeoTiff.pass(productId);
        if (pass != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, pass);
        }

        // never set before, so ALOS calibration multiplied by 10^9999.9
        setCalibrationFactor(absRoot, imageFiles, metadataSummary);
    }

    /**
     * From the LUT of the first polarisation; the others must agree. A LUT that cannot be read as this reader reads
     * PALSAR-2's, or LUTs that disagree, leave the factor unset: the product opens, and ALOSCalibrator refuses it.
     * (They failed the open, also for viewing.) Without any LUT, as for ALOS-4 L2.1, it is the summary's
     * Pdi_CalibrationFactor, in dB.
     */
    public static void setCalibrationFactor(final MetadataElement absRoot, final List<File> imageFiles,
                                            final Map<String, String> summary) {
        Double factor = null;
        for (File imageFile : imageFiles) {
            final Double cf;
            try {
                cf = JaxaGeoTiff.calibrationFactorDb(imageFile);
            } catch (IOException e) {
                org.esa.snap.core.util.SystemUtils.LOG.warning("ALOS GeoTIFF: " + e.getMessage()
                        + "; the product cannot be calibrated");
                return;
            }
            if (cf == null) {
                continue;
            }
            if (factor == null) {
                factor = cf;
            } else if (Math.abs(factor - cf) > 0.01) {
                org.esa.snap.core.util.SystemUtils.LOG.warning("ALOS GeoTIFF: the calibration LUTs disagree, "
                        + factor + " and " + cf + " dB; the product cannot be calibrated");
                return;
            }
        }
        if (factor == null) {
            factor = JaxaGeoTiff.summaryCalibrationFactorDb(summary);
        }
        if (factor == null) {
            org.esa.snap.core.util.SystemUtils.LOG.warning("ALOS GeoTIFF: no calibration LUT beside "
                    + imageFiles.get(0).getName() + " and no calibration factor in the summary; "
                    + "the product cannot be calibrated");
            return;
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.calibration_factor, factor);
        absRoot.getAttribute(AbstractMetadata.calibration_factor).setUnit("dB");
    }

    private void addOriginalMetaData(Product product) {
        final MetadataElement origRoot = AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot());
        for (Map.Entry<String, String> entry : this.metadataSummary.entrySet()) {
            AbstractMetadata.setAttribute(origRoot, entry.getKey(), entry.getValue());
        }
    }

    private void addGeoCoding(final Product product) {
        if (product.getSceneGeoCoding() != null) {
            return;
        }

        try {
            final float latUL = Float.parseFloat(metadataSummary.get("Img_ImageSceneLeftTopLatitude"));
            final float lonUL = Float.parseFloat(metadataSummary.get("Img_ImageSceneLeftTopLongitude"));
            final float latUR = Float.parseFloat(metadataSummary.get("Img_ImageSceneRightTopLatitude"));
            final float lonUR = Float.parseFloat(metadataSummary.get("Img_ImageSceneRightTopLongitude"));
            final float latLL = Float.parseFloat(metadataSummary.get("Img_ImageSceneLeftBottomLatitude"));
            final float lonLL = Float.parseFloat(metadataSummary.get("Img_ImageSceneLeftBottomLongitude"));
            final float latLR = Float.parseFloat(metadataSummary.get("Img_ImageSceneRightBottomLatitude"));
            final float lonLR = Float.parseFloat(metadataSummary.get("Img_ImageSceneRightBottomLongitude"));

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            absRoot.setAttributeDouble(AbstractMetadata.first_near_lat, latUL);
            absRoot.setAttributeDouble(AbstractMetadata.first_near_long, lonUL);
            absRoot.setAttributeDouble(AbstractMetadata.first_far_lat, latUR);
            absRoot.setAttributeDouble(AbstractMetadata.first_far_long, lonUR);
            absRoot.setAttributeDouble(AbstractMetadata.last_near_lat, latLL);
            absRoot.setAttributeDouble(AbstractMetadata.last_near_long, lonLL);
            absRoot.setAttributeDouble(AbstractMetadata.last_far_lat, latLR);
            absRoot.setAttributeDouble(AbstractMetadata.last_far_long, lonLR);

            final float[] latCorners = new float[]{latUL, latUR, latLL, latLR};
            final float[] lonCorners = new float[]{lonUL, lonUR, lonLL, lonLR};

            ReaderUtils.addGeoCoding(product, latCorners, lonCorners);
        } catch (RuntimeException e) {
            org.esa.snap.core.util.SystemUtils.LOG.warning("ALOS-2: no geocoding from the summary corners: " + e);
        }
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        throw new IOException("ALOS-2: " + destBand.getName() + " is read through its source image");
    }
}
