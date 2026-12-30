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
package eu.esa.sar.calibration.gpf.support;

import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;

import java.awt.Point;

/**
 * The calibration and noise vectors of a product count the pixels of its original raster. A subset moves them, which
 * its offset tells; after multilooking or resampling pixel x is no longer pixel x + offset, and the gain of another
 * column was applied. These checks refuse such a product.
 */
public final class OriginalRaster {

    /** Above the shift of a precise orbit, below that of a subset which changes a table value by 0.01 dB. */
    private static final double MAX_SHIFT_DEG = 0.01;

    private OriginalRaster() {
    }

    /** All checks of a Sentinel-1 product. */
    public static void checkSentinel1(final Product product, final String step) {
        checkSentinel1(AbstractMetadata.getAbstractedMetadata(product),
                AbstractMetadata.getOriginalProductMetadata(product), step);
        checkNotSubsampled(product.getMetadataRoot().getElement(Product.HISTORY_ROOT_NAME), step);
        checkSubsetOffset(product, step);
    }

    /**
     * The Subset operator cuts the swaths of an SLC by a geographic region or by a reference band without moving the
     * subset offset. Its history then lacks the region, as it does when only bands were selected, so the position the
     * annotation has for the recorded offset is compared with the swath's own.
     */
    private static void checkSubsetOffset(final Product product, final String step) {
        final MetadataElement origRoot = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement annotations = origRoot == null ? null : origRoot.getElement("annotation");
        if (annotations == null
                || !hasSubsetWithoutRegion(product.getMetadataRoot().getElement(Product.HISTORY_ROOT_NAME))) {
            return;
        }
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        for (MetadataElement annotation : annotations.getElements()) {
            final MetadataElement header = descendant(annotation, "product", "adsHeader");
            final MetadataElement points = descendant(annotation, "product", "geolocationGrid", "geolocationGridPointList");
            final String swath = header == null ? "" : header.getAttributeString("swath", "");
            if (points == null || !(swath.startsWith("IW") || swath.startsWith("EW"))) {
                continue; // the others are the scene's raster, whose offset is moved
            }
            final String polarisation = header.getAttributeString("polarisation", "");
            for (Band band : product.getBands()) {
                if (!(band instanceof VirtualBand) && band.getName().contains(swath)
                        && band.getName().contains(polarisation) && band.getGeoCoding() instanceof TiePointGeoCoding
                        && !isAt(band, Sentinel1Utils.getSubsetOffset(absRoot, swath, polarisation), points)) {
                    throw new OperatorException(step + ": the product is a subset by geographic region or reference band,"
                            + " and its position in the original image is not known. Apply " + step.toLowerCase()
                            + " before the subset, or make the subset by pixel region");
                }
            }
        }
    }

    /** Is the annotated grid point nearest to the band's centre where the band's own grids have it? */
    private static boolean isAt(final Band band, final Point offset, final MetadataElement points) {
        MetadataElement nearest = null;
        double distance = Double.MAX_VALUE, x = 0, y = 0;
        for (MetadataElement point : points.getElements()) {
            final double px = number(point, "pixel") - offset.x, py = number(point, "line") - offset.y;
            final double d = Math.hypot(px - band.getRasterWidth() / 2.0, py - band.getRasterHeight() / 2.0);
            if (d < distance) {
                nearest = point;
                distance = d;
                x = px + 0.5;
                y = py + 0.5;
            }
        }
        if (nearest == null) {
            return true;
        }
        final TiePointGeoCoding geoCoding = (TiePointGeoCoding) band.getGeoCoding(); // its grids reach outside the band
        final double lat = number(nearest, "latitude");
        final double dLat = geoCoding.getLatGrid().getPixelDouble(x, y) - lat;
        final double dLon = Math.IEEEremainder(geoCoding.getLonGrid().getPixelDouble(x, y) - number(nearest, "longitude"), 360);
        return !(Math.hypot(dLat, dLon * Math.cos(Math.toRadians(lat))) > MAX_SHIFT_DEG);
    }

    private static double number(final MetadataElement elem, final String name) {
        return Double.parseDouble(elem.getAttributeString(name, "NaN").trim());
    }

    private static MetadataElement descendant(final MetadataElement elem, final String... names) {
        MetadataElement result = elem;
        for (String name : names) {
            result = result == null ? null : result.getElement(name);
        }
        return result;
    }

    private static boolean hasSubsetWithoutRegion(final MetadataElement history) {
        if (history == null) {
            return false;
        }
        if (history.getName().equals("SubsetInfo") && !history.containsAttribute("SubRegion.x")) {
            return true;
        }
        for (MetadataElement child : history.getElements()) {
            if (hasSubsetWithoutRegion(child)) {
                return true;
            }
        }
        return false;
    }

