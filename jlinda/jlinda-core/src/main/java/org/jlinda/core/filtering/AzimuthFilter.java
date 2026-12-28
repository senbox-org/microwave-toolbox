package org.jlinda.core.filtering;

import org.esa.snap.core.util.SystemUtils;
import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.jlinda.core.SLCImage;
import org.jlinda.core.Window;
import org.jlinda.core.utils.DMatrixUtils;
import org.jlinda.core.utils.LinearAlgebraUtils;
import org.jlinda.core.utils.SpectralUtils;
import org.jlinda.core.utils.WeightWindows;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.util.logging.Logger;

/**
 * User: pmar@ppolabs.com
 * Date: 4/8/11
 * Time: 5:01 PM
 */
public class AzimuthFilter extends SlcDataFilter {

    static Logger logger = SystemUtils.LOG;

    SLCImage metadata1;

    private long nRows;
    private long nCols;

    private double PRF;               // pulse repetition freq. [Hz]
    private double ABW;  // azimuth band width [Hz]

    // TODO: for now hardcoded!
    private double hammingAlpha;
    private boolean doHamming;
    //    private double hammingAlpha = filtAziInput.getHammingAlpha();

    private boolean variableFilter = false;

    private float deltaF;
    private float freq;
    private double rsr2x;

    private Window absTile = new Window();

    DMatrixRMaj filterVector;

    // constant filter: one weight per row (azimuth frequency), the same for every column
    private DMatrixRMaj rowFilter;


    public AzimuthFilter() {
    }

    public DMatrixRMaj getFilterVector() {
        return filterVector;
    }

    public void setHammingAlpha(double hammingAlpha) {
        this.hammingAlpha = hammingAlpha;
        doHamming = (hammingAlpha < 0.9999);
    }

    public void setVariableFilter(boolean variableFilter) {
        this.variableFilter = variableFilter;
    }

    public AzimuthFilter(SLCImage master, SLCImage slave, DComplexMatrix data, Window tileWindow) {

        this.setMetadata(master);
        this.setMetadata1(slave);
        this.setData(data);
        this.setTile(tileWindow);
        defineParameters();

    }

    public void setMetadata1(SLCImage metadata1) {
        this.metadata1 = metadata1;
    }

    public void defineParameters() {

        // declare filter matrix
        nRows = data.rows;
        nCols = data.columns;
        filter = new DMatrixRMaj((int) nRows, (int) nCols); // filter
        rowFilter = null;

        // define absolute coordinates
        setAbsTile(tile);

        PRF = metadata.getPRF();
        ABW = metadata.getAzimuthBandwidth();
        deltaF = (float) (PRF / nRows);
        freq = (float) (-PRF / 2.0);
        rsr2x = metadata.getRsr2x();
    }

    private void setAbsTile(Window win) {
        absTile.linelo = metadata.getCurrentWindow().linelo + win.linelo;
        absTile.linehi = metadata.getCurrentWindow().linelo + nRows - 1;
        absTile.pixlo = metadata.getCurrentWindow().pixlo + win.pixlo;
        absTile.pixhi = metadata.getCurrentWindow().pixlo + nCols - 1;
    }

    @Override
    public void defineFilter() {

        if ((metadata.doppler.isF_DC_const() && metadata1.doppler.isF_DC_const()) || !variableFilter) {
            defineConstFilter();
        } else {
            defineVariableFilter();
        }
    }

    @Override
    public void applyFilter() {

        SpectralUtils.fft_inplace(data, 1);

        if (rowFilter != null) {
            // FILTERED = diag(FILTER) * SLCIMAGE: scale each row (azimuth frequency) by its weight
            final double[] d = data.data;
            final int cols = data.columns;
            for (int r = 0; r < data.rows; r++) {
                final double w = rowFilter.data[r];
                for (int k = 2 * r * cols, end = 2 * (r + 1) * cols; k < end; k++) {
                    d[k] *= w;
                }
            }
        } else {
            // variable filter: one weight per element
            data.muli(filter);
        }

        SpectralUtils.invfft_inplace(data, 1);

    }

    private void defineConstFilter() {

//        logger.info("Filtering data by same fDC for each column.");
//        double fDC_m = metadata.doppler.getF_DC_a0();      // zero doppler freq. [Hz]
//        double fDC_s = metadata1.doppler.getF_DC_a0();       // zero doppler freq. [Hz]
        double fDC_m = metadata.doppler.getF_DC_const();   // const doppler freq. [Hz]
        double fDC_s = metadata1.doppler.getF_DC_const();  // const doppler freq. [Hz]

//        logger.info("Using constant dopplers for filtering");
//        logger.info("-------");
//        logger.info("Image #1 fDC: " + fDC_m);
//        logger.info("Image #2 fDC: " + fDC_s);
//        logger.info("-------");

        double fDC_mean = 0.5 * (fDC_m + fDC_s);   // mean doppler centroid freq.
        double ABW_new = Math.max(1.0, 2.0 * (0.5 * ABW - Math.abs(fDC_m - fDC_mean)));       // new bandwidth>1.0

        //logger.info("New Azimuth Bandwidth: " + ABW_new + " [Hz]");
        //logger.info("New central frequency: " + fDC_mean + " [Hz]");

        DMatrixRMaj freqAxis = defineFrequencyAxis(nRows, freq, deltaF);

        final double offset = 0.5;
        rowFilter = columnFilterHamming(freqAxis, fDC_m, fDC_mean, ABW_new, offset);
        filter = null;

    }

