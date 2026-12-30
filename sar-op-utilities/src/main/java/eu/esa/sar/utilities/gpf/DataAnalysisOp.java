/*
 * Copyright (C) 2015 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.utilities.gpf;

import com.bc.ceres.core.ProgressMonitor;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.util.ResourceUtils;

import java.awt.Rectangle;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * Computes, for every band of the source product, the statistics of its valid pixels (no-data, the valid-pixel
 * expression and NaN excluded), in geophysical values:
 * <ol>
 * <li>minimum and maximum</li>
 * <li>mean and standard deviation (of the population)</li>
 * <li>coefficient of variation, standard deviation / mean</li>
 * <li>equivalent number of looks: mean^2 / variance of the intensity; for an amplitude band of its square. It is not
 * defined (NaN) for dB, phase and complex (real/imaginary) bands.</li>
 * </ol>
 * The bands are passed through. The statistics are computed once, when the operator is executed (in gpt and in graphs,
 * before any tile is written), and put in the target's metadata, element "Statistics", and in a text file of the SNAP
 * report folder.
 */
@OperatorMetadata(alias = "Data-Analysis",
        category = "Raster",
        description = "Computes statistics",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2015 by Array Systems Computing Inc.",
        internal = true)
public class DataAnalysisOp extends Operator {

    @SourceProduct
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Write the statistics to a text file in the SNAP report folder", defaultValue = "true")
    private boolean writeToFile = true;

    static final String STATISTICS = "Statistics";

    private Band[] bands;
    private Stats[] stats;

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public DataAnalysisOp() {
    }

