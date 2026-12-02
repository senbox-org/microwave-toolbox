package org.jlinda.core.utils;

import edu.emory.mathcs.jtransforms.fft.DoubleFFT_1D;
import edu.emory.mathcs.jtransforms.fft.DoubleFFT_2D;
import org.ejml.data.DMatrixRMaj;
import org.esa.snap.core.util.SystemUtils;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.logging.Logger;

public class SpectralUtils {

    static Logger logger = SystemUtils.LOG;

    private static void fftTransform1D_inplace(DComplexMatrix vector, int fftLength, int direction) {
        switch (direction) {
            case 1:
                fft1D_inplace(vector, fftLength);
                break;
            case -1:
                invfft1D_inplace(vector, fftLength);
                break;
            default:
                throw new IllegalArgumentException("fourier1D: direction 1, or -1");
        }
    }

    public static void fft1D_inplace(DComplexMatrix vector, final int fftLength) {
        DoubleFFT_1D fft = new DoubleFFT_1D(fftLength);
        fft.complexForward(vector.data);
    }

    public static void invfft1D_inplace(DComplexMatrix vector, final int fftLength) {
        DoubleFFT_1D fft = new DoubleFFT_1D(fftLength);
        fft.complexInverse(vector.data, true);
    }

    public static DComplexMatrix fft1D(DComplexMatrix vector, final int fftLength) {
        DoubleFFT_1D fft = new DoubleFFT_1D(fftLength);
        fft.complexForward(vector.data);
        return vector;
    }

    public static DComplexMatrix invfft1D(DComplexMatrix vector, final int fftLength) {
        DoubleFFT_1D fft = new DoubleFFT_1D(fftLength);
        fft.complexInverse(vector.data, true);
        return vector;
    }

    private static DComplexMatrix fftTransform(DComplexMatrix A, final int dimension, final int flag) {
        DComplexMatrix result = A.dup(); // have to copy matrix!
        fftTransformInPlace(result, dimension, flag);
        return result;
    }

    private static void fftTransformInPlace(DComplexMatrix cplxData, int dimension, int flag) {
        int i;
        final int columns = cplxData.columns;
        final int rows = cplxData.rows;

        switch (dimension) {
            case 1: {
                for (i = 0; i < columns; ++i) {
                    DComplexMatrix VECTOR = cplxData.getColumn(i);
                    fftTransform1D_inplace(VECTOR, rows, flag);
                    cplxData.putColumn(i, VECTOR);
                }
                break;
            }
            case 2: {
                for (i = 0; i < rows; ++i) {
                    DComplexMatrix VECTOR = cplxData.getRow(i);
                    fftTransform1D_inplace(VECTOR, columns, flag);
                    cplxData.putRow(i, VECTOR);
                }
                break;
            }
            default:
                logger.severe("ifft: dimension != {1,2}");
                throw new IllegalArgumentException("ifft: dimension != {1,2}");
        }
    }

    public static DComplexMatrix fft(DComplexMatrix inMatrix, final int dimension) {
        return fftTransform(inMatrix, dimension, 1);
    }

    public static DComplexMatrix invfft(DComplexMatrix inMatrix, final int dimension) {
        return fftTransform(inMatrix, dimension, -1);
    }

    public static void fft_inplace(DComplexMatrix inMatrix, int dimension) {
        fftTransformInPlace(inMatrix, dimension, 1);
    }

    public static void invfft_inplace(DComplexMatrix inMatrix, int dimension) {
        fftTransformInPlace(inMatrix, dimension, -1);
    }

    /** 2-D DFT in place. The matrix is row-major interleaved, which is the layout JTransforms expects. */
    public static void fft2D_inplace(DComplexMatrix A) {
        new DoubleFFT_2D(A.rows, A.columns).complexForward(A.data);
    }

    public static DComplexMatrix fft2D(DComplexMatrix inMatrix) {
        DComplexMatrix outMatrix = inMatrix.dup();
        fft2D_inplace(outMatrix);
        return outMatrix;
    }

    /** Inverse of {@link #fft2D_inplace(DComplexMatrix)}, scaled by 1/(rows*columns). */
    public static void invfft2D_inplace(DComplexMatrix A) {
        new DoubleFFT_2D(A.rows, A.columns).complexInverse(A.data, true);
    }

