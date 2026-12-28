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
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.reader.plugins.GTiffDriverProductReaderPlugIn;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.awt.Dimension;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * An Umbra detected-product delivery: one GeoTIFF (GEC, MM or CSI) and its metadata, in a folder or a zip.
 */
public class UmbraProductDirectory extends JSONProductDirectory {

    private static final GTiffDriverProductReaderPlugIn geoTiffPlugIn = new GTiffDriverProductReaderPlugIn();

    private final File inputFile;
    private final List<Product> bandProducts = new ArrayList<>();

    private String productName = "Umbra";
    private String productType = "GEC";
    private String productDescription = "";

    private JSONObject stacJson;
    private UmbraMetadata meta;
    private String imageName;   // file name or zip entry of the GeoTIFF to read
    private File imageFile;     // the GeoTIFF on disk (extracted from the zip if needed)
    private GeoCoding geoCoding;

    /**
     * @param inputFile  what the user opened: a folder, a GeoTIFF, a metadata json or a zip
     * @param headerFile the delivery's metadata json, or the zip itself
     */
    public UmbraProductDirectory(final File inputFile, final File headerFile) {
        super(headerFile);
        this.inputFile = inputFile;
    }

    @Override
    public void close() throws IOException {
        for (Product bandProduct : bandProducts) {
            bandProduct.closeIO();
            bandProduct.dispose();
        }
        bandProducts.clear();
        super.close(); // closes the zip VirtualDir, which removes any extracted GeoTIFF
    }

    UmbraMetadata getUmbraMetadata() {
        return meta;
    }

    @Override
    public void readProductDirectory() throws IOException {
        final JSONObject primary;
        if (ZipUtils.isZip(productInputFile)) {
            final List<String> entries = Arrays.asList(getProductDir().listAllFiles());
            final String metadataEntry = UmbraReaderPlugIn.selectMetadata(entries, null);
            final String stacEntry = UmbraReaderPlugIn.selectStac(entries, null);
            if (metadataEntry == null && stacEntry == null) {
                throw new IOException("Umbra archive " + productInputFile.getName() + " has no Umbra metadata " +
                        "(*_METADATA.json, *_MM.json or *.stac.v2.json); extract it and open the GeoTIFF with the " +
                        "GeoTIFF reader, or the *_SICD*.nitf with the Umbra SICD reader");
            }
            primary = metadataEntry == null || metadataEntry.equals(stacEntry) ? null : parse(metadataEntry);
            stacJson = stacEntry == null ? null : parse(stacEntry);
            imageName = UmbraReaderPlugIn.selectImage(entries, null);
            if (imageName == null) {
                throw new IOException("Umbra archive " + productInputFile.getName() + " has no detected GeoTIFF " +
                        "(GEC / MM / CSI). Zipped SICD and CPHD are not supported: extract the archive and open the " +
                        "*_SICD*.nitf with the Umbra SICD reader");
            }
        } else {
            final boolean headerIsStac = UmbraReaderPlugIn.isStacName(productInputFile.getName());
            primary = headerIsStac ? null : parse(productInputFile);
            final File stacFile = headerIsStac ? productInputFile : UmbraReaderPlugIn.findStacSibling(productInputFile);
            stacJson = stacFile == null ? null : parse(stacFile);
            if (isImage(inputFile)) {
                imageName = inputFile.getName();
            } else {
                final String[] names = getBaseDir().list();
                imageName = names == null ? null : UmbraReaderPlugIn.selectImage(Arrays.asList(names),
                        UmbraReaderPlugIn.collectPrefix(productInputFile.getName()));
            }
            if (imageName == null) {
                throw new IOException("No Umbra GEC / MM / CSI GeoTIFF found next to " + productInputFile);
            }
        }
        this.json = primary != null ? primary : stacJson;
        this.meta = UmbraMetadata.parse(primary, stacJson);

        productType = UmbraReaderPlugIn.isCsiName(imageName) ? "CSI" : "GEC";
        final String prefix = UmbraReaderPlugIn.collectPrefix(imageName);
        productName = (prefix != null ? prefix : stripExtension(UmbraReaderPlugIn.baseName(imageName))) + "_" + productType;
    }

    private static boolean isImage(final File f) {
        return f.isFile() && UmbraReaderPlugIn.isImageName(f.getName());
    }

