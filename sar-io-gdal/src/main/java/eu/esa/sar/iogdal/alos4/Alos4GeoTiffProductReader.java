/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.alos4;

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

public class Alos4GeoTiffProductReader extends SARReader {

    private Map<String, String> metadataSummary = null;
    private String imageFileName = null;
    private List<File> imageFiles = List.of();
    /** read tile by tile: the GDAL product reader wrote a .ovr file next to each image over 200 MP */
    private final JaxaGeoTiff images = new JaxaGeoTiff();
    private final DateFormat standardDateFormat = ProductData.UTC.createDateFormat("yyyyMMdd HH:mm:ss");

    public Alos4GeoTiffProductReader(ProductReaderPlugIn readerPlugIn) {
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
            throw new IOException("Cannot find summary metadata file for ALOS-4 GeoTIFF product");
        }
        this.metadataSummary = JaxaGeoTiff.readSummary(summaryFile);
        final String satellite = metadataSummary.get("Lbi_Satellite");
        if (satellite != null && !satellite.toUpperCase().replace("-", "").contains("ALOS4")) {
            throw new IOException(summaryFile.getName() + " is of " + satellite + ", not ALOS-4");
        }

        imageFiles = findImageFiles(inputFile);
        if (imageFiles.isEmpty()) {
            throw new IOException("Cannot find any ALOS-4 GeoTIFF image files");
        }
        this.imageFileName = imageFiles.get(0).getName();

        final File firstImageFile = imageFiles.get(0);
        final GDALTileImages first = images.open(firstImageFile);
        final Product product = new Product(getProductName(), getProductType(), first.getWidth(), first.getHeight());
        product.setFileLocation(firstImageFile);
        product.setProductReader(this);
        product.setDescription("ALOS-4 PALSAR-3 GeoTIFF product");

        images.addBands(product, imageFiles);

        // Set times
        String startTimeStr = metadataSummary.get("Img_SceneStartDateTime");
        String endTimeStr = metadataSummary.get("Img_SceneEndDateTime");
        if (startTimeStr != null) {
            product.setStartTime(AbstractMetadata.parseUTC(startTimeStr, standardDateFormat));
        }
        if (endTimeStr != null) {
            product.setEndTime(AbstractMetadata.parseUTC(endTimeStr, standardDateFormat));
        }

        addAbstractedMetadata(product);
        addOriginalMetaData(product);
        addGeoCoding(product);
        addCommonSARMetadata(product);

