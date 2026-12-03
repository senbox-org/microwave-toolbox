package org.jlinda.core.filtering;

import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.jlinda.core.Window;
import org.jlinda.core.utils.DMatrixUtils;
import org.jlinda.core.utils.ElementMath;
import org.jlinda.core.utils.LinearAlgebraUtils;
import org.jlinda.core.utils.SarUtils;
import org.jlinda.core.utils.SpectralUtils;
import org.jlinda.core.utils.WeightWindows;
import org.jlinda.core.utils.complex.DComplex;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.*;

import static org.jlinda.core.io.DataReader.readCplxFloatData;
import static org.jlinda.core.io.DataReader.readFloatData;

/**
 * User: pmar@ppolabs.com
 * Date: 6/8/11
 * Time: 12:04 PM
 */
@Ignore
public class PhaseFilterTest {

    private static final String testDirectoryGoldstein = "/d2/etna/etna_test/phaseFiltTest/goldstein/";
    private static final String testDirectorySpectral = "/d2/etna/etna_test/phaseFiltTest/spectral/";
    private static final String testDirectorySpatial = "/d2/etna/etna_test/phaseFiltTest/spatialconv/";
    private static final double DELTA_01 = 1e-01;
    private static final double DELTA_03 = 1e-03;
    private static final double DELTA_005 = 5e-01;
    private DMatrixRMaj kernel2d;

    //private static Logger initLog() {
    //    String filePathToLog4JProperties = "log4j.properties";
    //    Logger logger = logger.getLogger(PhaseFilterUtils.class);
    //    PropertyConfigurator.configure(filePathToLog4JProperties);
    //    return logger;
    //}

    @BeforeClass
    public static void setUp() {
        //initLog();
    }


    @Test
    public void testGoldstein_no_smoothing() throws Exception {

        // load input data
        // master data
        String cplxDataFileName = testDirectoryGoldstein + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 32, 512);

        String cplxDataFilteredFileName = testDirectoryGoldstein + "data_filtered.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 32, 512);

        double[] smoothKernel = null;
        float alpha = (float) 0.5;
        int overlap = 12;
        DComplexMatrix cplxDataFilt_ACTUAL = PhaseFilterUtils.goldstein(cplxData, alpha, overlap, smoothKernel);

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_01);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_01);

    }

    @Test
    public void testGoldstein_with_smoothing() throws Exception {

        // load input data
        // master data
        String cplxDataFileName = testDirectoryGoldstein + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 32, 512);

        String cplxDataFilteredFileName = testDirectoryGoldstein + "data_filtered_smooth.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 32, 512);

        double[] smoothKernel = {0.2, 0.2, 0.2, 0.2, 0.2};
        float alpha = (float) 0.5;
        int overlap = 12;
        DComplexMatrix cplxDataFilt_ACTUAL = PhaseFilterUtils.goldstein(cplxData, alpha, overlap, smoothKernel);

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_01);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_01);

    }

