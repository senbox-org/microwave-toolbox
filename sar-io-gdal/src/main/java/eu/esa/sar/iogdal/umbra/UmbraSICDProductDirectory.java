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
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.reader.plugins.NITFDriverProductReaderPlugIn;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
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
public class UmbraSICDProductDirectory extends JSONProductDirectory {

    private String productName = "Umbra";
    private String productType = "Umbra";
    private String productDescription = "";

    private final DateFormat dateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd_HH:mm:ss");

    private static final NITFDriverProductReaderPlugIn nitfPlugin = new NITFDriverProductReaderPlugIn();
    private final List<Product> bandProducts = new ArrayList<>();
    private final File nitfFile;

    public UmbraSICDProductDirectory(final File nitfFile, final File headerFile) {
        super(headerFile);
        this.nitfFile = nitfFile;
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

    @Override
    protected void findImages(final MetadataElement newRoot) throws IOException {
        addImageFile(nitfFile.getAbsolutePath(), newRoot);
    }

    @Override
    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        if (nitfFile.exists() && nitfFile.length() > 0) {
            final ProductReader nitfReader = nitfPlugin.createReaderInstance();
            final Product bandProduct = nitfReader.readProductNodes(nitfFile, null);
            bandProduct.setName(nitfFile.getName());
            bandProducts.add(bandProduct);

            ProductUtils.copyMetadata(bandProduct.getMetadataRoot(),
                    newRoot.getElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA));
        }
    }

    @Override
    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        Dimension dim = super.getProductDimensions(newRoot);
        if (dim.width == 0 && !bandProducts.isEmpty()) {
            int w = bandProducts.get(0).getSceneRasterWidth();
            int h = bandProducts.get(0).getSceneRasterHeight();
            return new Dimension(w, h);
        }
        return dim;
    }

    @Override
    protected void addBands(final Product product) {

        if(bandProducts.isEmpty()) {
            return;
        }

        int noDataValue = 0;
        for (Product bandProduct : bandProducts) {
            String bandProductName = bandProduct.getName().toLowerCase();
            if(bandProductName.endsWith("csi-sidd.nitf")) {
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

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            final String pol = absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar);
            String suffix = pol;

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

                        Band band = ProductUtils.copyBand(bandProduct.getBandAt(b).getName(), bandProduct, bandName, product, true);
                        band.setUnit(unit);
                        band.setNoDataValueUsed(true);
                        band.setNoDataValue(noDataValue);

                        if (real) {
                            lastRealBand = band;
                        } else {
                            ReaderUtils.createVirtualIntensityBand(product, lastRealBand, band, '_' + suffix);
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
        MetadataElement collectsElem = productElem.containsElement("collects") ?
                productElem.getElement("collects") : derivedProduct.getElement("collects");

        MetadataElement SICD = null;
        if(derivedProduct.containsElement("SICD")) {
            SICD = derivedProduct.getElement("SICD");
            if (SICD.containsElement("SICD"))
                SICD = SICD.getElement("SICD");
        }

        final String defStr = AbstractMetadata.NO_METADATA_STRING;
        final int defInt = AbstractMetadata.NO_METADATA;

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "Umbra");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.algorithm, "PFA");

        if(SICD != null) {
            MetadataElement groundResolution = getElem(SICD, "groundResolution", "ground_resolution");

            productType = nitfFile.getName().endsWith("SICD.nitf") ? "SICD" : "SIDD";
            setSLC(productType.equals("SICD"));
            productName = productInputFile.getName().substring(0, productInputFile.getName().indexOf("_")) + "_" + productType;

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, isSLC() ? "COMPLEX":"DETECTED");

            if(productElem.containsAttribute("productSku")) {
                productDescription = productElem.getAttributeString("productSku");
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, productDescription);
            }

            if(productElem.containsAttribute("imagingMode")) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, productElem.getAttributeString("imagingMode"));
            }
            //AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SATELLITE, productElem.getAttributeString("umbraSatelliteName"));

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, getDouble(groundResolution, "rangeMeters", "ground_resolution1"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, getDouble(groundResolution, "azimuthMeters", "ground_resolution2"));

            if(SICD.containsAttribute("numRows")) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, getInt(SICD, "numColumns"));
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, getInt(SICD, "numRows"));
            }
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, 1);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, 1);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 0);

        if (collectsElem != null) {
            final MetadataElement collects = collectsElem.getElement("collects");

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, collects.getAttributeString("satelliteTrack"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, collects.getAttributeString("observationDirection").toLowerCase());
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency, collects.getAttributeDouble("radarCenterFrequencyHz")/ Constants.oneMillion);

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

                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME, startTime);
            } catch (Exception e) {
                SystemUtils.LOG.severe("Unable to get product times");
            }

            if(SICD != null) {
                // 1. Generate Orbit State Vectors from the Aperture Reference Point Polynomial
                MetadataElement position = getElem(SICD, "apertureReferencePointPolynomial", "apertureReferencePointPolynomial");
                MetadataElement timeCOA = getElem(collects, "timeOfCenterOfAperturePolynomial", "timeOfCenterOfAperturePolynomial");
                if (position != null && timeCOA != null) {
                    addOrbitStateVectors(absRoot, position, timeCOA);
                }
                // No Doppler polynomial, slant-range-to-first-pixel, PRF, or TPGs are synthesized:
                // this product is PFA / not zero-Doppler. Use InversePFAOp to reformat before
                // running downstream Range-Doppler operators.
            }
        }
    }

    private ProductData.UTC getTime(String timeStr) throws Exception {
        timeStr = timeStr.replace("T", "_").replace("Z", "");
        timeStr = timeStr.substring(0, timeStr.indexOf("."));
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

        // use corner points as alternative to geocoding from GeoTiff
        final MetadataElement origMetadata = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement productElem = origMetadata.getElement("ProductMetadata");

        if(!productElem.containsElement("collects")) {
            return;
        }
        final MetadataElement collects = productElem.getElement("collects").getElement("collects");

        final MetadataElement geometry = collects.getElement("footprintPolygonLla");
        final String type = geometry.getAttributeString("type");

        final MetadataElement coordinatesList1;
        if(type.toLowerCase().equals("multipolygon")) {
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
        // PFA product — no zero-Doppler tie-point grids. InversePFAOp builds the
        // physically-correct TPGs on the resampled output.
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

    private void addOrbitStateVectors(final MetadataElement absRoot, final MetadataElement positionPoly,
                                      final MetadataElement timePoly) {

        final double[] x = getCoefficients(positionPoly.getElement("X"));
        final double[] y = getCoefficients(positionPoly.getElement("Y"));
        final double[] z = getCoefficients(positionPoly.getElement("Z"));
        final double[] dx = polyder(x), dy = polyder(y), dz = polyder(z);

        final ProductData.UTC tStart = absRoot.getAttributeUTC(AbstractMetadata.first_line_time);
        final ProductData.UTC tStop  = absRoot.getAttributeUTC(AbstractMetadata.last_line_time);

        // This is the crucial reference time (t_coa) for the ARP polynomials.
        final double timeOfCenterOfAperture = timePoly.getElement("Coefs").getElement("Coefs").getAttributeDouble("Coefs1");

        final double mjdStart = tStart.getMJD();
        final double mjdStop  = tStop.getMJD();

        final MetadataElement osvList = absRoot.getElement(AbstractMetadata.orbit_state_vectors);

        final int num = 21;
        for (int i = 0; i < num; i++) {
            final double frac = (double) i / (num - 1);
            final double mjd = mjdStart + frac * (mjdStop - mjdStart);
            final double tSec = (mjd - tStart.getMJD()) * 86400.0 - timeOfCenterOfAperture;

            final MetadataElement v = new MetadataElement(AbstractMetadata.orbit_vector + (i + 1));
            final ProductData.UTC vUTC = new ProductData.UTC(mjd);
            v.setAttributeUTC(AbstractMetadata.orbit_vector_time, vUTC);
            v.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos, polyval(x,  tSec));
            v.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos, polyval(y,  tSec));
            v.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos, polyval(z,  tSec));
            v.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel, polyval(dx, tSec));
            v.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel, polyval(dy, tSec));
            v.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel, polyval(dz, tSec));
            osvList.addElement(v);

            if (i == 0) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME, vUTC);
            }
        }
    }

    private static double[] getCoefficients(MetadataElement poly) {
        final List<Double> coeffs = new ArrayList<>();
        // The coefficients are child elements of the "Coefs" element
        final MetadataElement coefsElem = poly.getElement("Coefs");
        if (coefsElem != null) {
            // The JSON parser creates child elements for each item in the array
            for (int i = 1; i <= coefsElem.getNumAttributes(); i++) {
                coeffs.add(coefsElem.getAttributeDouble(coefsElem.getName() + i));
            }
        }
        return coeffs.stream().mapToDouble(d -> d).toArray();
    }

    private static double polyval(double[] p, double x) {
        double y = 0;
        for (int i = p.length - 1; i >= 0; i--) {
            y = y * x + p[i];
        }
        return y;
    }

    private static double[] polyder(double[] p) {
        if (p.length <= 1) {
            return new double[]{0};
        }
        double[] d = new double[p.length - 1];
        for (int i = p.length - 1; i > 0; i--) {
            d[i - 1] = p[i] * i;
        }
        return d;
    }

}
