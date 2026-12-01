package org.jlinda.core.utils;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.Constants;
import org.jlinda.core.Window;

public class MathUtils {

    public static boolean isEven(long value) {
        return value % 2 == 0;
    }

    public static boolean isOdd(long value) {
        return !isEven(value);
    }

    public static boolean isPower2(long value) {
        return value == 1 || value == 2 || value == 4 || value == 8 || value == 16 ||
                value == 32 || value == 64 || value == 128 || value == 256 ||
                value == 512 || value == 1024 || value == 2048 || value == 4096;
    }

    public static double rad2deg(double valueInRadians) {
//        return Math.toDegrees(rad);
        return valueInRadians * Constants.RTOD;
    }

    public static double deg2rad(double valueInDegrees) {
//        return Math.toDegrees(rad);
        return valueInDegrees * Constants.DTOR;
    }

    public static int[][] distributePoints(final int numOfPoints, final Window window) {

        final float lines = window.lines();
        final float pixels = window.pixels();

        final int[][] result = new int[numOfPoints][2];

        // Distribution for dl=dp
        float winP = (float) Math.sqrt(numOfPoints / (lines / pixels));   // wl: #windows in line direction
        float winL = numOfPoints / winP;                     // wp: #windows in pixel direction
        if (winL < winP) {
            // switch wl,wp : later back
            winL = winP;
        }

        final int winL_int = (int) Math.floor(winL); // round
        final float deltaLin = (lines - 1) / (float) (winL_int - 1);
        final int totalPix = (int) Math.floor(pixels * winL_int);
        final float deltaPix = (float) (totalPix - 1) / (float) (numOfPoints - 1);

        float pix = -deltaPix;
        float lin;
        int lCounter = 0;
        for (int i = 0; i < numOfPoints; i++) {
            pix += deltaPix;
            while (Math.floor(pix) >= pixels) {
                pix -= pixels;
                lCounter++;
            }
            lin = lCounter * deltaLin;

            // also correct distribution to window
            result[i][0] = (int) (Math.floor(lin) + window.linelo);
            result[i][1] = (int) (Math.floor(pix) + window.pixlo);
        }
        return result;
    }

    public static double[][] distributePointsDoubles(final int numOfPoints, final Window window) {

        final double[][] doublePoints = new double[numOfPoints][2];
        final int[][] intPoints = distributePoints(numOfPoints, window);

        // cast to double
        for (int i = 0; i < numOfPoints; i++) {
            doublePoints[i][0] = intPoints[i][0];
            doublePoints[i][1] = intPoints[i][1];
        }

        return doublePoints;
    }

    // 1D increment
    public static double[] increment(int m, double begin, double pitch) {
        final double[] array = new double[m];
        for (int i = 0; i < m; i++) {
            array[i] = begin + i * pitch;
        }
        return array;
    }

    // 2D increment
    public static double[][] increment(int m, int n, double begin, double pitch) {
        final double[][] array = new double[m][n];
        for (int i = 0; i < m; i++) {
            for (int j = 0; j < n; j++) {
                array[i][j] = begin + i * pitch;
            }
        }
        return array;
    }

    // TODO: move to simulation package
    // generates unit ramp (left to right)
    public static DMatrixRMaj ramp(final int nRows, final int nColumns) {
        // Ramp generation (to easy for function?)
        final double maxHeight = 1;
        final double[] row = increment(nColumns, 0, maxHeight / (nColumns - 1));
        final DMatrixRMaj ramp = new DMatrixRMaj(nRows, nColumns);
        for (int r = 0; r < nRows; r++) {
            System.arraycopy(row, 0, ramp.data, r * nColumns, nColumns);
        }
        return ramp;
    }

    // lying vector (vectorize): 1 x n row of the elements in column order, like MATLAB's x(:)'
    public static DMatrixRMaj lying(DMatrixRMaj inMatrix) {
        final int rows = inMatrix.numRows;
        final int cols = inMatrix.numCols;
        final DMatrixRMaj out = new DMatrixRMaj(1, rows * cols);
        int k = 0;
        for (int c = 0; c < cols; c++) {
            for (int r = 0; r < rows; r++) {
                out.data[k++] = inMatrix.data[r * cols + c];
            }
        }
        return out;
    }
}