    @Override
    public void initialize() throws OperatorException {
        try {
            bands = sourceProduct.getBands();
            stats = null; // initialize runs again on update: the statistics of the old source are stale

            targetProduct = new Product(sourceProduct.getName(),
                    sourceProduct.getProductType(),
                    sourceProduct.getSceneRasterWidth(),
                    sourceProduct.getSceneRasterHeight());

            for (Band band : bands) {
                if (!targetProduct.containsBand(band.getName())) {
                    ProductUtils.copyBand(band.getName(), sourceProduct, targetProduct, true);
                }
            }
            ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * Reads every tile of every band once and completes the statistics. The framework runs this once, before any
     * tile is computed; it used to be left to dispose(), which gpt does not call for a single operator, and to tiles
     * computed in parallel, which updated the same sums without a lock.
     * <p>
     * The statistics are complete before the target is written, so the operators before this one compute their
     * tiles here, and again when the target is written unless the tile cache holds them. Cancelling stops between
     * rows of tiles and leaves no statistics.
     */
    @Override
    public void doExecute(ProgressMonitor pm) throws OperatorException {
        if (stats != null) {
            return;
        }
        final Stats[] result = new Stats[bands.length];
        int rows = 0;
        for (Band band : bands) {
            rows += tileRows(band);
        }
        pm.beginTask("Computing statistics", rows);
        try {
            for (int b = 0; b < bands.length; b++) {
                result[b] = compute(bands[b], pm);
                if (result[b] == null) {
                    getLogger().info("Data-Analysis of " + sourceProduct.getName() + " cancelled");
                    return;
                }
            }
        } finally {
            pm.done();
        }
        stats = result;
        addToMetadata();
        if (writeToFile) {
            writeStatsToFile();
        }
    }

    private static int tileRows(final Band band) {
        final int tileHeight = band.getSourceImage().getTileHeight();
        return (band.getRasterHeight() + tileHeight - 1) / tileHeight;
    }

    /**
     * The statistics of a band, the tiles of a row of tiles in parallel and merged in order, so that the result
     * does not depend on the threads. Null when cancelled.
     * <p>
     * The samples are compared with the no-data value directly: Tile.isSampleValid fetched a tile of the valid mask
     * per pixel, minutes a band, and with the mask's tiles out of the cache recomputed them per pixel.
     */
    private Stats compute(final Band band, final ProgressMonitor pm) {
        final Stats total = new Stats(Unit.getUnitType(band), band.getUnit() == null || band.getUnit().trim().isEmpty());
        final int tileWidth = band.getSourceImage().getTileWidth(), tileHeight = band.getSourceImage().getTileHeight();
        final int w = band.getRasterWidth(), h = band.getRasterHeight();
        final int columns = (w + tileWidth - 1) / tileWidth;
        for (int y0 = 0; y0 < h; y0 += tileHeight) {
            if (pm.isCanceled()) {
                return null;
            }
            final int y = y0;
            final Stats[] parts = IntStream.range(0, columns).parallel().mapToObj(c -> {
                final int x0 = c * tileWidth;
                final Rectangle rect = new Rectangle(x0, y, Math.min(tileWidth, w - x0), Math.min(tileHeight, h - y));
                final Samples samples = Samples.read(getSourceTile(band, rect), band, true);
                final Stats part = new Stats(total.unit, total.unitless);
                for (int i = 0; i < samples.values.length; i++) {
                    if (samples.valid[i]) {
                        part.add(samples.values[i]);
                    }
                }
                return part;
            }).toArray(Stats[]::new);
            for (Stats part : parts) {
                total.merge(part);
            }
            pm.worked(1);
        }
        return total;
    }

    /** The statistics, computed now if the framework has not executed the operator. */
    private Stats stats(final int bandIdx) {
        if (stats == null) {
            final boolean write = writeToFile;
            writeToFile = false;
            try {
                doExecute(ProgressMonitor.NULL);
            } finally {
                writeToFile = write;
            }
        }
        return stats[bandIdx];
    }

    private void addToMetadata() {
        final MetadataElement root = targetProduct.getMetadataRoot();
        final MetadataElement old = root.getElement(STATISTICS);
        if (old != null) {
            root.removeElement(old);
        }
        final MetadataElement elem = new MetadataElement(STATISTICS);
        for (int b = 0; b < bands.length; b++) {
            final MetadataElement band = new MetadataElement(bands[b].getName());
            final Stats s = stats[b];
            if (bands[b].getUnit() != null && !bands[b].getUnit().isEmpty()) {
                band.setAttributeString("unit", bands[b].getUnit());
            }
            band.addAttribute(new MetadataAttribute("valid_pixels", ProductData.createInstance(new long[]{s.count}), true));
            band.setAttributeDouble("min", s.min());
            band.setAttributeDouble("max", s.max());
            band.setAttributeDouble("mean", s.mean());
            band.setAttributeDouble("std", s.std());
            band.setAttributeDouble("coefficient_of_variation", s.coefficientOfVariation());
            band.setAttributeDouble("enl", s.enl());
            elem.addElement(band);
        }
        root.addElement(elem);
    }

    private void writeStatsToFile() {
        // a new file for each run, as the report folder is shared: products of one name overwrote each other's
        final File folder = ResourceUtils.getReportFolder();
        File file = new File(folder, sourceProduct.getName() + "_statistics.txt");
        for (int n = 2; file.exists(); n++) {
            file = new File(folder, sourceProduct.getName() + "_statistics_" + n + ".txt");
        }
        try (PrintStream p = new PrintStream(file, StandardCharsets.UTF_8)) {
            for (int b = 0; b < bands.length; b++) {
                final Stats s = stats[b];
                p.println();
                p.println("Band: " + bands[b].getName());
                p.format(Locale.ROOT, "Valid pixels = %d%n", s.count);
                p.format(Locale.ROOT, "Min = %.6g%n", s.min());
                p.format(Locale.ROOT, "Max = %.6g%n", s.max());
                p.format(Locale.ROOT, "Mean = %.6g%n", s.mean());
                p.format(Locale.ROOT, "Standard deviation = %.6g%n", s.std());
                p.format(Locale.ROOT, "Coefficient of variation = %.6g%n", s.coefficientOfVariation());
                p.format(Locale.ROOT, "Equivalent number of looks = %.6g%n", s.enl());
            }
            if (p.checkError()) {
                throw new IOException("Unable to write " + file);
            }
        } catch (IOException e) {
            throw new OperatorException("Unable to write the statistics to " + file + ": " + e.getMessage(), e);
        }
        getLogger().info("Statistics of " + sourceProduct.getName() + " written to " + file);
        targetProduct.getMetadataRoot().getElement(STATISTICS).setAttributeString("report_file", file.getPath());
    }

    /**
     * Count, mean and sum of squared deviations of the values and of their squares, merged by Chan's formula: the
     * sums of x, x^2 and x^4 lost the variance to cancellation over large images.
     */
    static final class Stats {
        final Unit.UnitType unit;
        final boolean unitless; // no unit: taken as intensity for the looks
        long count;
        private double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY;
        private double mean, m2;   // of x
        private double meanSq, m2Sq; // of x^2, for the looks of an amplitude band

        Stats(final Unit.UnitType unit, final boolean unitless) {
            this.unit = unit;
            this.unitless = unitless;
        }

        void add(final double v) {
            if (!Double.isFinite(v)) {
                return; // an infinity makes every moment NaN
            }
            count++;
            min = Math.min(min, v);
            max = Math.max(max, v);
            final double d = v - mean;
            mean += d / count;
            m2 += d * (v - mean);
            final double v2 = v * v, d2 = v2 - meanSq;
            meanSq += d2 / count;
            m2Sq += d2 * (v2 - meanSq);
        }

        void merge(final Stats o) {
            if (o.count == 0) {
                return;
            }
            if (count == 0) {
                count = o.count; min = o.min; max = o.max;
                mean = o.mean; m2 = o.m2; meanSq = o.meanSq; m2Sq = o.m2Sq;
                return;
            }
            final long n = count + o.count;
            final double d = o.mean - mean, dSq = o.meanSq - meanSq;
            final double fa = (double) count / n, fb = (double) o.count / n;
            m2 += o.m2 + d * d * count * fb;
            m2Sq += o.m2Sq + dSq * dSq * count * fb;
            mean = mean * fa + o.mean * fb;
            meanSq = meanSq * fa + o.meanSq * fb;
            count = n;
            min = Math.min(min, o.min);
            max = Math.max(max, o.max);
        }

        double min() { return count == 0 ? Double.NaN : min; }

        double max() { return count == 0 ? Double.NaN : max; }

        double mean() { return count == 0 ? Double.NaN : mean; }

        double std() { return count == 0 ? Double.NaN : Math.sqrt(m2 / count); }

        double coefficientOfVariation() { return std() / mean(); }

        /** mean^2 / variance of the intensity: of the values, or of their squares for amplitude. */
        double enl() {
            if (count == 0) {
                return Double.NaN;
            }
            switch (unit) {
                case AMPLITUDE:
                    return meanSq * meanSq / (m2Sq / count);
                case INTENSITY:
                    return mean * mean / (m2 / count);
                case UNKNOWN: // no unit is taken as intensity; metres, kelvin, degrees ... have no looks
                    return unitless ? mean * mean / (m2 / count) : Double.NaN;
                default: // dB, phase, real, imaginary: not intensities
                    return Double.NaN;
            }
        }
    }

    // The following functions are for unit test only.
    public int getNumOfBands() {
        return bands.length;
    }

    public long getNumOfValidPixels(int bandIdx) {
        return stats(bandIdx).count;
    }

    public double getMin(int bandIdx) {
        return stats(bandIdx).min();
    }

    public double getMax(int bandIdx) {
        return stats(bandIdx).max();
    }

    public double getMean(int bandIdx) {
        return stats(bandIdx).mean();
    }

    public double getStd(int bandIdx) {
        return stats(bandIdx).std();
    }

    public double getVarCoef(int bandIdx) {
        return stats(bandIdx).coefficientOfVariation();
    }

    public double getENL(int bandIdx) {
        return stats(bandIdx).enl();
    }

    /**
     * The SPI is used to register this operator in the graph processing framework
     * via the SPI configuration file
     * {@code META-INF/services/org.esa.snap.core.gpf.OperatorSpi}.
     * This class may also serve as a factory for new operator instances.
     *
     * @see OperatorSpi#createOperator()
     * @see OperatorSpi#createOperator(java.util.Map, java.util.Map)
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(DataAnalysisOp.class);
        }
    }
}
