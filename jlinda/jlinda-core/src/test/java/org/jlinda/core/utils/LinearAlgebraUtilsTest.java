package org.jlinda.core.utils;

import org.ejml.data.DMatrixRMaj;
import org.ejml.dense.row.CommonOps_DDRM;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplex;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.jlinda.core.utils.MatrixAssert.assertMatrixEquals;

public class LinearAlgebraUtilsTest {

    private static DMatrixRMaj A_15 = new DMatrixRMaj(5, 1);
    private static DMatrixRMaj A_15_SHIFT_EXPECTED = new DMatrixRMaj(5, 1);

    private static DMatrixRMaj A_33 = new DMatrixRMaj(3, 3);
    private static DMatrixRMaj A_33_FLIP_EXPECTED = new DMatrixRMaj(3, 3);
    private static DMatrixRMaj ATA_33_EXPECTED = new DMatrixRMaj(3, 3);

    private static DMatrixRMaj A_PASCAL_22 = new DMatrixRMaj(2, 2);
    private static DMatrixRMaj A_PASCAL_33 = new DMatrixRMaj(3, 3);
    private static DComplexMatrix A_PASCAL_22_CPLX;
    private static double[][] A_PASCAL_33_SQUARED = new double[3][3];

    private static final double[] X_22 = new double[]{3, 1};
    private static final double[] X_33 = new double[]{3, 1, 4};

    private static final double[] SOL_22_EXPECTED = new double[]{5, -2};
    private static final double[] SOL_33_EXPECTED = new double[]{10, -12, 5};
    private static final double[] SOL_33_EXPECTED_ABS = new double[]{10, 12, 5};

    private static final double DELTA = 1e-06;
    private static DMatrixRMaj A_PASCAL_33_CHOL_EXPECTED = new DMatrixRMaj(3, 3);

    private static DMatrixRMaj A_PASCAL_33_CHOL_INV_EXPECTED = new DMatrixRMaj(3, 3);
    private static DComplexMatrix A_PASCAL_22_CPLX_times2_EXPECTED = new DComplexMatrix(2, 2);

