package org.jlinda.core.geocode;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.Baseline;
import org.jlinda.core.Orbit;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.utils.DMatrixUtils;
import org.jlinda.core.utils.MathUtils;
import org.jlinda.core.utils.PolyUtils;
import org.jlinda.core.utils.complex.DComplexMatrix;

/**
 * DInSAR core class
 * <p/>
 * Differential insar with an unwrapped topo interferogram (hgt or real4 format) and a wrapped(!) defo interf.
 * <p/>
 * The topography is removed from the deformation interferogram by the formula (prime ' denotes defo pair):
 * <p/>
 * dr = lambda\4pi * [phi' - phi(Bperp'/Bperp)]
 * phi_diff = phi(Bperp'/Bperp) - phi'
 * <p/>
 * where Bperp is the perpendicular baseline for points on the ellipsoid (and not the true one)!
 * <p/>
 * Implementation details: First the baseline for a number of points for topo and defo interferograms computed,
 * and then the ratio between baselines is modeled by a 2D polynomial of degree 1. Then this polynomial is
 * evaluated to compute the new (defo only) phase according to the equation above.
 * It is assumed that the interferogram's are coregistered on each other and have the same dimensions.
 * <p/>
 * Input:
 * -input parameters
 * -orbits
 * -info on input files
 * <p/>
 * Output:
 * -complex float file with differential phase.
 * (set to (0,0) for not ok unwrapped parts)
 *
 * Known issues:
 *  - polyfit will trigger warnings on maxerror deviating more then expected, it's because of scaling of error is
 *    not being performed. See code example how to resolve for this.
 *
 *  - potential issues with threading safety, volatile on 'data' fields not being properly tested.
 *
 * Note: optimization was done in how the unwrapped_phase is subtracted from DEFO pair. I am working
 *       with tiles now, and not removing TOPO phase line by line as initally implemented. This resulted
 *       ~10x improvement. See unit tests for some rough benchmarks.
 *
 * Performance issues & TODO: input of TOPO (unwrapped phase coming from SNAPHU) has to be looped
 *    for a NaN values check. Perhaps it is more efficient to do this check while parsing the dat
 *    into NEST.
 */

public class DInSAR {

    final private SLCImage masterMeta;
    final private SLCImage slaveDefoMeta;
    final private SLCImage topoSlaveMeta;
    final private Orbit masterOrbit;
    final private Orbit slaveDefoOrbit;
    final private Orbit slaveTopoOrbit;

    private volatile Window dataWindow;
    private Window tileWindow;

    private DMatrixRMaj topoData;
    private DComplexMatrix defoData;

    private DMatrixRMaj rhs;

    public DInSAR(SLCImage masterMeta, Orbit masterOrbit,
                  SLCImage slaveDefoMeta, Orbit slaveDefoOrbit,
                  SLCImage topoSlaveMeta, Orbit slaveTopoOrbit) {

        this.masterMeta = masterMeta;
        this.masterOrbit = masterOrbit;

        this.slaveDefoMeta = slaveDefoMeta;
        this.slaveDefoOrbit = slaveDefoOrbit;

        this.topoSlaveMeta = topoSlaveMeta;
        this.slaveTopoOrbit = slaveTopoOrbit;

        dataWindow = masterMeta.getCurrentWindow();
    }

    public void setDataWindow(Window dataWindow) {
        this.dataWindow = dataWindow;
    }

    public void setTileWindow(Window tileWindow) {
        this.tileWindow = tileWindow;
    }

    public void setTopoData(DMatrixRMaj topoData) {
        this.topoData = topoData;
    }

    public void setDefoData(DComplexMatrix defoData) {
        this.defoData = defoData;
    }

    public DComplexMatrix getDefoData() {
        return defoData;
    }