    private static String stripExtension(final String n) {
        final int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private JSONObject parse(final String zipEntry) throws IOException {
        try (InputStream is = getInputStream(zipEntry)) {
            return parse(is, zipEntry);
        }
    }

    private static JSONObject parse(final File file) throws IOException {
        try (InputStream is = Files.newInputStream(file.toPath())) {
            return parse(is, file.getPath());
        }
    }

    private static JSONObject parse(final InputStream is, final String name) throws IOException {
        try (Reader r = new InputStreamReader(is, StandardCharsets.UTF_8)) {
            return (JSONObject) new JSONParser().parse(r);
        } catch (Exception e) {
            throw new IOException("Unable to parse Umbra metadata " + name + ": " + e.getMessage(), e);
        }
    }

    @Override
    protected MetadataElement addMetaData() throws IOException {
        final MetadataElement root = new MetadataElement(Product.METADATA_ROOT_NAME);
        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(root);
        if (json != null && json != stacJson) {
            orig.addElement(toElement("ProductMetadata", json));
        }
        if (stacJson != null) {
            orig.addElement(toElement("StacItem", stacJson));
        }
        addAbstractedMetadataHeader(root);
        return root;
    }

    /** JSON to metadata without the XML-name restrictions of jsonToXML (STAC keys such as "Umbra SAR Processor"). */
    static MetadataElement toElement(final String name, final JSONObject json) {
        final MetadataElement elem = new MetadataElement(name);
        for (Object key : json.keySet()) {
            addValue(elem, String.valueOf(key), json.get(key));
        }
        return elem;
    }

    private static void addValue(final MetadataElement parent, final String key, final Object value) {
        if (value instanceof JSONObject) {
            parent.addElement(toElement(key, (JSONObject) value));
        } else if (value instanceof JSONArray) {
            final MetadataElement list = new MetadataElement(key);
            int cnt = 1;
            for (Object o : (JSONArray) value) {
                if (o instanceof JSONObject || o instanceof JSONArray) {
                    addValue(list, key, o);
                } else {
                    list.setAttributeString(key + cnt++, String.valueOf(o));
                }
            }
            parent.addElement(list);
        } else {
            parent.setAttributeString(key, String.valueOf(value));
        }
    }

    @Override
    protected void addImageFile(final String imgPath, final MetadataElement newRoot) {
        // the single GeoTIFF is selected in readProductDirectory and read in findImages
    }

    @Override
    protected void findImages(final MetadataElement newRoot) throws IOException {
        if (ZipUtils.isZip(productInputFile)) {
            SystemUtils.LOG.info("Umbra: extracting " + imageName + " from " + productInputFile.getName());
            imageFile = getProductDir().getFile(imageName);
        } else {
            imageFile = new File(getBaseDir(), imageName);
        }
        if (!imageFile.isFile() || imageFile.length() == 0) {
            throw new IOException("Umbra GeoTIFF " + imageFile + " is missing or empty");
        }
        final ProductReader geoTiffReader = geoTiffPlugIn.createReaderInstance();
        final Product bandProduct = geoTiffReader.readProductNodes(imageFile, null);
        bandProduct.setName(imageFile.getName());
        bandProducts.add(bandProduct);
        geoCoding = UmbraGeoCoding.fromGdal(imageFile, bandProduct.getSceneRasterWidth(), bandProduct.getSceneRasterHeight());
        if (geoCoding == null) {
            geoCoding = bandProduct.getSceneGeoCoding();
        }
    }

    /** The raster is authoritative: the JSON sizes describe the full GEC and are wrong for subsets such as *_GEC_sm.tif. */
    @Override
    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        final Product raster = bandProducts.get(0);
        final int w = raster.getSceneRasterWidth();
        final int h = raster.getSceneRasterHeight();
        final MetadataElement absRoot = newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        if (meta.numCols != null && meta.numRows != null && (meta.numCols != w || meta.numRows != h)) {
            SystemUtils.LOG.info("Umbra: " + imageName + " is " + w + "x" + h + " while the metadata states " +
                    meta.numCols + "x" + meta.numRows + "; using the raster size");
        }
        setDimensions(absRoot, meta, w, h);
        return new Dimension(w, h);
    }

