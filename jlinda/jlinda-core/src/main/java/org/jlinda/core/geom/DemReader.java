package org.jlinda.core.geom;

import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.dataop.dem.ElevationModel;

import java.util.concurrent.CancellationException;

/**
 * Reads heights from an elevation model, reporting failures as {@link DemReadException}.
 */
public final class DemReader {

    private DemReader() {
    }

    /**
     * @return the height as the elevation model reports it: its no-data value or NaN where it has none
     */
    public static double getElevation(final ElevationModel dem, final GeoPos geoPos) {
        try {
            return dem.getElevation(geoPos);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw new DemReadException(e);
        }
    }

    /**
     * @return the height, or NaN where the DEM has none
     */
    public static double getElevation(final ElevationModel dem, final GeoPos geoPos, final double noDataValue) {
        final double height = getElevation(dem, geoPos);
        return height == noDataValue ? Double.NaN : height;
    }

    /**
     * @return the DEM sample, or NaN where the DEM has none
     */
    public static double getSample(final ElevationModel dem, final double pixelX, final double pixelY) {
        try {
            return dem.getSample(pixelX, pixelY);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            throw new DemReadException(e);
        }
    }
}
