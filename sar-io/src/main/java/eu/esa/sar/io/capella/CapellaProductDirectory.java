/*
 * Copyright (C) 2021 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.io.capella;

import eu.esa.sar.commons.io.ImageIOFile;
import eu.esa.sar.commons.io.JSONProductDirectory;
import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.io.geotiffxml.GeoTiffUtils;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.util.ImageUtils;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.geotools.referencing.CRS;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.Map;

import static eu.esa.sar.io.sentinel1.Sentinel1Directory.sentinelDateFormat;
import static eu.esa.snap.core.dataio.CfConstants.SCALE_FACTOR;

/**
 * This class represents a product directory.
 */
public class CapellaProductDirectory extends JSONProductDirectory {

    private int width, height;
    private final String productName;
    private String pol;
    private String productType;
    private double scaleFactor;
    private String calibration = null;
    private Product bandProduct;

    private static final GeoTiffProductReaderPlugIn geoTiffPlugIn = new GeoTiffProductReaderPlugIn();
    private final DateFormat standardDateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd HH:mm:ss");

    public CapellaProductDirectory(final File inputFile) {
        super(inputFile);

        productName = inputFile.getName().replace("_extended.json", "");
    }

    @Override
    public void close() throws IOException  {
        super.close();
        if(bandProduct != null) {
            bandProduct.dispose();
        }
    }

