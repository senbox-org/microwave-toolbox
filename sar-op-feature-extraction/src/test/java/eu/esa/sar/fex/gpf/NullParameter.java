/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf;

import org.esa.snap.core.gpf.Operator;

import java.lang.reflect.Field;

/**
 * Sets a parameter field to null, as a graph or parameter dialog with an empty field does.
 * {@code Operator.setParameter(name, null)} removes the parameter instead and leaves the field at its default.
 */
public final class NullParameter {

    private NullParameter() {
    }

    public static void set(final Operator operator, final String... names) throws ReflectiveOperationException {
        for (final String name : names) {
            final Field field = operator.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(operator, null);
        }
    }
}
