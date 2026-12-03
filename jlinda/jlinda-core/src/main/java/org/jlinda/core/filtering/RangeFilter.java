package org.jlinda.core.filtering;

import org.apache.commons.math3.util.FastMath;
import org.esa.snap.core.util.SystemUtils;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.jlinda.core.Constants;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.utils.*;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.logging.Logger;

import static org.jlinda.core.utils.LinearAlgebraUtils.*;

public class RangeFilter extends ProductDataFilter {

    static Logger logger = SystemUtils.LOG;

    // data
    private DMatrixRMaj power;
    private int fftLength;

    // input tile
    private long nRows;
    private long nCols;

    private double RSR; // in MHz
    private double RBW; // in MHz

    // input for filtering
    private int nlMean = 15;
    private double SNRthreshold = 5;
    private double alphaHamming = 0.75;
    private int ovsFactor = 1;

    private boolean doHamming = false;
    private boolean doOversampleFlag = false;
    private boolean doWeightCorrelFlag = false;

// input for TILE coordinates
    // private Window absTile = new Window();

    //// CONSTRUCTORS /////
    public RangeFilter() {
    }

    public RangeFilter(SLCImage master, SLCImage slave, DComplexMatrix data, DComplexMatrix data1) throws Exception {
        this.setMetadata(master);
        this.setMetadata1(slave);
        this.setData(data);
        this.setData1(data1);
        defineParameters();
    }

    //// GETTERS AND SETTERS ////
    public void setAlphaHamming(double alphaHamming) {
        this.alphaHamming = alphaHamming;
    }

    public void setOvsFactor(int ovsFactor) {
        this.ovsFactor = ovsFactor;
    }

    public void setDoWeightCorrelFlag(boolean doWeightCorrelFlag) {
        this.doWeightCorrelFlag = doWeightCorrelFlag;
    }

    public void setFftLength(int fftLength) {
        this.fftLength = fftLength;
    }

    public void setNlMean(int nlMean) {
        this.nlMean = nlMean;
    }

    public void setSNRthreshold(double SNRthreshold) {
        this.SNRthreshold = SNRthreshold;
    }


    public void defineParameters() throws Exception {

        // declare filter matrix
        nRows = data.rows;
        nCols = data.columns;
//        filter = new DMatrixRMaj((int) nRows, (int) nCols); // filter
        filter = DMatrixUtils.ones((int) nRows, (int) nCols); // filter

        // define filtering params
        RSR = 0.5 * metadata.getRsr2x();
        RBW = metadata.getRangeBandwidth();

        doOversampleFlag = (ovsFactor != 1);
        doHamming = (alphaHamming < 0.9999);

        computePowerMatrix(); // returns power
        fftLength = power.numCols;

        sanityChecks();
    }

