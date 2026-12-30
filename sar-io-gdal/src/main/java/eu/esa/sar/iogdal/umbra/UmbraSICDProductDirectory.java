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

import eu.esa.sar.iogdal.support.GDALTileImages;

import eu.esa.sar.commons.io.JSONProductDirectory;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;

import java.awt.Dimension;
import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * An Umbra SIDD or CSI-SIDD NITF (read with the GDAL NITF driver) and the metadata of its delivery.
 * SICD NITFs are read by {@link UmbraSICDNativeProductReader}.
 */
public class UmbraSICDProductDirectory extends JSONProductDirectory {

    private String productName = "Umbra";
    private String productType = "SIDD";
    private String productDescription = "";

    /** The SIDD, read tile by tile (see UmbraProductDirectory: the GDAL product reader could recurse without end). */
    private GDALTileImages images;
    private final File nitfFile;

    private JSONObject stacJson;
    private UmbraMetadata meta;
    private GeoCoding geoCoding;

    /**
     * @param nitfFile   the SIDD / CSI-SIDD NITF
     * @param headerFile the delivery's METADATA.json, MM.json or STAC item
     */
    public UmbraSICDProductDirectory(final File nitfFile, final File headerFile) {
        super(headerFile);
        this.nitfFile = nitfFile;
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
    public void readProductDirectory() throws IOException {
        final boolean headerIsStac = UmbraReaderPlugIn.isStacName(productInputFile.getName());
        final JSONObject primary = headerIsStac ? null : parse(productInputFile);
        final File stacFile = headerIsStac ? productInputFile : UmbraReaderPlugIn.findStacSibling(productInputFile);
        stacJson = stacFile == null ? null : parse(stacFile);
        this.json = primary != null ? primary : stacJson;
        this.meta = UmbraMetadata.parse(primary, stacJson);

        productType = nitfFile.getName().toUpperCase().contains("CSI") ? "CSI-SIDD" : "SIDD";
        final String prefix = UmbraReaderPlugIn.collectPrefix(nitfFile.getName());
        productName = (prefix != null ? prefix : nitfFile.getName()) + "_" + productType;
    }

    private static JSONObject parse(final File file) throws IOException {
        try (Reader r = Files.newBufferedReader(file.toPath(), StandardCharsets.UTF_8)) {
            return (JSONObject) new JSONParser().parse(r);
        } catch (Exception e) {
            throw new IOException("Unable to parse Umbra metadata " + file + ": " + e.getMessage(), e);
        }
    }

    @Override
    protected MetadataElement addMetaData() throws IOException {
        final MetadataElement root = new MetadataElement(Product.METADATA_ROOT_NAME);
        final MetadataElement orig = AbstractMetadata.addOriginalProductMetadata(root);
        if (json != null && json != stacJson) {
            orig.addElement(UmbraProductDirectory.toElement("ProductMetadata", json));
        }
        if (stacJson != null) {
            orig.addElement(UmbraProductDirectory.toElement("StacItem", stacJson));
        }
        addAbstractedMetadataHeader(root);
        return root;
    }

    @Override
    protected void findImages(final MetadataElement newRoot) throws IOException {
        addImageFile(nitfFile.getAbsolutePath(), newRoot);
    }

    @Override
    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        if (nitfFile.exists() && nitfFile.length() > 0) {
            images = new GDALTileImages(nitfFile);
            // the NITF header items, as the GDAL product reader listed them
            final MetadataElement nitf = new MetadataElement("NITF");
            for (Map.Entry<String, String> item : images.getMetadata("").entrySet()) {
                // many are blank, which setAttributeString refuses
                AbstractMetadata.setAttribute(nitf, item.getKey(), item.getValue());
            }
            newRoot.getElement(AbstractMetadata.ORIGINAL_PRODUCT_METADATA).addElement(nitf);

            // GDAL's NITF geotransform is rotated; SNAP's GDAL reader dropped the rotation (see UmbraGeoCoding)
            geoCoding = UmbraGeoCoding.fromGdalOrCorners(nitfFile, images);
        } else {
            throw new IOException("Umbra NITF " + nitfFile + " is missing or empty");
        }
    }

    /** The raster is authoritative: the JSON describes the SICD / GEC, whose sizes differ from the SIDD's. */
    @Override
    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        final int w = images.getWidth();
        final int h = images.getHeight();
        UmbraProductDirectory.setDimensions(newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT), meta, w, h);
        return new Dimension(w, h);
    }

    @Override
    protected void addBands(final Product product) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final String pol = absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar);
        final int noDataValue = 0;

        if ("CSI-SIDD".equals(productType) && images.getNumBands() >= 3) {
            final String[] names = {"r", "g", "b"};
            for (int i = 0; i < names.length; i++) {
                UmbraProductDirectory.addImageBand(product, images, i, names[i], geoCoding, noDataValue);
            }
            return;
        }
        for (int b = 0; b < images.getNumBands(); ++b) {
            final String suffix = images.getNumBands() == 1 ? pol : pol + "_" + (b + 1);
            final Band band = UmbraProductDirectory.addImageBand(product, images, b, "Amplitude_" + suffix, geoCoding, noDataValue);
            SARReader.createVirtualIntensityBand(product, band, '_' + suffix);
        }
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) {
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        setSLC(false);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.algorithm, "PFA");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 0);
        UmbraProductDirectory.setCommonMetadata(absRoot, meta, productInputFile.getName());
        productDescription = meta.productSku != null ? meta.productSku : "";
    }

    @Override
    protected void addGeoCoding(final Product product) {
        if (geoCoding != null) {
            product.setSceneGeoCoding(geoCoding);
            UmbraGeoCoding.setSpacingFromGeoCoding(product, geoCoding);
        } else {
            SystemUtils.LOG.warning("Umbra: " + nitfFile.getName() + " carries no georeferencing; product has no geocoding");
        }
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
}