    @BeforeClass
    public static void setUpTestMatrices() throws Exception {


        A_PASCAL_22 = DMatrixUtils.ones(2, 2);
        A_PASCAL_22.set(1, 1, 2);

        A_PASCAL_33 = DMatrixUtils.ones(3, 3);
        A_PASCAL_33.set(1, 1, 2);
        A_PASCAL_33.set(1, 2, 3);
        A_PASCAL_33.set(2, 1, 3);
        A_PASCAL_33.set(2, 2, 6);

        A_PASCAL_33_SQUARED = new double[][]{{1, 1, 1}, {1, 8, 27}, {1, 27, 216}};

        A_PASCAL_33_CHOL_EXPECTED = A_PASCAL_33.copy();
        // define lower triangular block
        A_PASCAL_33_CHOL_EXPECTED.set(1, 0, 1);
        A_PASCAL_33_CHOL_EXPECTED.set(1, 1, 1);
        A_PASCAL_33_CHOL_EXPECTED.set(2, 0, 1);
        A_PASCAL_33_CHOL_EXPECTED.set(2, 1, 2);
        A_PASCAL_33_CHOL_EXPECTED.set(2, 2, 1);

        // define inverted matrix
        A_PASCAL_33_CHOL_INV_EXPECTED.set(0, 0, 3);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(0, 1, -3);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(0, 2, 1);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(1, 0, -3);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(1, 1, 5);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(1, 2, -2);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(2, 0, 1);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(2, 1, -2);
        A_PASCAL_33_CHOL_INV_EXPECTED.set(2, 2, 1);

        // define complex PASCAL_22 matrix
        A_PASCAL_22_CPLX = new DComplexMatrix(A_PASCAL_22, A_PASCAL_22);

//        A_PASCAL_22_CPLX_times2_EXPECTED.put(0, 0, new DComplex(0, 4));
//        A_PASCAL_22_CPLX_times2_EXPECTED.put(0, 1, new DComplex(0, 6));
//        A_PASCAL_22_CPLX_times2_EXPECTED.put(1, 0, new DComplex(0, 6));
//        A_PASCAL_22_CPLX_times2_EXPECTED.put(1, 1, new DComplex(0, 10));
        A_PASCAL_22_CPLX_times2_EXPECTED.put(0, 0, new DComplex(0, 2));
        A_PASCAL_22_CPLX_times2_EXPECTED.put(0, 1, new DComplex(0, 2));
        A_PASCAL_22_CPLX_times2_EXPECTED.put(1, 0, new DComplex(0, 2));
        A_PASCAL_22_CPLX_times2_EXPECTED.put(1, 1, new DComplex(0, 8));

        // A_33
        A_33.set(0, 0, 1);
        A_33.set(0, 1, 2);
        A_33.set(0, 2, 3);
        A_33.set(1, 0, 4);
        A_33.set(1, 1, 5);
        A_33.set(1, 2, 6);
        A_33.set(2, 0, 7);
        A_33.set(2, 1, 8);
        A_33.set(2, 2, 9);

        // A_33
        A_33.set(0, 0, 1);
        A_33.set(0, 1, 2);
        A_33.set(0, 2, 3);
        A_33.set(1, 0, 4);
        A_33.set(1, 1, 5);
        A_33.set(1, 2, 6);
        A_33.set(2, 0, 7);
        A_33.set(2, 1, 8);
        A_33.set(2, 2, 9);

        // ATA_33
        ATA_33_EXPECTED.set(0, 0, 66);
        ATA_33_EXPECTED.set(0, 1, 78);
        ATA_33_EXPECTED.set(0, 2, 90);
        ATA_33_EXPECTED.set(1, 0, 78);
        ATA_33_EXPECTED.set(1, 1, 93);
        ATA_33_EXPECTED.set(1, 2, 108);
        ATA_33_EXPECTED.set(2, 0, 90);
        ATA_33_EXPECTED.set(2, 1, 108);
        ATA_33_EXPECTED.set(2, 2, 126);

        // A_33_FLIPED_EXPECTED
        DMatrixUtils.putColumn(A_33_FLIP_EXPECTED, 0, DMatrixUtils.getColumn(A_33, 2));
        DMatrixUtils.putColumn(A_33_FLIP_EXPECTED, 1, DMatrixUtils.getColumn(A_33, 1));
        DMatrixUtils.putColumn(A_33_FLIP_EXPECTED, 2, DMatrixUtils.getColumn(A_33, 0));

        // A_15_EXPECTED
        A_15 = DMatrixUtils.column(MathUtils.increment(5, 0, 1));

        // A_15_SHIFTED_EXPECTED
        A_15_SHIFT_EXPECTED = DMatrixUtils.column(3, 4, 0, 1, 2);

    }

    //// SOLVERS ////
    @Test
    public void testSolve22() throws Exception {
        double[] SOL_22_ACTUAL = LinearAlgebraUtils.solve22(DMatrixUtils.toArray2(A_PASCAL_22), X_22);
        Assert.assertArrayEquals(SOL_22_EXPECTED, SOL_22_ACTUAL, DELTA);
    }

    @Test
    public void testSolve33() throws Exception {
        double[] SOL_33_ACTUAL = LinearAlgebraUtils.solve33(DMatrixUtils.toArray2(A_PASCAL_33), X_33);
        Assert.assertArrayEquals(SOL_33_EXPECTED, SOL_33_ACTUAL, DELTA);

    }

    //// MATRIX ARITHMETIC ////
    @Test
    public void testAbsMatrix_JBLAS() throws Exception {
        DMatrixRMaj SOL_33_ACTUAL_ABS = LinearAlgebraUtils.absMatrix(DMatrixUtils.column(SOL_33_EXPECTED));
        assertMatrixEquals(DMatrixUtils.column(SOL_33_EXPECTED_ABS), SOL_33_ACTUAL_ABS);
    }