    protected void addAbstractedMetadataHeader(final MetadataElement root) {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origProdRoot = AbstractMetadata.addOriginalProductMetadata(root);

        final MetadataElement productMetadata = origProdRoot.getElement("ProductMetadata");
        final MetadataElement collect = productMetadata.getElement("collect");
        productType = resolveProductType(productMetadata.getAttributeString("product_type", null), productName);
        setSLC(getProductType().equals("SLC"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "Capella");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, getProductName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, getProductType());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, getProductDescription());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, getProductType().equals("SLC") ? "COMPLEX" : "DETECTED");
        if (isTerrainCorrectedProductType(getProductType())) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PROC_TIME, ReaderUtils.getTime(productMetadata, "processing_time", standardDateFormat));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, collect.getAttributeString("mode"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ProcessingSystemIdentifier, productMetadata.getAttributeString("software_version"));

        final MetadataElement image = collect.getElement("image");
        final MetadataElement imageGeometry = image.getElement("image_geometry");

        width = image.getAttributeInt("columns");
        height = image.getAttributeInt("rows");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, width);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, height);
        if (imageGeometry.getAttribute("delta_range_sample") != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, imageGeometry.getAttributeDouble("delta_range_sample"));
        } else {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, image.getAttributeDouble("pixel_spacing_column"));
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, image.getAttributeDouble("pixel_spacing_row"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, image.getAttributeDouble("range_looks"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, image.getAttributeDouble("azimuth_looks"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.algorithm, image.getAttributeString("algorithm"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 1);

        final String radiometry = image.getAttributeString("radiometry");
        scaleFactor = image.getAttributeDouble(SCALE_FACTOR);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.calibration_factor, scaleFactor);
        if (radiometry.contains("nought")) {
            calibration = radiometry.contains("gamma") ? "Gamma0" : radiometry.contains("sigma") ? "Sigma0" : "Beta0";
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.abs_calibration_flag, radiometry.contains("sigma")?1:0);
        }

        if(isSLC()) {
            if(imageGeometry.containsAttribute("range_to_first_sample")) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.slant_range_to_first_pixel,
                        imageGeometry.getAttributeDouble("range_to_first_sample"));
            }
        }

        final ProductData.UTC firstLineTime;
        if(imageGeometry.containsAttribute("first_line_time")) {
            firstLineTime = ReaderUtils.getTime(imageGeometry, "first_line_time", standardDateFormat);
        } else {
            firstLineTime = ReaderUtils.getTime(collect, "start_timestamp", standardDateFormat);
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, firstLineTime);

        final double firstTime = firstLineTime.getMJD() * 24.0 * 3600.0;
        final MetadataAttribute attribute = imageGeometry.getAttribute("delta_line_time");
        if (attribute != null) {
            final double delta_line_time = imageGeometry.getAttributeDouble("delta_line_time");
            final double lastTime = firstTime + (height - 1) * delta_line_time;
            final ProductData.UTC lastLineTime = new ProductData.UTC(lastTime / 3600.0 / 24.0);

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, lastLineTime);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval, delta_line_time);
        } else {
            final MetadataElement centerPixel = image.getElement("center_pixel");
            final ProductData.UTC centerTime = ReaderUtils.getTime(centerPixel, "center_time", standardDateFormat);
            final double midTime = centerTime.getMJD() * 24.0 * 3600.0;
            final double imageDuration = (midTime - firstTime) * 2.0;
            final double lastTime = firstTime + imageDuration;
            final ProductData.UTC lastLineTime = new ProductData.UTC(lastTime / 3600.0 / 24.0);

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, lastLineTime);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                    ReaderUtils.getLineTimeInterval(firstLineTime, lastLineTime, height));
        }

        final MetadataElement state = collect.getElement("state");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, state.getAttributeString("direction", "unknown").toUpperCase());

        final MetadataElement radar = collect.getElement("radar");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency, radar.getAttributeDouble("center_frequency") / Constants.oneMillion);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, radar.getAttributeString("pointing"));

        final MetadataElement prfElem = radar.getElement("prf");
        final MetadataElement prf = prfElem.getElement("prf");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.pulse_repetition_frequency, prf.getAttributeDouble("prf"));

        final String transmit_polarization = radar.getAttributeString("transmit_polarization");
        final String receive_polarization = radar.getAttributeString("receive_polarization");
        pol = (transmit_polarization + receive_polarization).toUpperCase();
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, pol);

        addOrbitStateVectors(absRoot, state.getElement("state_vectors"));
    }

    @Override
    protected String getProductName() {
        return productName;
    }

    @Override
    protected String getProductType() {
        return productType != null ? productType : productTypeFromName(productName);
    }

    /**
     * The product type from the metadata's top-level {@code product_type} (SLC, GEO, GEC, ...) when
     * present; otherwise derived from the file name.
     */
    static String resolveProductType(final String jsonProductType, final String productName) {
        if (jsonProductType != null && !jsonProductType.trim().isEmpty()) {
            return jsonProductType.trim().toUpperCase();
        }
        return productTypeFromName(productName);
    }

    static String productTypeFromName(final String productName) {
        if (productName.contains("SLC")) {
            return "SLC";
        }
        // GEC is projected onto the ellipsoid; do not report it as the DEM-corrected GEO product.
        return productName.contains("_GEC_") ? "GEC" : "GEO";
    }

    /**
     * True for the GEO (Geocoded Terrain Corrected) product, which Capella geocodes and terrain corrects
     * with a DEM. GEC (Geocoded Ellipsoid Corrected) uses the WGS84 ellipsoid at the average scene
     * height without a DEM; SLC and SICD stay in radar geometry.
     */
    static boolean isTerrainCorrectedProductType(final String productType) {
        return productType != null && productType.trim().equalsIgnoreCase("GEO");
    }

    @Override
    protected String getProductDescription() {
        return productDescription(getProductType());
    }

    /**
     * SLC keeps its long name; every other type, GEO and GEC included, is described by its product type
     * (GEO has always been described as "GEO", so existing outputs are unchanged).
     */
    static String productDescription(final String productType) {
        return "SLC".equals(productType) ? "Single Look Complex" : productType;
    }

    double getScaleFactor() {
        return scaleFactor;
    }

    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        final String name = getBandFileNameFromImage(imgPath);
        if ((name.endsWith("tif")) && name.startsWith(productName) && !name.contains("preview")) {
            try {
                ImageInputStream imgStream = null;
                if(!productDir.isCompressed()) {
                    File file = productDir.getFile(imgPath);
                    if (file.length() == 0) {
                        throw new IOException("Product is corrupt or incomplete: " + imgPath + " is empty"); // was skipped: the band went missing
                    }
                    imgStream = ImageUtils.getImageInputStream(file);
                } else {
                    final Dimension bandDimensions = new Dimension(width, height);
                    final InputStream inStream = getInputStream(imgPath);
                    if (inStream.available() > 0) {
                        imgStream = checkImageExtent(ImageIOFile.createImageInputStream(inStream, bandDimensions), imgPath);
                    } else {
                        inStream.close();
                        throw new IOException("Product is corrupt or incomplete: " + imgPath + " is empty"); // was skipped: the band went missing
                    }
                }
                if(imgStream != null) {
                    final ImageIOFile img = new ImageIOFile(name, imgStream, GeoTiffUtils.getTiffIIOReader(imgStream),
                            1, 1, ProductData.TYPE_INT32, productInputFile);
                    bandImageFileMap.put(img.getName(), img);

                    ProductReader reader = geoTiffPlugIn.createReaderInstance();
                    bandProduct = reader.readProductNodes(productDir.getFile(imgPath), null);
                }
            } catch (Exception e) {
                throw new IOException("Unable to read image file " + imgPath + ": " + e.getMessage(), e);
            }
        }
    }

    private static String getProcessorVersion(final MetadataElement absRoot) {
        String processingVersion = absRoot.getAttributeString(AbstractMetadata.ProcessingSystemIdentifier);
        if(processingVersion != null) {
            processingVersion =  processingVersion.replace("v","");
        }
        return processingVersion;
    }

    /**
     * Numeric comparison of a dotted version ("1.10.0" is after "1.6.20"); the string compare got that wrong and a
     * missing version was an NPE (review 3f). Unknown / unparsable versions count as not before (no no-data guess).
     */
    static boolean isVersionBefore(final String version, final int... reference) {
        if (version == null || version.trim().isEmpty()) {
            return false;
        }
        final String[] parts = version.trim().replaceFirst("^[vV]", "").split("[.\\-_]");
        if (parts.length == 0 || !parts[0].matches("\\d.*")) {
            return false; // no leading number: unparsable
        }
        for (int i = 0; i < reference.length; i++) {
            final int v;
            try {
                v = i < parts.length && !parts[i].isEmpty()
                        ? Integer.parseInt(parts[i].replaceAll("\\D.*$", "")) : 0;
            } catch (NumberFormatException e) {
                return false;
            }
            if (v != reference[i]) {
                return v < reference[i];
            }
        }
        return false;
    }

    @Override
    protected void addBands(final Product product) {

        if(bandImageFileMap.isEmpty()) {
            return;
        }

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);

        double NoDataValue = 0;
        if(!isSLC() && isVersionBefore(getProcessorVersion(absRoot), 1, 6, 20)) {
            NoDataValue = bandProduct.getBandAt(0).getSampleFloat(0,0);
        }

        for (Map.Entry<String, ImageIOFile> stringImageIOFileEntry : bandImageFileMap.entrySet()) {
            final ImageIOFile img = stringImageIOFileEntry.getValue();
            int numImages = img.getNumImages();

            String suffix = pol;
            if (isSLC()) {
                numImages *= 2; // real + imaginary
            }

            String bandName;
            boolean real = true;
            Band lastRealBand = null;
            for (int i = 0; i < numImages; ++i) {

                if (isSLC()) {
                    String unit;

                    for (int b = 0; b < img.getNumBands(); ++b) {
                        if (real) {
                            bandName = "i" + '_' + suffix;
                            unit = Unit.REAL;
                        } else {
                            bandName = "q" + '_' + suffix;
                            unit = Unit.IMAGINARY;
                        }

                        final Band band = new Band(bandName, ProductData.TYPE_FLOAT32, width, height);
                        band.setUnit(unit);
                        band.setNoDataValueUsed(true);
                        band.setNoDataValue(NoDataValue);

                        product.addBand(band);
                        final ImageIOFile.BandInfo bandInfo = new ImageIOFile.BandInfo(band, img, 0, b);
                        bandMap.put(band, bandInfo);

                        if (real) {
                            lastRealBand = band;
                        } else {
                            ReaderUtils.createVirtualIntensityBand(product, lastRealBand, band, '_' + suffix);
                            bandInfo.setRealBand(lastRealBand);
                            bandMap.get(lastRealBand).setImaginaryBand(band);
                        }
                        real = !real;

                        // reset to null so it doesn't adopt a geocoding from the bands
                        product.setSceneGeoCoding(null);
                    }
                } else {
                    for (int b = 0; b < img.getNumBands(); ++b) {
                        bandName = calibration != null ? calibration : "Amplitude";
                        bandName += '_' + suffix;
                        final Band band = new Band(bandName, ProductData.TYPE_FLOAT32, width, height);
                        band.setUnit(calibration != null ? Unit.INTENSITY : Unit.AMPLITUDE);
                        band.setNoDataValueUsed(true);
                        band.setNoDataValue(NoDataValue);

                        product.addBand(band);
                        bandMap.put(band, new ImageIOFile.BandInfo(band, img, i, b));

                        if(calibration == null) {
                            SARReader.createVirtualIntensityBand(product, band, '_' + suffix);
                        }

                        // reset to null so it doesn't adopt a geocoding from the bands
                        product.setSceneGeoCoding(null);
                    }
                }
            }
        }
    }

    private void addOrbitStateVectors(final MetadataElement absRoot, final MetadataElement orbitList) {
        final MetadataElement orbitVectorListElem = absRoot.getElement(AbstractMetadata.orbit_state_vectors);

        final MetadataElement[] stateVectorElems = orbitList.getElements();
        for (int i = 1; i <= stateVectorElems.length; ++i) {
            addVector(AbstractMetadata.orbit_vector, orbitVectorListElem, stateVectorElems[i - 1], i);
        }

        // set state vector time
        if (absRoot.getAttributeUTC(AbstractMetadata.STATE_VECTOR_TIME, AbstractMetadata.NO_METADATA_UTC).
                equalElems(AbstractMetadata.NO_METADATA_UTC)) {

            DateFormat dateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd HH:mm:ss");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME,
                                          ReaderUtils.getTime(stateVectorElems[0], "time", dateFormat));
        }
    }

    private void addVector(final String name, final MetadataElement orbitVectorListElem,
                           final MetadataElement orbitElem, final int num) {
        final MetadataElement orbitVectorElem = new MetadataElement(name + num);

        final MetadataElement positionElem = orbitElem.getElement("position");
        final MetadataElement velocityElem = orbitElem.getElement("velocity");

        orbitVectorElem.setAttributeUTC(AbstractMetadata.orbit_vector_time,
                                        ReaderUtils.getTime(orbitElem, "time", sentinelDateFormat));

        String xPosName = positionElem.containsAttribute("x") ? "x" : "position1";
        String yPosName = positionElem.containsAttribute("y") ? "y" : "position2";
        String zPosName = positionElem.containsAttribute("z") ? "z" : "position3";
        // velocity names from the velocity element (were chosen by testing the position element, review 3f)
        String xVelName = velocityElem.containsAttribute("x") ? "x" : "velocity1";
        String yVelName = velocityElem.containsAttribute("y") ? "y" : "velocity2";
        String zVelName = velocityElem.containsAttribute("z") ? "z" : "velocity3";

        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos,
                positionElem.getAttributeDouble(xPosName, 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos,
                positionElem.getAttributeDouble(yPosName, 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos,
                positionElem.getAttributeDouble(zPosName, 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel,
                velocityElem.getAttributeDouble(xVelName, 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel,
                velocityElem.getAttributeDouble(yVelName, 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel,
                velocityElem.getAttributeDouble(zVelName, 0));

        orbitVectorListElem.addElement(orbitVectorElem);
    }

    @Override
    protected void addGeoCoding(final Product product) {
        if(bandProduct != null) {
            ProductUtils.copyGeoCoding(bandProduct, product);
        }

        if(product.getSceneGeoCoding() == null) {
            try {
                final MetadataElement origProdRoot = AbstractMetadata.getOriginalProductMetadata(product);
                final MetadataElement productMetadata = origProdRoot.getElement("ProductMetadata");
                final MetadataElement collect = productMetadata.getElement("collect");
                final MetadataElement image = collect.getElement("image");
                final MetadataElement imageGeometry = image.getElement("image_geometry");

                if(imageGeometry.containsElement("coordinate_system")) {
                    final MetadataElement coordinateSystem = imageGeometry.getElement("coordinate_system");
                    final MetadataElement geotransform = imageGeometry.getElement("geotransform");

                    double easting = geotransform.getAttributeDouble("geotransform1");
                    double northing = geotransform.getAttributeDouble("geotransform4");
                    double pixelSizeX = image.getAttributeDouble("pixel_spacing_column");
                    double pixelSizeY = image.getAttributeDouble("pixel_spacing_row");

                    final CoordinateReferenceSystem crs = CRS.parseWKT(coordinateSystem.getAttributeString("WKT"));
                    CrsGeoCoding crsGeoCoding = new CrsGeoCoding(crs, product.getSceneRasterWidth(), product.getSceneRasterHeight(),
                            easting, northing, pixelSizeX, pixelSizeY, 0, 0);
                    product.setSceneGeoCoding(crsGeoCoding);
                }
            } catch (Exception e) {
                SystemUtils.LOG.severe("unable to create geocoding");
            }
        }
    }

    @Override
    protected void addTiePointGrids(final Product product) {

        final int gridWidth = 4;
        final int gridHeight = 4;
        final double subSamplingX = (double) product.getSceneRasterWidth() / (gridWidth - 1);
        final double subSamplingY = (double) product.getSceneRasterHeight() / (gridHeight - 1);
        if (subSamplingX == 0 || subSamplingY == 0)
            return;

        final MetadataElement origProdRoot = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement productMetadata = origProdRoot.getElement("ProductMetadata");
        final MetadataElement collect = productMetadata.getElement("collect");
        final MetadataElement image = collect.getElement("image");
        final MetadataElement centerPixel = image.getElement("center_pixel");
        final double incidenceAngle = centerPixel.getAttributeDouble("incidence_angle");

        final double[] incidenceCorners = new double[] { incidenceAngle,incidenceAngle,incidenceAngle,incidenceAngle};

        if (product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) == null) {
            final float[] fineAngles = new float[gridWidth * gridHeight];
            ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, incidenceCorners, fineAngles);

            final TiePointGrid incidentAngleGrid = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, gridWidth, gridHeight, 0, 0,
                    subSamplingX, subSamplingY, fineAngles);
            incidentAngleGrid.setUnit(Unit.DEGREES);
            product.addTiePointGrid(incidentAngleGrid);
        }

        if (isSLC() && product.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME) == null) {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            final double slantRangeToFirstPixel = absRoot.getAttributeDouble(
                    AbstractMetadata.slant_range_to_first_pixel, 0);
            final double rangeSpacing = absRoot.getAttributeDouble(AbstractMetadata.range_spacing, 0);

            if (slantRangeToFirstPixel > 0 && rangeSpacing > 0) {
                final double slantRangeToLastPixel = slantRangeToFirstPixel +
                        (product.getSceneRasterWidth() - 1) * rangeSpacing;

                // Convert slant range distance (m) to two-way travel time (ns)
                final double firstTimeNs = slantRangeToFirstPixel / Constants.halfLightSpeed * Constants.oneBillion;
                final double lastTimeNs = slantRangeToLastPixel / Constants.halfLightSpeed * Constants.oneBillion;

                final double[] slantRangeCorners = new double[]{
                        firstTimeNs, lastTimeNs, firstTimeNs, lastTimeNs
                };

                final float[] fineSlantRange = new float[gridWidth * gridHeight];
                ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight, slantRangeCorners, fineSlantRange);

                final TiePointGrid slantRangeGrid = new TiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME,
                        gridWidth, gridHeight, 0, 0, subSamplingX, subSamplingY, fineSlantRange);
                slantRangeGrid.setUnit(Unit.NANOSECONDS);
                product.addTiePointGrid(slantRangeGrid);
            }
        }
    }
}