    private void defineVariableFilter() {

//        if (nCols != metadata.getCurrentWindow().pixels())
        //if (nCols != absTile.pixels())
        //    logger.warning("this will crash, nRows input matrix not ok...");

        // Compute fDC_master, fDC_slave for all columns
        // Create axis to evaluate fDC polynomial for master/slave
        // fDC(column) = fdc_a0 + fDC_a1*(col/RSR) + fDC_a2*(col/RSR)^2
        // fDC = y = Ax
        // Capitals indicate matrices (FDC_M <-> fDC_m)
        //logger.info("Filtering data by evaluated polynomial fDC for each column.");


        // TODO: possible bug, different tiling is NEST : here buffer over the full range line!
        DMatrixRMaj xAxis = defineAxis(absTile.pixlo, absTile.pixhi, rsr2x / 2.0, 0);
//        DMatrixRMaj xAxis = defineAxis(metadata.getCurrentWindow().pixlo, metadata.getCurrentWindow().pixhi, metadata.getRsr2x() / 2.0, 0);
//        DMatrixRMaj xAxis = defineAxis(metadata.getCurrentWindow().pixlo, metadata.getCurrentWindow().pixhi, metadata.getRsr2x() / 2.0);
        DMatrixRMaj fDC_Master = defineDopplerAxis(metadata, xAxis);

        // redefine xAxis with different scale factor
        xAxis = defineAxis(absTile.pixlo, absTile.pixhi, rsr2x / 2.0, metadata1.getCoarseOffsetP());
        DMatrixRMaj fDC_Slave = defineDopplerAxis(metadata1, xAxis);

        //logger.info("Dumping matrices fDC_m, fDC_s (__DEBUG defined)");
        //logger.info("fDC_m: " + fDC_Master.toString());
        //logger.info("fDC_s: " + fDC_Slave.toString());

        // Axis for filter in frequencies
        // use fft properties to shift...
        DMatrixRMaj frequencyAxis = defineFrequencyAxis(nRows, freq, deltaF);
        DMatrixRMaj filterVector; // filter per column

        /// design a filter
        double fDC_m;   // zero doppler freq. [Hz]
        double fDC_s;   // zero doppler freq. [Hz]
        double fDC_mean;// mean doppler centroid freq.
        double ABW_new; // new bandwidth > 1.0
        final double offset = 0;

        for (long i = 0; i < nCols; ++i) {

            fDC_m = fDC_Master.get(0, (int) i);
            fDC_s = fDC_Slave.get(0, (int) i);
            fDC_mean = 0.5 * (fDC_m + fDC_s);
            ABW_new = Math.max(1.0, 2.0 * (0.5 * ABW - Math.abs(fDC_m - fDC_mean)));

            if (doHamming) {
                filterVector = columnFilterHamming(frequencyAxis, fDC_m, fDC_mean, ABW_new, offset);
            } else {
                filterVector = columnFilterRect(frequencyAxis, fDC_mean, ABW_new, offset);
            }

            DMatrixUtils.putColumn(this.filter, (int) i, filterVector);   // store filter Vector in filter Matrix

        } // foreach column

    }

    private DMatrixRMaj columnFilterHamming(final DMatrixRMaj frequencyAxis, final double fDC_m, final double fDC_mean, final double ABW_new, final double offset) {

//        DMatrixRMaj filterVector;

        DMatrixRMaj inVerseHamming = WeightWindows.inverseHamming(frequencyAxis, ABW, PRF, hammingAlpha);

        // Shift this circular by myshift pixels
        long myShift = (long) (Math.rint((nRows * fDC_m / PRF) + offset)); // round
        LinearAlgebraUtils.wshift_inplace(inVerseHamming, (int) -myShift);    // center at fDC_m

        // Newhamming is scaled and centered around new mean
        myShift = (long) (Math.rint((nRows * fDC_mean / PRF) + offset));                   // round
        filterVector = WeightWindows.hamming(frequencyAxis, ABW_new, PRF, hammingAlpha); // fftshifted
        LinearAlgebraUtils.wshift_inplace(filterVector, (int) -myShift);                      // center at fDC_mean
        CommonOps_DDRM.elementMult(filterVector, inVerseHamming);

        SpectralUtils.ifftshift_inplace(filterVector);           // fftsh works on data!
        return filterVector;

    }