    @Test
    public void testAbsMatrix_Arrays() throws Exception {
        // absMatrix(double[][]) works in place: pass copies so the shared SOL_33_EXPECTED is not modified
        double[][] SOL_33_EXPECTED_TEMP = new double[][]{SOL_33_EXPECTED.clone(), SOL_33_EXPECTED.clone()};
        double[][] SOL_33_EXPECTED_ABS_TEMP = new double[][]{SOL_33_EXPECTED_ABS, SOL_33_EXPECTED_ABS};

        double[][] SOL_33_ACTUAL_ABS = LinearAlgebraUtils.absMatrix(SOL_33_EXPECTED_TEMP);
        Assert.assertArrayEquals(SOL_33_EXPECTED_ABS_TEMP, SOL_33_ACTUAL_ABS);
    }

    @Test
    public void testMatrixPower_JBLAS() throws Exception {
        assertMatrixEquals(new DMatrixRMaj(A_PASCAL_33_SQUARED),
                LinearAlgebraUtils.matrixPower(A_PASCAL_33, 3));
    }

    @Test
    public void testMatrixPower_Arrays() throws Exception {
        Assert.assertEquals(A_PASCAL_33_SQUARED,
                LinearAlgebraUtils.matrixPower(DMatrixUtils.toArray2(A_PASCAL_33), 3));
    }


    @Test
    public void testDotmult_JBLAS() throws Exception {
        DComplexMatrix A_PASCAL_22_CPLX_times2_ACTUAL = LinearAlgebraUtils.dotmult(A_PASCAL_22_CPLX, A_PASCAL_22_CPLX);
        assertMatrixEquals(A_PASCAL_22_CPLX_times2_EXPECTED, A_PASCAL_22_CPLX_times2_ACTUAL);
    }

    @Test
    public void testDotmult_inplace_JBLAS() throws Exception {
        DComplexMatrix A_PASCAL_22_CPLX_times2_ACTUAL = A_PASCAL_22_CPLX.dup();

        LinearAlgebraUtils.dotmult_inplace(A_PASCAL_22_CPLX_times2_ACTUAL, A_PASCAL_22_CPLX);
        assertMatrixEquals(A_PASCAL_22_CPLX_times2_EXPECTED, A_PASCAL_22_CPLX_times2_ACTUAL);
    }

    @Test
    public void testMatTxmatDouble_JBLAS() throws Exception {
        DMatrixRMaj ATA_33_ACTUAL = LinearAlgebraUtils.matTxmat(A_33, A_33);
        assertMatrixEquals(ATA_33_EXPECTED, ATA_33_ACTUAL);
    }

    @Test
    public void testMatTxmatComplex_JBLASS() throws Exception {
        DComplexMatrix ATA_33_CPLX_ACTUAL =
                LinearAlgebraUtils.matTxmat(new DComplexMatrix(A_33, A_33), new DComplexMatrix(A_33, A_33));
        DMatrixRMaj ATA_33_times2 = ATA_33_EXPECTED.copy();
        CommonOps_DDRM.scale(2, ATA_33_times2);
        DComplexMatrix ATA_33_CPLX_EXPECTED = new DComplexMatrix(new DMatrixRMaj(A_33.numRows, A_33.numCols), ATA_33_times2);

        assertMatrixEquals(ATA_33_CPLX_EXPECTED, ATA_33_CPLX_ACTUAL);

    }

    @Test
    public void testFliplr() throws Exception {
        DMatrixRMaj A_33_FLIP_ACTUAL = A_33.copy();
        LinearAlgebraUtils.fliplr_inplace(A_33_FLIP_ACTUAL);
        assertMatrixEquals(A_33_FLIP_EXPECTED, A_33_FLIP_ACTUAL);
    }

    @Test
    public void testWshift_inplace_JBLAS() throws Exception {
        DMatrixRMaj A_15_SHIFT_ACTUAL = A_15.copy();
        LinearAlgebraUtils.wshift_inplace(A_15_SHIFT_ACTUAL, 3);
        assertMatrixEquals(A_15_SHIFT_ACTUAL, A_15_SHIFT_EXPECTED);
    }

