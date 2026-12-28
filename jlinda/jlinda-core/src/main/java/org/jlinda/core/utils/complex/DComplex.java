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

/**
 * Mutable complex double, replacing {@code org.jblas.ComplexDouble}. The arithmetic follows jblas
 * operation for operation, so results are bit-identical to it. Methods ending in {@code i} work in place
 * and return {@code this}; the others return a new value.
 */
public final class DComplex {

    private double r;
    private double i;

    public DComplex(double real, double imag) {
        this.r = real;
        this.i = imag;
    }

    public DComplex(double real) {
        this(real, 0.0);
    }

    public double real() {
        return r;
    }

    public double imag() {
        return i;
    }

    public DComplex set(double real, double imag) {
        this.r = real;
        this.i = imag;
        return this;
    }

    public DComplex dup() {
        return new DComplex(r, i);
    }

    public double abs() {
        return Math.sqrt(r * r + i * i);
    }

    public DComplex conj() {
        return new DComplex(r, -i);
    }

    public DComplex conji() {
        i = -i;
        return this;
    }

    public DComplex add(DComplex c) {
        return dup().addi(c);
    }

    public DComplex addi(DComplex c) {
        r += c.r;
        i += c.i;
        return this;
    }

    public DComplex add(double v) {
        return new DComplex(r + v, i);
    }

    public DComplex sub(DComplex c) {
        return dup().subi(c);
    }

    public DComplex subi(DComplex c) {
        r -= c.r;
        i -= c.i;
        return this;
    }

    public DComplex mul(DComplex c) {
        return dup().muli(c);
    }

    public DComplex muli(DComplex c) {
        final double newR = r * c.r - i * c.i;
        final double newI = r * c.i + i * c.r;
        r = newR;
        i = newI;
        return this;
    }

    public DComplex mul(double v) {
        return new DComplex(r * v, i * v);
    }

    public DComplex div(DComplex c) {
        return dup().divi(c);
    }

    public DComplex divi(DComplex c) {
        final double d = c.r * c.r + c.i * c.i;
        final double newR = (r * c.r + i * c.i) / d;
        final double newI = (i * c.r - r * c.i) / d;
        r = newR;
        i = newI;
        return this;
    }

    public DComplex div(double v) {
        return new DComplex(r / v, i / v);
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof DComplex)) {
            return false;
        }
        final DComplex c = (DComplex) o;
        return Double.compare(r, c.r) == 0 && Double.compare(i, c.i) == 0;
    }

    @Override
    public int hashCode() {
        return Double.hashCode(r) * 31 + Double.hashCode(i);
    }

    @Override
    public String toString() {
        return i >= 0 ? r + " + " + i + "i" : r + " - " + (-i) + "i";
    }
}
