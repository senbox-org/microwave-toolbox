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
import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

/**
 * DComplexMatrix is interleaved row-major: element (r, c) has its real part at data[2*(r*columns + c)] and
 * its imaginary part right after. All tests use non-square matrices so a row/column mix-up shows.
 */
public class DComplexMatrixTest {

    /** 2 x 3 matrix with element (r, c) = (10r + c) + i(-(10r + c) - 0.5). */
    private static DComplexMatrix sample() {
        final DComplexMatrix m = new DComplexMatrix(2, 3);
        for (int r = 0; r < 2; r++) {
            for (int c = 0; c < 3; c++) {
                m.put(r, c, 10 * r + c, -(10 * r + c) - 0.5);
            }
        }
        return m;
    }

    private static void assertElement(String what, double re, double im, DComplex actual) {
        assertEquals(what + " real", re, actual.real(), 0.0);
        assertEquals(what + " imag", im, actual.imag(), 0.0);
    }

    @Test
    public void layoutIsInterleavedRowMajor() {
        final DComplexMatrix m = sample();
        assertEquals(2, m.rows);
        assertEquals(3, m.columns);
        assertEquals(6, m.length);
        assertArrayEquals(new double[]{0, -0.5, 1, -1.5, 2, -2.5, 10, -10.5, 11, -11.5, 12, -12.5}, m.data, 0.0);
        assertEquals(5, m.index(1, 2));
        assertElement("linear get(4)", 11, -11.5, m.get(4));
        assertEquals(12.0, m.getReal(1, 2), 0.0);
        assertEquals(-12.5, m.getImag(1, 2), 0.0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void wrappingConstructorChecksLength() {
        new DComplexMatrix(2, 3, new double[6]);
    }

    @Test
    public void realImagConstructorAndAccessors() {
        final DMatrixRMaj re = new DMatrixRMaj(new double[][]{{1, 2, 3}, {4, 5, 6}});
        final DMatrixRMaj im = new DMatrixRMaj(new double[][]{{-1, -2, -3}, {-4, -5, -6}});
        final DComplexMatrix m = new DComplexMatrix(re, im);
        assertElement("(1,0)", 4, -4, m.get(1, 0));
        assertArrayEquals(re.data, m.real().data, 0.0);
        assertArrayEquals(im.data, m.imag().data, 0.0);
        assertArrayEquals(new double[6], new DComplexMatrix(re).imag().data, 0.0);
    }

    @Test
    public void transposeDoesNotConjugate() {
        // jblas ComplexDoubleMatrix.transpose() is a plain transpose
        final DComplexMatrix t = sample().transpose();
        assertEquals(3, t.rows);
        assertEquals(2, t.columns);
        assertElement("t(2,1)", 12, -12.5, t.get(2, 1));
        assertElement("t(0,1)", 10, -10.5, t.get(0, 1));
    }

    @Test
    public void rowAndColumnAccess() {
        final DComplexMatrix m = sample();
        final DComplexMatrix row = m.getRow(1);
        assertEquals(1, row.rows);
        assertEquals(3, row.columns);
        assertElement("row(0,2)", 12, -12.5, row.get(0, 2));

        final DComplexMatrix col = m.getColumn(2);
        assertEquals(2, col.rows);
        assertEquals(1, col.columns);
        assertElement("col(1,0)", 12, -12.5, col.get(1, 0));

        final DComplexMatrix target = new DComplexMatrix(2, 3);
        target.putRow(0, m.getRow(1)).putColumn(1, m.getColumn(0));
        assertElement("putRow", 12, -12.5, target.get(0, 2));
        assertElement("putColumn overwrote (0,1)", 0, -0.5, target.get(0, 1));
        assertElement("putColumn (1,1)", 10, -10.5, target.get(1, 1));
        assertElement("untouched", 0, 0, target.get(1, 2));
    }

    @Test(expected = IllegalArgumentException.class)
    public void putColumnChecksLength() {
        sample().putColumn(0, new DComplexMatrix(3, 1));
    }

    @Test
    public void conjugate() {
        final DComplexMatrix m = sample();
        final DComplexMatrix c = m.conj();
        assertNotSame(m, c);
        assertElement("conj (1,1)", 11, 11.5, c.get(1, 1));
        assertElement("original kept", 11, -11.5, m.get(1, 1));
        assertSame(m, m.conji());
        assertElement("conji (0,2)", 2, 2.5, m.get(0, 2));
    }

    @Test
    public void elementWiseProductAndQuotient() {
        final DComplexMatrix a = sample();
        final DComplexMatrix b = sample().conji().addi(new DComplex(1, 2));

        final DComplexMatrix p = a.mul(b);
        for (int k = 0; k < a.length; k++) {
            final DComplex expected = a.get(k).mul(b.get(k));
            assertElement("product " + k, expected.real(), expected.imag(), p.get(k));
        }

        final DComplexMatrix q = p.div(b);
        assertArrayEquals("(a*b)/b = a", a.data, q.data, 1e-12);

        final DComplexMatrix d = a.div(b);
        for (int k = 0; k < a.length; k++) {
            final DComplex expected = a.get(k).div(b.get(k));
            assertElement("quotient " + k, expected.real(), expected.imag(), d.get(k));
        }
    }

    @Test
    public void scalarOperandsBroadcast() {
        final DComplex v = new DComplex(0.5, -2);
        final DComplexMatrix scalar = new DComplexMatrix(1, 1).put(0, v);

        assertArrayEquals(sample().muli(v).data, sample().muli(scalar).data, 0.0);
        assertArrayEquals(sample().divi(v).data, sample().divi(scalar).data, 0.0);
        assertArrayEquals(sample().addi(v).data, sample().addi(scalar).data, 0.0);
        assertArrayEquals(sample().addi(new DComplex(-0.5, 2)).data, sample().subi(scalar).data, 0.0);

        final DComplexMatrix scaled = sample().muli(v);
        assertElement("muli scalar (1,2)", 12 * 0.5 - (-12.5) * (-2), 12 * (-2) + (-12.5) * 0.5, scaled.get(1, 2));
    }

    @Test
    public void realScalars() {
        assertArrayEquals(sample().muli(new DComplex(3, 0)).data, sample().muli(3.0).data, 0.0);
        assertArrayEquals(sample().divi(new DComplex(4, 0)).data, sample().divi(4.0).data, 0.0);
    }

    @Test
    public void productWithRealMatrix() {
        final DMatrixRMaj x = new DMatrixRMaj(new double[][]{{1, 2, 3}, {-1, 0.5, 0}});
        final DComplexMatrix m = sample().muli(x);
        assertElement("(0,2)", 6, -7.5, m.get(0, 2));
        assertElement("(1,1)", 5.5, -5.75, m.get(1, 1));
        assertElement("(1,0)", -10, 10.5, m.get(1, 0));
    }

    @Test
    public void addAndSubtract() {
        final DComplexMatrix a = sample();
        final DComplexMatrix twice = a.add(a);
        assertElement("a+a", 22, -23, twice.get(1, 1));
        assertArrayEquals(new double[12], twice.sub(twice).data, 0.0);
        assertElement("original kept", 11, -11.5, a.get(1, 1));
    }

    @Test(expected = IllegalArgumentException.class)
    public void shapeMismatchIsRejected() {
        // same number of elements, different shape
        sample().muli(new DComplexMatrix(3, 2));
    }

    @Test
    public void sumRunsInColumnOrder() {
        // column order: (1e16 - 1e16) + 1 + 1 = 2; row order would give 1 (1e16 + 1 rounds to 1e16)
        final DComplexMatrix m = new DComplexMatrix(2, 2);
        m.put(0, 0, 1e16, -1e16).put(0, 1, 1, 1).put(1, 0, -1e16, 1e16).put(1, 1, 1, 1);
        assertElement("sum", 2, 2, m.sum());
    }

    @Test
    public void dupAndCopyAreIndependent() {
        final DComplexMatrix a = sample();
        final DComplexMatrix d = a.dup();
        d.put(0, 0, 99, 99);
        assertElement("dup independent", 0, -0.5, a.get(0, 0));

        final DComplexMatrix c = new DComplexMatrix(2, 3).copy(a);
        assertArrayEquals(a.data, c.data, 0.0);
        c.put(1, 2, 0, 0);
        assertElement("copy independent", 12, -12.5, a.get(1, 2));
    }

    @Test
    public void expiFromBothPhaseLayouts() {
        final double[][] phase = {{0, Math.PI / 2, 1}, {-1, Math.PI, 2}};
        final DComplexMatrix fromArray = DComplexMatrix.expi(phase);
        final DComplexMatrix fromMatrix = DComplexMatrix.expi(new DMatrixRMaj(phase));
        assertArrayEquals(fromArray.data, fromMatrix.data, 0.0);
        assertEquals(2, fromArray.rows);
        assertEquals(3, fromArray.columns);
        assertElement("expi(1,2)", Math.cos(2), Math.sin(2), fromArray.get(1, 2));
    }
}
