package org.jlinda.core.utils;

import org.apache.commons.math3.util.FastMath;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.esa.snap.core.util.SystemUtils;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplex;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.logging.Logger;

public class SarUtils {

    static Logger logger = SystemUtils.LOG;

    /**
     * HARMONIC INTERPOLATION
     * B=oversample(A, factorrow, factorcol);
     * 2 factors possible, extrapolation at end.
     * no vectors possible.
     */
    public static DComplexMatrix oversample(DComplexMatrix inputMatrix, final int factorRow, final int factorCol) throws IllegalArgumentException {

        final int l = inputMatrix.rows;
        final int p = inputMatrix.columns;
        final int halfL = l / 2;
        final int halfP = p / 2;
        final int L2 = factorRow * l;  // numRows of output matrix
        final int P2 = factorCol * p;  // columns of output matrix

        if (inputMatrix.isVector()) {
            logger.severe("oversample: only 2d matrices.");
            throw new IllegalArgumentException("oversample: only 2d matrices");
        }
        if (!MathUtils.isPower2(l) && factorRow != 1) {
            logger.severe("oversample: numlines != 2^n");
            throw new IllegalArgumentException("oversample: numlines != 2^n");
        }
        if (!MathUtils.isPower2(p) && factorCol != 1) {
            logger.severe("oversample: numcols != 2^n");
            throw new IllegalArgumentException("oversample: numcols != 2^n");
        }

        if (factorRow == 1 && factorCol == 1) {
            logger.info("oversample: both azimuth and range oversampling factors equal to 1!");
            logger.info("oversample: returning inputMatrix!");
            return inputMatrix;
        }

        final DComplex half = new DComplex(0.5);
        DComplexMatrix returnMatrix = new DComplexMatrix(L2, P2);

        final Window winA1;
        final Window winA2;
        final Window winR2;

        DComplexMatrix tempMatrix;
        if (factorRow == 1) {

            // 1d fourier transform per row
            tempMatrix = SpectralUtils.fft(inputMatrix, 2);

            // TODO: check this
            // divide by 2 because even fftlength
            tempMatrix.putColumn(halfP, tempMatrix.getColumn(halfP).muli(half));

            // zero padding windows
            winA1 = new Window(0, l - 1, 0, halfP);
            winA2 = new Window(0, l - 1, halfP, p - 1);
            winR2 = new Window(0, l - 1, P2 - halfP, P2 - 1);

            // prepare data
            LinearAlgebraUtils.setdata(returnMatrix, winA1, tempMatrix, winA1);
            LinearAlgebraUtils.setdata(returnMatrix, winR2, tempMatrix, winA2);

            // inverse fft per row
            SpectralUtils.invfft_inplace(returnMatrix, 2);

        } else if (factorCol == 1) {

            // 1d fourier transform per column
            tempMatrix = SpectralUtils.fft(inputMatrix, 1);

            // divide by 2 'cause even fftlength
            tempMatrix.putRow(halfL, tempMatrix.getRow(halfL).mul(half));
//            for (i=0; i<p; ++i){
//                A(halfl,i) *= half;
//            }

            // zero padding windows
            winA1 = new Window(0, halfL, 0, p - 1);
            winR2 = new Window(L2 - halfL, L2 - 1, 0, p - 1);
            winA2 = new Window(halfL, l - 1, 0, p - 1);

            // prepare data
            LinearAlgebraUtils.setdata(returnMatrix, winA1, tempMatrix, winA1);
            LinearAlgebraUtils.setdata(returnMatrix, winR2, tempMatrix, winA2);

            // inverse fft per row
            SpectralUtils.invfft_inplace(returnMatrix, 1);

        } else {

            // define extra windows for 2d oversampling
            Window winA3;
            Window winA4;
            Window winR3;
            Window winR4;

            // A=fft2d(A)
            tempMatrix = SpectralUtils.fft2D(inputMatrix);

            // divide by 2 'cause even fftlength
            tempMatrix.putColumn(halfP, tempMatrix.getColumn(halfP).muli(half));
            tempMatrix.putRow(halfL, tempMatrix.getRow(halfL).muli(half));
//            for (i=0; i<l; ++i) {
//                A(i,halfp) *= half;
//            }
//            for (i=0; i<p; ++i) {
//                A(halfl,i) *= half;
//            }

            // zero padding windows
            winA1 = new Window(0, halfL, 0, halfP);   // zero padding windows
            winA2 = new Window(0, halfL, halfP, p - 1);
            winA3 = new Window(halfL, l - 1, 0, halfP);
            winA4 = new Window(halfL, l - 1, halfP, p - 1);
            winR2 = new Window(0, halfL, P2 - halfP, P2 - 1);
            winR3 = new Window(L2 - halfL, L2 - 1, 0, halfP);
            winR4 = new Window(L2 - halfL, L2 - 1, P2 - halfP, P2 - 1);

            // prepare data
            LinearAlgebraUtils.setdata(returnMatrix, winA1, tempMatrix, winA1);
            LinearAlgebraUtils.setdata(returnMatrix, winR2, tempMatrix, winA2);
            LinearAlgebraUtils.setdata(returnMatrix, winR3, tempMatrix, winA3);
            LinearAlgebraUtils.setdata(returnMatrix, winR4, tempMatrix, winA4);

            // inverse back in 2d
            SpectralUtils.invfft2D_inplace(returnMatrix);
        }

        // scale
        returnMatrix.muli((double) (factorRow * factorCol));
        return returnMatrix;

    }