    public static DComplexMatrix invfft2d(DComplexMatrix inMatrix) {
        DComplexMatrix outMatrix = inMatrix.dup();
        invfft2D_inplace(outMatrix);
        return outMatrix;
    }

    // The shifts below work on vectors only, whose element order is the same in any storage order.

    public static DComplexMatrix fftshift(DComplexMatrix inMatrix) {
        if (!inMatrix.isVector()) {
            logger.severe("ifftshift: only vectors");
            throw new IllegalArgumentException("ifftshift: works only for vectors!");
        }

        final int cplxMatrixLength = 2*inMatrix.length;

        DComplexMatrix outMatrix = new DComplexMatrix(inMatrix.rows, inMatrix.columns);
        final int start = (int) (Math.floor((double) cplxMatrixLength / 2) + 1);

        System.arraycopy(inMatrix.data, start, outMatrix.data, 0, cplxMatrixLength - start);
        System.arraycopy(inMatrix.data, 0, outMatrix.data, cplxMatrixLength - start, start);

        return outMatrix;
    }

    public static DMatrixRMaj fftshift(DMatrixRMaj inMatrix) {
        if (!DMatrixUtils.isVector(inMatrix)) {
            logger.severe("ifftshift: only vectors");
            throw new IllegalArgumentException("ifftshift: works only for vectors!");
        }

        final int length = inMatrix.getNumElements();
        DMatrixRMaj outMatrix = new DMatrixRMaj(inMatrix.numRows, inMatrix.numCols);
        final int start = (int) (Math.ceil((double) length / 2));

        System.arraycopy(inMatrix.data, start, outMatrix.data, 0, length - start);
        System.arraycopy(inMatrix.data, 0, outMatrix.data, length - start, start);

        return outMatrix;
    }

    public static void fftshift_inplace(DComplexMatrix inMatrix) {
        // NOT very efficient! Allocating and copying! //
        inMatrix.copy(fftshift(inMatrix));
    }

    public static void fftshift_inplace(DMatrixRMaj inMatrix) {
        // NOT very efficient! Allocating and copying! //
        inMatrix.setTo(fftshift(inMatrix));
    }

    /**
     * ifftshift(inMatrix)                                                 *
     * ifftshift of vector inMatrix is returned in inMatrix by reference       *
     * undo effect of fftshift. ?p=floor(m/2); inMatrix=inMatrix[p:m-1 0:p-1]; *
     */
    public static DComplexMatrix ifftshift(DComplexMatrix inMatrix) throws IllegalArgumentException {

        if (!inMatrix.isVector()) {
            logger.severe("ifftshift: only vectors");
            throw new IllegalArgumentException("ifftshift: works only for vectors!");
        }

        final int cplxMatrixLength = 2*inMatrix.length;

        DComplexMatrix outMatrix = new DComplexMatrix(inMatrix.rows, inMatrix.columns);
        final int start = (int) (Math.floor((double) cplxMatrixLength / 2) - 1);

        System.arraycopy(inMatrix.data, start, outMatrix.data, 0, cplxMatrixLength - start);
        System.arraycopy(inMatrix.data, 0, outMatrix.data, cplxMatrixLength - start, start);

        return outMatrix;
    }

    public static DMatrixRMaj ifftshift(DMatrixRMaj inMatrix) throws IllegalArgumentException {

        if (!DMatrixUtils.isVector(inMatrix)) {
            logger.severe("ifftshift: only vectors");
            throw new IllegalArgumentException("ifftshift: works only for vectors!");
        }

        final int length = inMatrix.getNumElements();
        DMatrixRMaj outMatrix = new DMatrixRMaj(inMatrix.numRows, inMatrix.numCols);
        final int start = (int) (Math.ceil((double) length) / 2);

        System.arraycopy(inMatrix.data, start, outMatrix.data, 0, length - start);
        System.arraycopy(inMatrix.data, 0, outMatrix.data, length - start, start);

        return outMatrix;
    }

    public static void ifftshift_inplace(DComplexMatrix inMatrix) throws IllegalArgumentException {
        // NOT very efficient! Allocating and copying! //
        inMatrix.copy(ifftshift(inMatrix));
    }

    public static void ifftshift_inplace(DMatrixRMaj inMatrix) throws IllegalArgumentException {
        // NOT very efficient! Allocating and copying! //
        inMatrix.setTo(ifftshift(inMatrix));
    }

}
