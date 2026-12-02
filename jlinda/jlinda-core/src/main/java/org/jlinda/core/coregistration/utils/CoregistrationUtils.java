package org.jlinda.core.coregistration.utils;

import org.apache.commons.math3.util.FastMath;
import org.esa.snap.core.util.SystemUtils;
import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.Window;
import org.jlinda.core.utils.DMatrixUtils;
import org.jlinda.core.utils.ElementMath;
import org.jlinda.core.utils.LinearAlgebraUtils;
import org.jlinda.core.utils.MathUtils;
import org.jlinda.core.utils.SarUtils;
import org.jlinda.core.utils.SpectralUtils;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.logging.Logger;

public class CoregistrationUtils {

    static Logger logger = SystemUtils.LOG;

    public static double normalizedCrossCorrelation(final double[] offset,
                                                    final DComplexMatrix master,
                                                    final DComplexMatrix mask,
                                                    final int overSamplingFactor,
                                                    final int AccL,
                                                    final int AccP) {

        final int L = master.rows;
        final int P = master.columns;
        final int twoL = 2 * L;
        final int twoP = 2 * P;
        final int LP = L * P;

        if (master.rows != mask.rows || master.columns != mask.columns) {
            throw new IllegalArgumentException("mask, master not same size.");
        }

        if (!(MathUtils.isPower2(L) || MathUtils.isPower2(P))) {
            throw new IllegalArgumentException("mask, master size not power of 2.");
        }

        if (!MathUtils.isPower2(overSamplingFactor)) {
            throw new IllegalArgumentException("coherencefft factor not power of 2");
        }

        // Zero mean magnitude images
        DMatrixRMaj magMaster = SarUtils.magnitude(master);
        DMatrixRMaj magMask = SarUtils.magnitude(mask);

        // Pad zeros to slave
        DComplexMatrix mask2 = DComplexMatrix.zeros(twoL - 1, twoP - 1);
        Window windef = new Window();
        Window win = new Window(0, L - 1, 0, P - 1);
        LinearAlgebraUtils.setdata(mask2, win, new DComplexMatrix(magMask), windef);

        // Rotate master 180 degrees and pad zeros
        DComplexMatrix master2 = DComplexMatrix.zeros(twoL - 1, twoP - 1);
        for (int l = 0; l < L; ++l) {
            for (int p = 0; p < P; ++p) {
                double realPart = magMaster.get(L - 1 - l, P - 1 - p);
                master2.put(l, p, realPart, 0.0);
            }
        }

        SpectralUtils.fft2D_inplace(master2);
        SpectralUtils.fft2D_inplace(mask2);
        mask2.muli(master2);
        SpectralUtils.invfft2D_inplace(mask2);

        // Compute local sum of slave and slave^2
        final DMatrixRMaj slaveSq = magMask.copy();
        for (int i = 0; i < LP; i++) {
            slaveSq.data[i] = magMask.data[i] * magMask.data[i];
        }
        final DMatrixRMaj localSumSlave = computeLocalSum(magMask, L, P);
        final DMatrixRMaj localSumSlave2 = computeLocalSum(slaveSq, L, P);

        // Compute mean and std of master
        final double masterMean = ElementMath.mean(magMaster);
        final DMatrixRMaj magMasterCol = magMaster.copy();
        for (int i = 0; i < LP; i++) {
            final double v = magMasterCol.data[i] - masterMean;
            magMasterCol.data[i] = v * v;
        }
        final double masterStd = Math.sqrt(ElementMath.mean(magMasterCol)*LP/(LP - 1));

        // Compute normalized cross-correlation
        DMatrixRMaj ncc = new DMatrixRMaj(twoL - 1, twoP - 1);

        double maxCorr = -999.0f;
        int maxcorrL = 0, maxcorrP = 0;
        for (int l = 0; l < twoL - 1; ++l) {
            for (int p = 0; p < twoP - 1; ++p) {
                final double numerator = (mask2.getReal(l, p) - localSumSlave.get(l, p)*masterMean) / (LP - 1);

                final double a = localSumSlave2.get(l, p);
                final double b = localSumSlave.get(l, p)*localSumSlave.get(l, p) / LP;
                final double c = Math.sqrt((a - b)/(LP - 1));
                final double d = c * masterStd;
                final double denominator = Math.sqrt((localSumSlave2.get(l, p) -
                        localSumSlave.get(l, p)*localSumSlave.get(l, p) / LP) / (LP - 1)) * masterStd;

                if (denominator != 0.0) {
                    ncc.set(l, p, numerator / denominator);
                }

                if (ncc.get(l, p) > maxCorr) {
                    maxCorr = ncc.get(l, p);
                    maxcorrL = l;
                    maxcorrP = p;
                }
            }
        }

        double offsetL = maxcorrL + 1 - L;
        double offsetP = maxcorrP + 1 - P;

        // Estimate shift by oversampling cross-correlation
        if (overSamplingFactor > 1) {
            final int linelo = Math.max(maxcorrL - AccL, 0);
            final int linehi = Math.min(maxcorrL + AccL - 1, twoL - 2);
            final int pixello = Math.max(maxcorrP - AccP, 0);
            final int pixelhi = Math.min(maxcorrP + AccP - 1, twoP - 2);
            Window win3 = new Window(linelo, linehi, pixello, pixelhi);
            final DMatrixRMaj chip = new DMatrixRMaj((int) win3.lines(), (int) win3.pixels());
            LinearAlgebraUtils.setdata(chip, ncc, win3);

            final double[] peak = SarUtils.oversampledPeak(chip, overSamplingFactor, overSamplingFactor);
            if (peak != null) {
                final int offL = (int) peak[0];
                final int offP = (int) peak[1];
                maxCorr = peak[2];

                offsetL = linelo + (double)(offL + 1) / (double) overSamplingFactor - L + 1;
                offsetP = pixello + (double)(offP + 1) / (double) overSamplingFactor - P + 1;
            }
        }

        offset[0] = offsetL;
        offset[1] = offsetP;

        return maxCorr;
    }

