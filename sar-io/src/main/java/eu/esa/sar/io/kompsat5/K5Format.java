/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.io.kompsat5;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.jdom2.Document;
import org.jdom2.Element;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/**
 * Created by luis on 12/08/2016.
 */
public interface K5Format {

    Product open(final File inputFile) throws IOException;

    void close() throws IOException;

    void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException;

    /**
     * True for the Level 1D GTC (Geocoded Terrain Corrected) product, which is orthorectified with a
     * DTM: its Ground Projection Reference Surface is "EGM96+EQPS+DTM", against "EGM96+EQPS" for the
     * Level 1C GEC (ellipsoid corrected) product. WTC is its wide swath form. SCS and GRD stay in radar geometry.
     */
    static boolean isTerrainCorrectedProductType(final String productType) {
        if (productType == null) {
            return false;
        }
        final String type = productType.toUpperCase();
        return type.contains("GTC") || type.contains("WTC");
    }

    /** GEC / GTC, and WEC / WTC for wide swath: on a map grid. */
    static boolean isMapProjectedProductType(final String productType) {
        final String type = productType == null ? "" : productType.toUpperCase();
        return type.contains("GEC") || type.contains("WEC") || isTerrainCorrectedProductType(type);
    }

    /**
     * The element describing the image: the mosaic (MBI) of a map-projected wide swath product, the sub-swath's own
     * (SBI) otherwise. The other one is taken when the expected one is missing.
     */
    static MetadataElement getBandElement(final Product product) {
        final MetadataElement root = AbstractMetadata.getOriginalProductMetadata(product).getElement("Auxiliary")
                .getElement("Root");
        final MetadataElement subSwaths = root.getElement("SubSwaths");
        final MetadataElement subSwath = subSwaths == null ? null : subSwaths.getElement("SubSwath");
        final MetadataElement sbi = subSwath == null ? null : subSwath.getElement("SBI");
        final MetadataElement mbi = root.getElement("MBI");
        final boolean mosaic = "WIDE SWATH".equals(root.getAttributeString("AcquisitionMode", ""))
                && isMapProjectedProductType(root.getAttributeString("ProductType", ""));
        final MetadataElement element = mosaic ? (mbi != null ? mbi : sbi) : (sbi != null ? sbi : mbi);
        if (element == null) {
            throw new IllegalStateException("KOMPSAT-5: " + product.getName()
                    + " has no image description (SBI or MBI) in its auxiliary metadata");
        }
        return element;
    }

    /**
     * The map projection of a GEC / WEC (Level 1C, ellipsoid corrected) or GTC / WTC (Level 1D, terrain corrected)
     * product, which are on a map grid but get a tie-point geo-coding from this reader; {@code null}
     * for a product in radar geometry (SCS, DGM/GRD), whatever its projection annotation says.
     * Never empty for a map-grid product.
     */
    static String getMapProjectionName(final String productType, final String projectionId) {
        if (!isMapProjectedProductType(productType)) {
            return null;
        }
        final String id = projectionId == null ? "" : projectionId.trim();
        return id.isEmpty() || id.equals(AbstractMetadata.NO_METADATA_STRING) ? productType.trim() + " map grid" : id;
    }

    default void addAuxXML(final Product product) {
        try {
            final File folder = product.getFileLocation().getParentFile();
            File dnFile = null;
            final File[] files = folder.listFiles();
            if (files != null) {
                for (File f : files) {
                    final String name = f.getName().toLowerCase();
                    if (name.endsWith("_aux.xml")) {
                        dnFile = f;
                        break;
                    }
                }
            }
            if (dnFile != null) {
                final Document xmlDoc;
                try (final InputStream is = ProductUtils.getProductInputStream(dnFile)) {
                    xmlDoc = XMLSupport.LoadXML(is);
                }
                final Element rootElement = xmlDoc.getRootElement();

                AbstractMetadataIO.AddXMLMetadata(rootElement, AbstractMetadata.getOriginalProductMetadata(product));
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning("Unable to read aux file for " + product.getName());
        }
    }
}