    @Test
    public void testWshift_JBLAS() throws Exception {
        DMatrixRMaj A_15_SHIFT_ACTUAL = LinearAlgebraUtils.wshift(A_15, 3);
        assertMatrixEquals(A_15_SHIFT_ACTUAL, A_15_SHIFT_EXPECTED);
    }

    //// DECOMPOSITION AND INVERSION : internal implementation ////

    // arrays[][]
    @Test
    public void testCholesky_inplace_Arrays() throws Exception {
        double[][] A_PASCAL_33_CHOL_ARRAY_ACTUAL = DMatrixUtils.toArray2(A_PASCAL_33);
        LinearAlgebraUtils.chol_inplace(A_PASCAL_33_CHOL_ARRAY_ACTUAL);
        Assert.assertEquals(DMatrixUtils.toArray2(A_PASCAL_33_CHOL_EXPECTED), A_PASCAL_33_CHOL_ARRAY_ACTUAL);
    }

    @Test
    public void testCholesky_DecInvArrng_Methods_inplace_Arrays() throws Exception {

        double[][] A_PASCAL_33_CHOL_ARRAY_ACTUAL = DMatrixUtils.toArray2(A_PASCAL_33);
        LinearAlgebraUtils.chol_inplace(A_PASCAL_33_CHOL_ARRAY_ACTUAL);
        LinearAlgebraUtils.invertChol_inplace(A_PASCAL_33_CHOL_ARRAY_ACTUAL);
        LinearAlgebraUtils.arrangeCholesky_inplace(A_PASCAL_33_CHOL_ARRAY_ACTUAL);

        Assert.assertEquals(DMatrixUtils.toArray2(A_PASCAL_33_CHOL_INV_EXPECTED), A_PASCAL_33_CHOL_ARRAY_ACTUAL);

    }

    @Test
    public void testCholeskyInvert_inplace_Arrays() throws Exception {

        double[][] A_PASCAL_33_CHOL_ARRAY_ACTUAL = DMatrixUtils.toArray2(A_PASCAL_33);
        LinearAlgebraUtils.invert(A_PASCAL_33_CHOL_ARRAY_ACTUAL);

        Assert.assertEquals(DMatrixUtils.toArray2(A_PASCAL_33_CHOL_INV_EXPECTED), A_PASCAL_33_CHOL_ARRAY_ACTUAL);

    }

    @Test
    public void testCholeskyInvert_Arrays() throws Exception {
        double[][] A_PASCAL_33_CHOL_INV_ACTUAL = LinearAlgebraUtils.invert(DMatrixUtils.toArray2(A_PASCAL_33));
        Assert.assertEquals(DMatrixUtils.toArray2(A_PASCAL_33_CHOL_INV_EXPECTED), A_PASCAL_33_CHOL_INV_ACTUAL);
    }

    // JBLAS DMatrixRMaj()
    @Test
    public void testCholesky_inplace_JBLAS() throws Exception {

        DMatrixRMaj A_PASCAL_33_CHOL_MATRIX_ACTUAL = A_PASCAL_33.copy();
        LinearAlgebraUtils.chol_inplace(A_PASCAL_33_CHOL_MATRIX_ACTUAL);
        assertMatrixEquals(A_PASCAL_33_CHOL_EXPECTED, A_PASCAL_33_CHOL_MATRIX_ACTUAL);

    }

    @Test
    public void testCholesky_DecInvArrng_Mathods_inplace_JBLAS() throws Exception {

        DMatrixRMaj A_PASCAL_33_CHOL_MATRIX_ACTUAL = A_PASCAL_33.copy();
        LinearAlgebraUtils.chol_inplace(A_PASCAL_33_CHOL_MATRIX_ACTUAL);
        LinearAlgebraUtils.invertChol_inplace(A_PASCAL_33_CHOL_MATRIX_ACTUAL);
        LinearAlgebraUtils.arrangeCholesky_inplace(A_PASCAL_33_CHOL_MATRIX_ACTUAL);
        assertMatrixEquals(A_PASCAL_33_CHOL_INV_EXPECTED, A_PASCAL_33_CHOL_MATRIX_ACTUAL);

    }