    public static DMatrixRMaj computeLocalSum(final DMatrixRMaj magMaster, final int L, final int P) {

        DMatrixRMaj master2 = new DMatrixRMaj(3*L - 1, 3*P - 1);
        Window windef = new Window();
        Window win = new Window(L, 2*L - 1, P, 2*P - 1);
        LinearAlgebraUtils.setdata(master2, win, magMaster, windef);

        double tmp1, tmp2, tmp3;
        DMatrixRMaj s = new DMatrixRMaj(3*L - 1, 3*P - 1);
        for (int l = 0; l < 3*L - 1; ++l) {
            for (int p = 0; p < 3*P - 1; ++p) {
                if (l < 1) {
                    tmp1 = 0;
                } else {
                    tmp1 = s.get(l - 1, p);
                }

                if (p < 1) {
                    tmp2 = 0;
                } else {
                    tmp2 = s.get(l, p - 1);
                }

                if (l < 1 || p < 1) {
                    tmp3 = 0;
                } else {
                    tmp3 = s.get(l - 1, p - 1);
                }

                s.set(l, p, master2.get(l, p) + tmp1 + tmp2 - tmp3);
            }
        }

        DMatrixRMaj localSum = new DMatrixRMaj(2*L - 1, 2*P - 1);
        for (int l = 0; l < 2*L - 1; ++l) {
            for (int p = 0; p < 2*P - 1; ++p) {
                localSum.set(l, p, s.get(l + L, p + P) - s.get(l, p + P) - s.get(l + L, p) + s.get(l, p));
            }
        }

        return localSum;
    }