    /** @param step what has to come first, for the message: "Calibration" */
    public static void checkSentinel1(final MetadataElement absRoot, final MetadataElement origRoot, final String step) {
        final MetadataElement annotationElem = origRoot == null ? null : origRoot.getElement("annotation");
        if (annotationElem == null) {
            return;
        }
        // the reader sets the abstracted spacings to the average over all annotation data sets
        double rangeSum = 0, azimuthSum = 0;
        int n = 0;
        for (MetadataElement elem : annotationElem.getElements()) {
            final MetadataElement productElem = elem.getElement("product");
            final MetadataElement imageAnnotation = productElem == null ? null : productElem.getElement("imageAnnotation");
            final MetadataElement imageInformation = imageAnnotation == null ? null :
                    imageAnnotation.getElement("imageInformation");
            if (imageInformation == null || !imageInformation.containsAttribute("rangePixelSpacing") ||
                    !imageInformation.containsAttribute("azimuthPixelSpacing")) {
                return;
            }
            rangeSum += imageInformation.getAttributeDouble("rangePixelSpacing");
            azimuthSum += imageInformation.getAttributeDouble("azimuthPixelSpacing");
            n++;
        }
        if (n > 0) {
            checkSpacing(absRoot, rangeSum / n, azimuthSum / n, step);
        }
    }

    public static void checkRCM(final MetadataElement absRoot, final MetadataElement origRoot, final String step) {
        final MetadataElement product = origRoot == null ? null : origRoot.getElement("product");
        final MetadataElement reference = product == null ? null : product.getElement("imageReferenceAttributes");
        final MetadataElement raster = reference == null ? null : reference.getElement("rasterAttributes");
        checkSpacing(absRoot, readValue(raster, "sampledPixelSpacing"), readValue(raster, "sampledLineSpacing"), step);
    }

    private static void checkSpacing(final MetadataElement absRoot, final double range, final double azimuth,
                                     final String step) {
        if (differs(absRoot.getAttributeDouble(AbstractMetadata.range_spacing, 0), range) ||
                differs(absRoot.getAttributeDouble(AbstractMetadata.azimuth_spacing, 0), azimuth)) {
            throw new OperatorException(step + " must be applied before multilooking or resampling");
        }
    }

    /** A product.xml value: a child element (leaf with a units attribute) or a plain attribute; 0 when absent. */
    private static double readValue(final MetadataElement parent, final String name) {
        if (parent == null) {
            return 0;
        }
        final MetadataElement child = parent.getElement(name);
        if (child != null && child.containsAttribute(name)) {
            return child.getAttributeDouble(name);
        }
        return parent.containsAttribute(name) ? parent.getAttributeDouble(name) : 0;
    }

    /**
     * A subsampled subset keeps the abstracted pixel spacing and subset offsets of the full-resolution raster, so
     * the spacing check cannot see it; the subset builder records the subsampling in the history (SubsetInfo,
     * with earlier subsets nested inside).
     *
     * @param history the product's history element, or null
     */
    public static void checkNotSubsampled(final MetadataElement history, final String step) {
        if (history == null) {
            return;
        }
        if (history.getAttributeInt("SubSampling.x", 1) != 1 || history.getAttributeInt("SubSampling.y", 1) != 1) {
            throw new OperatorException(step + " must be applied before subsampling; use a subset without subsampling");
        }
        for (MetadataElement child : history.getElements()) {
            checkNotSubsampled(child, step);
        }
    }

    /**
     * A SAOCOM vector (noise or calibration LUT) spans the full swath of the product as delivered. A subset with an
     * x offset, or cropped from x = 0 to a smaller width, mapped the whole vector onto its own pixels. The delivered
     * width is the largest {@code nCols} in the original metadata, which a subset keeps; an offset in y only is fine,
     * since the vectors do not vary along azimuth. Without that metadata only the offset is checked.
     */
    public static void checkSaocomFullSwath(final Product product, final String step) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        if (absRoot != null && absRoot.getAttributeInt(AbstractMetadata.subset_offset_x, 0) != 0) {
            throw new OperatorException(step + ": apply it before taking a subset of the product");
        }
        final int delivered = saocomDeliveredWidth(AbstractMetadata.getOriginalProductMetadata(product));
        if (delivered > 0 && product.getSceneRasterWidth() != delivered) {
            throw new OperatorException(step + ": the product is " + product.getSceneRasterWidth()
                    + " pixels wide and was delivered " + delivered + " wide; apply it before taking a subset");
        }
    }

    /** The largest nCols of Original_Product_Metadata/product/features/imageAttributes/bands, or 0. */
    static int saocomDeliveredWidth(final MetadataElement origRoot) {
        MetadataElement e = origRoot;
        for (String name : new String[]{"product", "features", "imageAttributes", "bands"}) {
            e = e == null ? null : e.getElement(name);
        }
        int width = 0;
        if (e != null) {
            for (MetadataElement band : e.getElements()) {
                width = Math.max(width, band.getAttributeInt("nCols", 0));
            }
        }
        return width;
    }

    private static boolean differs(final double a, final double b) {
        return a > 0 && b > 0 && Math.abs(a - b) > 1e-3 * b;
    }
}
