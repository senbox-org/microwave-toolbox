/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.GDALLoader;
import org.esa.snap.dataio.gdal.drivers.Dataset;
import org.esa.snap.dataio.gdal.drivers.GDAL;
import org.esa.snap.dataio.gdal.drivers.GDALConst;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.geotools.referencing.CRS;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.opengis.referencing.crs.CoordinateReferenceSystem;

import java.awt.Rectangle;
import java.awt.geom.AffineTransform;
import java.io.File;
import java.io.IOException;

/**
 * Geocoding of Umbra GEC / MM / CSI GeoTIFFs and SIDD NITFs.
 * <p>
 * These rasters are in the image (slant-to-ground) orientation, not north-up: their GDAL geotransform has non-zero
 * rotation terms (e.g. Port of Antwerp GEC: [4.38394, 3.03e-7, -3.12e-6, 51.28522, -1.96e-6, -1.90e-7]). SNAP's GDAL
 * product reader builds its CrsGeoCoding from the origin and the diagonal terms only, which drops the rotation and
 * misplaces the scene by several kilometres, and gives SIDD NITFs no geocoding at all. The full affine transform is
 * therefore taken from GDAL here.
 */
final class UmbraGeoCoding {

    private UmbraGeoCoding() {
    }

    /**
     * As {@link #fromGdal}, or else from the four corners of a SIDD NITF. The NITF header rounds them to whole arc
     * seconds (about 30 m), so they rarely fit an affine grid exactly, and GDAL then gives them as ground control
     * points without a geotransform.
     */
    static GeoCoding fromGdalOrCorners(final File raster, final GDALTileImages images) throws IOException {
        final GeoCoding geoCoding = fromGdal(raster, images.getWidth(), images.getHeight());
        return geoCoding != null ? geoCoding : images.getGcpGeoCoding(null);
    }

    /** CrsGeoCoding from the raster's full GDAL geotransform, or null if it has no usable georeferencing. */
    static GeoCoding fromGdal(final File raster, final int width, final int height) throws IOException {
        // a first GDAL.open before the loader leaves GDAL disabled for the JVM
        GDALLoader.ensureGDALInitialised();
        try (Dataset ds = GDAL.open(raster.getPath(), GDALConst.gaReadonly())) {
            if (ds == null) {
                throw new IOException("Umbra: GDAL cannot open " + raster.getName() + ": " + GDAL.getLastErrorMsg());
            }
            final double[] gt = new double[6];
            ds.getGeoTransform(gt);
            if (gt[1] == 0 && gt[2] == 0 || isDefault(gt)) {
                return null;
            }
            final CoordinateReferenceSystem crs = parseCrs(ds.getProjectionRef());
            if (crs == null) {
                return null;
            }
            return new CrsGeoCoding(crs, new Rectangle(width, height), imageToMap(gt));
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            // was any Throwable, logged: the reader fell back to the GDAL reader's geocoding, which dropped the
            // rotation of the grid and was kilometres off
            throw new IOException("Umbra: cannot build geocoding from " + raster.getName() + ": " + e.getMessage(), e);
        }
    }

    /**
     * Ground distance in metres between the scene-centre pixel and its neighbour along a column (index 0, range)
     * and along a row (index 1, azimuth), or null when the geocoding cannot give it.
     */
    static double[] groundPixelSpacing(final GeoCoding gc, final int width, final int height) {
        if (gc == null || !gc.canGetGeoPos() || width < 2 || height < 2) {
            return null;
        }
        final double cx = width / 2.0, cy = height / 2.0;
        final PosVector c = ecef(gc, cx, cy), x = ecef(gc, cx + 1, cy), y = ecef(gc, cx, cy + 1);
        if (c == null || x == null || y == null) {
            return null;
        }
        return new double[]{distance(c, x), distance(c, y)};
    }

    /**
     * Sets range/azimuth_spacing to the raster's ground pixel spacing (review 2d: they held the JSON resolution,
     * ~50 % larger than the pixel). Keeps the existing values when the geocoding cannot give a spacing.
     */
    static void setSpacingFromGeoCoding(final Product product, final GeoCoding gc) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final double[] spacing = groundPixelSpacing(gc, product.getSceneRasterWidth(), product.getSceneRasterHeight());
        if (absRoot == null || spacing == null || !(spacing[0] > 0) || !(spacing[1] > 0)) {
            return;
        }
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, spacing[0]);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, spacing[1]);
    }

    private static PosVector ecef(final GeoCoding gc, final double x, final double y) {
        final GeoPos g = gc.getGeoPos(new PixelPos(x, y), null);
        if (g == null || !g.isValid()) {
            return null;
        }
        final PosVector v = new PosVector();
        GeoUtils.geo2xyzWGS84(g.getLat(), g.getLon(), 0.0, v);
        return v;
    }

    private static double distance(final PosVector a, final PosVector b) {
        final double dx = a.x - b.x, dy = a.y - b.y, dz = a.z - b.z;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** GDAL: X = gt0 + col*gt1 + row*gt2, Y = gt3 + col*gt4 + row*gt5 (pixel-corner convention, as SNAP's). */
    static AffineTransform imageToMap(final double[] gt) {
        return new AffineTransform(gt[1], gt[4], gt[2], gt[5], gt[0], gt[3]);
    }

    private static boolean isDefault(final double[] gt) {
        return gt[0] == 0 && gt[1] == 1 && gt[2] == 0 && gt[3] == 0 && gt[4] == 0 && gt[5] == 1;
    }

    private static CoordinateReferenceSystem parseCrs(final String wkt) {
        if (wkt == null || wkt.trim().isEmpty()) {
            return null;
        }
        try {
            // as GDALProductReader: GeoTools must not apply the WKT axis order (x stays longitude / easting)
            return CRS.parseWKT(wkt.replaceAll(",?(AXIS\\[\"([A-Za-z]*?)\",[A-Z]*?])", ""));
        } catch (Exception e) {
            final String u = wkt.toUpperCase();
            if (u.startsWith("GEOG") && u.contains("WGS") && u.contains("84")) {
                return DefaultGeographicCRS.WGS84;
            }
            SystemUtils.LOG.warning("Umbra: unsupported CRS " + wkt);
            return null;
        }
    }
}
