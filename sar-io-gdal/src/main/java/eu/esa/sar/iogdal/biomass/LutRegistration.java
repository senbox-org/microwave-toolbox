/*
 * Copyright (C) 2025 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.biomass;

import eu.esa.sar.commons.SARGeocoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.util.Maths;
import ucar.ma2.DataType;
import ucar.nc2.Attribute;
import ucar.nc2.NetcdfFile;
import ucar.nc2.Variable;

import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Registers BIOMASS netCDF LUTs to the image grid (review B8). Every LUT variable is sampled on its own axes,
 * named by its dimensions (relativeAzimuthTime*: seconds after the file's referenceAzimuthTime; slantRangeTime*:
 * two-way seconds), which extend seconds beyond the image. Each LUT is resampled onto an image-aligned tie-point
 * grid: node (col, row) takes the LUT value, bilinear in the LUT axes, at that pixel's zero-Doppler time and
 * slant range time (linear in column for SLC, through the SRGR polynomials for ground-range products).
 */
final class LutRegistration {

    final int gridWidth, gridHeight;
    final double subSamplingX, subSamplingY;
    private final NetcdfFile netcdfFile;
    private final double[] rowTime; // seconds after referenceAzimuthTime, per grid row
    private final double[][] nodeTau; // two-way slant range time, per grid row and column

    private LutRegistration(NetcdfFile netcdfFile, int gridWidth, int gridHeight, double subSamplingX,
                            double subSamplingY, double[] rowTime, double[][] nodeTau) {
        this.netcdfFile = netcdfFile;
        this.gridWidth = gridWidth;
        this.gridHeight = gridHeight;
        this.subSamplingX = subSamplingX;
        this.subSamplingY = subSamplingY;
        this.rowTime = rowTime;
        this.nodeTau = nodeTau;
    }

    /**
     * Grid of nodes on the image, or null when the file or the metadata has nothing to place them with (no reference
     * time, no line timing). A failure while reading them raises: it used to return null as well, and the LUTs were
     * then spread evenly over the image, seconds off (review B8 / 3b).
     */
    static LutRegistration create(final NetcdfFile netcdfFile, final Product product, final boolean isSLC,
                                  final double firstSampleSlantRangeTime, final double lastSampleSlantRangeTime)
            throws IOException {
        try {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            final Attribute refAttr = netcdfFile.findGlobalAttribute("referenceAzimuthTime");
            final ProductData.UTC firstLine = absRoot.getAttributeUTC(AbstractMetadata.first_line_time, null);
            final double lineInterval = absRoot.getAttributeDouble(AbstractMetadata.line_time_interval, 0);
            final int w = product.getSceneRasterWidth(), h = product.getSceneRasterHeight();
            if (refAttr == null || refAttr.getStringValue() == null || firstLine == null || !(lineInterval > 0)
                    || w < 2 || h < 2) {
                return null;
            }
            final double firstLineRel = secondsAfter(refAttr.getStringValue().trim(), firstLine);

            final AbstractMetadata.SRGRCoefficientList[] srgr = isSLC ? null
                    : AbstractMetadata.getSRGRCoefficients(absRoot);
            final double rangeSpacing = absRoot.getAttributeDouble(AbstractMetadata.range_spacing, 0);
            final boolean useSrgr = srgr != null && srgr.length > 0 && rangeSpacing > 0;
            if (!isSLC && !useSrgr) {
                SystemUtils.LOG.warning("BIOMASS: no SRGR coefficients; LUT range axis taken as linear in column");
            }
            final SlantRangeTimes slantRangeTimes = (row, cols) -> {
                final double[] tau = new double[cols.length];
                double[] coeffs = null;
                double origin = 0;
                if (useSrgr) {
                    final double mjd = firstLine.getMJD() + row * lineInterval / Constants.secondsInDay;
                    coeffs = SARGeocoding.getSRGRCoefficients(mjd, srgr);
                    origin = srgr[0].ground_range_origin;
                }
                for (int i = 0; i < cols.length; i++) {
                    tau[i] = coeffs != null
                            ? Maths.computePolynomialValue(origin + cols[i] * rangeSpacing, coeffs) / Constants.halfLightSpeed
                            : firstSampleSlantRangeTime
                            + cols[i] / (w - 1) * (lastSampleSlantRangeTime - firstSampleSlantRangeTime);
                }
                return tau;
            };

            // one grid node per LUT node over the image: 64 x 64 nodes smoothed the terrain out of the LUTs of an STA
            // product (gammaNought 0.22 dB rms off, up to 2.2 dB)
            final double[] edges = slantRangeTimes.at((h - 1) / 2.0, new double[]{0, w - 1});
            int gw = nodes(lutCells(netcdfFile, "slantRangeTime", edges[0], edges[1]), w);
            int gh = nodes(lutCells(netcdfFile, "relativeAzimuthTime", firstLineRel,
                    firstLineRel + (h - 1) * lineInterval), h);
            if ((double) gw * gh > MAX_NODES) {
                final double scale = Math.sqrt(MAX_NODES / ((double) gw * gh));
                gw = Math.max(2, (int) (gw * scale));
                gh = Math.max(2, (int) (gh * scale));
            }
            final double subX = (w - 1.0) / (gw - 1), subY = (h - 1.0) / (gh - 1);
            final double[] cols = new double[gw];
            for (int i = 0; i < gw; i++) {
                cols[i] = i * subX;
            }
            final double[] rowTime = new double[gh];
            final double[][] tau = new double[gh][];
            for (int j = 0; j < gh; j++) {
                rowTime[j] = firstLineRel + j * subY * lineInterval;
                tau[j] = slantRangeTimes.at(j * subY, cols);
            }
            return new LutRegistration(netcdfFile, gw, gh, subX, subY, rowTime, tau);
        } catch (Exception e) {
            throw new IOException("BIOMASS: cannot register LUTs to the image: " + e.getMessage(), e);
        }
    }

