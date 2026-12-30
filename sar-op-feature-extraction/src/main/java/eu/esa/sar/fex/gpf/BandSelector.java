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
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the backscatter band to use when the user names none. Several equally good bands are an error, not a guess. */
public final class BandSelector {

    // in order of preference, other names come last
    private static final String[] CALIBRATED = {"sigma0", "gamma0", "beta0"};
    private static final String[] UNCALIBRATED = {"intensity", "amplitude"};

    private static final Pattern TWO_DATES = Pattern.compile("\\d{1,2}[A-Za-z]{3}\\d{4}.*\\d{1,2}[A-Za-z]{3}\\d{4}");

    private static final Pattern DATE = Pattern.compile("(?<!\\d)\\d{1,2}[a-z]{3}\\d{4}");
    private static final Pattern QUANTITY = Pattern.compile("sigma0|gamma0|beta0|intensity|amplitude");

    private BandSelector() {
    }

    /** True for the intensity of an interferogram, which has the unit of a backscatter band but is not one. */
    public static boolean isInterferogramBand(final Band band) {
        final String name = band.getName().toLowerCase(Locale.ENGLISH);
        return name.contains("_ifg") || name.startsWith("ifg") || TWO_DATES.matcher(name).find();
    }

    /** The polarization in a band name, or "" if there is none or more than one (OperatorUtils throws then). */
    public static String getPolarization(final String bandName) {
        try {
            final String polarization = OperatorUtils.getPolarizationFromBandName(bandName);
            return polarization != null ? polarization : "";
        } catch (OperatorException e) {
            return "";
        }
    }

    private static String getPolarization(final Band band, final MetadataElement absRoot) {
        try {
            final String polarization = OperatorUtils.getBandPolarization(band.getName(), absRoot);
            return polarization != null ? polarization : "";
        } catch (OperatorException e) {
            return "";
        }
    }

    /**
     * The backscatter band of the first of the given polarizations that the product has, or null. Bands with the
     * polarization in the name come before those that only have the one of the product, and calibrated bands before
     * others.
     */
    public static Band findByPolarization(final Product product, final MetadataElement absRoot,
                                          final String... polarizations) {
        return findByPolarization(product, absRoot, band -> true, polarizations);
    }

    /** As above, among the bands that the filter accepts. */
    public static Band findByPolarization(final Product product, final MetadataElement absRoot,
                                          final Predicate<Band> filter, final String... polarizations) {
        for (final String polarization : polarizations) {
            final List<Band> named = new ArrayList<>();
            final List<Band> unnamed = new ArrayList<>();
            for (final Band band : product.getBands()) {
                if (Backscatter.isBackscatter(band) && !isInterferogramBand(band) && filter.test(band)
                        && polarization.equalsIgnoreCase(getPolarization(band, absRoot))) {
                    (getPolarization(band.getName()).isEmpty() ? unnamed : named).add(band);
                }
            }
            if (!named.isEmpty() || !unnamed.isEmpty()) {
                return selectPreferred(named.isEmpty() ? unnamed : named);
            }
        }
        return null;
    }

    /**
     * The cross-pol band that belongs to a co-pol band: of the same quantity and date, if the names tell them.
     */
    public static Band findCrossPol(final Product product, final MetadataElement absRoot, final Band coPolBand) {
        final String coPol = getPolarization(coPolBand, absRoot);
        final String[] crossPols = "hh".equalsIgnoreCase(coPol) ? new String[]{"hv", "vh"} : new String[]{"vh", "hv"};
        if (!coPol.isEmpty()) {
            for (final String crossPol : crossPols) {
                final String wanted = coPolBand.getName().toLowerCase(Locale.ENGLISH)
                        .replace(coPol.toLowerCase(Locale.ENGLISH), crossPol);
                for (final Band band : product.getBands()) {
                    if (band != coPolBand && Backscatter.isBackscatter(band) && band.getName().equalsIgnoreCase(wanted)) {
                        return band;
                    }
                }
            }
        }
        // in a stack the number of the secondary image differs between the polarizations, the date does not
        final String date = getDate(coPolBand);
        final Predicate<Band> sameDate = band -> date.isEmpty() || getDate(band).isEmpty() || getDate(band).equals(date);
        final Band sameQuantity = findByPolarization(product, absRoot,
                sameDate.and(band -> getQuantity(band).equals(getQuantity(coPolBand))), crossPols);
        return sameQuantity != null ? sameQuantity : findByPolarization(product, absRoot, sameDate, crossPols);
    }

    /** sigma0, gamma0, beta0, intensity or amplitude, or "" if the name has none of them. */
    public static String getQuantity(final Band band) {
        final Matcher matcher = QUANTITY.matcher(band.getName().toLowerCase(Locale.ENGLISH));
        return matcher.find() ? matcher.group() : "";
    }

    private static String getDate(final Band band) {
        final Matcher matcher = DATE.matcher(band.getName().toLowerCase(Locale.ENGLISH));
        return matcher.find() ? matcher.group() : "";
    }

    /** The preferred band of a list that is not empty. */
    public static Band selectPreferred(final List<Band> candidates) {
        int bestRank = Integer.MAX_VALUE;
        Band best = null;
        Band rival = null;
        for (final Band band : candidates) {
            final int rank = getRank(band.getName());
            if (rank < bestRank) {
                bestRank = rank;
                best = band;
                rival = null;
            } else if (rank == bestRank && !isSameData(best, band)) {
                rival = band;
            }
        }
        if (rival != null) {
            throw new OperatorException("Ambiguous backscatter band: both '" + best.getName() + "' and '"
                    + rival.getName() + "' can be used. Name the band in the parameters if the operator has one for "
                    + "it, or keep only one of them in the source product.");
        }
        return best;
    }

    // a band and its virtual dB version hold the same data
    public static boolean isSameData(final Band a, final Band b) {
        return stripDb(a.getName()).equals(stripDb(b.getName()));
    }

    private static String stripDb(final String name) {
        final String lower = name.toLowerCase(Locale.ENGLISH);
        return lower.endsWith("_db") ? lower.substring(0, lower.length() - 3) : lower;
    }

    private static int getRank(final String bandName) {
        final String name = bandName.toLowerCase(Locale.ENGLISH);
        for (int i = 0; i < CALIBRATED.length; i++) {
            if (name.startsWith(CALIBRATED[i])) {
                return i;
            }
        }
        for (int i = 0; i < UNCALIBRATED.length; i++) {
            if (name.startsWith(UNCALIBRATED[i])) {
                return CALIBRATED.length + i;
            }
        }
        return CALIBRATED.length + UNCALIBRATED.length;
    }
}