    /**
     * Finds the maximum of {@code oversample(new DComplexMatrix(chip), factorRow, factorCol).real()}
     * without building the oversampled matrix.
     * <p>
     * oversample is separable, so its real output is {@code Kr * chip * Kc'}, with one row of the kernel per
     * output line (pixel). The maximum is searched on the same output grid, but only within
     * {@link #PEAK_SEARCH_RADIUS} input samples of the chip's largest sample, which holds the peak of a
     * correlation surface. For a 32x32 chip oversampled 128x this needs about 1 MB instead of 0.8 GB.
     *
     * @return {row, column, value} with row and column as indices of the oversampled grid, or null when the
     * chip holds a non-finite value (oversample then yields no maximum either)
     */
    public static double[] oversampledPeak(final DMatrixRMaj chip, final int factorRow, final int factorCol) {
        final int l = chip.numRows;
        final int p = chip.numCols;
        if (DMatrixUtils.isVector(chip)) {
            throw new IllegalArgumentException("oversampledPeak: only 2d matrices");
        }
        if (factorRow < 1 || factorCol < 1) {
            throw new IllegalArgumentException("oversampledPeak: factors must be >= 1");
        }
        if (!MathUtils.isPower2(l) && factorRow != 1) {
            throw new IllegalArgumentException("oversampledPeak: numlines != 2^n");
        }
        if (!MathUtils.isPower2(p) && factorCol != 1) {
            throw new IllegalArgumentException("oversampledPeak: numcols != 2^n");
        }
        final int n = chip.getNumElements();
        for (int i = 0; i < n; i++) {
            if (!Double.isFinite(chip.data[i])) {
                return null;
            }
        }

        final int[] centre = DMatrixUtils.argmaxColumnMajor(chip);
        final int[] rows = searchRange(centre[0], l, factorRow);
        final int[] cols = searchRange(centre[1], p, factorCol);

        final DMatrixRMaj kr = interpolationKernel(rows[0], rows[1], l, factorRow);
        final DMatrixRMaj kc = interpolationKernel(cols[0], cols[1], p, factorCol);
        final DMatrixRMaj krChip = new DMatrixRMaj(kr.numRows, p);
        CommonOps_DDRM.mult(kr, chip, krChip);
        final DMatrixRMaj window = new DMatrixRMaj(kr.numRows, kc.numRows);
        CommonOps_DDRM.multTransB(krChip, kc, window);

        // first maximum in column-major order, as the jblas argmax picked on the full grid
        final int[] best = DMatrixUtils.argmaxColumnMajor(window);
        if (best == null) {
            return null;
        }
        return new double[]{rows[0] + best[0], cols[0] + best[1], window.get(best[0], best[1])};
    }

    /** Input samples on each side of the chip maximum that {@link #oversampledPeak} searches. */
    static final double PEAK_SEARCH_RADIUS = 1.5;

    private static int[] searchRange(final int centreSample, final int n, final int factor) {
        final int halfWidth = (int) Math.ceil(PEAK_SEARCH_RADIUS * factor);
        final int lo = Math.max(0, centreSample * factor - halfWidth);
        final int hi = Math.min(n * factor - 1, centreSample * factor + halfWidth);
        return new int[]{lo, hi};
    }

