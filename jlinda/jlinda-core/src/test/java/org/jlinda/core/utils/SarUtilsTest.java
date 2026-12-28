package org.jlinda.core.utils;

import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.ejml.dense.row.RandomMatrices_DDRM;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Ignore;
import org.junit.Test;

import java.nio.ByteOrder;
import java.util.Random;

import static org.jlinda.core.io.DataReader.*;
import static org.jlinda.core.utils.ElementMath.cos;
import static org.jlinda.core.utils.ElementMath.sin;
import static org.jlinda.core.utils.MatrixAssert.assertMatrixEquals;

@Ignore
public class SarUtilsTest {

    static int nRows = 128;
    static int nCols = 256;

    static DComplexMatrix cplxData;

    private static final double DELTA_08 = 1e-08;
    private static final double DELTA_04 = 1e-04;

    private static final String testDataLocation = "test/";
    private static final String testDataLocationCoh = "/d2/etna_test/cohTest/";

    @Before
    public void setUpMultilookTestData() {

        final int numFringes = 10;
        final boolean noiseFlag = false;
        final double noiseLevel = 0;
        cplxData = simulateIFG(nRows, nCols, numFringes, noiseFlag, noiseLevel);

    }

    @Test
    public void testMultilook() throws Exception {

        int[] mlookFactorAz = new int[]{1, 2, 5, 5};
        int[] mlookFactorRg = new int[]{2, 2, 1, 5};

        for (int i = 0; i < mlookFactorAz.length; i++) {
            int facAz = mlookFactorAz[i];
            int facRg = mlookFactorRg[i];

            // multilook
            DComplexMatrix cplxData_mlook_ACTUAL = SarUtils.multilook(cplxData, facAz, facRg);

            // read data
            String fileName = testDataLocation + "testdata_mlook_" + facAz + "_" + facRg + ".cr8";
            DComplexMatrix cplxData_mlook_EXPECTED = readCplxDoubleData(fileName,
                    cplxData_mlook_ACTUAL.rows, cplxData_mlook_ACTUAL.columns, ByteOrder.LITTLE_ENDIAN);

            // assertEqual
            Assert.assertArrayEquals(cplxData_mlook_EXPECTED.data, cplxData_mlook_ACTUAL.data, DELTA_08);

        }
    }

    @Test
    public void testOversample() throws Exception {

        int[] ovsmpFactorAz = new int[]{1, 2, 2, 3};
        int[] ovsmpFactorRg = new int[]{2, 1, 2, 3};

        for (int i = 0; i < ovsmpFactorAz.length; i++) {

            int facAz = ovsmpFactorAz[i];
            int facRg = ovsmpFactorRg[i];

            // oversample
            DComplexMatrix cplxData_ovsmp_ACTUAL = SarUtils.oversample(cplxData, facAz, facRg);

            // read data
            String fileName = testDataLocation + "testdata_ovsmp_" + facAz + "_" + facRg + ".cr8";
            DComplexMatrix cplxData_ovsmp_EXPECTED = readCplxDoubleData(fileName,
                    cplxData_ovsmp_ACTUAL.rows, cplxData_ovsmp_ACTUAL.columns, ByteOrder.LITTLE_ENDIAN);

            // assertEqual
            Assert.assertArrayEquals(cplxData_ovsmp_EXPECTED.data, cplxData_ovsmp_ACTUAL.data, DELTA_08);

        }

    }

    @Test
    public void testCoherence2() throws Exception {

        // get test data
        String fileTestDataName_1 = testDataLocationCoh + "CINT_input" + ".cr4.swap";
        String fileTestDataName_2 = testDataLocationCoh + "NORMS_input" + ".cr4.swap";

        final int nRows = 128;
        final int nCols = 512;
        final DComplexMatrix masterCplx = readCplxFloatData(fileTestDataName_1, nRows, nCols);
        final DComplexMatrix slaveCplx = readCplxFloatData(fileTestDataName_2, nRows, nCols);

        // loop through tests
        final int[] cohWinAz = new int[]{2, 10, 10, 20};
        final int[] cohWinRg = new int[]{2, 2, 10, 4};

        for (int i = 0; i < cohWinAz.length; i++) {

            int winAz = cohWinAz[i];
            int winRg = cohWinRg[i];

//            long time0 = System.currentTimeMillis();
            // estimate coherence
            DMatrixRMaj coh_ACTUAL = SarUtils.coherence2(masterCplx, slaveCplx, winAz, winRg);
//            long time1 = System.currentTimeMillis();
//            System.out.printf("Coherence estimated in %10.3f sec\n", (0.001 * (time1 - time0)));

            int cohRows = coh_ACTUAL.numRows;
            int cohCols = coh_ACTUAL.numCols;

            // read EXPECTED data
            String fileName = testDataLocationCoh + "coherence_output_" + winAz + "_" + winRg + ".r4.swap";
            float[][] coh_EXPECTED = readFloatData(fileName, cohRows, cohCols);

            // assertEqual
            for (int r = 0; r < cohRows; r++) {
                for (int c = 0; c < cohCols; c++) {
                    Assert.assertEquals(coh_EXPECTED[r][c], (float) coh_ACTUAL.get(r, c), (float) DELTA_04);
                }
            }
        }
    }

