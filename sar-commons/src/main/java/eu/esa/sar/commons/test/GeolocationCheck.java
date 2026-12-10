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
package eu.esa.sar.commons.test;

import eu.esa.sar.commons.OrbitStateVectors;
import eu.esa.sar.commons.SARGeocoding;
import eu.esa.sar.commons.SARUtils;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.util.ArrayList;
import java.util.List;

/**
 * Cross-checks a SAR product's timing/orbit/range metadata against its own geocoding.
 * <p>
 * For sample pixels (corners, edge midpoints, centre) the geocoding gives a lat/lon. That point is
 * mapped back into the image exactly as Range-Doppler terrain correction does: zero-Doppler time from
 * the orbit state vectors, slant range, then range index from SRGR (ground range) or near-edge slant
 * range (slant range), flipped when near range is on the right. The difference between the predicted
 * and the original pixel, converted to metres, is the inconsistency terrain correction would inherit.
 * <p>
 * Errors at the 0.1-1 km level can come from the assumed height (the geocoding is usually computed at
 * terrain or a reference height) and from ignored bistatic/atmospheric terms; the check targets the
 * km-scale errors from wrong orbits, times, slant range or SRGR (review B25, B26, B28).
 */
public final class GeolocationCheck {

    public static final class Sample {
        public final int x;
        public final int y;
        public final double predictedX;
        public final double predictedY;
        public final double errorRangeMetres;
        public final double errorAzimuthMetres;

        Sample(final int x, final int y, final double px, final double py, final double er, final double ea) {
            this.x = x;
            this.y = y;
            this.predictedX = px;
            this.predictedY = py;
            this.errorRangeMetres = er;
            this.errorAzimuthMetres = ea;
        }

        public double errorMetres() {
            return Math.hypot(errorRangeMetres, errorAzimuthMetres);
        }

        @Override
        public String toString() {
            if (Double.isNaN(predictedX)) {
                return String.format("(%d,%d) -> no zero-Doppler solution", x, y);
            }
            return String.format("(%d,%d) -> (%.1f,%.1f) error range %.0f m azimuth %.0f m",
                    x, y, predictedX, predictedY, errorRangeMetres, errorAzimuthMetres);
        }
    }

    private GeolocationCheck() {
    }

    /**
     * @param heightMetres ellipsoid height assumed for the geocoded points
     */
    public static List<Sample> evaluate(final Product product, final double heightMetres) throws Exception {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final GeoCoding geoCoding = product.getSceneGeoCoding();
        if (absRoot == null || geoCoding == null) {
            throw new IllegalArgumentException("product needs abstracted metadata and scene geocoding");
        }
        if (geoCoding instanceof CrsGeoCoding) {
            throw new IllegalArgumentException(product.getName() + " is map projected: the image is not in radar geometry");
        }
        final int width = product.getSceneRasterWidth();
        final int height = product.getSceneRasterHeight();

        final boolean srgrFlag = AbstractMetadata.getAttributeBoolean(absRoot, AbstractMetadata.srgr_flag);
        final double wavelength = SARUtils.getRadarWavelength(absRoot);
        final double rangeSpacing = AbstractMetadata.getAttributeDouble(absRoot, AbstractMetadata.range_spacing);
        final double azimuthSpacing = AbstractMetadata.getAttributeDouble(absRoot, AbstractMetadata.azimuth_spacing);
        final double firstLineUTC = AbstractMetadata.parseUTC(absRoot.getAttributeString(AbstractMetadata.first_line_time)).getMJD();
        final double lastLineUTC = AbstractMetadata.parseUTC(absRoot.getAttributeString(AbstractMetadata.last_line_time)).getMJD();
        final double lineTimeInterval = (lastLineUTC - firstLineUTC) / (height - 1);
        final double nearEdgeSlantRange = srgrFlag ? 0.0
                : AbstractMetadata.getAttributeDouble(absRoot, AbstractMetadata.slant_range_to_first_pixel);
        final AbstractMetadata.SRGRCoefficientList[] srgr = srgrFlag ? AbstractMetadata.getSRGRCoefficients(absRoot) : null;
        final OrbitStateVector[] osv = AbstractMetadata.getOrbitStateVectors(absRoot);
        if (osv == null || osv.length < 2) {
            throw new IllegalArgumentException("product has fewer than 2 orbit state vectors");
        }
        final OrbitStateVectors orbit = new OrbitStateVectors(osv, firstLineUTC, lineTimeInterval, height);
        final boolean nearRangeOnLeft = SARGeocoding.isNearRangeOnLeft(
                product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE), width);

