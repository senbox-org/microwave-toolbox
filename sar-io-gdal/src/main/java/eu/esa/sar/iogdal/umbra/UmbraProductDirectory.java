/*
 * Copyright (C) 2024 Skywatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import eu.esa.sar.commons.io.JSONProductDirectory;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.reader.plugins.GTiffDriverProductReaderPlugIn;
import org.esa.snap.dataio.geotiff.GeoTiffProductReaderPlugIn;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.awt.*;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * This class represents a product directory.
 */
public class UmbraProductDirectory extends JSONProductDirectory {

    private String productName = "Umbra";
    private String productType = "Umbra";
    private String productDescription = "";

    private final DateFormat dateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd_HH:mm:ss");

    //private static final GeoTiffProductReaderPlugIn geoTiffPlugIn = new GeoTiffProductReaderPlugIn();
    private static final GTiffDriverProductReaderPlugIn geoTiffPlugIn = new GTiffDriverProductReaderPlugIn();
    private final List<Product> bandProducts = new ArrayList<>();
    private final File inputFile;
    private final String selectedTifExt;

    public UmbraProductDirectory(final File inputFile, final File headerFile) {
        super(headerFile);
        this.inputFile = inputFile;
        this.selectedTifExt = getSelectedTif();
    }

    @Override
    public void close() throws IOException {
        for (Product bandProduct : bandProducts) {
            bandProduct.closeIO();
            bandProduct.dispose();
        }
        bandProducts.clear();
        super.close();
    }

    @Override
    public void readProductDirectory() {
        File headerFile;
        BufferedReader streamReader;
        JSONParser parser;

        try {
            headerFile = getFile(getRootFolder() + getHeaderFileName());
            streamReader = new BufferedReader(new FileReader(headerFile.getPath()));
            parser = new JSONParser();
            this.json = (JSONObject) parser.parse(streamReader);
        } catch (Exception e) {
            try {
                if (ZipUtils.isZip(productInputFile)) {
                    ZipFile productZip = new ZipFile(productInputFile, ZipFile.OPEN_READ);
                    final Enumeration<? extends ZipEntry> entries = productZip.entries();
                    while (entries.hasMoreElements()) {
                        final ZipEntry zipEntry = entries.nextElement();
                        final String name = zipEntry.getName().toLowerCase();
                        if (name.endsWith("json")) {
                            InputStream is = productZip.getInputStream(zipEntry);
                            streamReader = new BufferedReader(new InputStreamReader(is));
                            parser = new JSONParser();
                            this.json = (JSONObject) parser.parse(streamReader);
                            break;
                        }
                    }
                    if (this.json == null) {
                        throw new Exception("Could not read product directory.");
                    }
                } else {
                    throw e;
                }
            } catch (Exception e2) {
                try {
                    throw new Exception(e2);
                } catch (Exception e1) {
                    e1.printStackTrace();
                }
            }
        }
    }

