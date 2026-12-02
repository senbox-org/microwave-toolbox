package org.jlinda.core.utils;

import com.bc.ceres.annotation.STTM;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.utils.complex.DComplexMatrix;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Test;

import static org.jlinda.core.utils.MatrixAssert.assertMatrixEquals;

public class SpectralUtilsTest {

    private static DComplexMatrix complexMatrix_EXPECTED;
    private static DComplexMatrix complexMatrix_EXPECTED_2;

//    private static ComplexDoubleMatrix fftVector_EXPECTED;

    private static DComplexMatrix fftMatrix_dim1_EXPECTED;
    private static DComplexMatrix fftMatrix_dim2_EXPECTED;
    private static DComplexMatrix fftMatrix_2D_EXPECTED;
    private static DComplexMatrix fftMatrix_2D_EXPECTED_2;

    private static double[] vector_EXPECTED;
    private static double[] shiftVector_EXPECTED;


    @BeforeClass
    public static void setUpTestData() {

        DMatrixRMaj realMatrix_EXPECTED = new DMatrixRMaj(new double[][]{{2, 4, 8, 16}, {4, 4, 8, 16}, {8, 8, 8, 16}, {16, 16, 16, 16}});
        complexMatrix_EXPECTED = new DComplexMatrix(realMatrix_EXPECTED, realMatrix_EXPECTED);

        DMatrixRMaj realMatrix_EXPECTED_2 = new DMatrixRMaj(new double[][]{{2, 4}, {4, 4}, {8, 8}, {16, 16}});
        complexMatrix_EXPECTED_2 = new DComplexMatrix(realMatrix_EXPECTED_2, realMatrix_EXPECTED_2);

        fftMatrix_dim1_EXPECTED = new DComplexMatrix(
                new DMatrixRMaj(new double[][]{{30, 32, 40, 64}, {-18, -16, -8, 0}, {-10, -8, -8, 0}, {6, 8, 8, 0}}),
                new DMatrixRMaj(new double[][]{{30, 32, 40, 64}, {6, 8, 8, 0}, {-10, -8, -8, 0}, {-18, -16, -8, 0}}));

        fftMatrix_dim2_EXPECTED = new DComplexMatrix(
                new DMatrixRMaj(new double[][]{{30, -18, -10, 6}, {32, -16, -8, 8}, {40, -8, -8, 8}, {64, 0, 0, 0}}),
                new DMatrixRMaj(new double[][]{{30, 6, -10, -18}, {32, 8, -8, -16}, {40, 8, -8, -8}, {64, 0, 0, 0}}));

        fftMatrix_2D_EXPECTED = new DComplexMatrix(
                new DMatrixRMaj(new double[][]{{166, -42, -26, 22}, {-42, -2, -10, -18}, {-26, -10, -10, 6}, {22, -18, 6, 14}}),
                new DMatrixRMaj(new double[][]{{166, 22, -26, -42}, {22, 14, 6, -18}, {-26, 6, -10, -10}, {-42, -18, -10, -2}}));

        fftMatrix_2D_EXPECTED_2 = new DComplexMatrix(
                new DMatrixRMaj(new double[][]{{62, -2}, {-34, -2}, {-18, -2}, {14, -2}}),
                new DMatrixRMaj(new double[][]{{62, -2}, {14, -2}, {-18, -2}, {-34, -2}}));

        vector_EXPECTED = new double[]{0, 1, 2, 3, 4};
        shiftVector_EXPECTED = new double[]{3, 4, 0, 1, 2};

//        DoubleMatrix real = new DoubleMatrix(new double[]{30, -18, -10, 6});
//        DoubleMatrix complex = new DoubleMatrix(new double[]{30, 6, -10, -18});
//        fftVector_EXPECTED = new ComplexDoubleMatrix(real, complex);

    }

    @Test
    public void testFourier1D_inplace() throws Exception {

        DComplexMatrix tempVectorMatrix = complexMatrix_EXPECTED.getColumn(0);
        SpectralUtils.fft1D_inplace(tempVectorMatrix, tempVectorMatrix.length);

        assertMatrixEquals(fftMatrix_dim1_EXPECTED.getColumn(0), tempVectorMatrix);

       SpectralUtils.invfft1D_inplace(tempVectorMatrix, tempVectorMatrix.length);
        assertMatrixEquals(complexMatrix_EXPECTED.getColumn(0), tempVectorMatrix);

    }

    @Test
    public void testFourier1D() throws Exception {

        DComplexMatrix tempVectorMatrix = complexMatrix_EXPECTED.getColumn(0);
        DComplexMatrix fftVector_EXPECTED = SpectralUtils.fft1D(tempVectorMatrix, tempVectorMatrix.length);

        assertMatrixEquals(fftMatrix_dim1_EXPECTED.getColumn(0), fftVector_EXPECTED);

        DComplexMatrix complexVector_EXPECTED = SpectralUtils.invfft1D(fftVector_EXPECTED, tempVectorMatrix.length);
        assertMatrixEquals(complexMatrix_EXPECTED.getColumn(0), complexVector_EXPECTED);

    }