    private DMatrixRMaj columnFilterRect(DMatrixRMaj frequencyAxis, double fDC_mean, double ABW_new, double offset) {
//        DMatrixRMaj filterVector;
        long myShift = (long) (Math.rint((nRows * fDC_mean / PRF) + offset));   // round
        final DMatrixRMaj scaledAxis = new DMatrixRMaj(frequencyAxis.numRows, frequencyAxis.numCols);
        CommonOps_DDRM.divide(frequencyAxis, ABW_new, scaledAxis);              // copy: the axis is shared by all columns
        filterVector = WeightWindows.rect(scaledAxis);                          // fftshifted
        LinearAlgebraUtils.wshift_inplace(filterVector, (int) -myShift);        // center at fDC_mean
        SpectralUtils.ifftshift_inplace(filterVector);                          // fftsh works on data!
        return filterVector;
    }


    private static DMatrixRMaj defineAxis(final long min, final long max, final double scale, int offset) {
        DMatrixRMaj xAxis = new DMatrixRMaj(1, (int) max);  // lying
        for (long i = min; i <= max; ++i)
            xAxis.set(0, (int) (i - min), (i - 1.0 + offset) / (scale));
//        xAxis.divi(scale / 2.0);
        return xAxis;
    }

    private DMatrixRMaj defineFrequencyAxis(final long size, final double freq, final double deltaF) {
        DMatrixRMaj frequencyAxis = new DMatrixRMaj(1, (int) size);
        for (int i = 0; i < size; ++i)
            frequencyAxis.set(0, i, freq + (i * deltaF)); // [-fr:df:fr-df]
        return frequencyAxis;
    }

    // doppler progression of image over input axis
    private static DMatrixRMaj defineDopplerAxis(SLCImage master, DMatrixRMaj xAxis) {
        final double a0 = master.doppler.getF_DC_a0();
        final double a1 = master.doppler.getF_DC_a1();
        final double a2 = master.doppler.getF_DC_a2();
        final DMatrixRMaj fDC_Master = new DMatrixRMaj(xAxis.numRows, xAxis.numCols);
        for (int i = 0; i < xAxis.getNumElements(); i++) {
            final double x = xAxis.data[i];
            fDC_Master.data[i] = x * a1 + a0 + Math.pow(x, 2) * a2;
        }
        return fDC_Master;
    }

/*
    private static DMatrixRMaj invertHamming(DMatrixRMaj hammingAlpha, long nRows) {
        for (long ii = 0; ii < nRows; ++ii)
            hammingAlpha.put(0, (int) ii, (float) (1.0 / hammingAlpha.get(0, (int) ii)));
        return hammingAlpha;
    }
*/


/*
    private DMatrixRMaj temp(double fDC_m, double fDC_mean, double ABW_new, DMatrixRMaj freqAxis, final double offset) {

        DMatrixRMaj filterVector;

        if (doHamming) {
            // ______ NOT a good implementation for per col., cause wshift *AND* fftshift.
            // ______ DE-weight spectrum at centered at fDC_m ______
            // ______ spectrum should be periodic! (use wshift) ______
            DMatrixRMaj inverseHamming = WeightWindows.inverseHamming(freqAxis, ABW, PRF, hammingAlpha);

            // ______ Shift this circular by myshift pixels ______
            int myshift = (int) (((nRows * fDC_m / PRF) + offset));  // round

            LinearAlgebraUtils.wshift_inplace(inverseHamming, -myshift);          // center at fDC_m


            // ______ Newhamming is scaled and centered around new mean ______
            myshift = (int)(((nRows * fDC_mean / PRF) + offset));             // round
            filterVector = WeightWindows.hamming(freqAxis,ABW_new, PRF, hammingAlpha);         // fftshifted
            LinearAlgebraUtils.wshift_inplace(filterVector, -myshift);

            filterVector.mmuli(inverseHamming);

        } else {
            int myshift = (int)(((nRows * fDC_mean / PRF) + offset));       // round

            filterVector = WeightWindows.rect(freqAxis.divi(ABW_new));
            LinearAlgebraUtils.wshift_inplace(filterVector, -myshift);
        }
        return filterVector;
    }
*/


//    /**
//     * azimuthfilter
//     * Loop over whole master and slave image and filter out
//     * part of the spectrum that is not common.
//     * Only do zero doppler freq. offset.
//     * do not use a polynomial from header for now.
//     * (next we will, but assume image are almost coreg. in range,
//     * so f_dc polynomial can be eval. same)
//     * Per block in azimuth [1024] use a certain overlap with the
//     * next block so that same data is partially used for spectrum
//     * (not sure if this is requried).
//     * Filter is composed of: DE-hammingAlpha, RE-hammingAlpha (for correct
//     * new nRows and center of the spectrum).
//     * Trick in processor.c: First call routine as:
//     * (generalinput,filtaziinput,master,slave)
//     * in order to process the master, and then as:
//     * (generalinput,filtaziinput,slave,master)
//     * to filter the slave slc image.
//     */
//    public static void azimuthfilter(final todo_classes.inputgeneral generalinput,
//                                     final todo_classes.input_filtazi fitaziinput,
//                                     SLCImage master, // not const, fdc possibly reset here?
//                                     SLCImage slave) {
//
//
//    }

}