    private interface SlantRangeTimes {
        double[] at(double row, double[] cols) throws Exception;
    }

    /** Fewest nodes along an axis: they also carry the ground to slant range curve between LUT nodes. */
    private static final int MIN_NODES = 64;
    /** 16 MB per LUT; an STA scene needs 1.2 million. */
    private static final double MAX_NODES = 4e6;

    private static int nodes(final double lutCells, final int imageSize) {
        return Math.min(imageSize, Math.max(MIN_NODES, (int) Math.ceil(lutCells) + 1));
    }

    /** LUT cells between two times on the finest of the file's axes with this name (one per LUT resolution). */
    private static double lutCells(final NetcdfFile netcdfFile, final String axisName, final double from,
                                   final double to) throws IOException {
        double cells = 0;
        for (Variable v : netcdfFile.getVariables()) {
            if (isAxisNamed(v.getShortName(), axisName) && v.getRank() == 1 && v.getSize() > 1) {
                final double[] axis = (double[]) v.read().get1DJavaArray(DataType.DOUBLE);
                cells = Math.max(cells, Math.abs(fractionalIndex(axis, to) - fractionalIndex(axis, from)));
            }
        }
        return cells;
    }

    /** The variable named so in the variable's group or the nearest group above it; else in the root group. */
    static Variable findAxisVariable(final Variable variable, final String name, final NetcdfFile netcdfFile) {
        Variable v = null;
        for (ucar.nc2.Group g = variable.getParentGroup(); g != null && v == null; g = g.getParentGroup()) {
            v = g.findVariable(name);   // this group only (findVariableOrInParent walks up)
        }
        return v != null ? v : netcdfFile.findVariable(name);
    }

    /** A LUT on (azimuth time, slant range time): the variables this class places on the image. */
    static boolean isOnLutAxes(final Variable variable) {
        final int rank = variable.getRank();
        if (rank < 2) {
            return false;
        }
        final String time = variable.getDimension(rank - 2).getShortName();
        final String range = variable.getDimension(rank - 1).getShortName();
        return time != null && range != null && isAxisNamed(time, "relativeAzimuthTime")
                && isAxisNamed(range, "slantRangeTime");
    }

    /** slantRangeTime, slantRangeTime_2, slantRangeTime2; not slantRangeTimeOffset. */
    static boolean isAxisNamed(final String name, final String axisName) {
        return name.startsWith(axisName) && name.substring(axisName.length()).matches("(_\\d+|\\d*)");
    }

    /** The LUT resampled onto this grid, or null when the variable has no axes; an unreadable axis raises. */
    float[] resample(final Variable variable, final float[] lut, final int lutWidth, final int lutHeight,
                     final boolean longitude) throws IOException {
        final int rank = variable.getRank();
        final double[] timeAxis = axis(variable, variable.getDimension(rank - 2).getShortName(), lutHeight);
        final double[] rangeAxis = axis(variable, variable.getDimension(rank - 1).getShortName(), lutWidth);
        if (timeAxis == null || rangeAxis == null) {
            return null;
        }
        final float[] src = longitude ? unwrapLongitude(lut) : lut;
        final float[] out = new float[gridWidth * gridHeight];
        for (int j = 0; j < gridHeight; j++) {
            final double fy = fractionalIndex(timeAxis, rowTime[j]);
            for (int i = 0; i < gridWidth; i++) {
                final double fx = fractionalIndex(rangeAxis, nodeTau[j][i]);
                double v = bilinear(src, lutWidth, lutHeight, fx, fy);
                if (longitude && v > 180) {
                    v -= 360;
                }
                out[j * gridWidth + i] = (float) v;
            }
        }
        return out;
    }

