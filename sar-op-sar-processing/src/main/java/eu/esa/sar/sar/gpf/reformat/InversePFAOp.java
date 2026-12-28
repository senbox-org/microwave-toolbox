/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 */
package eu.esa.sar.sar.gpf.reformat;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.sicd.EcefOrbitPropagator;
import eu.esa.sar.commons.sicd.SicdMetadata;
import eu.esa.sar.commons.sicd.SicdOrbit;
import eu.esa.sar.commons.sicd.SicdProjection;
import eu.esa.sar.commons.sicd.SicdRadiometric;
import eu.esa.sar.commons.sicd.Wgs84;
import eu.esa.sar.commons.sicd.ZeroDopplerGeometry;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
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
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;

import java.awt.Rectangle;
import java.io.File;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Resamples a PFA-formed SICD (e.g. Umbra) onto a zero-Doppler slant-range / azimuth-time grid so the
 * Range-Doppler operators (Calibration, Terrain-Flattening, Terrain-Correction) can process it.
 * <p>
 * Each output pixel (slant range R, zero-Doppler time t) is located on the terrain (DEM, or the scene
 * centre height) on the platform's zero-Doppler plane, projected into the SICD with the SICD R/Rdot model
 * ({@link SicdProjection}) and interpolated there with a windowed sinc. The exact geometry is computed on a
 * coarse grid and interpolated bilinearly. The PFA↔zero-Doppler mapping depends on terrain height (squinted
 * spotlight), hence the DEM. Output phase is the SICD image phase at the mapped point (not zero-Doppler
 * referenced; not for InSAR). Calibration scale factors from the SICD Radiometric block are emitted as the
 * {@code beta0_scale}, {@code sigma0_scale} and {@code gamma0_scale} tie-point grids.
 */
@OperatorMetadata(alias = "Inverse-PFA",
        category = "Radar/SAR Utilities/Reformat",
        authors = "SkyWatch",
        version = "2.0",
        copyright = "Copyright (C) 2026 by SkyWatch Space Applications Inc.",
        description = "Resample a PFA-formed SICD (e.g. Umbra) onto a zero-Doppler slant-range / azimuth-time "
                + "grid for Range-Doppler operators (Calibration, Terrain-Flattening, Terrain-Correction)")
public class InversePFAOp extends Operator {

    static final String ALGORITHM = "PFA reformatted to zero-Doppler (Inverse-PFA)";
    private static final double C = Constants.lightSpeed;
    private static final String EXTERNAL_DEM = "External DEM";