        // inset from the borders: the zero-Doppler search only covers the image's own lines
        final int insetX = Math.max(1, width / 20);
        final int insetY = Math.max(1, height / 20);
        final int[] xs = {insetX, width / 2, width - 1 - insetX};
        final int[] ys = {insetY, height / 2, height - 1 - insetY};
        final List<Sample> samples = new ArrayList<>();
        final PosVector earthPoint = new PosVector();
        final PosVector sensorPos = new PosVector();
        for (int y : ys) {
            for (int x : xs) {
                final GeoPos geo = geoCoding.getGeoPos(new PixelPos(x + 0.5, y + 0.5), null);
                GeoUtils.geo2xyzWGS84(geo.getLat(), geo.getLon(), heightMetres, earthPoint);
                final double zdt = SARGeocoding.getEarthPointZeroDopplerTime(firstLineUTC, lineTimeInterval,
                        wavelength, earthPoint, orbit.sensorPosition, orbit.sensorVelocity);
                if (Double.compare(zdt, SARGeocoding.NonValidZeroDopplerTime) == 0) {
                    samples.add(new Sample(x, y, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY));
                    continue;
                }
                final double slantRange = SARGeocoding.computeSlantRange(zdt, orbit, earthPoint, sensorPos);
                double rangeIndex = SARGeocoding.computeRangeIndex(srgrFlag, width, firstLineUTC, lastLineUTC,
                        rangeSpacing, zdt, slantRange, nearEdgeSlantRange, srgr);
                if (rangeIndex == -1.0) {
                    samples.add(new Sample(x, y, Double.NaN, Double.NaN, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY));
                    continue;
                }
                if (!nearRangeOnLeft) {
                    rangeIndex = width - 1 - rangeIndex;
                }
                final double azimuthIndex = (zdt - firstLineUTC) / lineTimeInterval;
                samples.add(new Sample(x, y, rangeIndex, azimuthIndex,
                        (rangeIndex - x) * rangeSpacing, (azimuthIndex - y) * azimuthSpacing));
            }
        }
        return samples;
    }

    /**
     * Requires every sample to be within the limits. Range and azimuth have separate limits because a
     * geocoding computed on terrain (e.g. the Sentinel-1 geolocation grid) differs from the
     * ellipsoid-height prediction in range by about h / tan(incidence), but hardly in azimuth.
     */
    public static void assertConsistent(final Product product, final double heightMetres,
                                        final double maxRangeErrorMetres,
                                        final double maxAzimuthErrorMetres) throws Exception {
        final List<Sample> samples = evaluate(product, heightMetres);
        double worstRange = 0;
        double worstAzimuth = 0;
        for (Sample s : samples) {
            worstRange = Math.max(worstRange, Math.abs(s.errorRangeMetres));
            worstAzimuth = Math.max(worstAzimuth, Math.abs(s.errorAzimuthMetres));
        }
        if (!(worstRange <= maxRangeErrorMetres && worstAzimuth <= maxAzimuthErrorMetres)) {
            final StringBuilder msg = new StringBuilder("Orbit/timing/range metadata disagree with the geocoding of ")
                    .append(product.getName()).append(String.format(" by up to %.0f m in range (limit %.0f m)",
                            worstRange, maxRangeErrorMetres))
                    .append(String.format(" and %.0f m in azimuth (limit %.0f m):", worstAzimuth, maxAzimuthErrorMetres));
            for (Sample s : samples) {
                msg.append("\n  ").append(s);
            }
            throw new AssertionError(msg.toString());
        }
    }
}