    public static double crossCorrelateFFT(double[] offset,
                                           DComplexMatrix master, DComplexMatrix mask,
                                           int ovsfactor,
                                           int AccL, int AccP) {
        // Internal variables
        final int L = master.rows;
        final int P = master.columns;
        final int twoL = 2 * L;
        final int twoP = 2 * P;
        final int halfL = L / 2;
        final int halfP = P / 2;

        double offsetL;
        double offsetP;

        // Check input
        if (master.rows != mask.rows || master.columns != mask.columns) {
//            logger.severe("mask, master not same size.");
            throw new IllegalArgumentException("mask, master not same size.");
        }

        if (!(MathUtils.isPower2(L) || MathUtils.isPower2(P))) {
//            logger.severe("mask, master size not power of 2.");
            throw new IllegalArgumentException("mask, master size not power of 2.");
        }

        if (!MathUtils.isPower2(ovsfactor)) {
//            logger.severe("coherencefft factor not power of 2");
            throw new IllegalArgumentException("coherencefft factor not power of 2");
        }

        // Zero mean magnitude images
//        logger.info("Using de-meaned magnitude patches for incoherent cross-correlation");
        DMatrixRMaj magMaster = SarUtils.magnitude(master);
        DMatrixRMaj magMask = SarUtils.magnitude(mask);
        ElementMath.center(magMaster);
        ElementMath.center(magMask);

        // ======
        // (1) Compute cross-products of master/mask
        // Pad with N zeros to prevent periodical convolution
        DComplexMatrix master2 = DComplexMatrix.zeros(twoL, twoP); // initial 0
        DComplexMatrix mask2 = DComplexMatrix.zeros(twoL, twoP); // initial 0

        Window windef = new Window(); // defaults to total matrix
        Window win1 = new Window(0, L - 1, 0, P - 1);
        Window win2 = new Window(halfL, halfL + L - 1, halfP, halfP + P - 1);

        LinearAlgebraUtils.setdata(master2, win1, new DComplexMatrix(magMaster), windef); // zero-mean magnitude
        LinearAlgebraUtils.setdata(mask2, win2, new DComplexMatrix(magMask), windef); // zero-mean magnitude

        // Crossproducts in spectral/space domain
        // Use mask2 to store cross products temporarily
        SpectralUtils.fft2D_inplace(master2);
        SpectralUtils.fft2D_inplace(mask2);

        master2.conji();
        mask2.muli(master2); // corr = conj(M).*S

        // mask2.mmuli(Master2);

        SpectralUtils.invfft2D_inplace(mask2); // real(mask2): cross prod. in space

        // ======
        // (2) compute norms for all shifts
        // ....use tricks to do this efficient
        // ....real(mask2) contains cross-products
        // ....mask2(0,0):mask2(N,N) for shifts = -N/2:N/2
        // ....rest of this matrix should not be used
        // ....Use Master2 to store intensity here in re,im
        master2 = DComplexMatrix.zeros(twoL, twoP); // reset to zeros
        int l, p;
        // --- flipud(fliplr(master^2) in real ---
        // --- mask^2 in imag part; this saves a fft ---
        // --- automatically the real/imag parts contain the norms ---
        for (l = L; l < twoL; ++l) {
            for (p = P; p < twoP; ++p) {
                double realPart = magMaster.get(twoL - 1 - l, twoP - 1 - p);
                double imagPart = magMask.get(l - L, p - P);
                master2.put(l, p, FastMath.pow(realPart, 2), FastMath.pow(imagPart, 2));
            }
        }

        // allocate block for reuse
        DComplexMatrix BLOCK = new DComplexMatrix(twoL, twoP);
        for (l = halfL; l < halfL + L; ++l)
            for (p = halfP; p < halfP + P; ++p)
                BLOCK.put(l, p, 1, 0);
        SpectralUtils.fft2D_inplace(BLOCK);
        BLOCK.conji();

        // Compute the cross-products, i.e., the norms for each shift ---
        // Master2(0,0):Master2(N,N) for shifts = -N/2:N/2
        SpectralUtils.fft2D_inplace(master2);

        master2.muli(BLOCK);

        SpectralUtils.invfft2D_inplace(master2);// real(Master2): powers of master; imag(Master2): mask

        // ======
        // (3) find maximum correlation at pixel level
        DMatrixRMaj Covar = new DMatrixRMaj(L + 1, P + 1);// correlation for each shift

        double maxCorr = -999.0f;
        long maxcorrL = 0;// local index in Covar of maxCorr
        long maxcorrP = 0;// local index in Covar of maxCorr

        for (l = 0; l <= L; ++l) { // all shifts
            for (p = 0; p <= P; ++p) {// all shifts
                Covar.set(l, p, mask2.getReal(l, p) / Math.sqrt(master2.getReal(l, p) * master2.getImag(l, p)));
                if (Covar.get(l, p) > maxCorr) {
                    maxCorr = Covar.get(l, p);
                    maxcorrL = l;// local index in Covar of maxCorr
                    maxcorrP = p;// local index in Covar of maxCorr
                }
            }
        }

        offsetL = -halfL + maxcorrL; // update by reference
        offsetP = -halfP + maxcorrP; // update by reference
//        logger.info("Pixel level offset:     " + offsetL + ", " + offsetP + " (corr=" + maxCorr + ")");

        // ======
        // (4) oversample to find peak sub-pixel
        // Estimate shift by oversampling estimated correlation
        if (ovsfactor > 1) {
            // --- (4a) get little chip around max. corr, if possible ---
            // --- make sure that we can copy the data ---
            if (maxcorrL < AccL) {
//                logger.info("Careful, decrease AccL or increase winsizeL");
                maxcorrL = AccL;
            }
            if (maxcorrP < AccP) {
//                logger.info("Careful, decrease AccP or increase winsizeP");
                maxcorrP = AccP;
            }
            if (maxcorrL > (L - AccL)) {
//                logger.info("Careful, decrease AccL or increase winsizeL");
                maxcorrL = L - AccL;
            }
            if (maxcorrP > (P - AccP)) {
//                logger.info("Careful, decrease AccP or increase winsizeP");
                maxcorrP = P - AccP;
            }

            Window win3 = new Window(maxcorrL - AccL, maxcorrL + AccL - 1, maxcorrP - AccP, maxcorrP + AccP - 1);

            final DMatrixRMaj chip = new DMatrixRMaj((int) win3.lines(), (int) win3.pixels()); // construct as part
            LinearAlgebraUtils.setdata(chip, Covar, win3);

            // (4b) oversample chip to obtain sub-pixel max : here I can also fit the PolyNomial - much faster!

            final double[] peak = SarUtils.oversampledPeak(chip, ovsfactor, ovsfactor);
            if (peak != null) {
                final int offL = (int) peak[0];
                final int offP = (int) peak[1];
                maxCorr = peak[2];

                offsetL = -halfL + maxcorrL - AccL + (double) offL / (double) ovsfactor;
                offsetP = -halfP + maxcorrP - AccP + (double) offP / (double) ovsfactor;
            }

//            logger.info("Oversampling factor: " + ovsfactor);
//            logger.info("Sub-pixel level offset: " + offsetL + ", " + offsetP + " (corr=" + maxCorr + ")");
//            logger.info("Sub-pixel level offset: " + offsetL + ", " + offsetP + " (corr=" + maxCorr + ")");
        }

        offset[0] = offsetL;
        offset[1] = offsetP;

        return maxCorr;
    }