    private String getSelectedTif() {
        String name = inputFile.getName().toLowerCase();
        if (name.endsWith(".tif")) {
            return name;
        }
        return "gec.tif";
    }

    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        final String name = getBandFileNameFromImage(imgPath).toLowerCase();
        if (name.endsWith(selectedTifExt) && startsWithBaseName(name)) {
            final File file = new File(getBaseDir(), imgPath);
            if (file.exists() && file.length() > 0) {
                final ProductReader geoTiffReader = geoTiffPlugIn.createReaderInstance();
                final Product bandProduct = geoTiffReader.readProductNodes(file, null);
                bandProduct.setName(name);
                bandProducts.add(bandProduct);
            }
        }
    }

    private void findImagesInZipFile(final File inputFile) throws IOException {
        List<InputStream> imgFiles = new ArrayList<>();
        List<String> imgNames = new ArrayList<>();

        try (ZipFile inputZip = new ZipFile(inputFile, ZipFile.OPEN_READ)) {
            final Enumeration<? extends ZipEntry> entries = inputZip.entries();
            while (entries.hasMoreElements()) {
                final ZipEntry zipEntry = entries.nextElement();
                final String name = zipEntry.getName();
                if (name.toUpperCase().endsWith(".TIF")) {
                    imgFiles.add(inputZip.getInputStream(zipEntry));
                    imgNames.add(name);
                }
            }
        } catch (Exception e) {
            imgFiles = null;
        }
        if (imgFiles != null) {
            for (int x = 0; x < imgFiles.size(); x++) {
                addImageFile(imgFiles.get(x), imgNames.get(x));
            }

        }
    }

    private void addImageFile(final InputStream image, final String name) throws IOException {
        final ProductReader geoTiffReader = geoTiffPlugIn.createReaderInstance();
        final Product bandProduct = geoTiffReader.readProductNodes(image, null);
        bandProduct.setName(name);
        bandProducts.add(bandProduct);
    }

    private boolean startsWithBaseName(final String name) {
        String inputFileName = productInputFile.getName().toLowerCase();
        if (inputFileName.contains("umbra")) {
            String baseName = inputFileName.substring(0, inputFileName.indexOf("umbra"));
            return name.startsWith(baseName);
        }
        return true;
    }

    @Override
    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        Dimension dim = super.getProductDimensions(newRoot);
        if (dim.width == 0 && !bandProducts.isEmpty()) {
            int w = bandProducts.getFirst().getSceneRasterWidth();
            int h = bandProducts.getFirst().getSceneRasterHeight();
            return new Dimension(w, h);
        }
        return dim;
    }

    @Override
    protected void addBands(final Product product) {

        if(bandProducts.isEmpty()) {
            return;
        }

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final int width = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line);
        final int height = absRoot.getAttributeInt(AbstractMetadata.num_output_lines);
        final String pol = absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar, "VV");
        int noDataValue = 0;

        for (Product bandProduct : bandProducts) {
            String bandProductName = bandProduct.getName().toLowerCase();
            if(bandProductName.endsWith("csi.tif")) {
                Band r = ProductUtils.copyBand(bandProduct.getBandAt(0).getName(), bandProduct, "r", product, true);
                r.setUnit(Unit.AMPLITUDE);
                r.setNoDataValueUsed(true);
                r.setNoDataValue(noDataValue);

                Band g = ProductUtils.copyBand(bandProduct.getBandAt(1).getName(), bandProduct, "g", product, true);
                g.setUnit(Unit.AMPLITUDE);
                g.setNoDataValueUsed(true);
                g.setNoDataValue(noDataValue);

                Band b = ProductUtils.copyBand(bandProduct.getBandAt(2).getName(), bandProduct, "b", product, true);
                b.setUnit(Unit.AMPLITUDE);
                b.setNoDataValueUsed(true);
                b.setNoDataValue(noDataValue);

                continue;
            }

            int numImages = 1;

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

                    for (int b = 0; b < bandProduct.getNumBands(); ++b) {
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
                        band.setNoDataValue(noDataValue);

                        product.addBand(band);

                        if (real) {
                            lastRealBand = band;
                        } else {
                            ReaderUtils.createVirtualIntensityBand(product, lastRealBand, band, '_' + suffix);
                            bandMap.get(lastRealBand).setImaginaryBand(band);
                        }
                        real = !real;

                        // reset to null so it doesn't adopt a geocoding from the bands
                        product.setSceneGeoCoding(null);
                    }
                } else {
                    for (int b = 0; b < bandProduct.getNumBands(); ++b) {
                        bandName = "Amplitude" + '_' + suffix;
                        Band band = ProductUtils.copyBand(bandProduct.getBandAt(b).getName(), bandProduct, bandName, product, true);
                        band.setUnit(Unit.AMPLITUDE);
                        band.setNoDataValueUsed(true);
                        band.setNoDataValue(noDataValue);

                        SARReader.createVirtualIntensityBand(product, band, '_' + suffix);
                    }
                }
            }
        }
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) {

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origProdRoot = AbstractMetadata.addOriginalProductMetadata(root);
        final MetadataElement productElem = origProdRoot.getElement("ProductMetadata");
        final MetadataElement derivedProduct = getElem(productElem, "derivedProducts", "derived_products");

        final String defStr = AbstractMetadata.NO_METADATA_STRING;
        final int defInt = AbstractMetadata.NO_METADATA;

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");

        productType = selectedTifExt.endsWith("csi.tif") ? "CSI" : "GEC";
        productName = productInputFile.getName().substring(0, productInputFile.getName().indexOf("_")) + "_" + productType;
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);

        assert derivedProduct != null;
        if(derivedProduct.containsElement("GEC")) {
            MetadataElement gec = derivedProduct.getElement("GEC").getElement("GEC");
            MetadataElement groundResolution = gec.getElement("groundResolution");
            MetadataElement looks = gec.getElement("looks");

            productDescription = productElem.getAttributeString("productSku");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, productDescription);

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, productElem.getAttributeString("imagingMode"));
            //AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SATELLITE, productElem.getAttributeString("umbraSatelliteName"));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, groundResolution.getAttributeDouble("rangeMeters"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, groundResolution.getAttributeDouble("azimuthMeters"));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, gec.getAttributeInt("numRows", 0));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, gec.getAttributeInt("numColumns", 0));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, looks.getAttributeDouble("range", 1));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, looks.getAttributeDouble("azimuth", 1));

            // GEC is already terrain-corrected to the ellipsoid; downstream Range-Doppler
            // TC will refuse it via the standard is_terrain_corrected check.
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);

            // Calibration scale factor: Umbra's JSON schema has used several names across
            // product revisions. Try the most-likely fields, log if none found.
            final double scaleFactor = findCalibrationScale(gec, productElem);
            if (scaleFactor > 0.0) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.calibration_factor, scaleFactor);
            } else {
                SystemUtils.LOG.warning("Umbra GEC: no calibration scale factor found in JSON; " +
                        "Calibration operator will refuse this product until the field is identified.");
            }
        } else if(derivedProduct.containsElement("detected_image")) {
            MetadataElement detected_image = derivedProduct.getElement("detected_image");
            MetadataElement groundResolution = detected_image.getElement("ground_resolution");
            MetadataElement qa = detected_image.getElement("qa");

            //AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, productElem.getAttributeString("imagingMode"));
            //AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SATELLITE, productElem.getAttributeString("umbraSatelliteName"));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, groundResolution.getAttributeDouble("ground_resolution1"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, groundResolution.getAttributeDouble("ground_resolution2"));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, detected_image.getAttributeInt("num_rows", 0));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, detected_image.getAttributeInt("num_cols", 0));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, detected_image.getAttributeDouble("range_looks", 1));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, detected_image.getAttributeDouble("azimuth_looks", 1));

//            try {
//                ProductData.UTC startTime = getTime(qa.getAttributeString("startAtUTC"));
//                ProductData.UTC stopTime = getTime(qa.getAttributeString("endAtUTC"));
//
//                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
//                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, stopTime);
//                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
//                        ReaderUtils.getLineTimeInterval(startTime, stopTime,
//                                absRoot.getAttributeInt(AbstractMetadata.num_output_lines)));
//            } catch (Exception e) {
//                SystemUtils.LOG.severe("Unable to get product times");
//            }
        }

        if(productElem.containsElement("collects")) {
            final MetadataElement collects = productElem.getElement("collects").getElement("collects");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, collects.getAttributeString("satelliteTrack"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, collects.getAttributeString("observationDirection").toLowerCase());
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency, collects.getAttributeDouble("radarCenterFrequencyHz"));

            final MetadataElement polarizations = collects.getElement("polarizations");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, polarizations.getAttributeString("polarizations1"));

            try {
                ProductData.UTC startTime = getTime(collects.getAttributeString("startAtUTC"));
                ProductData.UTC stopTime = getTime(collects.getAttributeString("endAtUTC"));

                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, stopTime);
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                        ReaderUtils.getLineTimeInterval(startTime, stopTime,
                                absRoot.getAttributeInt(AbstractMetadata.num_output_lines)));
            } catch (Exception e) {
                SystemUtils.LOG.severe("Unable to get product times");
            }
        }
    }

    private ProductData.UTC getTime(String timeStr) throws Exception {
        timeStr = timeStr.replace("T", "_").replace("Z", "");
        if (timeStr.contains("+")) {
            timeStr = timeStr.substring(0, timeStr.indexOf("+"));
        }
        return ProductData.UTC.parse(timeStr, dateFormat);
    }

    @Override
    protected void addGeoCoding(final Product product) {
        if (product.getSceneGeoCoding() != null) {
            return;
        }

        if(bandProducts.getFirst().getSceneGeoCoding() != null) {
            ProductUtils.copyGeoCoding(bandProducts.getFirst(), product);
            return;
        }

        // use corner points as alternative to geocoding from GeoTiff
        final MetadataElement origMetadata = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement productElem = origMetadata.getElement("ProductMetadata");
        final MetadataElement collects = productElem.getElement("collects").getElement("collects");

        final MetadataElement geometry = collects.getElement("footprintPolygonLla");
        final String type = geometry.getAttributeString("type");

        final MetadataElement coordinatesList1;
        if(type.equalsIgnoreCase("multipolygon")) {
            final MetadataElement coordinatesList0 = geometry.getElement("coordinates");
            coordinatesList1 = coordinatesList0.getElement("coordinates");
        } else {
            coordinatesList1 = geometry.getElement("coordinates");
        }
        final MetadataElement coordinatesList2 = coordinatesList1.getElement("coordinates");
        final MetadataElement[] latLons = coordinatesList2.getElements();

        double[][] floatLatLons = new double[latLons.length][2];
        int x = 0;
        for (MetadataElement ll : latLons) {
            floatLatLons[x][0] = ll.getAttributeDouble("coordinates2");
            floatLatLons[x][1] = ll.getAttributeDouble("coordinates1");
            x = x + 1;
        }
        double[][] bounding = getBoundingBox(floatLatLons);

        final double latUL = bounding[0][0];
        final double lonUL = bounding[0][1];
        final double latUR = bounding[1][0];
        final double lonUR = bounding[1][1];
        final double latLL = bounding[2][0];
        final double lonLL = bounding[2][1];
        final double latLR = bounding[3][0];
        final double lonLR = bounding[3][1];

        final double[] latCorners = new double[]{latUL, latUR, latLL, latLR};
        final double[] lonCorners = new double[]{lonUL, lonUR, lonLL, lonLR};

        ReaderUtils.addGeoCoding(product, latCorners, lonCorners);
    }

    protected static double[][] getBoundingBox(double [][] coordinateList){
        final double [][] boundingBox = new double[4][2];
        double minX, minY, maxX, maxY;
        minX = coordinateList[0][0];
        minY = coordinateList[0][1];
        maxX = coordinateList[0][0];
        maxY = coordinateList[0][1];

        for(double [] coordinate: coordinateList){
            if (coordinate[0] < minX){
                minX = coordinate[0];
            }
            else if (coordinate[0] > maxX){
                maxX = coordinate[0];
            }

            if (coordinate[1] < minY){
                minY = coordinate[1];
            }
            else if (coordinate[1] > maxY){
                maxY = coordinate[1];
            }
        }

        boundingBox[0] = new double[]{minX, maxY}; // UL
        boundingBox[1] = new double[]{maxX, maxY}; // UR
        boundingBox[2] = new double[]{minX, minY}; // LL
        boundingBox[3] = new double[]{maxX, minY}; // LR

        return boundingBox;
    }

    @Override
    protected void addTiePointGrids(final Product product) {
        if (product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) != null) {
            return;
        }
        final MetadataElement origMetadata = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement productElem = origMetadata.getElement("ProductMetadata");
        if (productElem == null || !productElem.containsElement("collects")) {
            return;
        }
        final MetadataElement collects = productElem.getElement("collects").getElement("collects");
        if (!collects.containsAttribute("angleIncidenceDegrees")) {
            return;
        }
        final double incCenter = collects.getAttributeDouble("angleIncidenceDegrees");

        // Constant 2×2 TPG — Umbra GEC scenes are small (typically 5×5 km), so a single
        // scene-center incidence angle is the right granularity. UmbraCalibrator reads
        // this in the GEC-fallback path.
        final int gw = 2, gh = 2;
        final float[] data = new float[gw * gh];
        java.util.Arrays.fill(data, (float) incCenter);
        final int numRg = product.getSceneRasterWidth();
        final int numAz = product.getSceneRasterHeight();
        final TiePointGrid tpg = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE,
                gw, gh, 0, 0, (double) (numRg - 1) / (gw - 1), (double) (numAz - 1) / (gh - 1),
                data);
        tpg.setUnit(Unit.DEGREES);
        product.addTiePointGrid(tpg);
    }

    private static double findCalibrationScale(MetadataElement gec, MetadataElement productElem) {
        final String[] candidates = {
                "scaleFactor", "betaNoughtScaleFactor", "radiometricScaleFactor",
                "calibrationScaleFactor", "betaZeroScaleFactor"
        };
        for (String name : candidates) {
            if (gec.containsAttribute(name)) {
                double v = gec.getAttributeDouble(name);
                if (v > 0.0) return v;
            }
            if (productElem.containsAttribute(name)) {
                double v = productElem.getAttributeDouble(name);
                if (v > 0.0) return v;
            }
        }
        return 0.0;
    }

    @Override
    protected String getProductName() {
        return productName;
    }

    @Override
    protected String getProductDescription() {
        return productDescription;
    }

    @Override
    protected String getProductType() {
        return productType;
    }

    @Override
    protected void findImages(final MetadataElement newRoot) throws IOException {
        final String parentPath = getRelativePathToImageFolder();
        if (ZipUtils.isZip(productInputFile)) {
            findImagesInZipFile(productInputFile);
        } else {
            findImages(parentPath, newRoot);
        }
    }
}