    /**
     * The coordinate variable of a dimension: in the variable's own group or one above it. findVariable(shortName)
     * looked in the root group only, and the LUTs of a netCDF-4 file sit in subgroups with their axes.
     */
    private double[] axis(final Variable variable, final String name, final int length) throws IOException {
        if (name == null) {
            return null;
        }
        final Variable v = findAxisVariable(variable, name, netcdfFile);
        if (v == null || v.getRank() != 1 || v.getSize() != length || length < 2) {
            return null;
        }
        try {
            final double[] a = (double[]) v.read().get1DJavaArray(DataType.DOUBLE);
            for (int k = 1; k < a.length; k++) {
                if (!(a[k] > a[k - 1])) {
                    return null; // axes are increasing
                }
            }
            return a;
        } catch (Exception e) {
            throw new IOException("BIOMASS: LUT axis " + name + " not readable: " + e.getMessage(), e);
        }
    }

    /** Fractional index of v on an increasing axis, clamped to the axis. */
    static double fractionalIndex(final double[] axis, final double v) {
        if (v <= axis[0]) {
            return 0;
        }
        final int n = axis.length;
        if (v >= axis[n - 1]) {
            return n - 1;
        }
        int lo = 0, hi = n - 1;
        while (hi - lo > 1) {
            final int mid = (lo + hi) >>> 1;
            if (axis[mid] <= v) lo = mid; else hi = mid;
        }
        return lo + (v - axis[lo]) / (axis[hi] - axis[lo]);
    }

    static double bilinear(final float[] data, final int w, final int h, final double fx, final double fy) {
        final int x0 = Math.min((int) fx, w - 2), y0 = Math.min((int) fy, h - 2);
        final double ax = fx - x0, ay = fy - y0;
        final double v00 = data[y0 * w + x0], v01 = data[y0 * w + x0 + 1];
        final double v10 = data[(y0 + 1) * w + x0], v11 = data[(y0 + 1) * w + x0 + 1];
        final double value = (1 - ay) * ((1 - ax) * v00 + ax * v01) + ay * ((1 - ax) * v10 + ax * v11);
        if (!Double.isNaN(value)) {
            return value;
        }
        // a NaN node spread into every pixel around it: weigh the valid nodes only
        double sum = 0, weight = 0;
        final double[] v = {v00, v01, v10, v11};
        final double[] wt = {(1 - ay) * (1 - ax), (1 - ay) * ax, ay * (1 - ax), ay * ax};
        for (int k = 0; k < 4; k++) {
            if (!Double.isNaN(v[k]) && wt[k] > 0) {
                sum += wt[k] * v[k];
                weight += wt[k];
            }
        }
        return weight > 0 ? sum / weight : Double.NaN;
    }

    private static float[] unwrapLongitude(final float[] lon) {
        float min = Float.MAX_VALUE, max = -Float.MAX_VALUE;
        for (float v : lon) {
            if (Float.isNaN(v)) {
                continue;   // NaN made max - min NaN, and every negative longitude was shifted by 360
            }
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        if (max - min <= 180) {
            return lon;
        }
        final float[] out = lon.clone();
        for (int k = 0; k < out.length; k++) {
            if (out[k] < 0) out[k] += 360;
        }
        return out;
    }

    /** t - reference in seconds; the reference is ISO "yyyy-MM-ddTHH:mm:ss[.ffffff]" UTC. */
    static double secondsAfter(final String isoReference, final ProductData.UTC t) {
        final LocalDateTime ref = LocalDateTime.parse(isoReference.replace(' ', 'T'));
        final long refDays = ChronoUnit.DAYS.between(LocalDate.of(2000, 1, 1), ref.toLocalDate());
        final double refSec = ref.toLocalTime().toSecondOfDay() + ref.getNano() * 1e-9;
        return (t.getDaysFraction() - refDays) * Constants.secondsInDay
                + (t.getSecondsFraction() - refSec) + t.getMicroSecondsFraction() * 1e-6;
    }
}