    @SourceProduct(alias = "source")
    private Product sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Output slant-range sample spacing [m]; empty uses the SICD row spacing",
            label = "Range spacing [m]")
    private Double rangeSpacing;

    @Parameter(description = "Output azimuth sample spacing on the ground [m]; empty uses the SICD column spacing",
            label = "Azimuth spacing [m]")
    private Double azimuthSpacing;

    @Parameter(description = "The digital elevation model.", defaultValue = "Copernicus 30m Global DEM",
            label = "Digital Elevation Model")
    private String demName = "Copernicus 30m Global DEM";

    @Parameter(valueSet = {ResamplingFactory.NEAREST_NEIGHBOUR_NAME, ResamplingFactory.BILINEAR_INTERPOLATION_NAME,
            ResamplingFactory.CUBIC_CONVOLUTION_NAME},
            defaultValue = ResamplingFactory.BILINEAR_INTERPOLATION_NAME, label = "DEM Resampling Method")
    private String demResamplingMethod = ResamplingFactory.BILINEAR_INTERPOLATION_NAME;

    @Parameter(label = "External DEM")
    private File externalDEMFile = null;

    @Parameter(label = "DEM No Data Value", defaultValue = "0")
    private double externalDEMNoDataValue = 0;

    @Parameter(description = "Add the EGM96 geoid to the external DEM heights (off when they are already ellipsoidal)",
            label = "External DEM Apply EGM", defaultValue = "true")
    private Boolean externalDEMApplyEGM = true;

    @Parameter(description = "Half-width of the windowed-sinc interpolation kernel", valueSet = {"3", "4", "6", "8"},
            defaultValue = "4", label = "Sinc half-width")
    private int sincHalfWidth = 4;

    @Parameter(description = "The exact geometry is computed every N output pixels and interpolated in between",
            defaultValue = "16", interval = "[4, 128]", label = "Geometry grid step [pixels]")
    private int anchorStep = 16;

    @Parameter(description = "Leave out the faded border of the SICD's valid data: the roll-off to the noise floor at "
            + "each edge (Umbra SICDs roll off over the outer ~2-8%)",
            defaultValue = "true", label = "Trim faded edges")
    private boolean trimFadedEdges = true;

    @Parameter(description = "How far the power at a kept edge may be below the level just inside it",
            defaultValue = "1.0", interval = "(0, 30]", unit = "dB", label = "Edge fade threshold [dB]")
    private double edgeFadeThreshold = 1.0;

    private SicdMetadata sicd;
    private SicdProjection projection;
    private EcefOrbitPropagator orbit;
    private boolean flipY;
    /** Skew below this (phase change ≤ 2π·1e-6·hw across the kernel) is rounding noise, not a real spectral offset. */
    private static final double MAX_SKEW_CYCLES_PER_SAMPLE = 1e-6;
    private SincKernel kernel;
    private int srcW;
    private int srcH;
    /** Source pixels kept: the SICD ValidData polygon (or the whole image) less the trimmed faded edges. */
    private ValidRegion valid;
    /** Rows and columns of the valid region whose ends bound the output grid. */
    private static final int OUTLINE_SAMPLES = 32;
    private Band iSrc;
    private Band qSrc;
    private Band iTgt;
    private Band qTgt;
    private double[] scpEcf;
    /** SICD scene centre height: the first guess of every DEM height iteration. */
    private double hRef;
    private ElevationModel dem;
    private GeoidModel geoid;
    private double demNoData;
    private static final int MAX_HEIGHT_STEPS = 60;
    private static final double HEIGHT_TOLERANCE = 0.05;
    private static final double MIN_TERRAIN_HEIGHT = -500, MAX_TERRAIN_HEIGHT = 9000;
    private final AtomicLong unconvergedHeights = new AtomicLong();

    private double rFirst;
    private double dR;
    private double tFirst;
    private double dt;
    private double vGround;
    private int outW;
    private int outH;
    private int nAx;
    /** Anchors per cached geometry block (1024 output pixels at the default anchor step). */
    private static final int ANCHOR_BLOCK = 64;
    private int nAnchorBlocks;
    private final Map<Integer, double[][]> anchorBlocks = new ConcurrentHashMap<>();

    @Override
    public void initialize() throws OperatorException {
        try {
            final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            if (abs == null || !"PFA".equals(abs.getAttributeString(AbstractMetadata.algorithm, ""))) {
                throw new OperatorException("Inverse-PFA needs a PFA-formed SICD source (abstracted algorithm = PFA)");
            }
            final MetadataElement orig = AbstractMetadata.getOriginalProductMetadata(sourceProduct);
            final MetadataElement sicdElem = orig == null ? null : orig.getElement("SICD");
            if (sicdElem == null) {
                throw new OperatorException("SICD metadata not found at original_product_metadata/SICD; "
                        + "open the SICD .nitf with the Umbra SICD reader");
            }
            sicd = new SicdMetadata(sicdElem);
            if (!"PFA".equals(sicd.imageFormAlgo())) {
                throw new OperatorException("SICD ImageFormAlgo is " + sicd.imageFormAlgo() + ", not PFA");
            }
            iSrc = bandByUnit(Unit.REAL);
            qSrc = bandByUnit(Unit.IMAGINARY);
            if (iSrc == null || qSrc == null) {
                throw new OperatorException("Inverse-PFA needs complex i/q source bands");
            }
            srcW = sourceProduct.getSceneRasterWidth();
            srcH = sourceProduct.getSceneRasterHeight();
            kernel = new SincKernel(sincHalfWidth);
            if (srcW != sicd.numRows() || srcH != sicd.numCols()) {
                throw new OperatorException("Source raster " + srcW + "x" + srcH + " does not match SICD "
                        + sicd.numRows() + "x" + sicd.numCols() + " (subsets of a SICD are not supported)");
            }
            projection = new SicdProjection(sicd);
            orbit = SicdOrbit.propagator(sicd);
            flipY = sicd.colReversedInTime();
            scpEcf = sicd.scpEcf();
            hRef = sicd.scpLlh()[2];
            if (maxSkewCyclesPerSample() > MAX_SKEW_CYCLES_PER_SAMPLE) {
                // the interpolation would need a Grid.Sgn-dependent deskew that no available SICD exercises
                throw new OperatorException("SICD Grid DeltaKCOAPoly is not zero: spectrally skewed SICDs are not supported");
            }
            initDem();
            checkDemCoversScene();
            setValidRegion();
            computeOutputGrid();
            createTargetProduct();
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    /**
     * The valid source pixels: inside the SICD ValidData polygon when there is one (outside it the SICD holds fill),
     * less the faded border found inward from that boundary, with the SICD noise level as the floor below which power
     * is no scene content.
     */
    private void setValidRegion() {
        final double[][] vd = sicd.validData();
        final ValidRegion region;
        if (vd == null) {
            region = ValidRegion.whole(srcW, srcH);
        } else {
            final double[][] xy = new double[vd.length][];
            for (int k = 0; k < vd.length; k++) {
                xy[k] = new double[]{vd[k][0], flipY ? srcH - 1 - vd[k][1] : vd[k][1]};
            }
            region = ValidRegion.polygon(xy, srcW, srcH);
        }
        final double noiseDb = sicd.noisePowerDb();
        final double noise = Double.isNaN(noiseDb) ? Double.NaN : Math.pow(10, noiseDb / 10);
        final int[] t = trimFadedEdges ? FadedEdges.trims(iSrc, qSrc, region, edgeFadeThreshold, noise) : new int[4];
        valid = region.trimmed(t[0], t[1], t[2], t[3]);
        if (valid.isEmpty()) {
            throw new OperatorException("No valid data is left in " + sourceProduct.getName() + " after trimming the faded edges");
        }
        if (vd != null || t[0] + t[1] + t[2] + t[3] > 0) {
            SystemUtils.LOG.info("Inverse-PFA: valid data of " + sourceProduct.getName() + " (" + srcW + "x" + srcH + "): "
                    + (vd == null ? "whole image" : "SICD ValidData polygon of " + vd.length + " vertices")
                    + "; faded edges trimmed by x " + t[0] + " / " + t[1] + ", y " + t[2] + " / " + t[3] + " px"
                    + (Double.isNaN(noise) ? " (no SICD noise level)" : ""));
        }
    }

    private Band bandByUnit(String unit) {
        for (Band b : sourceProduct.getBands()) {
            if (unit.equals(b.getUnit())) {
                return b;
            }
        }
        return null;
    }

    private void initDem() throws Exception {
        final boolean external = demName.contains(EXTERNAL_DEM);
        if (external && externalDEMFile == null) {
            throw new OperatorException("External DEM file is not specified");
        }
        if (!external && externalDEMFile != null) {
            throw new OperatorException("An external DEM file (" + externalDEMFile.getName() + ") is given but the DEM is "
                    + demName + ": select '" + EXTERNAL_DEM + "' to use the file, or clear it");
        }
        if (external) {
            final FileElevationModel file = new FileElevationModel(externalDEMFile, demResamplingMethod, externalDEMNoDataValue);
            file.applyEarthGravitionalModel(externalDEMApplyEGM == null || externalDEMApplyEGM);
            dem = file;
            demNoData = externalDEMNoDataValue;
            demName = externalDEMFile.getName();
        } else {
            DEMFactory.checkIfDEMInstalled(demName);
            dem = DEMFactory.createElevationModel(demName, demResamplingMethod);
            demNoData = dem.getDescriptor().getNoDataValue();
        }
        geoid = DEMFactory.getGeoidModel(dem);
    }

    /** Heights above this from sea level where the DEM has no data at the SCP mean the DEM does not cover the scene. */
    private static final double MAX_SCP_HEIGHT_OFF_DEM = 100;

    /**
     * Where the DEM has no data the reformat puts the terrain at sea level (the geoid), which is right over the sea.
     * Over land it misplaces the scene by tens of pixels per hundred metres, so a DEM without data at the scene centre
     * of a scene well above sea level is refused, and missing data at the image corners is reported.
     */
    private void checkDemCoversScene() throws Exception {
        final double[] scp = sicd.scpLlh();
        if (dem.getElevation(new GeoPos(scp[0], scp[1])) == demNoData) {
            final double seaLevel = geoid.getEGM(scp[0], scp[1]);
            if (Math.abs(hRef - seaLevel) > MAX_SCP_HEIGHT_OFF_DEM) {
                throw new OperatorException(String.format("The DEM %s has no data at the scene centre (lat %.5f lon %.5f), "
                        + "where the SICD height is %.0f m: the scene would be put at sea level (%.0f m). Use a DEM that "
                        + "covers the scene", demName, scp[0], scp[1], hRef, seaLevel));
            }
        }
        int missing = 0;
        for (double[] c : sicd.imageCorners()) {
            missing += dem.getElevation(new GeoPos(c[0], c[1])) == demNoData ? 1 : 0;
        }
        if (missing > 0) {
            SystemUtils.LOG.warning("Inverse-PFA: the DEM " + demName + " has no data at " + missing
                    + " of the 4 image corners; the terrain there is put at sea level");
        }
    }

    /** Ellipsoidal terrain height at an ECEF point (sea level where the DEM has no data). */
    private double terrainHeight(double[] p) throws Exception {
        final double[] llh = Wgs84.geodetic(p);
        final double h = dem.getElevation(new GeoPos(llh[0], llh[1]));
        return h == demNoData ? geoid.getEGM(llh[0], llh[1]) : h;
    }

    /** Point at ellipsoidal height h on a curve of candidate terrain points (a zero-Doppler circle, a SICD pixel's R/Rdot contour). */
    @FunctionalInterface
    private interface PointAtHeight {
        double[] at(double h) throws Exception;
    }

    /** Terrain point at range {@code r} on the zero-Doppler plane of platform state {@code st}, near {@code guess}. */
    private double[] terrainPoint(double[] st, double r, double[] guess) throws Exception {
        final double[][] last = {guess};
        return onTerrain(h -> last[0] = ZeroDopplerGeometry.groundPoint(st, r, h, last[0]), Wgs84.geodetic(guess)[2]);
    }

    /** Terrain point imaged at SICD pixel (row, col), searching from height {@code seed}. */
    private double[] sicdPixelOnTerrain(double row, double col, double seed) throws Exception {
        return onTerrain(h -> projection.imageToHae(row, col, h), seed);
    }

    /**
     * The point p(h) of the curve that lies on the terrain: DEM(p(h)) = h. A fixed-point iteration h <- DEM(p(h))
     * converges only where the terrain slope towards the radar is below the incidence angle and diverges on the
     * steeper slopes in between, so the root is bracketed instead: steps of growing length from the seed height (a
     * neighbouring point's) until g(h) = DEM(p(h)) - h changes sign, then Illinois regula falsi. In layover several
     * heights solve it; the one found is near the seed.
     */
    private double[] onTerrain(PointAtHeight curve, double seed) throws Exception {
        double h = seed;
        double[] p = curve.at(h);
        double g = terrainHeight(p) - h;
        double lo = Double.NaN, glo = 0, hi = Double.NaN, ghi = 0;
        double stretch = 1;
        int side = 0;
        for (int k = 0; k < MAX_HEIGHT_STEPS; k++) {
            if (Math.abs(g) < HEIGHT_TOLERANCE || (!Double.isNaN(lo) && !Double.isNaN(hi) && Math.abs(hi - lo) < HEIGHT_TOLERANCE)) {
                return p;
            }
            if (g > 0) {
                lo = h;
                glo = g;
                if (side == 1) {
                    ghi /= 2;
                }
                side = 1;
            } else {
                hi = h;
                ghi = g;
                if (side == -1) {
                    glo /= 2;
                }
                side = -1;
            }
            if (Double.isNaN(lo) || Double.isNaN(hi)) {
                h = Math.max(MIN_TERRAIN_HEIGHT, Math.min(MAX_TERRAIN_HEIGHT, h + stretch * g));
                stretch *= 2;
            } else {
                h = (lo * ghi - hi * glo) / (ghi - glo);
            }
            p = curve.at(h);
            g = terrainHeight(p) - h;
        }
        if (unconvergedHeights.getAndIncrement() == 0) {
            final double[] llh = Wgs84.geodetic(p);
            SystemUtils.LOG.warning(String.format("Inverse-PFA: terrain height search did not converge near lat %.5f lon %.5f "
                    + "(left %.2f m off the DEM); further cases are counted", llh[0], llh[1], g));
        }
        return p;
    }

    private void computeOutputGrid() throws Exception {
        // the boundary of the valid region, in SICD rows (source x) and columns (source y, reversed when flipY)
        double tMin = Double.MAX_VALUE, tMax = -Double.MAX_VALUE, rMin = Double.MAX_VALUE, rMax = -Double.MAX_VALUE;
        double tGuess = sicd.scpTime(), seed = hRef;
        for (double[] p : valid.outline(OUTLINE_SAMPLES)) {
            final double row = p[0], col = flipY ? srcH - 1 - p[1] : p[1];
            final double[] s = sicdPixelOnTerrain(row, col, seed);
            seed = Wgs84.geodetic(s)[2];
            final double tz = SicdOrbit.zeroDopplerTime(orbit, s, tGuess);
            tGuess = tz;
            final double r = dist(s, orbit.state(tz));
            tMin = Math.min(tMin, tz);
            tMax = Math.max(tMax, tz);
            rMin = Math.min(rMin, r);
            rMax = Math.max(rMax, r);
        }
        final double tz0 = SicdOrbit.zeroDopplerTime(orbit, scpEcf, sicd.scpTime());
        final double r0 = dist(scpEcf, orbit.state(tz0));
        final double[] a = ZeroDopplerGeometry.groundPoint(orbit.state(tz0 - 0.5), r0, hRef, scpEcf);
        final double[] b = ZeroDopplerGeometry.groundPoint(orbit.state(tz0 + 0.5), r0, hRef, scpEcf);
        vGround = dist(a, b);

        dR = rangeSpacing != null ? rangeSpacing : sicd.rowSampleSpacing();
        if (azimuthSpacing == null) {
            azimuthSpacing = sicd.colSampleSpacing();
        }
        dt = azimuthSpacing / vGround;
        rFirst = rMin;
        tFirst = tMin;
        outW = (int) Math.floor((rMax - rMin) / dR) + 1;
        outH = (int) Math.floor((tMax - tMin) / dt) + 1;
        nAx = (outW - 1) / anchorStep + 2;
        nAnchorBlocks = (nAx - 2) / ANCHOR_BLOCK + 1;
    }

    /**
     * Exact source positions {srcX[], srcY[]} for anchors b·ANCHOR_BLOCK .. (b+1)·ANCHOR_BLOCK (inclusive) of anchor
     * row j (output y = j·anchorStep). Cached per block rather than per full row so that a tile computes only the
     * geometry it needs and tiles of one row band do not wait on one thread doing the whole width.
     */
    private double[][] anchorBlock(int j, int b) {
        return anchorBlocks.computeIfAbsent(j * nAnchorBlocks + b, key -> {
            try {
                final double[] st = orbit.state(tFirst + j * (double) anchorStep * dt);
                final int i0 = b * ANCHOR_BLOCK, n = Math.min(ANCHOR_BLOCK + 1, nAx - i0);
                final double[] sx = new double[ANCHOR_BLOCK + 1], sy = new double[ANCHOR_BLOCK + 1];
                double[] guess = scpEcf;
                for (int i = 0; i < n; i++) {
                    final double[] s = terrainPoint(st, rFirst + (i0 + i) * (double) anchorStep * dR, guess);
                    guess = s;
                    final double[] rc = projection.sceneToImage(s);
                    sx[i] = rc[0];
                    sy[i] = flipY ? srcH - 1 - rc[1] : rc[1];
                }
                return new double[][]{sx, sy};
            } catch (Exception e) {
                throw new OperatorException(e);
            }
        });
    }

    private void createTargetProduct() throws Exception {
        targetProduct = new Product(sourceProduct.getName() + "_ZD", "SLC", outW, outH);
        ProductUtils.copyMetadata(sourceProduct, targetProduct);
        final String suffix = iSrc.getName().startsWith("i_") ? iSrc.getName().substring(1) : "";
        iTgt = targetProduct.addBand("i" + suffix, ProductData.TYPE_FLOAT32);
        iTgt.setUnit(Unit.REAL);
        iTgt.setNoDataValueUsed(true);
        iTgt.setNoDataValue(0);
        qTgt = targetProduct.addBand("q" + suffix, ProductData.TYPE_FLOAT32);
        qTgt.setUnit(Unit.IMAGINARY);
        qTgt.setNoDataValueUsed(true);
        qTgt.setNoDataValue(0);
        ReaderUtils.createVirtualIntensityBand(targetProduct, iTgt, qTgt, suffix);

        final double avgHeight = addTiePointGrids();
        updateMetadata(avgHeight);
        targetProduct.setStartTime(utc(tFirst));
        targetProduct.setEndTime(utc(tFirst + (outH - 1) * dt));
    }

    /** Adds lat/lon/incidence/slant-range-time and calibration scale TPGs; returns the mean terrain height. */
    private double addTiePointGrids() throws Exception {
        final int step = Math.max(anchorStep, (int) Math.ceil(Math.max(outW, outH) / 80.0));
        final int gw = (outW - 1) / step + 2, gh = (outH - 1) / step + 2;
        final float[] inc = new float[gw * gh];
        final float[] srt = new float[gw * gh], beta = new float[gw * gh], sigma = new float[gw * gh];
        final float[] gamma = new float[gw * gh];
        final SicdRadiometric rad = new SicdRadiometric(sicd);
        final double[][] terrain = new double[gw * gh][];
        double hSum = 0;
        for (int j = 0; j < gh; j++) {
            final double[] st = orbit.state(tFirst + j * (double) step * dt);
            double[] guess = scpEcf;
            for (int i = 0; i < gw; i++) {
                final int k = j * gw + i;
                terrain[k] = terrainPoint(st, rFirst + i * (double) step * dR, guess);
                guess = terrain[k];
                hSum += Wgs84.geodetic(terrain[k])[2];
            }
        }
        final double hMean = hSum / (gw * gh);
        for (int j = 0; j < gh; j++) {
            final double[] st = orbit.state(tFirst + j * (double) step * dt);
            for (int i = 0; i < gw; i++) {
                final int k = j * gw + i;
                final double r = rFirst + i * (double) step * dR;
                final double[] s = terrain[k];
                final double[] llh = Wgs84.geodetic(s);
                // incidence of the actual (squinted) imaging geometry: ARP at the pixel's COA time
                final double[] rc = projection.sceneToImage(s);
                final double[] coa = projection.rRdot(rc[0], rc[1]);
                final double[] los = {coa[3] - s[0], coa[4] - s[1], coa[5] - s[2]};
                final double[] n = Wgs84.normal(llh[0], llh[1]);
                inc[k] = (float) Math.toDegrees(Math.acos((los[0] * n[0] + los[1] * n[1] + los[2] * n[2]) / coa[1]));
                srt[k] = (float) (2.0 * r / C * 1e9);
                if (rad.isAvailable()) {
                    final double[] m = projection.metresOf(rc[0], rc[1]);
                    beta[k] = (float) rad.beta0(m[0], m[1]);
                    sigma[k] = (float) rad.sigma0(m[0], m[1]);
                    gamma[k] = (float) rad.gamma0(m[0], m[1]);
                }
            }
        }
        addGeoCoding(hMean);
        tpg("incident_angle", gw, gh, step, inc, Unit.DEGREES);
        tpg("slant_range_time", gw, gh, step, srt, Unit.NANOSECONDS);
        if (rad.isAvailable()) {
            tpg("beta0_scale", gw, gh, step, beta, null);
            tpg("sigma0_scale", gw, gh, step, sigma, null);
            tpg("gamma0_scale", gw, gh, step, gamma, null);
        }
        return hMean;
    }

    /**
     * Lat/lon grid on the mean-height surface, ~21 points per side. A grid following the terrain at metre pixels is
     * too irregular for TiePointGeoCoding's lat/lon -> pixel polynomials, and SNAP Desktop fits those on the UI thread,
     * one per ~10 grid points: an 81 x 78 grid stalled it for seconds with no gain in lat/lon accuracy (float32-limited
     * to ~0.35 m). TC and TF position pixels from the orbit and the DEM, not from this grid.
     */
    private void addGeoCoding(double hMean) {
        final int step = Math.max(anchorStep, (int) Math.ceil(Math.max(outW, outH) / 20.0));
        final int gw = (outW - 1) / step + 2, gh = (outH - 1) / step + 2;
        final float[] lat = new float[gw * gh], lon = new float[gw * gh];
        for (int j = 0; j < gh; j++) {
            final double[] st = orbit.state(tFirst + j * (double) step * dt);
            double[] guess = scpEcf;
            for (int i = 0; i < gw; i++) {
                final double[] p = ZeroDopplerGeometry.groundPoint(st, rFirst + i * (double) step * dR, hMean, guess);
                guess = p;
                final double[] llh = Wgs84.geodetic(p);
                lat[j * gw + i] = (float) llh[0];
                lon[j * gw + i] = (float) llh[1];
            }
        }
        targetProduct.setSceneGeoCoding(new TiePointGeoCoding(tpg("latitude", gw, gh, step, lat, Unit.DEGREES),
                tpg("longitude", gw, gh, step, lon, Unit.DEGREES)));
    }

    private TiePointGrid tpg(String name, int gw, int gh, int step, float[] data, String unit) {
        final TiePointGrid g = new TiePointGrid(name, gw, gh, 0.5, 0.5, step, step, data);
        if (unit != null) {
            g.setUnit(unit);
        }
        targetProduct.addTiePointGrid(g);
        return g;
    }

    private void updateMetadata(double avgHeight) throws Exception {
        final MetadataElement abs = AbstractMetadata.getAbstractedMetadata(targetProduct);
        final double tLast = tFirst + (outH - 1) * dt;
        AbstractMetadata.setAttribute(abs, AbstractMetadata.PRODUCT, targetProduct.getName());
        AbstractMetadata.setAttribute(abs, AbstractMetadata.PRODUCT_TYPE, "SLC");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        AbstractMetadata.setAttribute(abs, AbstractMetadata.algorithm, ALGORITHM);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_line_time, utc(tFirst));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_line_time, utc(tLast));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.line_time_interval, dt);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.pulse_repetition_frequency, 1.0 / dt);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.slant_range_to_first_pixel, rFirst);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_spacing, dR);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_spacing, azimuthSpacing);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_sampling_rate, C / (2.0 * dR) / 1e6);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.range_bandwidth, sicd.rowImpRespBW() * C / 2.0 / 1e6);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.azimuth_bandwidth, sicd.colImpRespBW() * vGround);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.num_samples_per_line, outW);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.num_output_lines, outH);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.srgr_flag, 0);
        // SICD ARP times are monostatic-equivalent (the SICD projection has no bistatic term), so geocoders
        // must not add the R/c bistatic azimuth delay
        AbstractMetadata.setAttribute(abs, AbstractMetadata.bistatic_correction_applied, 1);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.avg_scene_height, avgHeight);
        AbstractMetadata.setAttribute(abs, AbstractMetadata.DEM, demName);
        AbstractMetadata.setOrbitStateVectors(abs, SicdOrbit.stateVectors(sicd, tFirst, tLast));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.STATE_VECTOR_TIME,
                AbstractMetadata.getOrbitStateVectors(abs)[0].time);

        final TiePointGrid lat = targetProduct.getTiePointGrid("latitude");
        final TiePointGrid lon = targetProduct.getTiePointGrid("longitude");
        final TiePointGrid inc = targetProduct.getTiePointGrid("incident_angle");
        final double xl = outW - 0.5, yl = outH - 0.5;
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_near_lat, lat.getPixelDouble(0.5, 0.5));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_near_long, lon.getPixelDouble(0.5, 0.5));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_far_lat, lat.getPixelDouble(xl, 0.5));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.first_far_long, lon.getPixelDouble(xl, 0.5));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_near_lat, lat.getPixelDouble(0.5, yl));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_near_long, lon.getPixelDouble(0.5, yl));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_far_lat, lat.getPixelDouble(xl, yl));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.last_far_long, lon.getPixelDouble(xl, yl));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.incidence_near, inc.getPixelDouble(0.5, outH / 2.0));
        AbstractMetadata.setAttribute(abs, AbstractMetadata.incidence_far, inc.getPixelDouble(xl, outH / 2.0));
    }

    private ProductData.UTC utc(double tSec) {
        return new ProductData.UTC(sicd.collectStart().getMJD() + tSec / 86400.0);
    }

    @Override
    public void computeTileStack(Map<Band, Tile> targetTiles, Rectangle r, ProgressMonitor pm) throws OperatorException {
        final Tile ti = targetTiles.get(iTgt), tq = targetTiles.get(qTgt);
        final int w = r.width, h = r.height;
        final double[] sx = new double[w * h], sy = new double[w * h];
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        for (int yy = 0; yy < h; yy++) {
            final int y = r.y + yy;
            final int ja = y / anchorStep;
            final double fy = (y - ja * (double) anchorStep) / anchorStep;
            int block = -1;
            double[][] a0 = null, a1 = null;
            for (int xx = 0; xx < w; xx++) {
                final int x = r.x + xx;
                final int ia = x / anchorStep;
                final int b = ia / ANCHOR_BLOCK, li = ia - b * ANCHOR_BLOCK;
                if (b != block) {
                    block = b;
                    a0 = anchorBlock(ja, b);
                    a1 = anchorBlock(ja + 1, b);
                }
                final double fx = (x - ia * (double) anchorStep) / anchorStep;
                final int k = yy * w + xx;
                sx[k] = bilerp(a0[0], a1[0], li, fx, fy);
                sy[k] = bilerp(a0[1], a1[1], li, fx, fy);
                minX = Math.min(minX, sx[k]);
                maxX = Math.max(maxX, sx[k]);
                minY = Math.min(minY, sy[k]);
                maxY = Math.max(maxY, sy[k]);
            }
        }
        final int hw = sincHalfWidth;
        final int x0 = Math.max(0, (int) Math.floor(minX) - hw), x1 = Math.min(srcW - 1, (int) Math.ceil(maxX) + hw);
        final int y0 = Math.max(0, (int) Math.floor(minY) - hw), y1 = Math.min(srcH - 1, (int) Math.ceil(maxY) + hw);
        final ProductData di = ti.getDataBuffer(), dq = tq.getDataBuffer();
        if (x0 > x1 || y0 > y1) {
            for (int yy = 0; yy < h; yy++) {
                for (int xx = 0; xx < w; xx++) {
                    di.setElemFloatAt(ti.getDataBufferIndex(r.x + xx, r.y + yy), 0f);
                    dq.setElemFloatAt(tq.getDataBufferIndex(r.x + xx, r.y + yy), 0f);
                }
            }
            return;
        }
        final Rectangle sr = new Rectangle(x0, y0, x1 - x0 + 1, y1 - y0 + 1);
        final float[] si = getSourceTile(iSrc, sr).getSamplesFloat();
        final float[] sq = getSourceTile(qSrc, sr).getSamplesFloat();
        final float[] out = new float[2];
        final double[] scratch = new double[kernel.scratchLength()];
        for (int yy = 0; yy < h; yy++) {
            for (int xx = 0; xx < w; xx++) {
                final int k = yy * w + xx;
                if (!valid.contains(sx[k], sy[k])) {
                    out[0] = 0f;   // outside the valid data, a trimmed faded edge, or outside the image
                    out[1] = 0f;
                } else {
                    kernel.interpolate(si, sq, sr, sx[k], sy[k], srcW, srcH, out, scratch);
                }
                di.setElemFloatAt(ti.getDataBufferIndex(r.x + xx, r.y + yy), out[0]);
                dq.setElemFloatAt(tq.getDataBufferIndex(r.x + xx, r.y + yy), out[1]);
            }
        }
    }

    private static double bilerp(double[] row0, double[] row1, int i, double fx, double fy) {
        final double top = row0[i] + fx * (row0[i + 1] - row0[i]);
        final double bottom = row1[i] + fx * (row1[i + 1] - row1[i]);
        return top + fy * (bottom - top);
    }

    /** Largest |DeltaKCOA|·SS (cycles per sample) over the SCP and the image corners, rows and columns. */
    private double maxSkewCyclesPerSample() {
        final int[] scp = sicd.scpPixel();
        double max = 0;
        for (double row : new double[]{0, scp[0], sicd.numRows() - 1}) {
            for (double col : new double[]{0, scp[1], sicd.numCols() - 1}) {
                final double xr = (row - scp[0]) * sicd.rowSampleSpacing(), yc = (col - scp[1]) * sicd.colSampleSpacing();
                max = Math.max(max, Math.abs(SicdMetadata.evalPoly2d(sicd.rowDeltaKCOAPoly(), xr, yc)) * sicd.rowSampleSpacing());
                max = Math.max(max, Math.abs(SicdMetadata.evalPoly2d(sicd.colDeltaKCOAPoly(), xr, yc)) * sicd.colSampleSpacing());
            }
        }
        return max;
    }

    private static double dist(double[] a, double[] b) {
        return Math.sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]));
    }

    @Override
    public void dispose() {
        if (unconvergedHeights.get() > 0) {
            SystemUtils.LOG.warning("Inverse-PFA: terrain height search did not converge at " + unconvergedHeights.get() + " points");
        }
        if (dem != null) {
            dem.dispose();
            dem = null;
        }
        super.dispose();
    }

    public static class Spi extends OperatorSpi {
        public Spi() {
            super(InversePFAOp.class);
        }
    }
}
