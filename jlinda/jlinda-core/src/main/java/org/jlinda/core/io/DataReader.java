package org.jlinda.core.io;

import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.Window;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.ByteOrder;

public class DataReader {

    public static DComplexMatrix readCplxDoubleData(final String fileName, final int rows, final int columns, final ByteOrder byteOrder) throws FileNotFoundException {

        final FlatBinaryDouble inRealFile = new FlatBinaryDouble();
        inRealFile.setFile(new File(fileName));
        inRealFile.setByteOrder(byteOrder);
        inRealFile.setDataWindow(new Window(0, (rows - 1), 0, (2 * columns - 1)));
        inRealFile.setInStream();
        inRealFile.readFromStream();

        // parse data from :: assume it is stored in "major-row order", [re,im] interleaved per line
        final DComplexMatrix result = new DComplexMatrix(rows, columns);
        final double[][] data = inRealFile.getData();
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < 2 * columns; j++) {
                result.data[2 * i * columns + j] = data[i][j];
            }
        }

        return result;

    }

    public static DComplexMatrix readCplxDoubleData(String fileName, int rows, int columns) throws FileNotFoundException {
        return readCplxDoubleData(fileName, rows, columns, ByteOrder.BIG_ENDIAN);
    }

    /** Rows x columns of floats as stored, indexed [row][column]. */
    public static float[][] readFloatData(final String fileName, final int rows, final int columns, final ByteOrder byteOrder) throws FileNotFoundException {
        final FlatBinaryFloat inRealFile = new FlatBinaryFloat();
        inRealFile.setFile(new File(fileName));
        inRealFile.setByteOrder(byteOrder);
        inRealFile.setDataWindow(new Window(0, rows - 1, 0, columns - 1));
        inRealFile.setInStream();
        inRealFile.readFromStream();

        return inRealFile.getData();
    }

    /** Rows x columns of floats as stored, indexed [row][column]. */
    public static float[][] readFloatData(final String fileName, final int rows, final int columns) throws FileNotFoundException {
        return readFloatData(fileName, rows, columns, ByteOrder.BIG_ENDIAN);
    }

    public static DMatrixRMaj readDoubleData(final String fileName, final int rows, final int columns, final ByteOrder byteOrder) throws FileNotFoundException {
        final FlatBinaryDouble inRealFile = new FlatBinaryDouble();
        inRealFile.setFile(new File(fileName));
        inRealFile.setByteOrder(byteOrder);
        inRealFile.setDataWindow(new Window(0, rows - 1, 0, columns - 1));
        inRealFile.setInStream();
        inRealFile.readFromStream();

        return new DMatrixRMaj(inRealFile.getData());
    }

    public static DMatrixRMaj readDoubleData(final String fileName, final int rows, final int columns) throws FileNotFoundException {
        return readDoubleData(fileName, rows, columns, ByteOrder.BIG_ENDIAN);
    }

    public static DComplexMatrix readCplxFloatData(final String fileName, final int rows, final int columns, final ByteOrder byteOrder) throws FileNotFoundException {

        final FlatBinaryFloat inRealFile = new FlatBinaryFloat();
        inRealFile.setFile(new File(fileName));
        inRealFile.setByteOrder(byteOrder);
        inRealFile.setDataWindow(new Window(0, (rows - 1), 0, (2 * columns - 1)));
        inRealFile.setInStream();
        inRealFile.readFromStream();

        // parse data from :: assume it is stored in "major-row order", [re,im] interleaved per line
        final DComplexMatrix result = new DComplexMatrix(rows, columns);
        final float[][] data = inRealFile.getData();
        for (int i = 0; i < rows; i++) {
            for (int j = 0; j < 2 * columns; j++) {
                result.data[2 * i * columns + j] = data[i][j];
            }
        }

        return result;

    }

    public static DComplexMatrix readCplxFloatData(final String fileName, final int rows, final int columns) throws FileNotFoundException {
        return readCplxFloatData(fileName, rows, columns, ByteOrder.BIG_ENDIAN);
    }

}
