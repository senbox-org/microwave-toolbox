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
package eu.esa.sar.sentinel1.gpf;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.jlinda.core.geom.DemReadException;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Callers that tolerate a failed Back-Geocoding, such as the bias estimation of a stack, must be able to tell that
 * the DEM is the reason.
 */
public class TestBackGeocodingDemFailure {

    @Test
    @STTM("SNAP-4411")
    public void testMissingElevationModelIsNamed() throws Exception {
        final File missing = new File("target/missing_dem.tif");
        for (final File external : new File[]{null, missing}) {
            final BackGeocodingOp op = new BackGeocodingOp();
            set(op, "demName", "no such DEM");
            set(op, "demResamplingMethod", "BILINEAR_INTERPOLATION");
            set(op, "externalDEMFile", external);
            for (int tile = 0; tile < 2; tile++) {
                final Throwable t = failureOf(op, "getElevationModel");
                assertTrue(String.valueOf(t), t instanceof DemReadException);
                assertTrue(t.getMessage(), t.getMessage().startsWith("Unable to load elevation model '" +
                        (external == null ? "no such DEM" : missing.getPath()) + "'"));
                assertNotNull(t.getCause());
                assertFalse((Boolean) field("isElevationModelAvailable").get(op));
            }
        }
    }

    @Test
    @STTM("SNAP-4411")
    public void testFailedReadAndCancellation() throws Exception {
        final BackGeocodingOp op = new BackGeocodingOp();
        final ElevationModel dem = mock(ElevationModel.class);
        when(dem.getDescriptor()).thenReturn(mock(ElevationModelDescriptor.class));
        final Sentinel1Utils.SubSwathInfo subSwath = new Sentinel1Utils.SubSwathInfo();
        subSwath.latitude = new double[][]{{10}};
        subSwath.longitude = new double[][]{{-68}};
        set(op, "dem", dem);
        set(op, "mSubSwath", new Sentinel1Utils.SubSwathInfo[]{subSwath});
        set(op, "subSwathIndex", 1);

        final IOException failure = new IOException("tile download failed");
        when(dem.getElevation(any())).thenThrow(failure);
        final Throwable t = failureOf(op, "computeBurstOffset");
        assertTrue(String.valueOf(t), t instanceof DemReadException);
        assertEquals("The DEM could not be read: tile download failed", t.getMessage());
        assertSame(failure, t.getCause());

        final CancellationException cancellation = new CancellationException();
        final ElevationModel cancelled = mock(ElevationModel.class);
        when(cancelled.getElevation(any())).thenThrow(cancellation);
        set(op, "dem", cancelled);
        assertSame(cancellation, failureOf(op, "computeBurstOffset"));
        assertFalse((Boolean) field("burstOffsetComputed").get(op));
    }

    private static Throwable failureOf(final BackGeocodingOp op, final String method) throws Exception {
        final Method m = BackGeocodingOp.class.getDeclaredMethod(method);
        m.setAccessible(true);
        try {
            m.invoke(op);
        } catch (InvocationTargetException e) {
            return e.getCause();
        }
        throw new AssertionError(method + " hid the DEM failure");
    }

    private static void set(final BackGeocodingOp op, final String name, final Object value) throws Exception {
        field(name).set(op, value);
    }

    private static Field field(final String name) throws Exception {
        final Field f = BackGeocodingOp.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }
}
