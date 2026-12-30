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

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.engine_utilities.datamodel.Unit;

/**
 * Converts calibrated backscatter samples of any supported unit to one common basis.
 * <p>
 * {@code AMPLITUDE_DB} is {@code 10*log10(amplitude)}: this is what SNAP's {@code LinearTodB} operator writes and
 * what the ERS and ASAR calibrators read. It is half the value of the {@code INTENSITY_DB} of the same pixel, so
 * it cannot be used as an intensity in dB directly.
 */
public final class Backscatter {

    private Backscatter() {
    }

    /** True for bands with a (linear or dB) amplitude or intensity unit. */
    public static boolean isBackscatter(final Band band) {
        final Unit.UnitType unitType = Unit.getUnitType(band);
        return unitType == Unit.UnitType.INTENSITY || unitType == Unit.UnitType.INTENSITY_DB
                || unitType == Unit.UnitType.AMPLITUDE || unitType == Unit.UnitType.AMPLITUDE_DB;
    }

    /** True for a linear sample of zero or less: a fill value, or below the noise that was subtracted. */
    public static boolean isEmpty(final double sample, final Unit.UnitType unitType) {
        return unitType != Unit.UnitType.INTENSITY_DB && unitType != Unit.UnitType.AMPLITUDE_DB && sample <= 0.0;
    }

    /** Linear intensity; negative linear samples become 0, NaN stays NaN. */
    public static double toLinearIntensity(final double sample, final Unit.UnitType unitType) {
        switch (unitType) {
            case INTENSITY_DB:
                return Math.pow(10.0, sample / 10.0);
            case AMPLITUDE_DB:
                return Math.pow(10.0, sample / 5.0);
            case AMPLITUDE:
                final double amplitude = Math.max(sample, 0.0);
                return amplitude * amplitude;
            default:
                return Math.max(sample, 0.0);
        }
    }

    /**
     * Intensity in dB; NaN stays NaN.
     *
     * @param linearFloor smallest linear sample (in the unit of the band) used in the logarithm
     */
    public static double toIntensityDb(final double sample, final Unit.UnitType unitType, final double linearFloor) {
        switch (unitType) {
            case INTENSITY_DB:
                return sample;
            case AMPLITUDE_DB:
                return 2.0 * sample;
            case AMPLITUDE:
                return 20.0 * Math.log10(Math.max(sample, linearFloor));
            default:
                return 10.0 * Math.log10(Math.max(sample, linearFloor));
        }
    }
}