    /**
     * Rows lo..hi of the matrix that maps n real samples to the n*factor outputs of 1D oversample: zero-padding
     * of the spectrum, the Nyquist bin split over both halves, and the factor rescaling. Output i lies at
     * t = i/factor - k samples from input k, and gets weight (1/n) * (sum_{|q|<n/2} cos(2 pi q t/n) + cos(pi t)).
     */
    private static DMatrixRMaj interpolationKernel(final int lo, final int hi, final int n, final int factor) {
        final DMatrixRMaj kernel = new DMatrixRMaj(hi - lo + 1, n);
        final int half = n / 2;
        for (int i = lo; i <= hi; i++) {
            for (int k = 0; k < n; k++) {
                double w;
                if (factor == 1) {
                    w = (i == k) ? 1.0 : 0.0;
                } else {
                    final double t = (double) i / factor - k;
                    w = 1.0 + FastMath.cos(Math.PI * t);
                    for (int q = 1; q < half; q++) {
                        w += 2.0 * FastMath.cos(2.0 * Math.PI * q * t / n);
                    }
                    w /= n;
                }
                kernel.set(i - lo, k, w);
            }
        }
        return kernel;
    }

    public static DMatrixRMaj intensity(final DComplexMatrix inputMatrix) {
        final DMatrixRMaj out = new DMatrixRMaj(inputMatrix.rows, inputMatrix.columns);
        final double[] d = inputMatrix.data;
        final double[] o = out.data;
        for (int i = 0; i < inputMatrix.length; i++) {
            o[i] = Math.pow(d[2 * i], 2) + Math.pow(d[2 * i + 1], 2);
        }
        return out;
    }

    public static DMatrixRMaj magnitude(final DComplexMatrix inputMatrix) {
        return ElementMath.sqrti(intensity(inputMatrix));
    }

    public static DMatrixRMaj angle(final DComplexMatrix cplxData) {
        DMatrixRMaj phaseData = new DMatrixRMaj(cplxData.rows, cplxData.columns);
        final double[] d = cplxData.data;
        for (int i = 0; i < cplxData.length; i++) {
            phaseData.data[i] = FastMath.atan2(d[2 * i + 1], d[2 * i]);
        }
        return phaseData;
    }

    public static DMatrixRMaj coherence2(final DComplexMatrix input, final DComplexMatrix norms, final int winL, final int winP) {

        // allocate output :: account for window overlap
        final int extent_RG = input.columns;
        final int extent_AZ = input.rows - winL + 1;
        final DMatrixRMaj result = new DMatrixRMaj(input.rows - winL + 1, input.columns - winP + 1);

        // temp variables
        int i, j, k, l;
        DComplex sum;
        DComplex power;
        final int leadingZeros = (winP - 1) / 2;  // number of pixels=0 floor...
        final int trailingZeros = (winP) / 2;     // floor...

        for (j = leadingZeros; j < extent_RG - trailingZeros; j++) {

            sum = new DComplex(0);
            power = new DComplex(0);

            //// Compute sum over first data block ////
            int minL = j - leadingZeros;
            int maxL = minL + winP;
            for (k = 0; k < winL; k++) {
                for (l = minL; l < maxL; l++) {
                    int inI = 2 * input.index(k, l);
                    sum.set(sum.real() + input.data[inI], sum.imag() + input.data[inI + 1]);
                    power.set(power.real() + norms.data[inI], power.imag() + norms.data[inI + 1]);
                }
            }
            result.set(0, minL, coherenceProduct(sum, power));

            //// Compute (relatively) sum over rest of data blocks ////
            final int maxI = extent_AZ - 1;
            for (i = 0; i < maxI; i++) {
                final int iwinL = i + winL;
                for (l = minL; l < maxL; l++) {
                    int inI = 2 * input.index(i, l);
                    int inWinL = 2 * input.index(iwinL, l);
                    sum.set(sum.real() + (input.data[inWinL] - input.data[inI]), sum.imag() + (input.data[inWinL + 1] - input.data[inI + 1]));
                    power.set(power.real() + (norms.data[inWinL] - norms.data[inI]), power.imag() + (norms.data[inWinL + 1] - norms.data[inI + 1]));
                }
                result.set(i + 1, j - leadingZeros, coherenceProduct(sum, power));
            }
        }
        return result;
    }

