/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.oceantools;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.DispersionInversion;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.IDWInterpolator;
import eu.esa.sar.fex.gpf.oceantools.bathymetry.SpectralEstimator;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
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
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Nearshore bathymetry (10-60 m) from SAR wave-dispersion inversion: wave
 * wavelength shortens as swell shoals into shallow water, and the linear
 * dispersion relation inverts that shortening back to depth. See
 * {@code docs/SAR-Bathymetry-Op-Spec.md} for the full algorithm
 * specification; section references below match that document. This is
 * explicitly the highest-effort, least-certain of the four specs in its
 * batch (see that spec's §1) — a tiled 2-D spectral pipeline plus an
 * iterative non-linear solve, not a thresholding/classification operator.
 * <p>
 * <b>Compute model:</b> two passes, documented explicitly because it is NOT
 * the usual single {@code computeTileStack} pattern. {@link #doExecute}
 * runs the full tile-grid spectral-estimation + dispersion-inversion
 * pipeline (§2.1-2.4) to produce a sparse set of per-tile depth/quality
 * estimates, then {@link #doExecute} itself runs the IDW interpolation
 * (§2.5) to a full-raster array — the interpolation step needs the
 * complete sparse result set before it can run, so it cannot be split
 * across tiles the way {@link #computeTileStack} is called. Only the
 * final copy-out is a plain {@link #computeTileStack}, the same
 * precompute/copy split {@code WaterExtentMappingOp} uses.
 * <p>
 * <b>No unit conversion on the source band:</b> unlike the other three ops
 * in this batch, the source amplitude/intensity band is read and processed
 * in whatever unit it is natively in (no dB conversion). Detrending,
 * windowing, and FFT peak-picking only need the *relative* modulation
 * pattern the wave field imprints on backscatter, not an absolutely
 * calibrated value — converting to dB would needlessly compress that
 * modulation's dynamic range.
 */
@OperatorMetadata(alias = "SAR-Bathymetry",
        category = "Radar/SAR Applications/Ocean/Bathymetry",
        authors = "SAR Toolbox Team",
        version = "1.0",
        copyright = "Copyright (C) 2026 by Array Systems Computing Inc.",
        description = "Nearshore bathymetry from SAR wave-dispersion inversion.")
public final class BathymetryRetrievalOp extends Operator {

    @SourceProduct(alias = "source")
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Source amplitude/intensity band. If empty, auto-detected (VV/HH preferred).",
            defaultValue = "", label = "Source Band")
    private String sourceBandName = "";

    @Parameter(description = "Tile size (meters) for per-tile spectral estimation.",
            defaultValue = "400.0", label = "Tile Size (m)")
    private double tileSize = 400.0;

    @Parameter(description = "Tile overlap fraction.", defaultValue = "0.5", label = "Tile Overlap",
            interval = "[0,1)")
    private double tileOverlap = 0.5;

    @Parameter(description = "Lower bound (meters) of the ocean-swell wavenumber search annulus.",
            defaultValue = "50.0", label = "Min Wavelength (m)")
    private double minWavelength = 50.0;

    @Parameter(description = "Upper bound (meters) of the ocean-swell wavenumber search annulus.",
            defaultValue = "500.0", label = "Max Wavelength (m)")
    private double maxWavelength = 500.0;

    @Parameter(description = "Depth (meters) above which an inverted estimate is rejected as outside the method's validity range.",
            defaultValue = "60.0", label = "Depth Max (m)")
    private double depthMax = 60.0;

    @Parameter(description = "A simplified, fixed (not per-scene-estimated) azimuth-cutoff compensation "
            + "wavelength (meters). <= 0 disables compensation.",
            defaultValue = "200.0", label = "Azimuth Cutoff Wavelength (m)")
    private double azimuthCutoffWavelength = 200.0;

    @Parameter(valueSet = {"deepWaterReference", "userSupplied"}, defaultValue = "deepWaterReference",
            label = "Wave Period Mode")
    private String wavePeriodMode = "deepWaterReference";

    @Parameter(description = "Wave period (seconds), used only when Wave Period Mode is 'userSupplied'.",
            defaultValue = "10.0", label = "Wave Period (s)")
    private double wavePeriod = 10.0;

    @Parameter(description = "Optional binary mask flagging deep-water reference tiles for 'deepWaterReference' mode.",
            defaultValue = "", label = "Deep Water Region Band")
    private String deepWaterRegionBandName = "";

    @Parameter(description = "Required binary mask restricting computation to the nearshore AOI.",
            defaultValue = "", label = "Coastal Mask Band")
    private String coastalMaskBandName = "";

    @Parameter(description = "Newton-Raphson stop criterion on the dispersion-relation residual.",
            defaultValue = "1e-4", label = "Convergence Tolerance")
    private double convergenceTol = 1e-4;

    @Parameter(description = "Newton-Raphson iteration cap.", defaultValue = "20", label = "Max Newton Iterations")
    private int maxNewtonIterations = 20;

    @Parameter(valueSet = {"IDW", "nearest"}, defaultValue = "IDW", label = "Interpolation Method")
    private String interpolationMethod = "IDW";

    @Parameter(description = "Emit the bathymetry_quality diagnostic band.", defaultValue = "true",
            label = "Output Quality")
    private boolean outputQuality = true;

    private static final double SEARCH_RADIUS_FACTOR = 3.0; // x tileSize, per spec §2.5
    private static final double MIN_TILE_QUALITY = 0.0; // tiles below this quality are excluded from the sample set

    public static final String BATHYMETRY_BAND_NAME = "bathymetry";
    public static final String BATHYMETRY_QUALITY_BAND_NAME = "bathymetry_quality";

    private Band sourceBand;
    private Band coastalMaskBand;
    private Band deepWaterRegionBand; // nullable

    private Band bathymetryTargetBand;
    private Band qualityTargetBand; // nullable

    private int width;
    private int height;
    private double pixelSpacingX;
    private double pixelSpacingY;
    private int tileSizePx;
    private int tileStepPx;

    private float[] bathymetryArray;
    private float[] qualityArray;

    @Override
    public void initialize() throws OperatorException {
        try {
            if (coastalMaskBandName.isEmpty()) {
                throw new OperatorException("Coastal Mask Band is required.");
            }
            if (!(minWavelength > 0) || !(maxWavelength > minWavelength)) {
                throw new OperatorException("Min/Max Wavelength must satisfy 0 < Min Wavelength < Max Wavelength.");
            }
            if (!(depthMax > 0)) {
                throw new OperatorException("Depth Max must be > 0.");
            }
            if (!(tileSize > 0)) {
                throw new OperatorException("Tile Size must be > 0.");
            }
            if (tileOverlap < 0 || tileOverlap >= 1) {
                throw new OperatorException("Tile Overlap must be in [0, 1).");
            }
            if (!(convergenceTol > 0)) {
                throw new OperatorException("Convergence Tolerance must be > 0.");
            }
            if (maxNewtonIterations < 1) {
                throw new OperatorException("Max Newton Iterations must be >= 1.");
            }
            if ("userSupplied".equals(wavePeriodMode) && !(wavePeriod > 0)) {
                throw new OperatorException("Wave Period must be > 0 when Wave Period Mode is 'userSupplied'.");
            }

            width = sourceProduct.getSceneRasterWidth();
            height = sourceProduct.getSceneRasterHeight();

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            sourceBand = sourceBandName.isEmpty()
                    ? findAmplitudeBand(sourceProduct, absRoot)
                    : getRequiredBand(sourceBandName, "Source Band");
            if (sourceBand == null) {
                throw new OperatorException("SAR-Bathymetry requires a calibrated amplitude/intensity band.");
            }

            coastalMaskBand = getRequiredBand(coastalMaskBandName, "Coastal Mask Band");
            validateCollocated(coastalMaskBand, "Coastal Mask Band");

            if (!deepWaterRegionBandName.isEmpty()) {
                deepWaterRegionBand = getRequiredBand(deepWaterRegionBandName, "Deep Water Region Band");
                validateCollocated(deepWaterRegionBand, "Deep Water Region Band");
            }

            computePixelSpacing();
            tileSizePx = Math.max(8, (int) Math.round(tileSize / ((pixelSpacingX + pixelSpacingY) / 2.0)));
            tileStepPx = Math.max(1, (int) Math.round(tileSizePx * (1.0 - tileOverlap)));

            createTargetProduct();

            SystemUtils.LOG.info("SAR-Bathymetry: source=" + sourceBand.getName() + ", coastalMask="
                    + coastalMaskBand.getName() + ", deepWaterRegion="
                    + (deepWaterRegionBand != null ? deepWaterRegionBand.getName() : "<none, will bootstrap>")
                    + ", pixelSpacing=(" + pixelSpacingX + "," + pixelSpacingY + ") m, tileSizePx=" + tileSizePx);

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /** Prefers VV then HH then any calibrated amplitude/intensity band (ocean scenes may be single-pol/unlabeled). */
    private static Band findAmplitudeBand(final Product product, final MetadataElement absRoot) {
        Band fallback = null;
        for (final String wantedPol : new String[]{"vv", "hh"}) {
            for (final Band band : product.getBands()) {
                if (!isCalibratedUnit(band)) {
                    continue;
                }
                if (fallback == null) {
                    fallback = band;
                }
                final String pol = OperatorUtils.getBandPolarization(band.getName(), absRoot);
                if (pol != null && pol.equalsIgnoreCase(wantedPol)) {
                    return band;
                }
            }
        }
        return fallback;
    }

    private static boolean isCalibratedUnit(final Band band) {
        final Unit.UnitType unitType = Unit.getUnitType(band);
        return unitType == Unit.UnitType.INTENSITY || unitType == Unit.UnitType.INTENSITY_DB
                || unitType == Unit.UnitType.AMPLITUDE || unitType == Unit.UnitType.AMPLITUDE_DB;
    }

    private Band getRequiredBand(final String bandName, final String paramLabel) {
        final Band band = sourceProduct.getBand(bandName);
        if (band == null) {
            throw new OperatorException(paramLabel + " '" + bandName + "' was not found in the source product.");
        }
        return band;
    }

    private void validateCollocated(final Band band, final String paramLabel) {
        if (band.getRasterWidth() != width || band.getRasterHeight() != height) {
            throw new OperatorException(paramLabel + " '" + band.getName() + "' (" + band.getRasterWidth()
                    + "x" + band.getRasterHeight() + ") is not on the same grid as the source product (" + width
                    + "x" + height + "). Collocate it onto the source product first.");
        }
    }

    /** Scene-center Vincenty distance over a short pixel span, same approach {@code ComputeSlopeAspectOp} uses. */
    private void computePixelSpacing() {
        final GeoCoding geoCoding = sourceProduct.getSceneGeoCoding();
        if (geoCoding == null) {
            throw new OperatorException("SAR-Bathymetry requires a source product with a geo-coding "
                    + "(needed to convert Tile Size from meters to pixels).");
        }
        final int cx = width / 2;
        final int cy = height / 2;
        final int halfX = Math.min(200, Math.max(1, width / 4));
        final int halfY = Math.min(200, Math.max(1, height / 4));

        final GeoPos p1x = geoCoding.getGeoPos(new PixelPos(cx - halfX, cy), null);
        final GeoPos p2x = geoCoding.getGeoPos(new PixelPos(cx + halfX, cy), null);
        pixelSpacingX = GeoUtils.vincenty_inverse(p1x, p2x).distance / (2.0 * halfX);

        final GeoPos p1y = geoCoding.getGeoPos(new PixelPos(cx, cy - halfY), null);
        final GeoPos p2y = geoCoding.getGeoPos(new PixelPos(cx, cy + halfY), null);
        pixelSpacingY = GeoUtils.vincenty_inverse(p1y, p2y).distance / (2.0 * halfY);

        if (!(pixelSpacingX > 0) || !(pixelSpacingY > 0)) {
            throw new OperatorException("Could not determine a usable pixel spacing from the source product's geo-coding.");
        }
    }

    private void createTargetProduct() {
        targetProduct = new Product(sourceProduct.getName() + "_Bathymetry",
                sourceProduct.getProductType(), width, height);
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);

        bathymetryTargetBand = new Band(BATHYMETRY_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
        bathymetryTargetBand.setUnit(Unit.METERS);
        bathymetryTargetBand.setDescription("Nearshore depth from SAR wave-dispersion inversion, valid in [0, "
                + depthMax + "] m within the coastal AOI only.");
        bathymetryTargetBand.setNoDataValue(Double.NaN);
        bathymetryTargetBand.setNoDataValueUsed(true);
        targetProduct.addBand(bathymetryTargetBand);

        if (outputQuality) {
            qualityTargetBand = new Band(BATHYMETRY_QUALITY_BAND_NAME, ProductData.TYPE_FLOAT32, width, height);
            qualityTargetBand.setUnit(Unit.INDEX);
            qualityTargetBand.setDescription("Peak-to-background spectral quality [0,1], NOT a calibrated "
                    + "probability; low values flag unreliable depth estimates.");
            qualityTargetBand.setNoDataValue(Double.NaN);
            qualityTargetBand.setNoDataValueUsed(true);
            targetProduct.addBand(qualityTargetBand);
        }
    }

    /** One tile's raw spectral-peak result, before the wave period (and therefore depth) is known. */
    private static final class TileSpectrum {
        final int centerX;
        final int centerY;
        final SpectralEstimator.PeakResult peak;

        TileSpectrum(final int centerX, final int centerY, final SpectralEstimator.PeakResult peak) {
            this.centerX = centerX;
            this.centerY = centerY;
            this.peak = peak;
        }
    }

    @Override
    public void doExecute(final ProgressMonitor pm) throws OperatorException {
        try {
            pm.beginTask("Computing SAR bathymetry...", 100);

            final List<TileSpectrum> tileSpectra = computeTileSpectra();
            pm.worked(40);
            if (tileSpectra.isEmpty()) {
                throw new OperatorException("SAR-Bathymetry: no tile within the coastal mask produced a usable "
                        + "spectral peak. Check Coastal Mask Band, Min/Max Wavelength, and that the scene actually "
                        + "shows wave-visible swell.");
            }

            final double period = resolveWavePeriod(tileSpectra);
            final double omega = 2.0 * Math.PI / period;
            targetProduct.getMetadataRoot().setAttributeString("wave_period_used", String.valueOf(period));
            pm.worked(10);

            final List<Integer> sampleXList = new ArrayList<>();
            final List<Integer> sampleYList = new ArrayList<>();
            final List<Float> depthList = new ArrayList<>();
            final List<Float> qualityList = new ArrayList<>();
            for (final TileSpectrum ts : tileSpectra) {
                final DispersionInversion.Result r = DispersionInversion.solve(
                        ts.peak.wavenumber, omega, depthMax, convergenceTol, maxNewtonIterations);
                if (!r.valid) {
                    continue;
                }
                sampleXList.add(ts.centerX);
                sampleYList.add(ts.centerY);
                depthList.add((float) r.depth);
                qualityList.add((float) ts.peak.quality);
            }
            pm.worked(10);

            if (sampleXList.isEmpty()) {
                throw new OperatorException("SAR-Bathymetry: every tile's dispersion inversion diverged or fell "
                        + "outside [0, Depth Max]. The resolved wave period (" + period + " s) may be wrong - "
                        + "check Wave Period Mode / Deep Water Region Band, or supply Wave Period directly.");
            }

            final int[] sampleX = toIntArray(sampleXList);
            final int[] sampleY = toIntArray(sampleYList);
            final float[] depthValues = toFloatArray(depthList);
            final float[] qualityValues = toFloatArray(qualityList);
            final boolean[] aoiMask = buildAoiMask();
            final double searchRadiusPx = SEARCH_RADIUS_FACTOR * tileSizePx;
            final boolean nearest = "nearest".equals(interpolationMethod);

            bathymetryArray = nearest
                    ? IDWInterpolator.interpolateNearest(width, height, sampleX, sampleY, depthValues, aoiMask, searchRadiusPx)
                    : IDWInterpolator.interpolate(width, height, sampleX, sampleY, depthValues, aoiMask, searchRadiusPx, 2.0);
            if (qualityTargetBand != null) {
                qualityArray = nearest
                        ? IDWInterpolator.interpolateNearest(width, height, sampleX, sampleY, qualityValues, aoiMask, searchRadiusPx)
                        : IDWInterpolator.interpolate(width, height, sampleX, sampleY, qualityValues, aoiMask, searchRadiusPx, 2.0);
            }

            pm.worked(40);
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /** §2.1/2.2: the tile grid, restricted to tiles overlapping the coastal mask with usable (valid) source data. */
    private List<TileSpectrum> computeTileSpectra() {
        final List<TileSpectrum> results = new ArrayList<>();
        for (int ty = 0; ty < height; ty += tileStepPx) {
            final int th = Math.min(tileSizePx, height - ty);
            if (th < 8) {
                continue;
            }
            for (int tx = 0; tx < width; tx += tileStepPx) {
                final int tw = Math.min(tileSizePx, width - tx);
                if (tw < 8) {
                    continue;
                }
                final int centerX = tx + tw / 2;
                final int centerY = ty + th / 2;
                if (!coastalMaskBand.isPixelValid(centerX, centerY)
                        || getMaskSample(coastalMaskBand, centerX, centerY) == 0) {
                    continue;
                }

                final TileData tileData = readTile(tx, ty, tw, th);
                if (tileData == null) {
                    continue; // too much invalid/no-data source coverage to trust this tile
                }

                final SpectralEstimator.PeakResult peak = SpectralEstimator.findDominantWave(
                        tileData.samples, tileData.valid, pixelSpacingX, pixelSpacingY, minWavelength,
                        maxWavelength, azimuthCutoffWavelength);
                if (peak.valid && peak.quality > MIN_TILE_QUALITY) {
                    results.add(new TileSpectrum(centerX, centerY, peak));
                }
            }
        }
        return results;
    }

    /** One tile's raw source samples plus a matching per-pixel validity mask (see {@link #readTile}). */
    private static final class TileData {
        final double[][] samples;
        final boolean[][] valid;

        TileData(final double[][] samples, final boolean[][] valid) {
            this.samples = samples;
            this.valid = valid;
        }
    }

    /**
     * Reads one tile's source samples and per-pixel validity, or null if too much of it is
     * invalid/no-data to trust. The validity mask is passed through to {@code SpectralEstimator} so
     * that a minority-invalid tile (e.g. one straddling a coastal-mask/land boundary, which this
     * operator's nearshore AOI makes routine, not rare) doesn't let invalid samples - commonly a
     * no-data fill such as 0 - pollute the tile mean/FFT as if they were real data.
     */
    private TileData readTile(final int tx, final int ty, final int tw, final int th) {
        final Tile srcTile = getSourceTile(sourceBand, new Rectangle(tx, ty, tw, th));
        final double[][] samples = new double[th][tw];
        final boolean[][] valid = new boolean[th][tw];
        int invalidCount = 0;
        for (int y = 0; y < th; y++) {
            for (int x = 0; x < tw; x++) {
                final int ax = tx + x;
                final int ay = ty + y;
                final boolean pixelValid = sourceBand.isPixelValid(ax, ay);
                valid[y][x] = pixelValid;
                if (!pixelValid) {
                    invalidCount++;
                }
                samples[y][x] = srcTile.getSampleDouble(ax, ay);
            }
        }
        final int total = tw * th;
        if (invalidCount > total / 2) {
            return null; // majority invalid - not a usable tile
        }
        return new TileData(samples, valid);
    }

    private static int getMaskSample(final Band band, final int x, final int y) {
        return (int) Math.round(band.getSampleFloat(x, y));
    }

    /**
     * §2.4: resolves the scene-wide wave period. {@code userSupplied} is a direct parameter read;
     * {@code deepWaterReference} derives it from the longest-wavelength (lowest-k) valid tiles -
     * either those under an explicit {@code deepWaterRegionBandName} mask, or, if none is supplied,
     * the top decile by wavelength among all valid tiles as a bootstrap proxy for "least shoaled,
     * most likely deep water" (the spec's own text left this fallback's exact selection rule
     * ambiguous; this is the resolution, documented here rather than left implicit in code - see
     * docs/SAR-Bathymetry-Op-Spec.md §8a).
     */
    private double resolveWavePeriod(final List<TileSpectrum> tileSpectra) {
        if ("userSupplied".equals(wavePeriodMode)) {
            return wavePeriod;
        }

        final List<TileSpectrum> candidates = new ArrayList<>();
        if (deepWaterRegionBand != null) {
            for (final TileSpectrum ts : tileSpectra) {
                if (deepWaterRegionBand.isPixelValid(ts.centerX, ts.centerY)
                        && getMaskSample(deepWaterRegionBand, ts.centerX, ts.centerY) != 0) {
                    candidates.add(ts);
                }
            }
            if (candidates.isEmpty()) {
                throw new OperatorException("SAR-Bathymetry: Deep Water Region Band was supplied but no tile "
                        + "center falls within it with a usable spectral peak.");
            }
        } else {
            final List<TileSpectrum> sorted = new ArrayList<>(tileSpectra);
            sorted.sort((a, b) -> Double.compare(a.peak.wavenumber, b.peak.wavenumber)); // ascending k = descending wavelength
            final int n = Math.max(1, sorted.size() / 10);
            candidates.addAll(sorted.subList(0, n));
            SystemUtils.LOG.info("SAR-Bathymetry: no Deep Water Region Band supplied; bootstrapping wave period "
                    + "from the " + n + " longest-wavelength tile(s) out of " + sorted.size() + " as a deep-water "
                    + "proxy - supply Deep Water Region Band explicitly for a more reliable result.");
        }

        double omegaSum = 0.0;
        for (final TileSpectrum ts : candidates) {
            omegaSum += Math.sqrt(DispersionInversion.GRAVITY * ts.peak.wavenumber); // deep-water limit, omega^2=g*k
        }
        final double meanOmega = omegaSum / candidates.size();
        return 2.0 * Math.PI / meanOmega;
    }

    private boolean[] buildAoiMask() {
        final boolean[] mask = new boolean[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                mask[y * width + x] = coastalMaskBand.isPixelValid(x, y) && getMaskSample(coastalMaskBand, x, y) != 0;
            }
        }
        return mask;
    }

    private static int[] toIntArray(final List<Integer> list) {
        final int[] result = new int[list.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = list.get(i);
        }
        return result;
    }

    private static float[] toFloatArray(final List<Float> list) {
        final float[] result = new float[list.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = list.get(i);
        }
        return result;
    }

    @Override
    public void computeTileStack(final Map<Band, Tile> targetTiles, final Rectangle targetRectangle,
                                  final ProgressMonitor pm) throws OperatorException {
        try {
            final int x0 = targetRectangle.x;
            final int y0 = targetRectangle.y;
            final int w = targetRectangle.width;
            final int h = targetRectangle.height;

            for (final Map.Entry<Band, Tile> entry : targetTiles.entrySet()) {
                final Band targetBand = entry.getKey();
                final Tile targetTile = entry.getValue();
                final ProductData targetData = targetTile.getDataBuffer();
                final float[] src = (targetBand == bathymetryTargetBand) ? bathymetryArray
                        : (targetBand == qualityTargetBand) ? qualityArray : null;
                if (src == null) {
                    continue;
                }
                for (int y = y0; y < y0 + h; y++) {
                    for (int x = x0; x < x0 + w; x++) {
                        targetData.setElemFloatAt(targetTile.getDataBufferIndex(x, y), src[y * width + x]);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    @Override
    public void dispose() {
        bathymetryArray = null;
        qualityArray = null;
    }

    /**
     * Operator SPI.
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(BathymetryRetrievalOp.class);
        }
    }
}