    @Override
    public void defineFilter() throws Exception {

        /// local variables ///
        /// define parameters ///
        int notFiltered = 0;
        final long outputLines = nRows - nlMean + 1;
        final long firstLine = ((nlMean - 1) / 2);        // indices in matrix system
        final long lastLine = firstLine + outputLines - 1;
        final boolean doHamming = (alphaHamming < 0.9999);

        /// shift parameters ////
        final double deltaF = RSR / nCols;

        DMatrixRMaj freqAxis = defineFrequencyAxis(nCols, RSR);
        DMatrixRMaj inverseHamming = null;
        if (doHamming) {
            inverseHamming = WeightWindows.inverseHamming(freqAxis, RBW, RSR, alphaHamming);
        }

        //// Use weighted correlation due to bias in normal definition
        // Note: Actually better de-weight with autoconvoluted hamming.
        if (doWeightCorrelFlag) {
            doWeightCorrel(RSR, RBW, fftLength, power);
        }

        DMatrixRMaj nlMeanPower = computeNlMeanPower(nlMean, fftLength, power);

        long shift; // returned by max
        double meanSNR = 0.;
        double meanShift = 0.;

        // shift (and its sign) of the last line whose peak SNR passed the threshold; a low-SNR line reuses it.
        // Before the first good line there is no estimate, so no spectral shift is applied (shift 0).
        long lastShift = 0;
        boolean lastNegShift = false;

        // Start actual filtering
        for (long outLine = firstLine; outLine <= lastLine; ++outLine) {

            double totalPower = ElementMath.sum(nlMeanPower);
            double maxValue = ElementMath.max(nlMeanPower);
            final int[] peak = DMatrixUtils.argmaxColumnMajor(nlMeanPower); // row vector: column = index
            shift = (peak == null) ? -1 : peak[1];
            double SNR = fftLength * (maxValue / (totalPower - maxValue));
            meanSNR += SNR;

            //// Check for negative shift
            boolean negShift = false;
            if (shift > (fftLength / 2)) {
                shift = fftLength - shift;
                negShift = true;
            }

            // ______ Do actual filtering ______
            if (SNR < SNRthreshold) {
                notFiltered++; // update notFiltered counter
                shift = lastShift;
                negShift = lastNegShift;
                //logger.warning("using last shift for filter");
            } else {
                lastShift = shift;
                lastNegShift = negShift;
            }

            meanShift += shift;
            DMatrixRMaj filterVector = defineFilterVector(deltaF, freqAxis, inverseHamming, shift);

            //// Use freq. as returned by fft ////
            SpectralUtils.ifftshift_inplace(filterVector);

            if (!negShift) {
                DMatrixUtils.putRow(filter, (int) outLine, filterVector);
            } else {
                fliplr_inplace(filterVector);
                DMatrixUtils.putRow(filter, (int) outLine, filterVector);
            }

            /// Update 'walking' mean
            if (outLine != lastLine) {
                final int row1 = (int) (outLine - firstLine) * power.numCols;
                final int rowN = (int) (outLine - firstLine + nlMean) * power.numCols;
                for (int k = 0; k < power.numCols; k++) {
                    nlMeanPower.data[k] += power.data[rowN + k] - power.data[row1 + k];
                }
            }

        } // loop over outLines

    }

    private DMatrixRMaj defineFilterVector(double deltaF, DMatrixRMaj freqAxis, DMatrixRMaj inverseHamming, long shift) {

        DMatrixRMaj filterVector;
        if (doHamming) {
            // newhamming is scaled and centered around new mean : filter is fftshifted
            filterVector = WeightWindows.hamming(CommonOps_DDRM.subtract(freqAxis, 0.5 * shift * deltaF, (DMatrixRMaj) null),
                    RBW - (shift * deltaF), RSR, alphaHamming);
            CommonOps_DDRM.elementMult(filterVector, inverseHamming);
        } else {
            // no weighting of spectra
            final DMatrixRMaj shifted = CommonOps_DDRM.subtract(freqAxis, .5 * shift * deltaF, (DMatrixRMaj) null);
            CommonOps_DDRM.divide(shifted, (RBW - shift * deltaF));
            filterVector = WeightWindows.rect(shifted);
        }
        return filterVector;
    }

    @Override
    public void applyFilter() {

        /// Average power to reduce noise : fft.ing in-place over data rows ///
        //logger.info("Took FFT over rows of master, slave.");
        SpectralUtils.fft_inplace(data, 2);
        SpectralUtils.fft_inplace(data1, 2);

        data.muli(this.filter);
        LinearAlgebraUtils.fliplr_inplace(filter);
        data1.muli(this.filter);

        // IFFT of spectrally filtered data, and return these
        SpectralUtils.invfft_inplace(data, 2);
        SpectralUtils.invfft_inplace(data1, 2);

    }

    public void applyFilterMaster() {
        /// Average power to reduce noise : fft.ing in-place over data rows ///
        //logger.info("Took FFT over rows of master, slave.");
        SpectralUtils.fft_inplace(data, 2);
        data.muli(this.filter);
        // IFFT of spectrally filtered data, and return these
        SpectralUtils.invfft_inplace(data, 2);
    }