/*
    @Test
    public void testPhaseFilterClass() throws Exception {

        // load input data
        // master data
        String cplxDataFileName = testDirectoryGoldstein + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 32, 512);

        String cplxDataFilteredFileName = testDirectoryGoldstein + "data_filtered_smooth.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 32, 512);

        String method = "goldstein";
        double[] kernelArray = new double[]{0.2, 0.2, 0.2, 0.2, 0.2};
        float alpha = (float) 0.5;
        int overlap = 1;
        int blockSize = 32;
        PhaseFilter phaseFilter = new PhaseFilter(method, cplxData, blockSize, overlap, kernelArray, alpha);
        phaseFilter.filter();

        DComplexMatrix cplxDataFilt_ACTUAL = phaseFilter.getData();

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_01);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_01);

    }
*/

    @Before
    public void setUpFilterKernel2d() {

        final int blockSize = 32;
        final DMatrixRMaj ones = DMatrixUtils.ones(1, blockSize);
        final DMatrixRMaj hammingWind = DMatrixUtils.column(WeightWindows.hamming(blockSize));
        kernel2d = DMatrixUtils.mmul(hammingWind, ones);
        kernel2d = CommonOps_DDRM.elementMult(kernel2d, DMatrixUtils.transpose(kernel2d), null);
    }

    @Test
    public void TestArrangingKernel() throws Exception {

        final int scalefactor = 1;
        DMatrixRMaj arrangedKernel2d_ACTUAL = PhaseFilterUtils.arrangeKernel2d(kernel2d, scalefactor);

        String kernel2dFileName = testDirectorySpectral + "kernel2d.r4.swap";
        float[][] arrangedKernel2d_EXPECTED = readFloatData(kernel2dFileName, 32, 32);

        Assert.assertArrayEquals(flatten(arrangedKernel2d_EXPECTED), toFloat(arrangedKernel2d_ACTUAL), (float) DELTA_01);

    }

    @Test
    public void testSpectral() throws Exception {

        // load input data
        String cplxDataFileName = testDirectorySpectral + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 32, 512);

        String cplxDataFilteredFileName = testDirectorySpectral + "data_filtered.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 32, 512);

        int overlap = 12;
        DComplexMatrix cplxDataFilt_ACTUAL = PhaseFilterUtils.spectralfilt(cplxData, kernel2d, overlap);

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_005);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_005);

    }


    @Test
    public void testSpatialConvFilter() throws Exception {

        String kernelFileName = testDirectorySpatial + "kernel2d.cr4.swap";
        DComplexMatrix kernel2d_EXPECTED = readCplxFloatData(kernelFileName, 128, 128);

        final double[] kernel = {0.2, 0.2, 0.2, 0.2, 0.2};
        DMatrixRMaj kernel2d = PhaseFilterUtils.constructRectKernel(128, kernel);

        DComplexMatrix kernel2d_ACTUAL = new DComplexMatrix(kernel2d);
        SpectralUtils.fft2D_inplace(kernel2d_ACTUAL);
        kernel2d_ACTUAL.conji();

        Assert.assertArrayEquals(kernel2d_EXPECTED.real().data, kernel2d_ACTUAL.real().data, DELTA_03);
        Assert.assertArrayEquals(kernel2d_EXPECTED.imag().data, kernel2d_ACTUAL.imag().data, DELTA_03);

    }

    @Test
    public void testSpatialConv() throws Exception {

        // load input data
        String cplxDataFileName = testDirectorySpatial + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 128, 512);

        String cplxDataFilteredFileName = testDirectorySpatial + "data_filtered.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 128, 512);

        final double[] kernel = {0.2, 0.2, 0.2, 0.2, 0.2};
        DMatrixRMaj kernel2d = PhaseFilterUtils.constructRectKernel(128, kernel);

        DComplexMatrix kernel2d_ACTUAL = new DComplexMatrix(kernel2d);
        SpectralUtils.fft2D_inplace(kernel2d_ACTUAL);
        kernel2d_ACTUAL.conji();

        int overlap = 2;

        DComplexMatrix cplxDataFilt_ACTUAL = PhaseFilterUtils.convbuffer(cplxData, kernel2d_ACTUAL, overlap);

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_01);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_01);

    }
    @Test
    public void testGoldstein_2D_no_smoothing() throws Exception {

        // load input data
        // master data
        String cplxDataFileName = testDirectoryGoldstein + "data_input.cr4.swap";
        DComplexMatrix cplxData = readCplxFloatData(cplxDataFileName, 32, 512);

        String cplxDataFilteredFileName = testDirectoryGoldstein + "data_filtered.cr4.swap";
        DComplexMatrix cplxDataFilt_EXPECTED = readCplxFloatData(cplxDataFilteredFileName, 32, 512);

        double[] smoothKernel = null;
        float alpha = (float) 0.5;
        int overlap = 12;
        int blockSize = 32;
        DComplexMatrix cplxDataFilt_ACTUAL = goldstein_2D(cplxData, alpha, blockSize, overlap, smoothKernel);

        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.real().data, cplxDataFilt_ACTUAL.real().data, DELTA_01);
        Assert.assertArrayEquals(cplxDataFilt_EXPECTED.imag().data, cplxDataFilt_ACTUAL.imag().data, DELTA_01);

    }

    public static DComplexMatrix goldstein_2D(
            final DComplexMatrix data,
            final float alpha,
            final int blockSize,
            final int overlap,
            final double[] smoothKernel) { // lying down

        // ______ Allocate output matrix ______
        final int nLines = data.rows;
        final int nPixels = data.columns;

        final DComplexMatrix dataFilt = new DComplexMatrix(nLines, nPixels); // output

        // ______ Get block from buffer ______
        // initial values for range
        final int numOut = blockSize - (2 * overlap);   // number of output pixels

        int data_PixLo = 0;                          // index in DATA to get 1st block
        int data_PixHi = blockSize - 1;                 // index in DATA to get 1st block
        int outBlock_PixLo = 0;                      // index in BLOCK (only 1st block)
        int outBlock_PixHi = blockSize - 1 - overlap;   // index in BLOCK (except last block)
        int outFilt_PixLo = outBlock_PixLo;          // index in FILTERED (1st block)
        int outFilt_PixHi = outBlock_PixHi;          // index in FILTERED

        // inital values for azimuth
        int data_LinLo = 0;                          // index in DATA to get 1st block
        int data_LinHi = blockSize - 1;                 // index in DATA to get 1st block
        int outBlock_LinLo = 0;                      // index in BLOCK (only 1st block)
        int outBlock_LinHi = blockSize - 1 - overlap;   // index in BLOCK (except last block)
        int outFilt_LinLo = outBlock_LinLo;          // index in FILTERED (1st block)
        int outFilt_LinHi = outBlock_LinHi;          // index in FILTERED

        boolean lastAzimuthLine = false;          // only just started...
        boolean lastBlockInRange = false;          // only just started...

        // smoothing parameters
        boolean doSmooth;
        int smooth = 0;   // half block nLines, odd kernel
        DComplexMatrix kernel2D = null;

        // note that int floors division
        try {
            smooth = smoothKernel.length / 2;
            doSmooth = (smooth != 0);
        } catch (Exception e) {
            doSmooth = false;
        }

        if (doSmooth) {
            kernel2D = constructSmoothingKernel(smoothKernel, blockSize, smooth);
        }

        DMatrixRMaj amplitude;



        int j = 0;
        while (j < nLines) {

            // check if we are doing the last block along range
            if (data_LinHi >= nLines - 1) {
                lastAzimuthLine = true;
                data_LinHi = nLines - 1;                        // prevent reading after file
                data_LinLo = data_LinHi - blockSize + 1;        // but make sure SIZE pixels are read
                outFilt_LinHi = data_LinHi;                     // index in FILTERED 2b written
                outBlock_LinHi = blockSize - 1;                 // write all to the end
                outBlock_LinLo = outBlock_LinHi - (outFilt_LinHi - outFilt_LinLo + 1) + 1;
            }

            int counter = 1;
            int i = 0;
            while (i < nPixels) {

                // check if we are doing the last block along range
                if (data_PixHi >= nPixels - 1) {
                    lastBlockInRange = true;
                    data_PixHi = nPixels - 1;                   // prevent reading after file
                    data_PixLo = data_PixHi - blockSize + 1;       // but make sure SIZE pixels are read
                    outFilt_PixHi = data_PixHi;                 // index in FILTERED 2b written
                    outBlock_PixHi = blockSize - 1;                // write all to the end
                    outBlock_PixLo = outBlock_PixHi - (outFilt_PixHi - outFilt_PixLo + 1) + 1;
                }

                // set data windows
                Window winData = new Window(data_LinLo, data_LinHi, data_PixLo, data_PixHi);
                Window winBlock = new Window(outBlock_LinLo, outBlock_LinHi, outBlock_PixLo, outBlock_PixHi);
                Window winFiltered = new Window(outFilt_LinLo, outFilt_LinHi, outFilt_PixLo, outFilt_PixHi);

//                System.out.println("Data: " + winData.toString());
//                System.out.println("Block: " + winBlock.toString());
//                System.out.println("Filtered: " + winFiltered.toString());
//                System.out.println("Counter:" + counter++);
//                System.out.println("-=-----------");

                DComplexMatrix block = new DComplexMatrix((int) winData.lines(), (int) winData.pixels());


                // Construct BLOCK as part of DATA
                LinearAlgebraUtils.setdata(block, data, winData);

                // Get spectrum/amplitude/smooth/filter ______
                SpectralUtils.fft2D_inplace(block);
                amplitude = SarUtils.magnitude(block);

                // ______ use FFT's for convolution with rect ______
                if (doSmooth)
                    amplitude = PhaseFilterUtils.smooth(amplitude, kernel2D);

                double maxAmplitude = CommonOps_DDRM.elementMax(amplitude);

                final double goldThresh = 1e-20;
                if (maxAmplitude > goldThresh) { // how reliable this threshold is?
                    CommonOps_DDRM.divide(amplitude, maxAmplitude);
                    ElementMath.powi(amplitude, alpha);
                    LinearAlgebraUtils.dotmult_inplace(block, new DComplexMatrix(amplitude));
                }

                SpectralUtils.invfft2D_inplace(block);

                // ______ Set correct part that is filtered in output matrix ______
                LinearAlgebraUtils.setdata(dataFilt, winFiltered, block, winBlock);

                if (!lastBlockInRange) {
                    // ______ Update indexes in matrices, will be corrected for last block ______
                    data_PixLo += numOut;                       // next block
                    data_PixHi += numOut;                       // next block
                    outBlock_PixLo = overlap;                   // index in block, valid for all middle blocks
                    outFilt_PixLo = outFilt_PixHi + 1;          // index in FILTERED, next range line
                    outFilt_PixHi = outFilt_PixLo + numOut - 1; // index in FILTERED
                } else {
                    data_PixLo = 0;                          // index in DATA to get 1st block
                    data_PixHi = blockSize - 1;                 // index in DATA to get 1st block
                    outBlock_PixLo = 0;                      // index in BLOCK (only 1st block)
                    outBlock_PixHi = blockSize - 1 - overlap;   // index in BLOCK (except last block)
                    outFilt_PixLo = outBlock_PixLo;          // index in FILTERED (1st block)
                    outFilt_PixHi = outBlock_PixHi;          // index in FILTERED
                    break;
                }
                i++;
            }

            if (lastAzimuthLine && lastBlockInRange) {
                break;
            }
            // ______ Update indexes in matrices, will be corrected for last block ______
            data_LinLo += numOut;                       // next block
            data_LinHi += numOut;                       // next block
            outBlock_LinLo = overlap;                   // index in block, valid for all middle blocks
            outFilt_LinLo = outFilt_LinHi + 1;          // index in FILTERED, next range line
            outFilt_LinHi = outFilt_LinLo + numOut - 1; // index in FILTERED

            j++;
        }
        return dataFilt;
    }


    private static DComplexMatrix constructSmoothingKernel(double[] inKernel, int nLines, int smooth) {

        DComplexMatrix kernel2D = null;
        DComplexMatrix kernel1D = new DComplexMatrix(1, nLines);             // init to zeros

        for (int ii = -smooth; ii <= smooth; ++ii) {// 1d kernel function of block
            int tmpValue_1 = (ii + nLines) % nLines;
            int tmpValue_2 = ii + smooth;// used to be ii-SMOOTH: wrong
            kernel1D.put(0, tmpValue_1, new DComplex(inKernel[tmpValue_2]));
        }

        kernel2D = LinearAlgebraUtils.matTxmat(kernel1D, kernel1D);
        SpectralUtils.fft2D_inplace(kernel2D);  // should be real sinc

        return kernel2D;
    }

    public static DMatrixRMaj constructRectKernel(final int size, final double[] kernel) {
        final int overlapLines = (int) Math.floor(kernel.length / 2.);
        // ______ 1d kernel function ______
        final DMatrixRMaj kernel1d = new DMatrixRMaj(1, size); // init to zeros
        for (int ii = -overlapLines; ii <= overlapLines; ++ii) {
            kernel1d.set(0, (ii + size) % size, kernel[ii + overlapLines]);
        }
        return LinearAlgebraUtils.matTxmat(kernel1d, kernel1d);
    }

    private static float[] toFloat(DMatrixRMaj m) {
        final float[] out = new float[m.getNumElements()];
        for (int i = 0; i < out.length; i++) {
            out[i] = (float) m.data[i];
        }
        return out;
    }

    private static float[] flatten(float[][] a) {
        final int cols = a.length == 0 ? 0 : a[0].length;
        final float[] out = new float[a.length * cols];
        for (int r = 0; r < a.length; r++) {
            System.arraycopy(a[r], 0, out, r * cols, cols);
        }
        return out;
    }
}