    public static double crossCorrelateSPACE(double[] offset,
                                      DComplexMatrix master, DComplexMatrix mask,
                                      final int AccL, final int AccP, final int osFactor) {
        // Internal variables
        final int L = master.rows;
        final int P = master.columns;
        // final int AccL = fineinput.AccL;
        // final int AccP = fineinput.AccP;
        final int factor = osFactor;

        // Select parts of master/slave
        final int MasksizeL = L - 2 * AccL;
        final int MasksizeP = P - 2 * AccP;

        // offset
        double offsetL;
        double offsetP;

        // ______ Check input ______
        if (!MathUtils.isPower2(AccL) || !MathUtils.isPower2(AccP)) {
            logger.severe("AccL should be power of 2 for oversampling.");
            throw new IllegalArgumentException("AccL should be power of 2 for oversampling.");
        }
        if (MasksizeL < 4 || MasksizeP < 4) {
            logger.severe("Correlationwindow size too small (<4; size= FC_winsize-2*FC_Acc).");
            throw new IllegalArgumentException("Correlationwindow size too small (<4; size= FC_winsize-2*FC_Acc).");
        }

        // ______Shift center of Slave over Master______
        Window winmask = new Window(AccL, AccL + MasksizeL - 1, AccP, AccP + MasksizeP - 1);
        DMatrixRMaj coher = new DMatrixRMaj(2 * AccL, 2 * AccP); // store result

        // 1st element: shift==AccL
        Window windef = new Window(); // defaults to total

        DMatrixRMaj magMask = SarUtils.magnitude(mask); // magnitude
        ElementMath.center(magMask); // subtract mean
        DMatrixRMaj Mask2 = new DMatrixRMaj((int) winmask.lines(), (int) winmask.pixels());
        LinearAlgebraUtils.setdata(Mask2, magMask, winmask); // construct as part
        double normmask = 0.0; // squared 2-norm
        for (int i = 0; i < Mask2.getNumElements(); i++) {
            normmask += Mask2.data[i] * Mask2.data[i];
        }
        DMatrixRMaj Master2 = new DMatrixRMaj(MasksizeL, MasksizeP);
        DMatrixRMaj magMaster = SarUtils.magnitude(master);
        ElementMath.center(magMaster);
        Window winmaster = new Window();
        for (int i = 0; i < 2 * AccL; i++) {
            winmaster.linelo = i;
            winmaster.linehi = i + MasksizeL - 1;
            for (int j = 0; j < 2 * AccP; j++) {
                winmaster.pixlo = j;
                winmaster.pixhi = j + MasksizeP - 1;
                LinearAlgebraUtils.setdata(Master2, windef, magMaster, winmaster);
                // ______Coherence for this position______
                double cohs1s2 = 0.;
                double cohs1s1 = 0.;
                for (int k = 0; k < MasksizeL; k++) {
                    for (int l = 0; l < MasksizeP; l++) {
                        cohs1s2 += (Master2.get(k, l) * Mask2.get(k, l));
                        cohs1s1 += FastMath.pow(Master2.get(k, l), 2);
                    }
                }
                coher.set(i, j, cohs1s2 / Math.sqrt(cohs1s1 * normmask)); // [-1 1]
            }
        }

        // Correlation in space domain
        final DMatrixRMaj coher8 = SarUtils.oversample(new DComplexMatrix(coher), factor, factor).real();

        final int[] coher8Max = DMatrixUtils.argmaxColumnMajor(coher8);

        int offL = coher8Max[0];
        int offP = coher8Max[1];
        final double macCorr = coher8.get(offL, offP);
        offsetL = AccL - offL / (double) (factor);
        offsetP = AccP - offP / (double) (factor);

        logger.info("Oversampling factor: " + factor);
        logger.info("Sub-pixel level offset: " + offsetL + ", " + offsetP + " (corr=" + macCorr + ")");

        offset[0] = offsetL;
        offset[1] = offsetP;

        return macCorr;
    }
}