    @Test
    public void testFft_dim1_inplace() throws Exception {

        DComplexMatrix tempMatrix = complexMatrix_EXPECTED;
        SpectralUtils.fft_inplace(tempMatrix, 1);

        assertMatrixEquals(fftMatrix_dim1_EXPECTED, tempMatrix);

        SpectralUtils.invfft_inplace(tempMatrix, 1);
        assertMatrixEquals(complexMatrix_EXPECTED, tempMatrix);

    }

    @Test
    public void testFft_dim1() throws Exception {

        DComplexMatrix fftMatrix_dim1_ACTUAL = SpectralUtils.fft(complexMatrix_EXPECTED, 1);
        assertMatrixEquals(fftMatrix_dim1_EXPECTED, fftMatrix_dim1_ACTUAL);

        DComplexMatrix ifftMatrix_dim_ACTUAL = SpectralUtils.invfft(fftMatrix_dim1_ACTUAL, 1);
        assertMatrixEquals(complexMatrix_EXPECTED, ifftMatrix_dim_ACTUAL);

    }

    @Test
    public void testFft_dim2_inplace() throws Exception {

        DComplexMatrix tempMatrix = complexMatrix_EXPECTED;
        SpectralUtils.fft_inplace(tempMatrix, 2);

        assertMatrixEquals(fftMatrix_dim2_EXPECTED, tempMatrix);

        SpectralUtils.invfft_inplace(tempMatrix, 2);
        assertMatrixEquals(complexMatrix_EXPECTED, tempMatrix);

    }

    @Test
    public void testFft_dim2() throws Exception {

        DComplexMatrix fftMatrix_dim2_ACTUAL = SpectralUtils.fft(complexMatrix_EXPECTED.getRow(0), 2);
        assertMatrixEquals(fftMatrix_dim2_EXPECTED.getRow(0), fftMatrix_dim2_ACTUAL);

        DComplexMatrix ifftMatrix_dim_ACTUAL = SpectralUtils.invfft(fftMatrix_dim2_ACTUAL, 2);
        assertMatrixEquals(complexMatrix_EXPECTED.getRow(0), ifftMatrix_dim_ACTUAL);

    }

    @Test
    public void testFftshiftDouble() throws Exception {

        final DMatrixRMaj matrix_EXPECTED = DMatrixUtils.column(vector_EXPECTED);
        final DMatrixRMaj matrixShift_EXPECTED = DMatrixUtils.column(shiftVector_EXPECTED);

        DMatrixRMaj matrixShift_ACTUAL = SpectralUtils.fftshift(matrix_EXPECTED);
        assertMatrixEquals(matrixShift_EXPECTED,matrixShift_ACTUAL);

    }

    @Test
    public void testFftshiftComplex() throws Exception {

        DComplexMatrix matrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(vector_EXPECTED),
                DMatrixUtils.column(vector_EXPECTED));

