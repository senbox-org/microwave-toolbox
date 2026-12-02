/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. https://www.skywatch.com
 *
 * This program is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License as published by the Free
 * Software Foundation; either version 3 of the License, or (at your option)
 * any later version.
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or
 * FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for
 * more details.
 *
 * You should have received a copy of the GNU General Public License along
 * with this program; if not, see http://www.gnu.org/licenses/
 */
package org.jlinda.core.utils.complex;

import org.ejml.data.DMatrixRMaj;

/**
 * Dense complex matrix replacing {@code org.jblas.ComplexDoubleMatrix} for the element-wise work jLinda
 * does (interferograms, coherence, filtering, FFT containers). It is not a linear-algebra type.
 * <p>
 * Storage is <b>row-major</b> and interleaved: element (r, c) is {@code data[2*(r*columns+c)]} (real) and
 * {@code data[2*(r*columns+c)+1]} (imaginary). jblas was column-major, so a linear index {@code i} means a
 * different element here than it did there; code that only walks every element with the same index in
 * several matrices is unaffected, code that derives (r, c) from {@code i} is not.
 * <p>
 * Field names follow jblas ({@code rows}, {@code columns}, {@code length}, {@code data}). Element-wise
 * arithmetic follows {@link DComplex}, which is bit-identical to jblas. As in jblas, an operand that is a
 * 1x1 matrix is broadcast as a scalar.
 */
public final class DComplexMatrix {

    public int rows;
    public int columns;
    /** Number of complex elements, rows * columns. */
    public int length;
    /** Interleaved [re, im] in row-major order, 2 * length values. */
    public double[] data;

    public DComplexMatrix(int rows, int columns) {
        this(rows, columns, new double[2 * rows * columns]);
    }

    /** Wraps {@code data} (interleaved row-major, length 2*rows*columns) without copying. */
    public DComplexMatrix(int rows, int columns, double[] data) {
        if (rows < 0 || columns < 0 || data.length != 2 * rows * columns) {
            throw new IllegalArgumentException("DComplexMatrix: " + rows + "x" + columns + " needs "
                    + 2 * rows * columns + " values, got " + data.length);
        }
        this.rows = rows;
        this.columns = columns;
        this.length = rows * columns;
        this.data = data;
    }

    public DComplexMatrix(DMatrixRMaj real, DMatrixRMaj imag) {
        this(real.numRows, real.numCols);
        if (imag != null && (imag.numRows != rows || imag.numCols != columns)) {
            throw new IllegalArgumentException("DComplexMatrix: real and imaginary parts differ in size");
        }
        final double[] re = real.data;
        for (int i = 0; i < length; i++) {
            data[2 * i] = re[i];
        }
        if (imag != null) {
            final double[] im = imag.data;
            for (int i = 0; i < length; i++) {
                data[2 * i + 1] = im[i];
            }
        }
    }

    /** Complex matrix with the given real part and zero imaginary part. */
    public DComplexMatrix(DMatrixRMaj real) {
        this(real, null);
    }

    public static DComplexMatrix zeros(int rows, int columns) {
        return new DComplexMatrix(rows, columns);
    }

    /** exp(i * phase) element-wise: (cos(phase), sin(phase)). */
    public static DComplexMatrix expi(DMatrixRMaj phase) {
        final DComplexMatrix out = new DComplexMatrix(phase.numRows, phase.numCols);
        final double[] p = phase.data;
        final double[] o = out.data;
        for (int i = 0; i < out.length; i++) {
            o[2 * i] = Math.cos(p[i]);
            o[2 * i + 1] = Math.sin(p[i]);
        }
        return out;
    }

    /** exp(i * phase) element-wise for a phase indexed [row][column]. */
    public static DComplexMatrix expi(double[][] phase) {
        final int rows = phase.length;
        final int columns = rows == 0 ? 0 : phase[0].length;
        final DComplexMatrix out = new DComplexMatrix(rows, columns);
        final double[] o = out.data;
        int k = 0;
        for (double[] row : phase) {
            for (int c = 0; c < columns; c++) {
                o[k++] = Math.cos(row[c]);
                o[k++] = Math.sin(row[c]);
            }
        }
        return out;
    }

    public boolean isEmpty() {
        return length == 0;
    }

    public boolean isVector() {
        return rows == 1 || columns == 1;
    }

    public boolean isScalar() {
        return length == 1;
    }

    public int index(int r, int c) {
        return r * columns + c;
    }

    // ---------------------------------------------------------------- element access

    public DComplex get(int r, int c) {
        final int k = 2 * (r * columns + c);
        return new DComplex(data[k], data[k + 1]);
    }

    public DComplex get(int i) {
        return new DComplex(data[2 * i], data[2 * i + 1]);
    }

    public double getReal(int r, int c) {
        return data[2 * (r * columns + c)];
    }

