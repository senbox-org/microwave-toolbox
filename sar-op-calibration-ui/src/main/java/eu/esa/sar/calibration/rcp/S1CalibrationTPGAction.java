/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.calibration.rcp;

import eu.esa.sar.calibration.gpf.Sentinel1RemoveThermalNoiseOp;
import eu.esa.sar.calibration.gpf.calibrators.Sentinel1Calibrator;
import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.InputProductValidator;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.actions.AbstractSnapAction;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionRegistration;
import org.openide.util.*;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.awt.Point;
import java.util.ArrayList;
import java.util.List;

/**
 * S1CalibrationTPGAction action.
 */
@ActionID(category = "Raster", id = "S1CalibrationTPGAction")
@ActionRegistration(displayName = "#CTL_S1CalibrationTPGActionName")
@ActionReference(path = "Menu/Radar/Radiometric", position = 800)
@NbBundle.Messages({
        "CTL_S1CalibrationTPGActionName=Create Calibration LUT TPG",
        "CTL_S1CalibrationTPGActionDescription=Creates a tie point grid from calibration and noise vectors"
})
public class S1CalibrationTPGAction extends AbstractSnapAction implements ContextAwareAction, LookupListener {

    private final Lookup lkp;

    private final static String CALIBRATION_VECTOR_TPG = "CalibrationVector";
    private final static String NOISE_VECTOR_TPG = "NoiseVector";

    public S1CalibrationTPGAction() {
        this(Utilities.actionsGlobalContext());
    }

    public S1CalibrationTPGAction(Lookup lkp) {
        this.lkp = lkp;
        Lookup.Result<Product> lkpContext = lkp.lookupResult(Product.class);
        lkpContext.addLookupListener(WeakListeners.create(LookupListener.class, this, lkpContext));
        setEnableState();

        putValue(NAME, Bundle.CTL_S1CalibrationTPGActionName());
        putValue(SHORT_DESCRIPTION, Bundle.CTL_S1CalibrationTPGActionDescription());
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new S1CalibrationTPGAction(actionContext);
    }

    @Override
    public void resultChanged(LookupEvent ev) {
        setEnableState();
    }

    public void setEnableState() {
        final Product product = lkp.lookup(Product.class);
        boolean enable = false;
        if (product != null && AbstractMetadata.hasAbstractedMetadata(product)) {
            final InputProductValidator validator = new InputProductValidator(product);
            enable = validator.isSentinel1Product();
        }
        setEnabled(enable);
    }

    @Override
    public void actionPerformed(ActionEvent event) {
        final Product product = lkp.lookup(Product.class);
        if (product != null) {
            final S1CalibrationTPGDialog dlg = new S1CalibrationTPGDialog();
            dlg.show();

            if (dlg.IsOK()) {
                try {
                    Sentinel1Utils su = new Sentinel1Utils(product);
                    int numSubswaths = su.getNumOfSubSwath();

                    List<String> selectedPolList = new ArrayList<>();
                    for (String pol : OperatorUtils.getPolarisations(product)) {
                        if (pol != null) {
                            selectedPolList.add(pol.toUpperCase());
                        }
                    }

                    boolean doSigma0 = dlg.doSigma0();
                    boolean doGamma = dlg.doGamma();
                    boolean doBeta0 = dlg.doBeta0();
                    boolean doDN = dlg.doDN();
                    boolean doNoise = dlg.doNoise();

                    if (doSigma0 || doGamma || doBeta0 || doDN) {
                        Sentinel1Calibrator.CalibrationInfo[] calInfo =
                                Sentinel1Calibrator.getCalibrationVectors(product, selectedPolList,
                                        doSigma0, doBeta0, doGamma, doDN);

                        addCalibrationTiePointGrids(product, calInfo, numSubswaths,
                                doSigma0, doGamma, doBeta0, doDN);
                    }

                    if (doNoise) {
                        MetadataElement origMetadataRoot = AbstractMetadata.getOriginalProductMetadata(product);

                        Sentinel1RemoveThermalNoiseOp.ThermalNoiseInfo[] noiseList =
                                Sentinel1RemoveThermalNoiseOp.getThermalNoiseVectors(
                                        origMetadataRoot, selectedPolList, numSubswaths);

                        addNoiseTiePointGrids(product, noiseList, numSubswaths);
                    }

                } catch (Exception e) {
                    SnapApp.getDefault().handleError("Unable to add TPG", e);
                }
            }
        }
    }