    static void setDimensions(final MetadataElement absRoot, final UmbraMetadata meta, final int w, final int h) {
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, w);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, h);
        if (meta.startTime != null) {
            final ProductData.UTC end = meta.endTime != null ? meta.endTime : meta.startTime;
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                    ReaderUtils.getLineTimeInterval(meta.startTime, end, h));
        }
    }

    @Override
    protected void addBands(final Product product) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final String pol = absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar);
        final int noDataValue = 0;

        for (Product bandProduct : bandProducts) {
            if ("CSI".equals(productType) && bandProduct.getNumBands() >= 3) {
                final String[] names = {"r", "g", "b"};
                for (int i = 0; i < names.length; i++) {
                    final Band band = ProductUtils.copyBand(bandProduct.getBandAt(i).getName(), bandProduct,
                            names[i], product, true);
                    band.setUnit(Unit.AMPLITUDE);
                    band.setNoDataValueUsed(true);
                    band.setNoDataValue(noDataValue);
                }
                continue;
            }
            for (int b = 0; b < bandProduct.getNumBands(); ++b) {
                final String suffix = bandProduct.getNumBands() == 1 ? pol : pol + "_" + (b + 1);
                final Band band = ProductUtils.copyBand(bandProduct.getBandAt(b).getName(), bandProduct,
                        "Amplitude_" + suffix, product, true);
                band.setUnit(Unit.AMPLITUDE);
                band.setNoDataValueUsed(true);
                band.setNoDataValue(noDataValue);
                SARReader.createVirtualIntensityBand(product, band, '_' + suffix);
            }
        }
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        // GEC is already terrain-corrected to the ellipsoid; downstream Range-Doppler
        // TC will refuse it via the standard is_terrain_corrected check.
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        setCommonMetadata(absRoot, meta, productInputFile.getName());

        productDescription = meta.productSku != null ? meta.productSku : "";
        if ("GEC".equals(productType)) {
            if (meta.calibrationScale != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.calibration_factor, meta.calibrationScale);
            } else {
                SystemUtils.LOG.warning("Umbra GEC: no calibration scale factor found in JSON; " +
                        "Calibration operator will refuse this product until the field is identified.");
            }
        }
    }

    /** Abstracted metadata shared by the GeoTIFF and the SIDD readers. */
    static void setCommonMetadata(final MetadataElement absRoot, final UmbraMetadata meta, final String source) {
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "Umbra");
        if (meta.productSku != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, meta.productSku);
        }
        if (meta.acquisitionMode != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, meta.acquisitionMode);
        }
        if (meta.rangeResolution != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, meta.rangeResolution);
        }
        if (meta.azimuthResolution != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, meta.azimuthResolution);
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, meta.rangeLooks != null ? meta.rangeLooks : 1);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, meta.azimuthLooks != null ? meta.azimuthLooks : 1);

        String pol = meta.polarization;
        if (pol == null) {
            // 1.2.0 and MM 3.x metadata state no polarization; Umbra collected VV only until HH was introduced
            // in 2025, by which time deliveries carry a STAC item with sar:polarizations.
            SystemUtils.LOG.warning("Umbra: " + source + " states no polarization; assuming VV");
            pol = "VV";
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, pol);

        if (meta.pass != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, meta.pass);
            SystemUtils.LOG.fine("Umbra: pass " + meta.pass + " from " + meta.passSource);
        }
        if (meta.lookDirection != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, meta.lookDirection);
        }
        if (meta.radarFrequencyMHz != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency, meta.radarFrequencyMHz);
        }
        if (meta.incidenceAngleDeg != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_near, meta.incidenceAngleDeg);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_far, meta.incidenceAngleDeg);
        }
        if (meta.startTime != null) {
            final ProductData.UTC end = meta.endTime != null ? meta.endTime : meta.startTime;
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, meta.startTime);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, end);
        } else {
            SystemUtils.LOG.severe("Umbra: no acquisition time in " + source);
        }
    }

    @Override
    protected void addGeoCoding(final Product product) {
        if (geoCoding != null) {
            // Replace whatever the copied bands brought along: only the full affine transform is correct.
            product.setSceneGeoCoding(geoCoding);
            UmbraGeoCoding.setSpacingFromGeoCoding(product, geoCoding);
        } else {
            // No fallback from the footprint polygon: Umbra rasters are rotated with respect to north, so a
            // lat/lon box (or any 4 footprint vertices) cannot be tied to the raster corners.
            SystemUtils.LOG.warning("Umbra: " + imageName + " carries no georeferencing; product has no geocoding");
        }
    }

    @Override
    protected void addTiePointGrids(final Product product) {
        addIncidenceAngleGrid(product, meta);
    }

    /**
     * Constant 2x2 incidence-angle TPG: Umbra scenes are small (typically 5x5 km), so the scene-centre incidence
     * angle is the right granularity. UmbraCalibrator reads this in the GEC-fallback path.
     */
    static void addIncidenceAngleGrid(final Product product, final UmbraMetadata meta) {
        if (meta.incidenceAngleDeg == null || product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) != null) {
            return;
        }
        final int gw = 2, gh = 2;
        final float[] data = new float[gw * gh];
        Arrays.fill(data, meta.incidenceAngleDeg.floatValue());
        final int numRg = product.getSceneRasterWidth();
        final int numAz = product.getSceneRasterHeight();
        final TiePointGrid tpg = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE,
                gw, gh, 0, 0, (double) (numRg - 1) / (gw - 1), (double) (numAz - 1) / (gh - 1), data);
        tpg.setUnit(Unit.DEGREES);
        product.addTiePointGrid(tpg);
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
}