        DComplexMatrix shiftMatrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(shiftVector_EXPECTED),
                DMatrixUtils.column(shiftVector_EXPECTED));

        DComplexMatrix matrixShiftCplx_ACTUAL = SpectralUtils.fftshift(matrixCplx_EXPECTED);

        assertMatrixEquals(shiftMatrixCplx_EXPECTED, matrixShiftCplx_ACTUAL);

    }

    @Test
    public void testFftshiftDouble_inplace() throws Exception {

        double[] vectorTemp_EXPECTED = vector_EXPECTED.clone();

        DMatrixRMaj shiftMatrixDouble_EXPECTED = DMatrixUtils.column(shiftVector_EXPECTED);
        DMatrixRMaj shiftMatrixDouble_ACTUAL = DMatrixUtils.column(vectorTemp_EXPECTED);

        SpectralUtils.fftshift_inplace(shiftMatrixDouble_ACTUAL);

        assertMatrixEquals(shiftMatrixDouble_EXPECTED, shiftMatrixDouble_ACTUAL);

    }

    @Test
    public void testFftshiftComplex_inplace() throws Exception {

        double[] vectorTemp_EXPECTED = vector_EXPECTED.clone();

        DComplexMatrix shiftMatrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(shiftVector_EXPECTED),
                DMatrixUtils.column(shiftVector_EXPECTED));

        DComplexMatrix shiftMatrixCplx_ACTUAL = new DComplexMatrix(DMatrixUtils.column(vectorTemp_EXPECTED),
                DMatrixUtils.column(vectorTemp_EXPECTED));

        SpectralUtils.fftshift_inplace(shiftMatrixCplx_ACTUAL);
        assertMatrixEquals(shiftMatrixCplx_EXPECTED, shiftMatrixCplx_ACTUAL);

    }

    @Test
    public void testIfftshiftDouble() throws Exception {

        final DMatrixRMaj matrix_EXPECTED = DMatrixUtils.column(vector_EXPECTED);
        final DMatrixRMaj matrixShift_EXPECTED = DMatrixUtils.column(shiftVector_EXPECTED);

        DMatrixRMaj matrix_ACTUAL = SpectralUtils.ifftshift(matrixShift_EXPECTED);
        assertMatrixEquals(matrix_EXPECTED,matrix_ACTUAL);

    }

    @Test
    public void testIfftshiftComplex() throws Exception {

        DComplexMatrix matrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(vector_EXPECTED),
                DMatrixUtils.column(vector_EXPECTED));

        DComplexMatrix shiftMatrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(shiftVector_EXPECTED),
                DMatrixUtils.column(shiftVector_EXPECTED));

        DComplexMatrix matrixCplx_ACTUAL = SpectralUtils.ifftshift(shiftMatrixCplx_EXPECTED);

        assertMatrixEquals(matrixCplx_EXPECTED, matrixCplx_ACTUAL);

    }

    @Test
    public void testIfftshiftDouble_inplace() throws Exception {

        double[] shiftVectorTemp_EXPECTED = shiftVector_EXPECTED.clone();
        DMatrixRMaj matrixDouble_EXPECTED = DMatrixUtils.column(vector_EXPECTED);

        DMatrixRMaj matrixDouble_ACTUAL = DMatrixUtils.column(shiftVectorTemp_EXPECTED);

        SpectralUtils.ifftshift_inplace(matrixDouble_ACTUAL);

        assertMatrixEquals(matrixDouble_EXPECTED, matrixDouble_ACTUAL);

    }

    @Test
    public void testIfftshiftComplex_inplace() throws Exception {

        double[] shiftVectorTemp_EXPECTED = shiftVector_EXPECTED.clone();

        DComplexMatrix matrixCplx_ACTUAL = new DComplexMatrix(DMatrixUtils.column(shiftVectorTemp_EXPECTED),
                DMatrixUtils.column(shiftVectorTemp_EXPECTED));

        DComplexMatrix matrixCplx_EXPECTED = new DComplexMatrix(DMatrixUtils.column(vector_EXPECTED),
                DMatrixUtils.column(vector_EXPECTED));

        SpectralUtils.ifftshift_inplace(matrixCplx_ACTUAL);

        assertMatrixEquals(matrixCplx_EXPECTED, matrixCplx_ACTUAL);

    }


    @Test
    @STTM("SNAP-4387")
    public void testFft2D() throws Exception {
        DComplexMatrix fftMatrix_2D_ACTUAL = SpectralUtils.fft2D(complexMatrix_EXPECTED);
        assertMatrixEquals(fftMatrix_2D_EXPECTED, fftMatrix_2D_ACTUAL);

        // Not Square matrix! row vs column order!
        DComplexMatrix fftMatrix_2D_ACTUAL_2 = SpectralUtils.fft2D(complexMatrix_EXPECTED_2);
        assertMatrixEquals(fftMatrix_2D_EXPECTED_2, fftMatrix_2D_ACTUAL_2);
    }

    @Test
    @STTM("SNAP-4387")
    public void testFft2D_inplace() throws Exception {
        DComplexMatrix fftMatrix_2D_ACTUAL = complexMatrix_EXPECTED.dup();
        SpectralUtils.fft2D_inplace(fftMatrix_2D_ACTUAL);
        assertMatrixEquals(fftMatrix_2D_EXPECTED, fftMatrix_2D_ACTUAL);

        // Not Square matrix!
        DComplexMatrix fftMatrix_2D_ACTUAL_2 = complexMatrix_EXPECTED_2.dup();
        SpectralUtils.fft2D_inplace(fftMatrix_2D_ACTUAL_2);
        assertMatrixEquals(fftMatrix_2D_EXPECTED_2, fftMatrix_2D_ACTUAL_2);

    }

    @Test
    public void testInvfft2D() throws Exception {
        DComplexMatrix complexMatrix_ACTUAL = SpectralUtils.invfft2d(fftMatrix_2D_EXPECTED);
        assertMatrixEquals(complexMatrix_EXPECTED, complexMatrix_ACTUAL);

        // Not Square matrix!
        DComplexMatrix complexMatrix_ACTUAL_2 = SpectralUtils.invfft2d(fftMatrix_2D_EXPECTED_2);
        assertMatrixEquals(complexMatrix_EXPECTED_2, complexMatrix_ACTUAL_2);

    }

    @Test
    public void testInvfft2D_inplace() throws Exception {

        DComplexMatrix complexMatrix_ACTUAL = fftMatrix_2D_EXPECTED.dup();
        SpectralUtils.invfft2D_inplace(complexMatrix_ACTUAL);
        assertMatrixEquals(complexMatrix_EXPECTED, complexMatrix_ACTUAL);

        // Not Square matrix!
        DComplexMatrix complexMatrix_ACTUAL_2 = fftMatrix_2D_EXPECTED_2.dup();
        SpectralUtils.invfft2D_inplace(complexMatrix_ACTUAL_2);
        assertMatrixEquals(complexMatrix_EXPECTED_2, complexMatrix_ACTUAL_2);

    }

}