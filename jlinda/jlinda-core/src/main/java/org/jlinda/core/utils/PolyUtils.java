package org.jlinda.core.utils;

import org.apache.commons.math3.util.FastMath;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.ejml.dense.row.factory.LinearSolverFactory_DDRM;
import org.ejml.interfaces.linsol.LinearSolverDense;
import org.esa.snap.core.util.SystemUtils;

import java.util.logging.Level;
import java.util.logging.Logger;

public class PolyUtils {

    // TODO: Major clean-up and open sourcing of Polynomial and PolyFit classes from ppolabs.commons

    // ToDo: polyfit and polyval are in conflict
    // Description: Polynomial I fit using coeffs=polyfit(x,y), I have to evaluate using polyval(y,x,coeffs)
    private static final Logger logger = SystemUtils.LOG;

    public static double normalize2(double data, final int min, final int max) {
        data -= (0.5 * (min + max));
        data /= (0.25 * (max - min));
        return data;
    }

    public static double normalize2(double data, final double min, final double max) {
        data -= (0.5 * (min + max));
        data /= (0.25 * (max - min));
        return data;
    }

    public static DMatrixRMaj normalize(DMatrixRMaj t) {
        final DMatrixRMaj out = t.copy();
        final int n = t.getNumElements();
        final double mid = t.get(n / 2);
        for (int k = 0; k < n; k++) {
            out.data[k] = (t.data[k] - mid) / 10.0;
        }
        return out;
    }

    public static int degreeFromCoefficients(int numOfCoefficients) {
        return (int) (0.5 * (-1 + (int) (Math.sqrt((1 + 8 * numOfCoefficients))))) - 1;
    }

    public static int numberOfCoefficients(final int degree) {
        return (int) (0.5 * (FastMath.pow(degree + 1, 2) + degree + 1));
    }

    /**
     * polyfit
     * <p/>
     * Compute coefficients of x=a0+a1*t+a2*t^2+a3*t3 polynomial
     * for orbit interpolation.  Do this to facilitate a method
     * in case only a few datapoints are given.
     * Data t is normalized approximately [-x,x], then polynomial
     * coefficients are computed.  For poly_val this is repeated
     * see getxyz, etc.
     * <p/>
     * input:
     * - matrix by getdata with time and position info
     * output:
     * - matrix with coeff.
     * (input for interp. routines)
     */
    public static double[] polyFitNormalized(DMatrixRMaj t, DMatrixRMaj y, final int degree) throws IllegalArgumentException {
        return polyFit(normalize(t), y, degree);
    }

    public static double[] polyFit2D(final DMatrixRMaj x, final DMatrixRMaj y, final DMatrixRMaj z, final int degree) throws IllegalArgumentException {

        if (x.getNumElements() != y.getNumElements() || !DMatrixUtils.isVector(x) || !DMatrixUtils.isVector(y)) {
            logger.severe("polyfit: require same size vectors.");
            throw new IllegalArgumentException("polyfit: require same size vectors.");
        }

        final int numOfObs = x.getNumElements();
        final int numOfUnknowns = numberOfCoefficients(degree);

        // Set up design-matrix: column (p,q) holds y^(p-q) * x^q
        final DMatrixRMaj A = new DMatrixRMaj(numOfObs, numOfUnknowns);
        int col = 0;
        for (int p = 0; p <= degree; p++) {
            for (int q = 0; q <= p; q++) {
                for (int i = 0; i < numOfObs; i++) {
                    A.data[i * numOfUnknowns + col] = Math.pow(y.data[i], p - q) * Math.pow(x.data[i], q);
                }
                col++;
            }
        }

        // Fit polynomial
        logger.fine("Solving lin. system of equations with Cholesky.");
        final DMatrixRMaj zCol = DMatrixUtils.asColumn(z);
        final DMatrixRMaj rhs = solveNormalEquations(A, zCol);

        // work out residuals
        final DMatrixRMaj y_hat = DMatrixUtils.mmul(A, rhs);
        final DMatrixRMaj e_hat = DMatrixUtils.sub(zCol, y_hat);
        final double maxError = DMatrixUtils.normmax(e_hat);

        if (maxError > 0.02) {
            logger.warning("WARNING: Max. polyFit2D approximation error at datapoints (x,y,or z?): {"+maxError+"}");
        } else {
            logger.info("Max. polyFit2D approximation error at datapoints (x,y,or z?): {"+maxError+"}");
        }

        if (logger.isLoggable(Level.FINE)) {
            logger.fine("REPORTING POLYFIT LEAST SQUARES ERRORS");
            logger.fine(" time \t\t\t y \t\t\t yhat  \t\t\t ehat");
            for (int i = 0; i < numOfObs; i++) {
                logger.fine(" (" + x.get(i) + "," + y.get(i) + ") :" + "\t" + y.get(i) + "\t" + y_hat.get(i) + "\t" + e_hat.get(i));
            }
        }
        return DMatrixUtils.toArray(rhs);
    }