    public void computeBperpRatios() throws Exception {

        // Normalization factors for polynomial
        double minL = dataWindow.linelo;
        double maxL = dataWindow.linehi;
        double minP = dataWindow.pixlo;
        double maxP = dataWindow.pixhi;

        // Model perpendicular baseline for master and defo
        // .....compute B on grid every 500 lines, 100 pixels
        // .....in window for topoData/defoData
        final int nPoints = 200;
        final int[][] positionArray = MathUtils.distributePoints(nPoints, masterMeta.getCurrentWindow());
        DMatrixRMaj position = new DMatrixRMaj(nPoints, 2);
        for (int i = 0; i < nPoints; i++) {
            position.set(i, 0, positionArray[i][0]);
            position.set(i, 1, positionArray[i][1]);
        }

        // model baselines
        Baseline topoBaseline = new Baseline();
        topoBaseline.model(masterMeta, topoSlaveMeta, masterOrbit, slaveTopoOrbit);

        Baseline defoBaseline = new Baseline();
        defoBaseline.model(masterMeta, slaveDefoMeta, masterOrbit, slaveDefoOrbit);

        DMatrixRMaj bPerpTopo = new DMatrixRMaj(nPoints, 1);
        DMatrixRMaj bPerpDefo = new DMatrixRMaj(nPoints, 1);

        for (int i = 0; i < nPoints; ++i) {
            bPerpTopo.set(i, topoBaseline.getBperp(position.get(i, 0), position.get(i, 1), 0));
            bPerpDefo.set(i, defoBaseline.getBperp(position.get(i, 0), position.get(i, 1), 0));
        }

        // Now model ratio bPerpDefo/bPerpTopo as linear ______
        //   ...r(l,p) = a00 + a10*l + a01*p ______
        //   ...give stats on max. error ______

        DMatrixRMaj baselineRatio = new DMatrixRMaj(nPoints, 1);
        for (int i = 0; i < nPoints; ++i) {
            baselineRatio.data[i] = bPerpDefo.data[i] / bPerpTopo.data[i];
        }

        rhs = DMatrixUtils.column(PolyUtils.polyFit2D(normalize(DMatrixUtils.getColumn(position, 0), minL, maxL),
                normalize(DMatrixUtils.getColumn(position, 1), minP, maxP), baselineRatio, 1));

        // TODO: polyfit will trigger a warning on e_hat larger than expected, for DInSAR e_hat has to be scaled!
/*
        ....for DInSAR baseline ratio estimation this error should be scaled
        ....eg using jblas notation

        double maxErrorRatio = e_hat.normmax() // max error
        int maxErrorRatioIdx = e_hat.abs().argmax() // index of maximum error
        double maxRelativeErrorRatio = 100.0 * maxErrorRatio / ratio.get(maxErrorRatioIdx)
        logger.INFO("maximum error for l,p : {}, {}", x.get(maxErrorRatioIdx), y.get(maxErrorRatioIdx));
        logger.INFO("Ratio = {}; estimate = {}; rel.error = ", ratio(maxErrorRatioIdx), y_hat(maxErrorRatioIdx), maxRelativeErrorRatio);


        if (maxRelativeErrorRatio < 5.0) {
            logger.INFO("max (relative) error: OK!");
        } else {
            logger.warning("max error quite large");
            logger.warning("Error in deformation vector larger than 5% due to mismodeling baseline!");
        }
*/

    }

    public void applyDInSAR(final Window tileWindow, final DComplexMatrix defoData, final DMatrixRMaj topoData) {

        // Normalization factors for polynomial
        double minL = dataWindow.linelo;
        double maxL = dataWindow.linehi;
        double minP = dataWindow.pixlo;
        double maxP = dataWindow.pixhi;

        DMatrixRMaj azimuthAxisNormalize = DMatrixUtils.linspace((int) tileWindow.linelo, (int) tileWindow.linehi, defoData.rows);
        normalize_inplace(azimuthAxisNormalize, minL, maxL);

        DMatrixRMaj rangeAxisNormalize = DMatrixUtils.linspace((int) tileWindow.pixlo, (int) tileWindow.pixhi, defoData.columns);
        normalize_inplace(rangeAxisNormalize, minP, maxP);

        DMatrixRMaj ratio = PolyUtils.polyval(azimuthAxisNormalize, rangeAxisNormalize, rhs, PolyUtils.degreeFromCoefficients(rhs.getNumElements()));

        // phase factor exp(-i * topo * ratio)
        final int n = defoData.length;
        final DComplexMatrix ratioBaselinesCplx = new DComplexMatrix(defoData.rows, defoData.columns);
        for (int i = 0; i < n; i++) {
            final double scaledTopo = topoData.data[i] * ratio.data[i];
            ratioBaselinesCplx.data[2 * i] = Math.cos(scaledTopo);
            ratioBaselinesCplx.data[2 * i + 1] = -Math.sin(scaledTopo);
        }

        // NaNs in the unwrapped data (real or imaginary part) become zero
        for (int k = 0; k < 2 * n; k++) {
            if (Double.isNaN(defoData.data[k])) {
                defoData.data[k] = 0.0d;
            }
        }
        defoData.muli(ratioBaselinesCplx);
    }

    public static double[] linspace(final int lower, final int upper, final int size) {
        double[] result = new double[size];
        for (int i = 0; i < size; i++) {
            double t = (double) i / (size - 1);
            result[i] = lower * (1 - t) + t * upper;
        }
        return result;
    }

    public static double[] linspace(final int lower, final int upper) {
        return linspace(lower, upper, 100);
    }

    private void normalize_inplace(DMatrixRMaj data, double min, double max) {
        final double shift = .5 * (min + max);
        final double scale = .25 * (max - min);
        final int n = data.getNumElements();
        for (int i = 0; i < n; i++) {
            data.data[i] = (data.data[i] - shift) / scale;
        }
    }

    private DMatrixRMaj normalize(DMatrixRMaj in, double min, double max) {
        DMatrixRMaj out = in.copy();
        normalize_inplace(out, min, max);
        return out;
    }

}