    @Test
    public void testComplexOvsmpIfg() throws Exception {

        // loop through tests
        int[] ovsmpAz = new int[]{1, 2, 2, 3};
        int[] ovsmpRg = new int[]{2, 1, 2, 3};

        for (int i = 0; i < ovsmpAz.length; i++) {

            int ovsAz = ovsmpAz[i];
            int ovsRg = ovsmpRg[i];

            // get test data
            String fileTestDataName = testDataLocation + "testdata_ifg_ovsmp_" + ovsAz + "_" + ovsRg + ".cr8";

            DComplexMatrix ifgCplx_EXPECTED = readCplxDoubleData(fileTestDataName, ovsAz * nRows, ovsRg * nCols, ByteOrder.LITTLE_ENDIAN);

            // compute IFG
            DComplexMatrix ifgCplx_ACTUAL = SarUtils.computeIfg(cplxData, cplxData, ovsAz, ovsRg);

            // assertEqual
            assertMatrixEquals(ifgCplx_EXPECTED, ifgCplx_ACTUAL);

        }
    }

    @Test
    public void testComplexIfg() throws Exception {

        // get test data
        String fileTestDataName = testDataLocation + "testdata_ifg_ovsmp_" + 1 + "_" + 1 + ".cr8";

        DComplexMatrix ifgCplx_EXPECTED = readCplxDoubleData(fileTestDataName, nRows, nCols, ByteOrder.LITTLE_ENDIAN);

        // compute IFG
        DComplexMatrix ifgCplx_ACTUAL = SarUtils.computeIfg(cplxData, cplxData);

        // assertEqual
        assertMatrixEquals(ifgCplx_EXPECTED, ifgCplx_ACTUAL);

    }

    // TODO: make it more robust -- sanity checks
    @Test
    public void testIntensity() throws Exception {
        DMatrixRMaj intensity_ACTUAL = SarUtils.intensity(cplxData);
        assertMatrixEquals(DMatrixUtils.ones(cplxData.rows, cplxData.columns), intensity_ACTUAL);
    }

    // TODO: make it more robust -- sanity checks
    @Test
    public void testMagnitude() throws Exception {
        DMatrixRMaj magnitude_ACTUAL = SarUtils.magnitude(cplxData);
        assertMatrixEquals(DMatrixUtils.ones(cplxData.rows, cplxData.columns), magnitude_ACTUAL);
    }

    private static DComplexMatrix simulateIFG(final int nRows, final int nCols, final int numFringes, boolean noiseFlag, final double noiseLevel) {

        DMatrixRMaj phaseMatrix = MathUtils.ramp(nRows, nCols);
        CommonOps_DDRM.scale(2 * Math.PI, phaseMatrix);
        CommonOps_DDRM.scale(numFringes, phaseMatrix);
        DMatrixRMaj magMatrix = DMatrixUtils.ones(nRows, nCols);

        if (noiseFlag) {
            final Random random = new Random();
            CommonOps_DDRM.addEquals(phaseMatrix, noiseLevel * Math.PI, RandomMatrices_DDRM.rectangleGaussian(nRows, nCols, 0, 1, random));
            CommonOps_DDRM.addEquals(magMatrix, noiseLevel * 2, RandomMatrices_DDRM.rectangleGaussian(nRows, nCols, 0, 1, random));
        }

        DComplexMatrix temp1 = new DComplexMatrix(magMatrix);
        DComplexMatrix temp2 = new DComplexMatrix(cos(phaseMatrix), sin(phaseMatrix));
        return temp1.mul(temp2);
    }

}