    @Test
    public void testCholeskyInvert_inplace_JBLAS() throws Exception {

        DMatrixRMaj A_PASCAL_33_CHOL_MATRIX_ACTUAL = A_PASCAL_33.copy();
        LinearAlgebraUtils.invert_inplace(A_PASCAL_33_CHOL_MATRIX_ACTUAL);
        assertMatrixEquals(A_PASCAL_33_CHOL_INV_EXPECTED, A_PASCAL_33_CHOL_MATRIX_ACTUAL);

    }

    @Test
    public void testCholeskyInvert_JBLAS() throws Exception {
        DMatrixRMaj A_PASCAL_33_CHOL_INV_ACTUAL = LinearAlgebraUtils.invert(A_PASCAL_33);
        assertMatrixEquals(A_PASCAL_33_CHOL_INV_EXPECTED, A_PASCAL_33_CHOL_INV_ACTUAL);
    }


    //// DATA FILLING ////
    @Test
    public void testSetdataDouble_JBLAS() throws Exception {
        DMatrixRMaj inMatrix = A_PASCAL_33;
        Window inWin = new Window(0, 1, 0, 1);

        DMatrixRMaj outMatrix = new DMatrixRMaj(inMatrix.numRows - 1, inMatrix.numCols - 1);
        Window outWin = new Window(0, 1, 0, 1);
        LinearAlgebraUtils.setdata(outMatrix, outWin, inMatrix, inWin);

        assertMatrixEquals(A_PASCAL_22, outMatrix);

    }

    @Test
    public void testSetdataCmplx_JBLAS() throws Exception {
        DComplexMatrix inMatrix = new DComplexMatrix(A_PASCAL_33, A_PASCAL_33);
        Window inWin = new Window(0, 1, 0, 1);

        DComplexMatrix outMatrix = new DComplexMatrix(inMatrix.rows - 1, inMatrix.columns - 1);
        Window outWin = new Window(0, 1, 0, 1);
        LinearAlgebraUtils.setdata(outMatrix, outWin, inMatrix, inWin);

        assertMatrixEquals(new DComplexMatrix(A_PASCAL_22, A_PASCAL_22), outMatrix);

    }

    @Test
    public void testSetdataDouble_fill_JBLAS() throws Exception {
        DMatrixRMaj inMatrix = A_PASCAL_33;
        Window inWin = new Window(0, 1, 0, 1);

        DMatrixRMaj outMatrix = new DMatrixRMaj(inMatrix.numRows - 1, inMatrix.numCols - 1);
        LinearAlgebraUtils.setdata(outMatrix, inMatrix, inWin);

        assertMatrixEquals(A_PASCAL_22, outMatrix);

    }


    @Test
    public void testSetdataFor() throws Exception {

        double[][] doubles = {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}};

        DMatrixRMaj inMatrix = new DMatrixRMaj(doubles);
        DMatrixRMaj outMatrix_ACTUAL = new DMatrixRMaj(2*inMatrix.numRows, inMatrix.numCols);
        DMatrixRMaj outMatrix_EXPECTED = new DMatrixRMaj(2*inMatrix.numRows, inMatrix.numCols);
        outMatrix_EXPECTED.set(0, 1, 5);
        outMatrix_EXPECTED.set(1, 1, 8);

        LinearAlgebraUtils.setdata(outMatrix_ACTUAL, new Window(0, 1, 1, 1), inMatrix, new Window(1, 2, 1, 1));

        assertMatrixEquals(outMatrix_ACTUAL, outMatrix_EXPECTED);

//        System.out.println("inMatrix = " + inMatrix.toString());
//        System.out.println("outMatrix_ACTUAL = " + outMatrix_ACTUAL.toString());
//
//        System.out.println("inMatrix = " + Arrays.toString(inMatrix.data));
//        System.out.println("outMatrix_ACTUAL = " + Arrays.toString(outMatrix_ACTUAL.data));

    }

}