    /**
     * Solves the normal equations AᵀA x = Aᵀb with Cholesky (AᵀA is symmetric positive definite) and logs a
     * warning when max|N inv(N) - I| exceeds 1e-6, as the jblas version did.
     */
    static DMatrixRMaj solveNormalEquations(final DMatrixRMaj A, final DMatrixRMaj b) {
        final int n = A.numCols;
        final DMatrixRMaj N = new DMatrixRMaj(n, n);
        CommonOps_DDRM.multInner(A, N);
        final DMatrixRMaj rhs = new DMatrixRMaj(n, b.numCols);
        CommonOps_DDRM.multTransA(A, b, rhs);

        final LinearSolverDense<DMatrixRMaj> solver = LinearSolverFactory_DDRM.symmPosDef(n);
        if (!solver.setA(N.copy())) {
            logger.severe("polyfit: normal matrix is not positive definite.");
            throw new IllegalArgumentException("polyfit: normal matrix is not positive definite.");
        }
        final DMatrixRMaj x = new DMatrixRMaj(n, b.numCols);
        solver.solve(rhs, x);

        final DMatrixRMaj Qx_hat = new DMatrixRMaj(n, n);
        solver.invert(Qx_hat);
        final DMatrixRMaj check = DMatrixUtils.mmul(N, Qx_hat);
        for (int i = 0; i < n; i++) {
            check.data[i * n + i] -= 1.0;
        }
        final double maxDeviation = DMatrixUtils.normmax(check);
        logger.fine("polyfit orbit: max(abs(N*inv(N)-I)) = " + maxDeviation);

        // ___ report max error... (seems sometimes this can be extremely large) ___
        if (maxDeviation > 1e-6) {
            logger.warning("polyfit orbit: max(abs(N*inv(N)-I)) = {"+maxDeviation+"}");
            logger.warning("polyfit orbit interpolation unstable!");
        }
        return x;
    }