    private interface Values<V> {
        float[] of(V vector);
    }

    private void addCalibrationTiePointGrids(final Product product, final Sentinel1Calibrator.CalibrationInfo[] calInfoList,
                                             final int numSubswaths,
                                             boolean doSigma0, boolean doGamma, boolean doBeta0, boolean doDN) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        for (Sentinel1Calibrator.CalibrationInfo calInfo : calInfoList) {
            final Band referenceBand = findBand(product, numSubswaths, calInfo.subSwath, calInfo.polarization);
            if (referenceBand == null) {
                continue; // that swath or polarisation is not in the product (a subset)
            }
            final String suffix = '_' + calInfo.subSwath + '_' + calInfo.polarization;
            final Point offset = Sentinel1Utils.getSubsetOffset(absRoot, calInfo.subSwath, calInfo.polarization);
            final Sentinel1Utils.CalibrationVector[] vectors = calInfo.calibrationVectorList;
            final int[] lines = new int[vectors.length];
            final int[][] pixels = new int[vectors.length][];
            for (int k = 0; k < vectors.length; k++) {
                lines[k] = vectors[k].line;
                pixels[k] = vectors[k].pixels;
            }
            if (doSigma0) {
                addGrid(product, referenceBand, CALIBRATION_VECTOR_TPG + "_Sigma0LUT" + suffix, offset, lines, pixels,
                        values(vectors, v -> v.sigmaNought), "sigma0 calibration amplitude gain");
            }
            if (doGamma) {
                addGrid(product, referenceBand, CALIBRATION_VECTOR_TPG + "_GammaLUT" + suffix, offset, lines, pixels,
                        values(vectors, v -> v.gamma), "gamma0 calibration amplitude gain");
            }
            if (doBeta0) {
                addGrid(product, referenceBand, CALIBRATION_VECTOR_TPG + "_Beta0LUT" + suffix, offset, lines, pixels,
                        values(vectors, v -> v.betaNought), "beta0 calibration amplitude gain");
            }
            if (doDN) {
                addGrid(product, referenceBand, CALIBRATION_VECTOR_TPG + "_DNLUT" + suffix, offset, lines, pixels,
                        values(vectors, v -> v.dn), "DN calibration amplitude gain");
            }
        }
    }

    private static <V> float[][] values(final V[] vectors, final Values<V> values) {
        final float[][] result = new float[vectors.length][];
        for (int k = 0; k < vectors.length; k++) {
            result[k] = values.of(vectors[k]);
        }
        return result;
    }

    /** Grid nodes across the band: as many as the longest vector has samples, at most one per pixel. */
    private static final int MAX_GRID_ROWS = 2000;

    private void addGrid(final Product product, final Band referenceBand, final String name, final Point offset,
                         final int[] lines, final int[][] pixels, final float[][] values, final String description) {
        if (product.getTiePointGrid(name) != null) {
            return;
        }
        final int width = referenceBand.getRasterWidth(), height = referenceBand.getRasterHeight();
        int columns = 2;
        for (int[] p : pixels) {
            columns = Math.max(columns, p.length);
        }
        columns = Math.min(columns, Math.max(2, width));
        final int rows = Math.min(Math.max(2, lines.length), Math.min(MAX_GRID_ROWS, Math.max(2, height)));
        final float[] data = regularGrid(lines, pixels, values, offset.x, offset.y, width, height, columns, rows);
        final TiePointGrid tpg = new TiePointGrid(name, columns, rows, 0.5, 0.5,
                (double) (width - 1) / (columns - 1), (double) (height - 1) / (rows - 1), data);
        tpg.setDescription(description);
        product.addTiePointGrid(tpg);
    }

    /**
     * The vectors resampled to a regular grid of the band: node (c, r) at pixel (c (w-1)/(columns-1), r (h-1)/(rows-1)),
     * the vectors' pixels and lines counted on the original raster, so a subset's offset is added. Values are
     * interpolated linearly along each vector, then between the vectors above and below the line, and held beyond
     * the ends. The vectors were copied one after the other into the grid as if at regular positions; with the
     * noise vectors one column wider than their values, every row was shifted.
     */
    static float[] regularGrid(final int[] lines, final int[][] pixels, final float[][] values,
                               final int offsetX, final int offsetY, final int width, final int height,
                               final int columns, final int rows) {
        final float[] data = new float[columns * rows];
        final double[] lower = new double[columns], upper = new double[columns];
        for (int r = 0; r < rows; r++) {
            final double line = offsetY + (rows == 1 ? 0 : (double) r * (height - 1) / (rows - 1));
            int k = 0;
            while (k + 1 < lines.length && lines[k + 1] <= line) {
                k++;
            }
            final int k1 = Math.min(k + 1, lines.length - 1);
            final double mu = k1 == k || lines[k1] == lines[k] ? 0
                    : Math.max(0, Math.min(1, (line - lines[k]) / (double) (lines[k1] - lines[k])));
            for (int c = 0; c < columns; c++) {
                final double pixel = offsetX + (columns == 1 ? 0 : (double) c * (width - 1) / (columns - 1));
                lower[c] = along(pixels[k], values[k], pixel);
                upper[c] = along(pixels[k1], values[k1], pixel);
                data[r * columns + c] = (float) ((1 - mu) * lower[c] + mu * upper[c]);
            }
        }
        return data;
    }

    private static double along(final int[] pixels, final float[] values, final double pixel) {
        final int n = Math.min(pixels.length, values.length);
        if (n == 0) {
            return 0;
        }
        if (pixel <= pixels[0]) {
            return values[0];
        }
        if (pixel >= pixels[n - 1]) {
            return values[n - 1];
        }
        int i = 0;
        while (i + 2 < n && pixels[i + 1] <= pixel) {
            i++;
        }
        final int dx = pixels[i + 1] - pixels[i];
        return dx <= 0 ? values[i] : values[i] + (values[i + 1] - values[i]) * (pixel - pixels[i]) / dx;
    }

    private void addNoiseTiePointGrids(final Product product,
                                       final Sentinel1RemoveThermalNoiseOp.ThermalNoiseInfo[] noiseList,
                                       final int numSubswaths) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        for (Sentinel1RemoveThermalNoiseOp.ThermalNoiseInfo noiseInfo : noiseList) {
            final Band referenceBand = findBand(product, numSubswaths, noiseInfo.subSwath, noiseInfo.polarization);
            if (referenceBand == null) {
                continue; // that swath or polarisation is not in the product (a subset)
            }
            final Point offset = Sentinel1Utils.getSubsetOffset(absRoot, noiseInfo.subSwath, noiseInfo.polarization);
            final Sentinel1Utils.NoiseVector[] vectors = noiseInfo.noiseVectorList;
            final int[] lines = new int[vectors.length];
            final int[][] pixels = new int[vectors.length][];
            for (int k = 0; k < vectors.length; k++) {
                lines[k] = vectors[k].line;
                pixels[k] = vectors[k].pixels;
            }
            // the range vectors only: from IPF 2.9 the noise is their product with the azimuth vectors
            addGrid(product, referenceBand, NOISE_VECTOR_TPG + '_' + noiseInfo.subSwath + '_' + noiseInfo.polarization,
                    offset, lines, pixels, values(vectors, v -> v.noiseLUT), "thermal noise range vectors (power)");
        }
    }

    private static Band findBand(final Product product, final int numSubswaths,
                                 final String subSwath, final String polarization) {
        // band 0 was the fallback: the grids of a swath or polarisation not in the product were put on another's
        for (Band band : product.getBands()) {
            String name = band.getName().toUpperCase();
            if (name.contains(polarization)) {
                if (numSubswaths == 1) {
                    return band;
                } else if (name.contains(subSwath)) {
                    return band;
                }
            }
        }
        return null;
    }
}