    static double coherenceProduct(final DComplex sum, final DComplex power) {
        final double product = power.real() * power.imag();
        return (product > 0.0) ? sum.abs() / Math.sqrt(product) : 0.0;
    }

    public static DComplexMatrix multilook(final DComplexMatrix inputMatrix, final int factorRow, final int factorColumn) {

        if (factorRow == 1 && factorColumn == 1) {
            return inputMatrix;
        }

        logger.info("multilook input [inputMatrix] size: " +
                inputMatrix.length + " lines: " + inputMatrix.rows + " pixels: " + inputMatrix.columns);

        if (inputMatrix.rows / factorRow == 0 || inputMatrix.columns / factorColumn == 0) {
            logger.info("Multilooking was not necessary for this inputMatrix: inputMatrix.rows < mlR or buffer.columns < mlC");
            return inputMatrix;
        }

        DComplex sum;
        final DComplex factorLP = new DComplex(factorRow * factorColumn);
        DComplexMatrix outputMatrix = new DComplexMatrix(inputMatrix.rows / factorRow, inputMatrix.columns / factorColumn);
        for (int i = 0; i < outputMatrix.rows; i++) {
            for (int j = 0; j < outputMatrix.columns; j++) {
                sum = new DComplex(0);
                for (int k = i * factorRow; k < (i + 1) * factorRow; k++) {
                    for (int l = j * factorColumn; l < (j + 1) * factorColumn; l++) {
                        sum.addi(inputMatrix.get(k, l));
                    }
                }
                outputMatrix.put(i, j, sum.div(factorLP));
            }
        }
        return outputMatrix;
    }

    public static DComplexMatrix computeIfg(final DComplexMatrix masterData, final DComplexMatrix slaveData) throws Exception {
        return LinearAlgebraUtils.dotmult(masterData, slaveData.conj());
    }

    public static DComplexMatrix computeIfg(final DComplexMatrix masterData, final DComplexMatrix slaveData,
                                            final int ovsFactorAz, final int ovsFactorRg) throws Exception {
        if (ovsFactorAz == 1 && ovsFactorRg == 1) {
            return computeIfg(masterData, slaveData);
        }   else {
            return computeIfg(oversample(masterData, ovsFactorAz, ovsFactorRg), oversample(slaveData, ovsFactorAz, ovsFactorRg));
        }

    }