    public static double[] polyFit(DMatrixRMaj t, DMatrixRMaj y, final int degree) throws IllegalArgumentException {

        if (t.getNumElements() != y.getNumElements() || !DMatrixUtils.isVector(t) || !DMatrixUtils.isVector(y)) {
            logger.severe("polyfit: require same size vectors.");
            throw new IllegalArgumentException("polyfit: require same size vectors.");
        }

        // Normalize _posting_ for numerical reasons
        final int numOfPoints = t.getNumElements();

        // Check redundancy
        final int numOfUnknowns = degree + 1;
        logger.fine("Degree of interpolating polynomial: {"+degree+"}");
        logger.fine("Number of unknowns: {"+numOfUnknowns+"}");
        logger.fine("Number of data points: {"+numOfPoints+"}");

        if (numOfPoints < numOfUnknowns) {
            logger.severe("Number of points is smaller than parameters solved for.");
            throw new IllegalArgumentException("Number of points is smaller than parameters solved for.");
        }

        // Set up system of equations to solve coeff :: Design matrix
        logger.fine("Setting up linear system of equations");
        final DMatrixRMaj A = new DMatrixRMaj(numOfPoints, numOfUnknowns);
        for (int i = 0; i < numOfPoints; i++) {
            for (int j = 0; j <= degree; j++) {
                A.data[i * numOfUnknowns + j] = Math.pow(t.data[i], j);
            }
        }

        // Fit polynomial through computed vector of phases
        logger.fine("Solving lin. system of equations with Cholesky.");
        final DMatrixRMaj yCol = DMatrixUtils.asColumn(y);
        final DMatrixRMaj x = solveNormalEquations(A, yCol);

        // work out residuals
        final DMatrixRMaj y_hat = DMatrixUtils.mmul(A, x);
        final DMatrixRMaj e_hat = DMatrixUtils.sub(yCol, y_hat);

        // 0.05 is already 1 wavelength! (?)
//        if (e_hat.normmax() > 0.02) {
//            logger.warning("WARNING: Max. approximation error at datapoints (x,y,or z?): {"+e_hat.normmax()+"}");
//        } else {
//            logger.fine("Max. approximation error at datapoints (x,y,or z?): {"+ e_hat.normmax()+"}");
//        }

        if (logger.isLoggable(Level.FINE)) {
            logger.fine("REPORTING POLYFIT LEAST SQUARES ERRORS");
            logger.fine(" time \t\t\t y \t\t\t yhat  \t\t\t ehat");
            for (int i = 0; i < numOfPoints; i++) {
                logger.fine(" " + t.get(i) + "\t" + y.get(i) + "\t" + y_hat.get(i) + "\t" + e_hat.get(i));
            }

            for (int i = 0; i < numOfPoints - 1; i++) {
                // ___ check if dt is constant, not necessary for me, but may ___
                // ___ signal error in header data of SLC image ___
                double dt = t.get(i + 1) - t.get(i);
                logger.fine("Time step between point " + i + 1 + " and " + i + "= " + dt);

                if (Math.abs(dt - (t.get(1) - t.get(0))) > 0.001)// 1ms of difference we allow...
                    logger.warning("WARNING: Orbit: data does not have equidistant time interval?");
            }
        }
        return DMatrixUtils.toArray(x);
    }

    public static double polyVal1D(double x, double[] coeffs) {
        double sum = 0.0;
        for (int d = coeffs.length - 1; d >= 0; --d) {
            sum *= x;
            sum += coeffs[d];
        }
        return sum;
    }

