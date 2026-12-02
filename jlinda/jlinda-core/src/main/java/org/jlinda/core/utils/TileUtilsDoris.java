package org.jlinda.core.utils;

import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.engine_utilities.gpf.TileIndex;
import org.ejml.data.DMatrixRMaj;
import org.jlinda.core.utils.complex.DComplexMatrix;

import java.awt.*;

/**
* User: pmar@ppolabs.com
* Date: 6/20/11
* Time: 11:19 PM
*/
public class TileUtilsDoris {

    // see javadoc for Tile (interface)
    public static DComplexMatrix pullComplexDoubleMatrix(final Tile tile1, final Tile tile2) {

        final int height = tile1.getHeight();
        final int width = tile1.getWidth();
        final DComplexMatrix result = new DComplexMatrix(height, width);
        final double[] data = result.data;
        final int n = height * width;

        final ProductData samples1 = tile1.getRawSamples();

        // raw samples and matrix are both row-major: element k is pixel (k / width, k % width)
        if (tile2 != null) {
            final ProductData samples2 = tile2.getRawSamples();
            for (int k = 0; k < n; k++) {
                data[2 * k] = samples1.getElemDoubleAt(k);
                data[2 * k + 1] = samples2.getElemDoubleAt(k);
            }
        } else {
            for (int k = 0; k < n; k++) {
                data[2 * k] = samples1.getElemDoubleAt(k);
            }
        }

        //samples1.dispose();
        //samples2.dispose();
        return result;
    }

    // see javadoc for Tile (interface)
    public static DMatrixRMaj pullDoubleMatrix(final Tile tile) {

        final int height = tile.getHeight();
        final int width = tile.getWidth();
        final DMatrixRMaj result = new DMatrixRMaj(height, width);
        final double[] data = result.data;
        final int n = height * width;

        final ProductData samples = tile.getRawSamples();

        for (int k = 0; k < n; k++) {
            data[k] = samples.getElemDoubleAt(k);
        }

        samples.dispose();

        return result;
    }

    public static void pushFloatMatrix(DMatrixRMaj data, Tile tile, Rectangle rect) {

        final ProductData samples = tile.getRawSamples(); // checkout
        final int width = (int) rect.getWidth();

        for (int y = 0, rowIdx = 0; y < rect.getHeight(); y++, rowIdx++) {
            final int stride = y * width;
            for (int x = 0, columnIdx = 0; x < rect.getWidth(); x++, columnIdx++) {
                samples.setElemFloatAt(stride + x, (float) data.get(rowIdx, columnIdx));
            }
        }
        tile.setRawSamples(samples); // commit
        samples.dispose();
    }

    public static void pushDoubleMatrix(final DMatrixRMaj data, final Tile tile, final Rectangle rect) {

        final int maxX = rect.x + rect.width;
        final int maxY = rect.y + rect.height;
        final ProductData samples = tile.getDataBuffer();
        final TileIndex tgtIndex = new TileIndex(tile);
        for (int y = rect.y; y < maxY; y++) {
            tgtIndex.calculateStride(y);
            final int yy = y - rect.y;
            for (int x = rect.x; x < maxX; x++) {
                samples.setElemFloatAt(tgtIndex.getIndex(x), (float)data.get(yy, x - rect.x));
            }
        }
    }

    public static void pushDoubleMatrix(DMatrixRMaj data, Tile tile, Rectangle rect, int y0, int x0) {

        final ProductData samples = tile.getRawSamples(); // checkout
        final int width = (int) rect.getWidth();

        for (int y = 0, rowIdx = y0; y < rect.getHeight(); y++, rowIdx++) {
            final int stride = y * width;
            for (int x = 0, columnIdx = x0; x < rect.getWidth(); x++, columnIdx++) {
                samples.setElemDoubleAt(stride + x, data.get(rowIdx, columnIdx));
            }
        }
        tile.setRawSamples(samples); // commit
        samples.dispose();
    }

    public static void pushDoubleArray2D(double[][] data, Tile tile, Rectangle rect) {

        /*
        final ProductData samples = tile.getRawSamples(); // checkout
        final int width = (int) rect.getWidth();

        for (int y = 0, rowIdx = 0; y < rect.getHeight(); y++, rowIdx++) {
            final int stride = y * width;
            for (int x = 0, columnIdx = 0; x < rect.getWidth(); x++, columnIdx++) {
                samples.setElemDoubleAt(stride + x, data[rowIdx][columnIdx]);
            }
        }
        tile.setRawSamples(samples); // commit
        samples.dispose();
        */
        final int maxX = rect.x + rect.width;
        final int maxY = rect.y + rect.height;
        final ProductData samples = tile.getDataBuffer();
        final TileIndex tgtIndex = new TileIndex(tile);
        for (int y = rect.y; y < maxY; y++) {
            tgtIndex.calculateStride(y);
            final int yy = y - rect.y;
            for (int x = rect.x; x < maxX; x++) {
                samples.setElemFloatAt(tgtIndex.getIndex(x), (float)data[yy][x - rect.x]);
            }
        }
    }

    public static void pushComplexFloatMatrix(DComplexMatrix cplxData, Tile tileReal, Tile tileImag, Rectangle rect) {

        final int width = (int) rect.getWidth();
        final int height = (int) rect.getHeight();
        final ProductData samplesReal = tileReal.getRawSamples(); // checkout
        final ProductData samplesImag = tileImag.getRawSamples(); // checkout
        final double[] data = cplxData.data;
        final int columns = cplxData.columns;

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int arrayIdx = y * width + x;
                final int k = 2 * (y * columns + x);
                samplesReal.setElemFloatAt(arrayIdx, (float) data[k]);
                samplesImag.setElemFloatAt(arrayIdx, (float) data[k + 1]);
            }
        }

        tileReal.setRawSamples(samplesReal); // commit
        tileImag.setRawSamples(samplesImag); // commit

        samplesImag.dispose();
        samplesReal.dispose();

    }

    public static void pushComplexDoubleMatrix(
            final DComplexMatrix data, final Tile tileI, final Tile tileQ, final Rectangle rect) {

        final int maxX = rect.x + rect.width;
        final int maxY = rect.y + rect.height;

        final ProductData samplesReal = tileI.getDataBuffer();
        final ProductData samplesImag = tileQ.getDataBuffer();
        final double[] d = data.data;
        final int columns = data.columns;

        final TileIndex tgtIndex = new TileIndex(tileI);
        for (int y = rect.y; y < maxY; y++) {
            tgtIndex.calculateStride(y);
            final int yy = y - rect.y;
            for (int x = rect.x; x < maxX; x++) {
                final int k = 2 * (yy * columns + x - rect.x);
                samplesReal.setElemFloatAt(tgtIndex.getIndex(x), (float) d[k]);
                samplesImag.setElemFloatAt(tgtIndex.getIndex(x), (float) d[k + 1]);
            }
        }
    }
}
