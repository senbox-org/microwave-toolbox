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
package eu.esa.sar.fex.gpf.disaster;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discovers coherence bands in a stack, pairs each to its (master, slave)
 * acquisition dates, and splits a set of pairs into a single co-event pair
 * plus the remaining pre-event baseline pairs, §2.1/§3 of
 * {@code docs/Damage-Proxy-Map-Op-Spec.md}.
 * <p>
 * The {@code ddMMMyyyy} band-name date-token convention and "last two date
 * tokens" extraction logic match {@code SBASInversionOp}'s {@code Network}
 * builder (sar-op-insar) exactly, but are re-implemented here rather than
 * imported, to avoid a new cross-module compile dependency — see the spec's
 * §6 file-layout note.
 */
public final class CoherenceBaseline {

    private static final Pattern DATE_PATTERN = Pattern.compile("(\\d{1,2}[A-Za-z]{3}\\d{4})");
    private static final String COH_BAND_PREFIX = "coh_";

    private CoherenceBaseline() {
    }

    /** One coherence band and the two acquisition dates it connects, ordered master &lt; slave chronologically. */
    public static final class CoherencePair {
        public final Band band;
        public final String masterDate;
        public final String slaveDate;
        public final long masterEpochMillis;
        public final long slaveEpochMillis;

        CoherencePair(final Band band, final String masterDate, final String slaveDate,
                      final long masterEpochMillis, final long slaveEpochMillis) {
            this.band = band;
            this.masterDate = masterDate;
            this.slaveDate = slaveDate;
            this.masterEpochMillis = masterEpochMillis;
            this.slaveEpochMillis = slaveEpochMillis;
        }
    }

    /** The result of splitting a stack's coherence pairs into one co-event pair plus the rest as pre-event baseline. */
    public static final class Selection {
        public final CoherencePair coEvent;
        public final List<CoherencePair> preEvent;

        Selection(final CoherencePair coEvent, final List<CoherencePair> preEvent) {
            this.coEvent = coEvent;
            this.preEvent = preEvent;
        }
    }

    /**
     * Finds every coherence band in {@code product} (unit {@link Unit#COHERENCE}
     * or a name starting with {@code "coh_"}, per {@code CoherenceOp}'s and
     * {@code MultiMasterInSAROp}'s conventions) and resolves its date pair.
     */
    public static List<CoherencePair> findCoherenceBands(final Product product) {
        final DateFormat dateFormat = ProductData.UTC.createDateFormat("ddMMMyyyy");
        final List<CoherencePair> pairs = new ArrayList<>();

        for (final Band band : product.getBands()) {
            final String unit = band.getUnit();
            final boolean isCoherence = Unit.COHERENCE.equals(unit) || band.getName().startsWith(COH_BAND_PREFIX);
            if (!isCoherence) {
                continue;
            }
            final String[] dates = extractLastTwoDates(band.getName());
            if (dates == null) {
                continue;
            }
            final long t0 = parseSafe(dateFormat, dates[0]);
            final long t1 = parseSafe(dateFormat, dates[1]);
            if (t0 <= t1) {
                pairs.add(new CoherencePair(band, dates[0], dates[1], t0, t1));
            } else {
                pairs.add(new CoherencePair(band, dates[1], dates[0], t1, t0));
            }
        }
        return pairs;
    }