    public static double[][] polyval(final double[] x, final double[] y, final double[] coeff, int degree) {

        if (degree < -1) {
            logger.warning("polyValGrid: degree < -1 ????");
        }

        //if (x.length > y.length) {
        //    logger.warning("polValGrid: x larger than y, while optimized for y larger x");
        //}

        if (degree == -1) {
            degree = degreeFromCoefficients(coeff.length);
        }

        // evaluate polynomial //
        double[][] result = new double[x.length][y.length];
        int i;
        int j;
        double c00, c10, c01, c20, c11, c02, c30, c21, c12, c03, c40, c31, c22, c13, c04, c50, c41, c32, c23, c14, c05;

        int columns = result[0].length;
        int rows = result.length;
        switch (degree) {
            case 0:
                result[0][0] = coeff[0];
                break;
            case 1:
                c00 = coeff[0];
                c10 = coeff[1];
                c01 = coeff[2];
                for (j = 0; j < columns; j++) {
                    double c00pc01y1 = c00 + c01 * y[j];
                    for (i = 0; i < rows; i++) {
                        result[i][j] = c00pc01y1 + c10 * x[i];
                    }
                }
                break;
            case 2:
                c00 = coeff[0];
                c10 = coeff[1];
                c01 = coeff[2];
                c20 = coeff[3];
                c11 = coeff[4];
                c02 = coeff[5];
                for (j = 0; j < columns; j++) {
                    double y1 = y[j];
                    double c00pc01y1 = c00 + c01 * y1;
                    double c02y2 = c02 * FastMath.pow(y1, 2);
                    double c11y1 = c11 * y1;
                    for (i = 0; i < rows; i++) {
                        double x1 = x[i];
                        result[i][j] = c00pc01y1
                                + c10 * x1
                                + c20 * FastMath.pow(x1, 2)
                                + c11y1 * x1
                                + c02y2;
                    }
                }
                break;
            case 3:
                c00 = coeff[0];
                c10 = coeff[1];
                c01 = coeff[2];
                c20 = coeff[3];
                c11 = coeff[4];
                c02 = coeff[5];
                c30 = coeff[6];
                c21 = coeff[7];
                c12 = coeff[8];
                c03 = coeff[9];
                for (j = 0; j < columns; j++) {
                    double y1 = y[j];
                    double y2 = FastMath.pow(y1, 2);
                    double c00pc01y1 = c00 + c01 * y1;
                    double c02y2 = c02 * y2;
                    double c11y1 = c11 * y1;
                    double c21y1 = c21 * y1;
                    double c12y2 = c12 * y2;
                    double c03y3 = c03 * y1 * y2;
                    for (i = 0; i < rows; i++) {
                        double x1 = x[i];
                        double x2 = FastMath.pow(x1, 2);
                        result[i][j] = c00pc01y1
                                + c10 * x1
                                + c20 * x2
                                + c11y1 * x1
                                + c02y2
                                + c30 * x1 * x2
                                + c21y1 * x2
                                + c12y2 * x1
                                + c03y3;
                    }
                }
                break;

            case 4:
                c00 = coeff[0];
                c10 = coeff[1];
                c01 = coeff[2];
                c20 = coeff[3];
                c11 = coeff[4];
                c02 = coeff[5];
                c30 = coeff[6];
                c21 = coeff[7];
                c12 = coeff[8];
                c03 = coeff[9];
                c40 = coeff[10];
                c31 = coeff[11];
                c22 = coeff[12];
                c13 = coeff[13];
                c04 = coeff[14];
                for (j = 0; j < columns; j++) {
                    double y1 = y[j];
                    double y2 = FastMath.pow(y1, 2);
                    double c00pc01y1 = c00 + c01 * y1;
                    double c02y2 = c02 * y2;
                    double c11y1 = c11 * y1;
                    double c21y1 = c21 * y1;
                    double c12y2 = c12 * y2;
                    double c03y3 = c03 * y1 * y2;
                    double c31y1 = c31 * y1;
                    double c22y2 = c22 * y2;
                    double c13y3 = c13 * y2 * y1;
                    double c04y4 = c04 * y2 * y2;
                    for (i = 0; i < rows; i++) {
                        double x1 = x[i];
                        double x2 = FastMath.pow(x1, 2);
                        result[i][j] = c00pc01y1
                                + c10 * x1
                                + c20 * x2
                                + c11y1 * x1
                                + c02y2
                                + c30 * x1 * x2
                                + c21y1 * x2
                                + c12y2 * x1
                                + c03y3
                                + c40 * x2 * x2
                                + c31y1 * x2 * x1
                                + c22y2 * x2
                                + c13y3 * x1
                                + c04y4;
                    }
                }
                break;
            case 5:
                c00 = coeff[0];
                c10 = coeff[1];
                c01 = coeff[2];
                c20 = coeff[3];
                c11 = coeff[4];
                c02 = coeff[5];
                c30 = coeff[6];
                c21 = coeff[7];
                c12 = coeff[8];
                c03 = coeff[9];
                c40 = coeff[10];
                c31 = coeff[11];
                c22 = coeff[12];
                c13 = coeff[13];
                c04 = coeff[14];
                c50 = coeff[15];
                c41 = coeff[16];
                c32 = coeff[17];
                c23 = coeff[18];
                c14 = coeff[19];
                c05 = coeff[20];
                for (j = 0; j < columns; j++) {
                    double y1 = y[j];
                    double y2 = FastMath.pow(y1, 2);
                    double y3 = y2 * y1;
                    double c00pc01y1 = c00 + c01 * y1;
                    double c02y2 = c02 * y2;
                    double c11y1 = c11 * y1;
                    double c21y1 = c21 * y1;
                    double c12y2 = c12 * y2;
                    double c03y3 = c03 * y3;
                    double c31y1 = c31 * y1;
                    double c22y2 = c22 * y2;
                    double c13y3 = c13 * y3;
                    double c04y4 = c04 * y2 * y2;
                    double c41y1 = c41 * y1;
                    double c32y2 = c32 * y2;
                    double c23y3 = c23 * y3;
                    double c14y4 = c14 * y2 * y2;
                    double c05y5 = c05 * y3 * y2;
                    for (i = 0; i < rows; i++) {
                        double x1 = x[i];
                        double x2 = FastMath.pow(x1, 2);
                        double x3 = x1 * x2;
                        result[i][j] = c00pc01y1
                                + c10 * x1
                                + c20 * x2
                                + c11y1 * x1
                                + c02y2
                                + c30 * x3
                                + c21y1 * x2
                                + c12y2 * x1
                                + c03y3
                                + c40 * x2 * x2
                                + c31y1 * x3
                                + c22y2 * x2
                                + c13y3 * x1
                                + c04y4
                                + c50 * x3 * x2
                                + c41y1 * x2 * x2
                                + c32y2 * x3
                                + c23y3 * x2
                                + c14y4 * x1
                                + c05y5;
                    }
                }
                break;

            default:
                for (j = 0; j < columns; j++) {
                    double yy = y[j];
                    for (i = 0; i < rows; i++) {
                        double xx = x[i];
                        result[i][j] = polyval(xx, yy, coeff, degree);
                    }
                }
        } // switch degree

        return result;
    }