    public void applyFilterSlave() {

        //logger.info("Took FFT over rows of master, slave.");
        SpectralUtils.fft_inplace(data1, 2);
        LinearAlgebraUtils.fliplr_inplace(filter);
        data1.muli(this.filter);
        // IFFT of spectrally filtered data, and return these
        SpectralUtils.invfft_inplace(data1, 2);
    }


    //// HELPER PRIVATE METHODS ////

    private void sanityChecks() {
        /// sanity check on input paramaters ///
        if (!MathUtils.isOdd(nlMean)) {
            logger.severe("nlMean has to be odd.");
            throw new IllegalArgumentException("nlMean has to be odd.");
        }
        if (!MathUtils.isPower2(nCols)) {
            logger.severe("numPixels (FFT) has to be power of 2.");
            throw new IllegalArgumentException("numPixels (FFT) has to be power of 2.");
        }
        if (!MathUtils.isPower2(ovsFactor)) {
            logger.severe("oversample factor (FFT) has to be power of 2.");
            throw new IllegalArgumentException("oversample factor (FFT) has to be power of 2.");
        }
        if (data1.rows != nRows) {
            logger.severe("secondary not same size as reference.");
            throw new IllegalArgumentException("secondary not same size as reference.");
        }
        if (data1.columns != nCols) {
            logger.severe("secondary not same size as reference.");
            throw new IllegalArgumentException("secondary not same size as reference.");
        }
//        if (outputLines < 1) {
//            logger.warning("no outputLines, continuing....");
//        }
    }

    /* COMPUTE CPLX IFG ON THE FLY -> power */
    private void computePowerMatrix() throws Exception {
        DComplexMatrix ifg;
        if (doOversampleFlag) {
            ifg = SarUtils.computeIfg(data, data1, 1, ovsFactor);
        } else {
            ifg = SarUtils.computeIfg(data, data1);
        }
        SpectralUtils.fft_inplace(ifg, 2);  // ifg = fft over rows
        power = SarUtils.intensity(ifg);    // power   = ifg.*conj(ifg);
    }

    //// HELPER PRIVATE STATIC ////
    private static DMatrixRMaj computeNlMeanPower(final long nlMean, final long fftLength, DMatrixRMaj power) {
//        DMatrixRMaj nlmeanpower = sum(power(0,nlMean-1, 0,fftlength-1),1);
//        final IntervalRange rangeRows = new IntervalRange(0, (int) (nlMean));
//        final IntervalRange rangeColumns = new IntervalRange(0, (int) (fftLength));
        final Window window = new Window(0, nlMean-1, 0, fftLength-1);
        DMatrixRMaj temp = new DMatrixRMaj((int)nlMean, (int)fftLength);
        setdata(temp, window, power, window);
        return CommonOps_DDRM.sumCols(temp, null);
    }

    // EXPERIMENTAL function: not recommended with oversampling, tho results are ok?!
    private static void doWeightCorrel(final double RSR, final double RBW,  final long fftLength, DMatrixRMaj data) {

        int j;
        int i;

        final long numLines = data.numRows;
        final long numPixels = data.numCols;

        // weigth = numpoints in spectral convolution for fft squared for power...
        int indexNoPeak = (int) ((1. - (RBW / RSR)) * numPixels);
        for (j = 0; j < fftLength; ++j) {

            long nPnts = Math.abs(numPixels - j);
            double weight = (nPnts < indexNoPeak) ? FastMath.pow(numPixels, 2) : FastMath.pow(nPnts, 2); // ==zero

            for (i = 0; i < numLines; ++i) {
                data.set(i, j, data.get(i, j) / weight);
            }
        }
    }

    private static DMatrixRMaj defineFrequencyAxis(final long numPixs, final double RSR) {
        final double deltaF = RSR / numPixs;
        final double freq = -RSR / 2.;
        DMatrixRMaj freqAxis = new DMatrixRMaj(1, (int) numPixs);
        for (int i = 0; i < numPixs; ++i) {
            freqAxis.set(0, i, freq + (i * deltaF));
        }
        return freqAxis;
    }
}