    /**
     * Splits {@code pairs} into the single co-event pair and the remaining
     * pre-event baseline pairs.
     * <p>
     * If {@code eventDate} is supplied ({@code "YYYY-MM-DD"}, or the stack's
     * native {@code ddMMMyyyy} token format is also accepted for
     * convenience), the co-event pair is the one whose slave date is on or
     * after it; exactly one match is required. Otherwise, the pair with the
     * most recent slave date is taken as the co-event pair.
     */
    public static Selection selectCoEvent(final List<CoherencePair> pairs, final String eventDate) {
        if (pairs.size() < 2) {
            throw new IllegalArgumentException(
                    "At least 2 coherence bands are required (>=1 pre-event baseline + 1 co-event), found "
                            + pairs.size() + ".");
        }

        final CoherencePair coEvent;
        if (eventDate != null && !eventDate.trim().isEmpty()) {
            final long eventMillis = parseEventDate(eventDate.trim());
            final List<CoherencePair> matches = new ArrayList<>();
            for (final CoherencePair p : pairs) {
                if (p.slaveEpochMillis >= eventMillis) {
                    matches.add(p);
                }
            }
            if (matches.isEmpty()) {
                throw new IllegalArgumentException("No coherence band has a slave date on or after eventDate '"
                        + eventDate + "'.");
            }
            if (matches.size() > 1) {
                throw new IllegalArgumentException("Multiple coherence bands (" + matches.size()
                        + ") have a slave date on or after eventDate '" + eventDate + "' - ambiguous co-event "
                        + "pair. Narrow eventDate or supply a stack with exactly one co-event pair.");
            }
            coEvent = matches.get(0);
        } else {
            // Auto-selecting "the pair with the latest slave date" as the co-event pair is only
            // safe when there are exactly 2 pairs total - the minimal, unambiguous-by-construction
            // case (one baseline pair, one co-event pair). With 3+ pairs, a redundant/multi-reference
            // network (plausible input from MultiMasterInSAROp/SBASInversionOp, or any ongoing
            // time-series-monitoring stack that happens to also be used for damage mapping) can
            // have a topology where "latest slave date" is not actually the pair spanning the real
            // event - silently guessing would be a quiet wrong answer, not a crash. A stricter,
            // date-interval-nesting check was tried here and rejected: it falsely flagged the
            // perfectly legitimate "star" network (several pairs sharing one reference master date)
            // that TestCoherenceBaseline already exercises, because that shape is geometrically
            // indistinguishable from a genuinely ambiguous network using date intervals alone.
            if (pairs.size() > 2) {
                throw new IllegalArgumentException("Cannot auto-select a co-event pair from " + pairs.size()
                        + " coherence bands without eventDate - auto-selection is only unambiguous for the "
                        + "minimal case of exactly 2 pairs (1 baseline + 1 co-event). Pass eventDate explicitly.");
            }
            CoherencePair latest = pairs.get(0);
            for (final CoherencePair p : pairs) {
                if (p.slaveEpochMillis > latest.slaveEpochMillis) {
                    latest = p;
                }
            }
            coEvent = latest;
        }

        final List<CoherencePair> preEvent = new ArrayList<>();
        for (final CoherencePair p : pairs) {
            if (p != coEvent) {
                preEvent.add(p);
            }
        }
        if (preEvent.isEmpty()) {
            throw new IllegalArgumentException(
                    "No pre-event baseline coherence band remained after selecting the co-event pair.");
        }
        return new Selection(coEvent, preEvent);
    }

    private static long parseEventDate(final String s) {
        try {
            return ProductData.UTC.createDateFormat("yyyy-MM-dd").parse(s).getTime();
        } catch (Exception ignoreIso) {
            try {
                return ProductData.UTC.createDateFormat("ddMMMyyyy").parse(s).getTime();
            } catch (Exception ex) {
                throw new IllegalArgumentException(
                        "Could not parse eventDate '" + s + "' as yyyy-MM-dd or ddMMMyyyy", ex);
            }
        }
    }

    private static long parseSafe(final DateFormat df, final String s) {
        try {
            return df.parse(s).getTime();
        } catch (Exception ex) {
            throw new IllegalArgumentException("Could not parse epoch date '" + s + "' as ddMMMyyyy", ex);
        }
    }

    /** Returns the LAST TWO ddMMMyyyy tokens in {@code name}, in order of appearance, or null if fewer than 2. */
    private static String[] extractLastTwoDates(final String name) {
        final Matcher m = DATE_PATTERN.matcher(name);
        String d1 = null, d2 = null;
        while (m.find()) {
            d1 = d2;
            d2 = m.group(1);
        }
        if (d1 == null || d2 == null) {
            return null;
        }
        return new String[]{d1, d2};
    }
}