    /**
     * Evaluates the 2-D polynomial on the grid x (rows) by y (columns), row by row: the x-dependent factors
     * are formed once per row and the inner loop runs along y, so the row-major result is written
     * sequentially. Grouping the factors by x rather than by y moves the rounding by about one ulp.
     */
    public static DMatrixRMaj polyval(final DMatrixRMaj x, final DMatrixRMaj y, final DMatrixRMaj coeff, int degree) {

        if (!DMatrixUtils.isColumnVector(x)) {
            logger.warning("polyValGrid: require (x) standing data vectors!");
            throw new IllegalArgumentException("polyval functions require (x) standing data vectors!");
        }

        if (!DMatrixUtils.isColumnVector(y)) {
            logger.warning("polyValGrid: require (y) standing data vectors!");
            throw new IllegalArgumentException("polyval functions require (y) standing data vectors!");
        }

        if (!DMatrixUtils.isColumnVector(coeff)) {
            logger.warning("polyValGrid: require (coeff) standing data vectors!");
            throw new IllegalArgumentException("polyval functions require (coeff) standing data vectors!");
        }

        if (degree < -1) {
            logger.warning("polyValGrid: degree < -1 ????");
        }

        if (degree == -1) {
            degree = degreeFromCoefficients(coeff.getNumElements());
        }

        // evaluate polynomial //
        final int rows = x.getNumElements();
        final int columns = y.getNumElements();
        final DMatrixRMaj result = new DMatrixRMaj(rows, columns);
        final double[] r = result.data;
        final double[] xd = x.data;
        final double[] yd = y.data;
        final double[] c = coeff.data;

        switch (degree) {
            case 0:
                result.set(0, 0, c[0]);
                break;
            case 1: {
                final double b2 = c[2];
                for (int i = 0; i < rows; i++) {
                    final double x1 = xd[i];
                    // terms without y, summed once per row
                    final double ax = c[0] + c[1] * x1;
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        final double y1 = yd[j];
                        r[o + j] = ax
                                + b2 * y1;
                    }
                }
                break;
            }
            case 2: {
                final double b2 = c[2];
                final double b5 = c[5];
                for (int i = 0; i < rows; i++) {
                    final double x1 = xd[i];
                    final double x2 = x1 * x1;
                    // terms without y, summed once per row
                    final double ax = c[0] + c[1] * x1 + c[3] * x2;
                    final double a11 = c[4] * x1;
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        final double y1 = yd[j];
                        final double y2 = y1 * y1;
                        r[o + j] = ax
                                + b2 * y1
                                + a11 * y1
                                + b5 * y2;
                    }
                }
                break;
            }
            case 3: {
                final double b2 = c[2];
                final double b5 = c[5];
                final double b9 = c[9];
                for (int i = 0; i < rows; i++) {
                    final double x1 = xd[i];
                    final double x2 = x1 * x1;
                    final double x3 = x2 * x1;
                    // terms without y, summed once per row
                    final double ax = c[0] + c[1] * x1 + c[3] * x2 + c[6] * x3;
                    final double a11 = c[4] * x1;
                    final double a21 = c[7] * x2;
                    final double a12 = c[8] * x1;
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        final double y1 = yd[j];
                        final double y2 = y1 * y1;
                        final double y3 = y2 * y1;
                        r[o + j] = ax
                                + b2 * y1
                                + a11 * y1
                                + b5 * y2
                                + a21 * y1
                                + a12 * y2
                                + b9 * y3;
                    }
                }
                break;
            }
            case 4: {
                final double b2 = c[2];
                final double b5 = c[5];
                final double b9 = c[9];
                final double b14 = c[14];
                for (int i = 0; i < rows; i++) {
                    final double x1 = xd[i];
                    final double x2 = x1 * x1;
                    final double x3 = x2 * x1;
                    // terms without y, summed once per row
                    final double ax = c[0] + c[1] * x1 + c[3] * x2 + c[6] * x3 + c[10] * x2 * x2;
                    final double a11 = c[4] * x1;
                    final double a21 = c[7] * x2;
                    final double a12 = c[8] * x1;
                    final double a31 = c[11] * x3;
                    final double a22 = c[12] * x2;
                    final double a13 = c[13] * x1;
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        final double y1 = yd[j];
                        final double y2 = y1 * y1;
                        final double y3 = y2 * y1;
                        final double y4 = y2 * y2;
                        r[o + j] = ax
                                + b2 * y1
                                + a11 * y1
                                + b5 * y2
                                + a21 * y1
                                + a12 * y2
                                + b9 * y3
                                + a31 * y1
                                + a22 * y2
                                + a13 * y3
                                + b14 * y4;
                    }
                }
                break;
            }
            case 5: {
                final double b2 = c[2];
                final double b5 = c[5];
                final double b9 = c[9];
                final double b14 = c[14];
                final double b20 = c[20];
                for (int i = 0; i < rows; i++) {
                    final double x1 = xd[i];
                    final double x2 = x1 * x1;
                    final double x3 = x2 * x1;
                    // terms without y, summed once per row
                    final double ax = c[0] + c[1] * x1 + c[3] * x2 + c[6] * x3 + c[10] * x2 * x2 + c[15] * x3 * x2;
                    final double a11 = c[4] * x1;
                    final double a21 = c[7] * x2;
                    final double a12 = c[8] * x1;
                    final double a31 = c[11] * x3;
                    final double a22 = c[12] * x2;
                    final double a13 = c[13] * x1;
                    final double a41 = c[16] * x2 * x2;
                    final double a32 = c[17] * x3;
                    final double a23 = c[18] * x2;
                    final double a14 = c[19] * x1;
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        final double y1 = yd[j];
                        final double y2 = y1 * y1;
                        final double y3 = y2 * y1;
                        final double y4 = y2 * y2;
                        final double y5 = y3 * y2;
                        r[o + j] = ax
                                + b2 * y1
                                + a11 * y1
                                + b5 * y2
                                + a21 * y1
                                + a12 * y2
                                + b9 * y3
                                + a31 * y1
                                + a22 * y2
                                + a13 * y3
                                + b14 * y4
                                + a41 * y1
                                + a32 * y2
                                + a23 * y3
                                + a14 * y4
                                + b20 * y5;
                    }
                }
                break;
            }

            // TODO: solve up to 5 efficiently, do rest in loop
            default: {
                final double[] coeffArray = DMatrixUtils.toArray(coeff);
                for (int i = 0; i < rows; i++) {
                    final int o = i * columns;
                    for (int j = 0; j < columns; j++) {
                        r[o + j] = polyval(xd[i], yd[j], coeffArray, degree);
                    }
                }
            }
        } // switch degree

        return result;
    }

    public static double polyval(final double x, final double y, final DMatrixRMaj coeff, int degree) {
        return polyval(x, y, DMatrixUtils.toArray(coeff), degree);
    }

    public static double polyval(final double x, final double y, final double[] coeff) {
        return polyval(x, y, coeff, degreeFromCoefficients(coeff.length));
    }

    public static double polyval(final double x, final double y, final double[] coeff, int degree) {

        if (degree < 0 || degree > 1000) {
            logger.warning("polyval: degree value [" + degree + "] not realistic!");
            throw new IllegalArgumentException("polyval: degree not realistic!");
        }

        //// Check default arguments ////
        if (degree < -1) {
            logger.warning("polyValGrid: degree < -1 ????");
            degree = degreeFromCoefficients(coeff.length);
        }

        //// Evaluate polynomial ////
        double sum = coeff[0];

        if (degree == 1) {
            sum += (coeff[1] * x
                    + coeff[2] * y);
        } else if (degree == 2) {
            sum += (coeff[1] * x
                    + coeff[2] * y
                    + coeff[3] * x*x
                    + coeff[4] * x * y
                    + coeff[5] * y*y);
        } else if (degree == 3) {
            final double xx = x*x;
            final double yy = y*y;
            sum += (coeff[1] * x
                    + coeff[2] * y
                    + coeff[3] * xx
                    + coeff[4] * x * y
                    + coeff[5] * yy
                    + coeff[6] * xx * x
                    + coeff[7] * xx * y
                    + coeff[8] * x * yy
                    + coeff[9] * yy * y);
        } else if (degree == 4) {
            final double xx = x*x;
            final double xxx = xx * x;
            final double yy = y*y;
            final double yyy = yy * y;
            sum += (coeff[1] * x
                    + coeff[2] * y
                    + coeff[3] * xx
                    + coeff[4] * x * y
                    + coeff[5] * yy
                    + coeff[6] * xxx
                    + coeff[7] * xx * y
                    + coeff[8] * x * yy
                    + coeff[9] * yyy
                    + coeff[10] * xx * xx
                    + coeff[11] * xxx * y
                    + coeff[12] * xx * yy
                    + coeff[13] * x * yyy
                    + coeff[14] * yy * yy);
        } else if (degree == 5) {
            final double xx = x*x;
            final double xxx = xx * x;
            final double xxxx = xxx * x;
            final double yy = y*y;
            final double yyy = yy * y;
            final double yyyy = yyy * y;
            sum += (coeff[1] * x
                    + coeff[2] * y
                    + coeff[3] * xx
                    + coeff[4] * x * y
                    + coeff[5] * yy
                    + coeff[6] * xxx
                    + coeff[7] * xx * y
                    + coeff[8] * x * yy
                    + coeff[9] * yyy
                    + coeff[10] * xxxx
                    + coeff[11] * xxx * y
                    + coeff[12] * xx * yy
                    + coeff[13] * x * yyy
                    + coeff[14] * yyyy
                    + coeff[15] * xxxx * x
                    + coeff[16] * xxxx * y
                    + coeff[17] * xxx * yy
                    + coeff[18] * xx * yyy
                    + coeff[19] * x * yyyy
                    + coeff[20] * yyyy * y);
        } else if (degree != 0)                // degreee > 5
        {
            sum = 0.0;
            int coeffIndex = 0;
            for (int l = 0; l <= degree; l++) {
                for (int k = 0; k <= l; k++) {
                    sum += coeff[coeffIndex] * FastMath.pow(x, (double) (l - k)) * FastMath.pow(y, (double) k);
                    coeffIndex++;
                }
            }
        }

        return sum;
    }
}