    /**
     * Coherence over winL x winP windows from summed-area tables of {@code input} and {@code norms}.
     * Each table entry is value + up + left - diagonal.
     */
    public static DMatrixRMaj coherence3(final DComplexMatrix input, final DComplexMatrix norms, final int winL, final int winP) {
        final int rows = input.rows;
        final int cols = input.columns;

        double[] satInputReal = new double[rows * cols];
        double[] satInputImag = new double[rows * cols];
        double[] satNormsReal = new double[rows * cols];
        double[] satNormsImag = new double[rows * cols];

        double[] inputData = input.data;
        double[] normsData = norms.data;

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int idx = r * cols + c;
                int srcIdx = 2 * idx;

                double ir = inputData[srcIdx];
                double ii = inputData[srcIdx + 1];
                double nr = normsData[srcIdx];
                double ni = normsData[srcIdx + 1];

                if (r > 0) {
                    int upIdx = idx - cols;
                    ir += satInputReal[upIdx];
                    ii += satInputImag[upIdx];
                    nr += satNormsReal[upIdx];
                    ni += satNormsImag[upIdx];
                }
                if (c > 0) {
                    int leftIdx = idx - 1;
                    ir += satInputReal[leftIdx];
                    ii += satInputImag[leftIdx];
                    nr += satNormsReal[leftIdx];
                    ni += satNormsImag[leftIdx];
                }
                if (r > 0 && c > 0) {
                    int diagIdx = idx - cols - 1;
                    ir -= satInputReal[diagIdx];
                    ii -= satInputImag[diagIdx];
                    nr -= satNormsReal[diagIdx];
                    ni -= satNormsImag[diagIdx];
                }

                satInputReal[idx] = ir;
                satInputImag[idx] = ii;
                satNormsReal[idx] = nr;
                satNormsImag[idx] = ni;
            }
        }

        int resRows = rows - winL + 1;
        int resCols = cols - winP + 1;
        DMatrixRMaj result = new DMatrixRMaj(resRows, resCols);
        double[] resData = result.data;

        for (int r = 0; r < resRows; r++) {
            for (int c = 0; c < resCols; c++) {
                int r1 = r;
                int c1 = c;
                int r2 = r + winL - 1;
                int c2 = c + winP - 1;

                int A = r2 * cols + c2;
                int B = (r1 - 1) * cols + c2;
                int C = r2 * cols + (c1 - 1);
                int D = (r1 - 1) * cols + (c1 - 1);

                double sumIr = satInputReal[A];
                double sumIi = satInputImag[A];
                double sumNr = satNormsReal[A];
                double sumNi = satNormsImag[A];

                if (r1 > 0) {
                    sumIr -= satInputReal[B];
                    sumIi -= satInputImag[B];
                    sumNr -= satNormsReal[B];
                    sumNi -= satNormsImag[B];
                }
                if (c1 > 0) {
                    sumIr -= satInputReal[C];
                    sumIi -= satInputImag[C];
                    sumNr -= satNormsReal[C];
                    sumNi -= satNormsImag[C];
                }
                if (r1 > 0 && c1 > 0) {
                    sumIr += satInputReal[D];
                    sumIi += satInputImag[D];
                    sumNr += satNormsReal[D];
                    sumNi += satNormsImag[D];
                }

                double product = sumNr * sumNi;
                double val = 0.0;
                if (product > 0.0) {
                    double sumAbs = Math.sqrt(sumIr * sumIr + sumIi * sumIi);
                    val = sumAbs / Math.sqrt(product);
                }

                resData[r * resCols + c] = val;
            }
        }

        return result;
    }

    /**
     * Coherence after removing a local linear phase ramp, fitted per output pixel by least squares on the
     * wrapped phase differences inside the window. Each difference constrains exactly one of the two ramps,
     * so the normal matrix is diagonal and the least-squares ramp along an axis is the mean of the
     * differences along it. That is what the original 2x2 LU solve computed, bit for bit. A window one pixel
     * wide along an axis has no differences along it; that ramp is left at zero, where the normal matrix
     * used to be singular.
     */
    public static DMatrixRMaj coherence_LPR(final DComplexMatrix input, final DComplexMatrix norms, final int winL, final int winP) {
        final int rows = input.rows;
        final int cols = input.columns;
        final int resRows = rows - winL + 1;
        final int resCols = cols - winP + 1;
        final DMatrixRMaj result = new DMatrixRMaj(resRows, resCols);

        final double[] phase = angle(input).data;
        final double[] in = input.data;
        final double[] nm = norms.data;

        final int nAz = (winL - 1) * winP;
        final int nRg = winL * (winP - 1);

        for (int r = 0; r < resRows; r++) {
            for (int c = 0; c < resCols; c++) {
                double sumAz = 0.0;
                double sumRg = 0.0;
                for (int i = 0; i < winL; i++) {
                    for (int j = 0; j < winP; j++) {
                        final int here = (r + i) * cols + (c + j);
                        if (i < winL - 1) {
                            double phaseDiff = phase[here + cols] - phase[here];
                            sumAz += Math.atan2(Math.sin(phaseDiff), Math.cos(phaseDiff));
                        }
                        if (j < winP - 1) {
                            double phaseDiff = phase[here + 1] - phase[here];
                            sumRg += Math.atan2(Math.sin(phaseDiff), Math.cos(phaseDiff));
                        }
                    }
                }
                final double rampAz = nAz > 0 ? sumAz / nAz : 0.0;
                final double rampRg = nRg > 0 ? sumRg / nRg : 0.0;

                double sumIfgRe = 0.0, sumIfgIm = 0.0;
                double sumNormsRe = 0.0, sumNormsIm = 0.0;

                for (int i = 0; i < winL; i++) {
                    for (int j = 0; j < winP; j++) {
                        final int q = 2 * ((r + i) * cols + (c + j));
                        final double ramp = rampAz * (i - winL / 2.0) + rampRg * (j - winP / 2.0);
                        final double cr = Math.cos(ramp);
                        final double ci = -Math.sin(ramp);
                        final double ar = in[q], ai = in[q + 1];
                        sumIfgRe += ar * cr - ai * ci;
                        sumIfgIm += ar * ci + ai * cr;
                        sumNormsRe += nm[q];
                        sumNormsIm += nm[q + 1];
                    }
                }
                result.set(r, c, coherenceProduct(new DComplex(sumIfgRe, sumIfgIm), new DComplex(sumNormsRe, sumNormsIm)));
            }
        }
        return result;
    }
}
