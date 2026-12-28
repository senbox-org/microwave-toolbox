package org.jlinda.core.geom;

import org.esa.snap.core.gpf.OperatorException;

import java.util.concurrent.CancellationException;

/**
 * A DEM tile exists but could not be fetched or read. It is not the same as a position without elevation,
 * which the elevation models report as no-data: computing on would silently give wrong heights, so code that
 * tolerates other failures must let this one through.
 */
public class DemReadException extends OperatorException {

    public DemReadException(final Exception cause) {
        super("The DEM could not be read: " + (cause.getMessage() != null ? cause.getMessage() : cause.toString()), cause);
    }

    public DemReadException(final String message, final Throwable cause) {
        super(message, cause);
    }

    /**
     * To be called first by a catch block that tolerates or converts failures: throws the DEM failure or the
     * cancellation that caused the given exception, and returns if there is none.
     */
    public static void rethrow(final Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) {
            if (c instanceof DemReadException) {
                throw (DemReadException) c;
            }
            if (c instanceof CancellationException) {
                throw (CancellationException) c;
            }
        }
    }
}