        product.setModified(false);
        return product;
    }

    private List<File> findImageFiles(File inputFile) {
        List<File> imageFiles = new ArrayList<>();
        final File[] files = inputFile.getAbsoluteFile().getParentFile().listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName().toUpperCase();
                if (name.contains("ALOS4") && (name.endsWith(".TIF") || name.endsWith(".TIFF")) &&
                        name.contains("IMG-") &&
                        (name.contains("-HH-") || name.contains("-HV-") || name.contains("-VH-") || name.contains("-VV-"))) {
                    imageFiles.add(f);
                }
            }
        }
        imageFiles.sort(Comparator.comparing(File::getName));
        return imageFiles;
    }

    private File findSummaryFile(File imageFile) {
        final File dir = imageFile.getAbsoluteFile().getParentFile();
        if (dir == null) return null;
        final File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                String name = f.getName().toUpperCase();
                if (name.startsWith("SUMMARY") && name.endsWith(".TXT")) {
                    return f;
                }
            }
        }
        return null;
    }

    private String getProductName() {
        String sceneId = metadataSummary.get("Scs_SceneID");
        String productId = metadataSummary.get("Pds_ProductID");
        if (sceneId != null && productId != null) {
            return sceneId + "_" + productId;
        }
        if (sceneId != null) {
            return sceneId;
        }
        return imageFileName;
    }

    /**
     * True for ALOS-4 PALSAR-3 Level 2.1 products: Level 2.1 is orthorectified with a DEM (its summary records Pds_DEMName, e.g. AW3D30).
     * Level 1.5 is map-projected without terrain correction and is not flagged.
     *
     * @param processLevel the summary.txt Lbi_ProcessLevel value, e.g. "1.5" or "2.1"
     */
    static boolean isTerrainCorrectedLevel(final String processLevel) {
        return processLevel != null && processLevel.trim().equals("2.1");
    }

    private String getProductType() {
        String processLevel = metadataSummary.get("Lbi_ProcessLevel");
        if (processLevel != null) {
            return "ALOS4-L" + processLevel;
        }
        return "ALOS4-GeoTIFF";
    }

    private String getAcquisitionMode() {
        String obsMode = metadataSummary.get("Scs_ObsMode");
        if (obsMode == null) return "Stripmap";
        obsMode = obsMode.trim().toUpperCase();
        if (obsMode.contains("SPT")) {
            return "Spotlight";
        } else if (obsMode.contains("WB") || obsMode.contains("UWD") || obsMode.contains("UWS") ||
                   obsMode.contains("VBS") || obsMode.contains("VBD")) {
            return "ScanSAR";
        }
        return "Stripmap";
    }

    private void addAbstractedMetadata(final Product product) throws IOException {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, getProductName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, getProductType());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "ALOS4");
        // the map projection the image is on: never set, whichever way its CRS was parsed
        if (product.getSceneGeoCoding() != null && product.getSceneGeoCoding().getMapCRS() != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.map_projection,
                    product.getSceneGeoCoding().getMapCRS().getName().getCode());
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, getAcquisitionMode());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, "STANDARD GEOCODED IMAGE");
        if (isTerrainCorrectedLevel(metadataSummary.get("Lbi_ProcessLevel"))) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        }

        String facility = metadataSummary.get("Lbi_ProcessFacility");
        if (facility != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ProcessingSystemIdentifier, facility);
        }

        JaxaGeoTiff.setPolarizations(absRoot, imageFiles);

        // Spacing
        String pixelSpacing = metadataSummary.get("Pds_PixelSpacing");
        if (pixelSpacing != null) {
            float spacing = Float.parseFloat(pixelSpacing);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, spacing);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, spacing);
        }

        // Timing
        String startTimeStr = metadataSummary.get("Img_SceneStartDateTime");
        String endTimeStr = metadataSummary.get("Img_SceneEndDateTime");
        ProductData.UTC startTime = null;
        ProductData.UTC endTime = null;
        if (startTimeStr != null) {
            startTime = AbstractMetadata.parseUTC(startTimeStr, standardDateFormat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
        }
        if (endTimeStr != null) {
            endTime = AbstractMetadata.parseUTC(endTimeStr, standardDateFormat);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, endTime);
        }

        // Dimensions
        String numLines = metadataSummary.get("Pdi_NoOfLines_0");
        String numPixels = metadataSummary.get("Pdi_NoOfPixels_0");
        if (numLines != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, Integer.parseInt(numLines));
        }
        if (numPixels != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, Integer.parseInt(numPixels));
        }

        // Line time interval
        // only in radar geometry: the rows of a map-projected image are map rows, not lines in time
        if (startTime != null && endTime != null && numLines != null
                && absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected, 0) != 1) {
            int lines = Integer.parseInt(numLines);
            double durationSecs = (endTime.getMJD() - startTime.getMJD()) * 24 * 3600;
            if (lines > 1) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval, durationSecs / (lines - 1));
            }
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        // No orbit, pass, look side, PRF, radar frequency or looks: the summary has none of them. An orbit made up
        // from the scene centre (an eastward velocity "to pass validation"), DESCENDING, right looking, 2000 Hz and
        // 1 x 1 looks were written for every product.

        // never set before, so ALOS calibration multiplied by 10^9999.9
        eu.esa.sar.iogdal.alos2.Alos2GeoTiffProductReader.setCalibrationFactor(absRoot, imageFiles,
                metadataSummary);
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
            org.esa.snap.core.util.SystemUtils.LOG.warning("ALOS-4: no geocoding from the summary corners: " + e);
        }
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        throw new IOException("ALOS-4: " + destBand.getName() + " is read through its source image");
    }
}