    public double getImag(int r, int c) {
        return data[2 * (r * columns + c) + 1];
    }

    public DComplexMatrix put(int r, int c, DComplex v) {
        final int k = 2 * (r * columns + c);
        data[k] = v.real();
        data[k + 1] = v.imag();
        return this;
    }

    public DComplexMatrix put(int r, int c, double re, double im) {
        final int k = 2 * (r * columns + c);
        data[k] = re;
        data[k + 1] = im;
        return this;
    }

    public DComplexMatrix put(int i, DComplex v) {
        data[2 * i] = v.real();
        data[2 * i + 1] = v.imag();
        return this;
    }

    public DComplexMatrix put(int i, double re, double im) {
        data[2 * i] = re;
        data[2 * i + 1] = im;
        return this;
    }

    // ---------------------------------------------------------------- copies and parts

    public DComplexMatrix dup() {
        return new DComplexMatrix(rows, columns, data.clone());
    }

    /** Makes this matrix a copy of {@code src} (resizing it if needed) and returns it. */
    public DComplexMatrix copy(DComplexMatrix src) {
        if (src.length != length) {
            data = new double[2 * src.length];
        }
        rows = src.rows;
        columns = src.columns;
        length = src.length;
        System.arraycopy(src.data, 0, data, 0, 2 * length);
        return this;
    }

    public DMatrixRMaj real() {
        final DMatrixRMaj out = new DMatrixRMaj(rows, columns);
        final double[] o = out.data;
        for (int i = 0; i < length; i++) {
            o[i] = data[2 * i];
        }
        return out;
    }

    public DMatrixRMaj imag() {
        final DMatrixRMaj out = new DMatrixRMaj(rows, columns);
        final double[] o = out.data;
        for (int i = 0; i < length; i++) {
            o[i] = data[2 * i + 1];
        }
        return out;
    }

