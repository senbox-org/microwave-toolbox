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

import eu.esa.sar.fex.gpf.BandSelector;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.text.DateFormat;
import java.text.ParseException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Discovers coherence bands in a stack, pairs each to its (reference, secondary)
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

    /** One coherence band and the two acquisition dates it connects, the reference date being the earlier one. */
    public static final class CoherencePair {
        public final Band band;
        public final String referenceDate;
        public final String secondaryDate;
        public final long referenceEpochMillis;
        public final long secondaryEpochMillis;

        CoherencePair(final Band band, final String referenceDate, final String secondaryDate,
                      final long referenceEpochMillis, final long secondaryEpochMillis) {
            this.band = band;
            this.referenceDate = referenceDate;
            this.secondaryDate = secondaryDate;
            this.referenceEpochMillis = referenceEpochMillis;
            this.secondaryEpochMillis = secondaryEpochMillis;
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
     *
     * @param polarization if not empty, bands named after another polarization are left out
     */
    public static List<CoherencePair> findCoherenceBands(final Product product, final String polarization) {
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
            final String bandPol = BandSelector.getPolarization(band.getName());
            if (polarization != null && !polarization.isEmpty() && !bandPol.isEmpty()
                    && !bandPol.equalsIgnoreCase(polarization)) {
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
     * native {@code ddMMMyyyy} token format), the co-event pair is the one that
     * spans the event: reference date before it, secondary date on or after it.
     * Exactly one match is required. The baseline is made of the pairs that end
     * before the event; pairs that start on or after it are not used. Otherwise,
     * the pair with the more recent secondary date is taken as the co-event pair.
     */
    public static Selection selectCoEvent(final List<CoherencePair> pairs, final String eventDate) {
        if (pairs.size() < 2) {
            throw new IllegalArgumentException(
                    "At least 2 coherence bands are required (>=1 pre-event baseline + 1 co-event), found "
                            + pairs.size() + ".");
        }

        final CoherencePair coEvent;
        final List<CoherencePair> preEvent = new ArrayList<>();
        if (eventDate != null && !eventDate.trim().isEmpty()) {
            final long eventMillis = parseEventDate(eventDate.trim());
            final List<CoherencePair> matches = new ArrayList<>();
            for (final CoherencePair p : pairs) {
                if (p.secondaryEpochMillis < eventMillis) {
                    preEvent.add(p);
                } else if (p.referenceEpochMillis < eventMillis) {
                    matches.add(p);
                }
            }
            if (matches.isEmpty()) {
                throw new IllegalArgumentException("No coherence band spans eventDate '" + eventDate
                        + "' (reference date before it, secondary date on or after it).");
            }
            if (matches.size() > 1) {
                final StringBuilder names = new StringBuilder();
                for (final CoherencePair p : matches) {
                    names.append(names.length() > 0 ? ", " : "").append(p.band.getName());
                }
                throw new IllegalArgumentException("Ambiguous co-event pair: " + matches.size()
                        + " coherence bands span eventDate '" + eventDate + "' [" + names + "]. Keep one of them in "
                        + "the stack, or set the polarization if they differ in that only.");
            }
            coEvent = matches.get(0);
        } else {
            // Auto-selecting "the pair with the latest secondary date" as the co-event pair is only
            // safe when there are exactly 2 pairs total - the minimal, unambiguous-by-construction
            // case (one baseline pair, one co-event pair). With 3+ pairs, a redundant/multi-reference
            // network (plausible input from MultiMasterInSAROp/SBASInversionOp, or any ongoing
            // time-series-monitoring stack that happens to also be used for damage mapping) can
            // have a topology where "latest secondary date" is not actually the pair spanning the real
            // event - silently guessing would be a quiet wrong answer, not a crash. A stricter,
            // date-interval-nesting check was tried here and rejected: it falsely flagged the
            // perfectly legitimate "star" network (several pairs sharing one reference date)
            // that TestCoherenceBaseline already exercises, because that shape is geometrically
            // indistinguishable from a genuinely ambiguous network using date intervals alone.
            if (pairs.size() > 2) {
                throw new IllegalArgumentException("Cannot auto-select a co-event pair from " + pairs.size()
                        + " coherence bands without eventDate - auto-selection is only unambiguous for the "
                        + "minimal case of exactly 2 pairs (1 baseline + 1 co-event). Set Event Date, and Polarization "
                        + "if the bands differ in it.");
            }
            CoherencePair latest = pairs.get(0);
            for (final CoherencePair p : pairs) {
                if (p.secondaryEpochMillis > latest.secondaryEpochMillis) {
                    latest = p;
                }
            }
            coEvent = latest;
            for (final CoherencePair p : pairs) {
                if (p != coEvent && p.secondaryEpochMillis == coEvent.secondaryEpochMillis) {
                    throw new IllegalArgumentException("Both coherence bands ('" + pairs.get(0).band.getName()
                            + "', '" + pairs.get(1).band.getName() + "') end on the same date, so neither is a "
                            + "pre-event baseline. A pair of two acquisitions before the event is needed.");
                }
                if (p != coEvent) {
                    preEvent.add(p);
                }
            }
        }

        // a baseline of another polarization has another coherence level
        final String polarization = BandSelector.getPolarization(coEvent.band.getName());
        preEvent.removeIf(p -> !BandSelector.getPolarization(p.band.getName()).equalsIgnoreCase(polarization));

        if (preEvent.isEmpty()) {
            throw new IllegalArgumentException(
                    "No pre-event coherence band of the same polarization remained after selecting the co-event pair '"
                            + coEvent.band.getName() + "'.");
        }
        return new Selection(coEvent, preEvent);
    }

    private static long parseEventDate(final String s) {
        try {
            if (s.matches("\\d{4}-\\d{2}-\\d{2}")) {
                return LocalDate.parse(s).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli();
            }
            if (s.matches("\\d{1,2}[A-Za-z]{3}\\d{4}")) {
                final DateFormat format = ProductData.UTC.createDateFormat("ddMMMyyyy");
                format.setLenient(false);
                return format.parse(s).getTime();
            }
        } catch (DateTimeParseException | ParseException e) {
            // reported below
        }
        throw new IllegalArgumentException("Event Date '" + s + "' is not a date. Use the format 2026-03-31 or 31Mar2026.");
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
