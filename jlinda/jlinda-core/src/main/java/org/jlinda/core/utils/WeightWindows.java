package org.jlinda.core.utils;

import org.apache.commons.math3.util.FastMath;
import org.ejml.data.DMatrixRMaj;

public class WeightWindows {

    private static int n;

    public static DMatrixRMaj rect(final DMatrixRMaj x) throws IllegalArgumentException {
        if (!DMatrixUtils.isVector(x)) {
            System.err.println("myrect: only lying vectors.");
            throw new IllegalArgumentException();
        }

        return DMatrixUtils.column(rect(DMatrixUtils.toArray(x)));
    }

    public static double[] rect(final double[] x) {

        double[] rectWin = new double[x.length];

        for (int i = 0; i < x.length; ++i) {
            if (Math.abs(x[i]) <= 0.5) {
                rectWin[i] = 1.;
            }
        }

        return rectWin;
    }


    // w = .54 - .46*cos(2*pi*(0:M-1)'/(M-1));
    // see: http://www.mathworks.com/help/toolbox/signal/hamming.html
    public static double[] hamming(final int n) {
        double[] window = new double[n];
        for (int i = 0; i < n; i++) {
            window[i] = 0.54 - 0.46 * FastMath.cos(2 * Math.PI * ((double) i / (double) (n - 1)));
        }
        return window;
    }

    /**
     * myhamming
     * hamming window, lying vector
     * w = (a + (1.-a).*cos((2.*pi/fs).*fr)) .* myrect(fr./Br);
     * scale/shift filter by g(x)=f((x-xo)/s)
     * alpha==1 yields a myrect window
     * @param fr
     * @param br
     * @param fs
     * @param alpha
     * @return
     * @throws IllegalArgumentException
     */
    public static double[] hamming(final double[] fr, final double br, final double fs, final double alpha) throws IllegalArgumentException {

        if (alpha < 0.0 || alpha > 1.0) {
            System.err.println("myhamming: !alpha e{0..1}.");
            throw new IllegalArgumentException();
        }

        if (br > fs) {
            System.err.println("myhamming: RBW>RSR.");
            throw new IllegalArgumentException("Hamming weighting: RBW>RSR");
        }

        double[] hamWin = new double[fr.length];
        for (int i = 0; i < fr.length; ++i) {
            if (Math.abs(fr[i]/br) < 0.5) {   // rect window
                hamWin[i] = (alpha + (1 - alpha) * FastMath.cos((2 * Math.PI / fs) * fr[i]));
            }
        }
        return hamWin;
    }

    public static DMatrixRMaj hamming(final DMatrixRMaj fr, final double br, final double fs, final double alpha) throws IllegalArgumentException {
        if (!DMatrixUtils.isVector(fr)) {
            System.err.println("myhamming: only lying vectors.");
            throw new IllegalArgumentException();
        }
        return DMatrixUtils.column(hamming(DMatrixUtils.toArray(fr), br, fs, alpha));
    }

    public static double[] inverseHamming(final double[] hamming) {

        double[] invertHamming = new double[hamming.length];

        for (int i = 0; i < hamming.length; i++) {
            if (hamming[i] != 0) {
                invertHamming[i] = 1. / hamming[i];
            }
        }
        return invertHamming;
    }


    public static double[] inverseHamming(final double[] fr, final double br, final double fs, final double alpha) throws IllegalArgumentException {
        final double[] hamming = hamming(fr, br, fs, alpha);
        return inverseHamming(hamming);
    }


    public static DMatrixRMaj inverseHamming(final DMatrixRMaj fr, final double br, final double fs, final double alpha) throws IllegalArgumentException {
        if (!DMatrixUtils.isVector(fr)) {
            System.err.println("myhamming: only lying vectors.");
            throw new IllegalArgumentException();
        }
//        return DMatrixUtils.column(inverseHamming(DMatrixUtils.toArray(fr), br, fs, alpha));
        return DMatrixUtils.column(inverseHamming(DMatrixUtils.toArray(fr), br, fs, alpha));
    }


}