    public DComplexMatrix transpose() {
        final DComplexMatrix out = new DComplexMatrix(columns, rows);
        final double[] o = out.data;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < columns; c++) {
                final int src = 2 * (r * columns + c);
                final int dst = 2 * (c * rows + r);
                o[dst] = data[src];
                o[dst + 1] = data[src + 1];
            }
        }
        return out;
    }

    public DComplexMatrix getRow(int r) {
        final DComplexMatrix out = new DComplexMatrix(1, columns);
        System.arraycopy(data, 2 * r * columns, out.data, 0, 2 * columns);
        return out;
    }

    public DComplexMatrix getColumn(int c) {
        final DComplexMatrix out = new DComplexMatrix(rows, 1);
        final double[] o = out.data;
        for (int r = 0; r < rows; r++) {
            final int k = 2 * (r * columns + c);
            o[2 * r] = data[k];
            o[2 * r + 1] = data[k + 1];
        }
        return out;
    }

    public DComplexMatrix putRow(int r, DComplexMatrix v) {
        checkVectorLength(v, columns);
        System.arraycopy(v.data, 0, data, 2 * r * columns, 2 * columns);
        return this;
    }

    public DComplexMatrix putColumn(int c, DComplexMatrix v) {
        checkVectorLength(v, rows);
        final double[] s = v.data;
        for (int r = 0; r < rows; r++) {
            final int k = 2 * (r * columns + c);
            data[k] = s[2 * r];
            data[k + 1] = s[2 * r + 1];
        }
        return this;
    }

    private static void checkVectorLength(DComplexMatrix v, int n) {
        if (v.length != n) {
            throw new IllegalArgumentException("DComplexMatrix: vector of length " + v.length + ", need " + n);
        }
    }

    // ---------------------------------------------------------------- element-wise arithmetic

    public DComplexMatrix conj() {
        return dup().conji();
    }

    public DComplexMatrix conji() {
        for (int k = 1; k < data.length; k += 2) {
            data[k] = -data[k];
        }
        return this;
    }

    public DComplexMatrix mul(DComplexMatrix b) {
        return dup().muli(b);
    }

    /** Element-wise (Hadamard) product, in place. */
    public DComplexMatrix muli(DComplexMatrix b) {
        if (b.isScalar() && !isScalar()) {
            return muli(b.get(0));
        }
        checkSameLength(b);
        final double[] d = data, e = b.data;
        for (int k = 0; k < d.length; k += 2) {
            final double ar = d[k], ai = d[k + 1], br = e[k], bi = e[k + 1];
            d[k] = ar * br - ai * bi;
            d[k + 1] = ar * bi + ai * br;
        }
        return this;
    }

    public DComplexMatrix mul(DComplex v) {
        return dup().muli(v);
    }

    public DComplexMatrix muli(DComplex v) {
        final double br = v.real(), bi = v.imag();
        final double[] d = data;
        for (int k = 0; k < d.length; k += 2) {
            final double ar = d[k], ai = d[k + 1];
            d[k] = ar * br - ai * bi;
            d[k + 1] = ar * bi + ai * br;
        }
        return this;
    }

    public DComplexMatrix mul(double v) {
        return dup().muli(v);
    }

    /** Multiplies by the real scalar {@code v} as jblas did: a complex product with {@code (v, 0)}. */
    public DComplexMatrix muli(double v) {
        return muli(new DComplex(v, 0.0));
    }

    /** Element-wise product with a real matrix of the same size, in place: (a + ib) * x. */
    public DComplexMatrix muli(DMatrixRMaj x) {
        if (x.getNumElements() != length) {
            throw new IllegalArgumentException("DComplexMatrix: real operand has " + x.getNumElements()
                    + " elements, need " + length);
        }
        final double[] d = data, e = x.data;
        for (int i = 0; i < length; i++) {
            final double ar = d[2 * i], ai = d[2 * i + 1], br = e[i];
            d[2 * i] = ar * br - ai * 0.0;
            d[2 * i + 1] = ar * 0.0 + ai * br;
        }
        return this;
    }

    public DComplexMatrix div(DComplexMatrix b) {
        return dup().divi(b);
    }

    public DComplexMatrix divi(DComplexMatrix b) {
        if (b.isScalar() && !isScalar()) {
            return divi(b.get(0));
        }
        checkSameLength(b);
        final double[] d = data, e = b.data;
        for (int k = 0; k < d.length; k += 2) {
            final double ar = d[k], ai = d[k + 1], br = e[k], bi = e[k + 1];
            final double n = br * br + bi * bi;
            d[k] = (ar * br + ai * bi) / n;
            d[k + 1] = (ai * br - ar * bi) / n;
        }
        return this;
    }

    public DComplexMatrix div(DComplex v) {
        return dup().divi(v);
    }

    public DComplexMatrix divi(DComplex v) {
        final double br = v.real(), bi = v.imag();
        final double n = br * br + bi * bi;
        final double[] d = data;
        for (int k = 0; k < d.length; k += 2) {
            final double ar = d[k], ai = d[k + 1];
            d[k] = (ar * br + ai * bi) / n;
            d[k + 1] = (ai * br - ar * bi) / n;
        }
        return this;
    }

    public DComplexMatrix div(double v) {
        return dup().divi(v);
    }

    /** Divides by the real scalar {@code v} as jblas did: a complex quotient by {@code (v, 0)}. */
    public DComplexMatrix divi(double v) {
        return divi(new DComplex(v, 0.0));
    }

    public DComplexMatrix add(DComplexMatrix b) {
        return dup().addi(b);
    }

    public DComplexMatrix addi(DComplexMatrix b) {
        if (b.isScalar() && !isScalar()) {
            return addi(b.get(0));
        }
        checkSameLength(b);
        final double[] d = data, e = b.data;
        for (int k = 0; k < d.length; k++) {
            d[k] += e[k];
        }
        return this;
    }

    public DComplexMatrix addi(DComplex v) {
        final double br = v.real(), bi = v.imag();
        final double[] d = data;
        for (int k = 0; k < d.length; k += 2) {
            d[k] += br;
            d[k + 1] += bi;
        }
        return this;
    }

    public DComplexMatrix sub(DComplexMatrix b) {
        return dup().subi(b);
    }

    public DComplexMatrix subi(DComplexMatrix b) {
        if (b.isScalar() && !isScalar()) {
            final DComplex v = b.get(0);
            return addi(new DComplex(-v.real(), -v.imag()));
        }
        checkSameLength(b);
        final double[] d = data, e = b.data;
        for (int k = 0; k < d.length; k++) {
            d[k] -= e[k];
        }
        return this;
    }

    /**
     * Sum of all elements, accumulated column by column: jblas summed its column-major storage in order,
     * and keeping that order keeps the rounding identical.
     */
    public DComplex sum() {
        double re = 0.0, im = 0.0;
        for (int c = 0; c < columns; c++) {
            for (int r = 0; r < rows; r++) {
                final int k = 2 * (r * columns + c);
                re += data[k];
                im += data[k + 1];
            }
        }
        return new DComplex(re, im);
    }

    private void checkSameLength(DComplexMatrix b) {
        if (b.rows != rows || b.columns != columns) {
            throw new IllegalArgumentException("DComplexMatrix: " + rows + "x" + columns + " vs "
                    + b.rows + "x" + b.columns);
        }
    }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder("[");
        for (int r = 0; r < rows; r++) {
            if (r > 0) {
                sb.append("; ");
            }
            for (int c = 0; c < columns; c++) {
                if (c > 0) {
                    sb.append(", ");
                }
                sb.append(get(r, c));
            }
        }
        return sb.append(']').toString();
    }
}
