/*
 * Copyright (C) 2026 SkyWatch Space Applications Inc. https://www.skywatch.com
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
package eu.esa.sar.iogdal.umbra;

import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.SystemUtils;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * Normalised view of the Umbra delivery metadata. Umbra has shipped three JSON schemas for its detected
 * products, all of which are read here:
 * <ul>
 *     <li>camelCase {@code *_METADATA.json} (versions 1.0.0 and 2.0.0): {@code collects[]}, {@code derivedProducts{GEC,SICD}}</li>
 *     <li>snake_case {@code *_METADATA.json} 1.2.0 and {@code *_MM.json} 3.x: {@code derived_products.detected_image},
 *     {@code qa}, {@code geometry}, {@code scene_extent_geojson}</li>
 *     <li>the STAC item {@code *.stac.v2.json} (the only metadata in some archive deliveries)</li>
 * </ul>
 * Fields missing from the primary metadata are taken from the STAC item when one is supplied.
 */
final class UmbraMetadata {

    static final String ASCENDING = "ASCENDING";
    static final String DESCENDING = "DESCENDING";

    String version;
    /** Detected-image size as stated in the metadata: rows are image lines, columns are samples. */
    Integer numRows, numCols;
    ProductData.UTC startTime, endTime;
    String polarization;
    Double radarFrequencyMHz;
    String lookDirection;
    Double incidenceAngleDeg;
    String pass;
    String passSource;
    double[] sceneCentreLatLon;
    double[][] footprintLatLon;
    String acquisitionMode, satellite, productSku;
    Double rangeResolution, azimuthResolution, rangeLooks, azimuthLooks;
    Double calibrationScale;

    private UmbraMetadata() {
    }

    static UmbraMetadata parse(final JSONObject primary, final JSONObject stac) {
        final UmbraMetadata m = new UmbraMetadata();
        if (primary != null) {
            m.version = str(primary.get("version"));
            if (primary.containsKey("collects")) {
                m.readCamelCase(primary);
            } else if (primary.containsKey("derived_products") || primary.containsKey("qa")) {
                m.readSnakeCase(primary);
            } else if (primary.containsKey("properties")) {
                m.readStac(primary);
            }
        }
        if (stac != null) {
            m.readStac(stac);
        }
        return m;
    }

    // ---- camelCase 1.0.0 / 2.0.0 ----

    private void readCamelCase(final JSONObject json) {
        acquisitionMode = first(acquisitionMode, str(json.get("imagingMode")));
        satellite = first(satellite, str(json.get("umbraSatelliteName")));
        productSku = first(productSku, str(json.get("productSku")));

        final JSONObject collect = firstObject(json.get("collects"));
        if (collect != null) {
            startTime = first(startTime, time(collect.get("startAtUTC")));
            endTime = first(endTime, time(collect.get("endAtUTC")));
            polarization = first(polarization, pol(firstValue(collect.get("polarizations"))));
            final Double hz = num(collect.get("radarCenterFrequencyHz"));
            if (hz != null) {
                radarFrequencyMHz = first(radarFrequencyMHz, hz / 1.0e6);
            }
            lookDirection = first(lookDirection, look(str(collect.get("observationDirection"))));
            incidenceAngleDeg = first(incidenceAngleDeg, num(collect.get("angleIncidenceDegrees")));
            final double[] centre = lonLatToLatLon(collect.get("sceneCenterPointLla") instanceof JSONObject ?
                    ((JSONObject) collect.get("sceneCenterPointLla")).get("coordinates") : null);
            sceneCentreLatLon = first(sceneCentreLatLon, centre);
            footprintLatLon = first(footprintLatLon, ring(collect.get("footprintPolygonLla")));
        }

        final JSONObject derived = (JSONObject) json.get("derivedProducts");
        if (derived != null) {
            final JSONObject gec = firstObject(derived.get("GEC"));
            if (gec != null) {
                numRows = first(numRows, integer(gec.get("numRows")));
                numCols = first(numCols, integer(gec.get("numColumns")));
                final JSONObject res = (JSONObject) gec.get("groundResolution");
                if (res != null) {
                    rangeResolution = first(rangeResolution, num(res.get("rangeMeters")));
                    azimuthResolution = first(azimuthResolution, num(res.get("azimuthMeters")));
                }
                final JSONObject looks = (JSONObject) gec.get("looks");
                if (looks != null) {
                    rangeLooks = first(rangeLooks, num(looks.get("range")));
                    azimuthLooks = first(azimuthLooks, num(looks.get("azimuth")));
                }
                calibrationScale = first(calibrationScale, calibrationScale(gec, json));
            }
            // The satelliteTrack label of the 2023 deliveries is wrong for some collects (2023-05-06 UMBRA-04 and
            // 2023-05-08 UMBRA-05 are labelled opposite to their SICD orbit). The SICD aperture reference point
            // polynomial is the orbit itself, so the pass is taken from its velocity at the centre of aperture.
            final JSONObject sicd = firstObject(derived.get("SICD"));
            if (sicd != null && collect != null && pass == null) {
                final double[] z = arpZ(sicd);
                final Double tCoa = coaTime(collect);
                if (z != null) {
                    pass = passFromArp(z, tCoa != null ? tCoa : 0.0);
                    passSource = "SICD aperture reference point polynomial";
                }
            }
        }
        if (pass == null && collect != null) {
            pass = passLabel(str(collect.get("satelliteTrack")));
            if (pass != null) {
                passSource = "satelliteTrack label";
            }
        }
    }

    private static double[] arpZ(final JSONObject sicd) {
        final JSONObject arp = (JSONObject) sicd.get("apertureReferencePointPolynomial");
        if (arp == null || !(arp.get("Z") instanceof JSONObject)) {
            return null;
        }
        final Object coefs = ((JSONObject) arp.get("Z")).get("Coefs");
        if (!(coefs instanceof JSONArray) || ((JSONArray) coefs).isEmpty()) {
            return null;
        }
        final JSONArray a = (JSONArray) coefs;
        final double[] c = new double[a.size()];
        for (int i = 0; i < c.length; i++) {
            c[i] = ((Number) a.get(i)).doubleValue();
        }
        return c;
    }

    private static Double coaTime(final JSONObject collect) {
        final Object poly = collect.get("timeOfCenterOfAperturePolynomial");
        if (poly instanceof JSONObject) {
            Object c = ((JSONObject) poly).get("Coefs");
            while (c instanceof JSONArray && !((JSONArray) c).isEmpty()) {
                c = ((JSONArray) c).get(0);
            }
            return num(c);
        }
        return null;
    }

    private static Double calibrationScale(final JSONObject gec, final JSONObject root) {
        final String[] candidates = {"scaleFactor", "betaNoughtScaleFactor", "radiometricScaleFactor",
                "calibrationScaleFactor", "betaZeroScaleFactor"};
        for (String name : candidates) {
            for (JSONObject o : new JSONObject[]{gec, root}) {
                final Double v = num(o.get(name));
                if (v != null && v > 0.0) {
                    return v;
                }
            }
        }
        return null;
    }

    // ---- snake_case 1.2.0 / MM 3.x ----

    private void readSnakeCase(final JSONObject json) {
        final JSONObject derived = (JSONObject) json.get("derived_products");
        if (derived != null && derived.get("detected_image") instanceof JSONObject) {
            final JSONObject det = (JSONObject) derived.get("detected_image");
            numRows = first(numRows, integer(det.get("num_rows")));
            numCols = first(numCols, integer(det.get("num_cols")));
            final JSONArray res = (JSONArray) det.get("ground_resolution");
            if (res != null && res.size() == 2) {
                rangeResolution = first(rangeResolution, num(res.get(0)));
                azimuthResolution = first(azimuthResolution, num(res.get(1)));
            }
            rangeLooks = first(rangeLooks, num(det.get("range_looks")));
            azimuthLooks = first(azimuthLooks, num(det.get("azimuth_looks")));
        }
        final JSONObject qa = (JSONObject) json.get("qa");
        if (qa != null) {
            startTime = first(startTime, time(qa.get("collect_start_utc")));
            endTime = first(endTime, time(qa.get("collect_end_utc")));
            satellite = first(satellite, str(qa.get("sensor_name")));
            final String type = str(qa.get("collect_type"));
            if (type != null && type.toUpperCase(Locale.ROOT).contains("SPOTLIGHT")) {
                acquisitionMode = first(acquisitionMode, "SPOTLIGHT");
            }
        }
        final JSONObject geometry = (JSONObject) json.get("geometry");
        if (geometry != null) {
            final String side = str(geometry.get("side_of_track"));
            lookDirection = first(lookDirection, look(side));
            final Double graze = num(geometry.get("graze_angle"));
            if (graze != null) {
                incidenceAngleDeg = first(incidenceAngleDeg, 90.0 - Math.toDegrees(graze));
            }
            final Double azimuth = num(geometry.get("azimuth_angle"));
            if (pass == null && azimuth != null && side != null) {
                pass = passFromGeometry(azimuth, side);
                passSource = "geometry azimuth_angle and side_of_track";
            }
        }
        footprintLatLon = first(footprintLatLon, ring(json.get("scene_extent_geojson")));
        sceneCentreLatLon = first(sceneCentreLatLon, centroid(footprintLatLon));
        // these schemas carry no polarization and no radar frequency; the STAC item, when present, fills them in
    }

    // ---- STAC item ----

    private void readStac(final JSONObject json) {
        final JSONObject p = (JSONObject) json.get("properties");
        if (p == null) {
            return;
        }
        startTime = first(startTime, time(p.get("start_datetime")));
        endTime = first(endTime, time(p.get("end_datetime")));
        if (startTime == null) {
            startTime = time(p.get("datetime"));
        }
        polarization = first(polarization, pol(firstValue(p.get("sar:polarizations"))));
        final Double ghz = num(p.get("sar:center_frequency"));
        if (ghz != null) {
            radarFrequencyMHz = first(radarFrequencyMHz, ghz * 1000.0);
        }
        lookDirection = first(lookDirection, look(str(p.get("sar:observation_direction"))));
        incidenceAngleDeg = first(incidenceAngleDeg, num(p.get("view:incidence_angle")));
        acquisitionMode = first(acquisitionMode, str(p.get("sar:instrument_mode")));
        satellite = first(satellite, str(p.get("platform")));
        rangeResolution = first(rangeResolution, num(p.get("sar:resolution_range")));
        azimuthResolution = first(azimuthResolution, num(p.get("sar:resolution_azimuth")));
        rangeLooks = first(rangeLooks, num(p.get("sar:looks_range")));
        azimuthLooks = first(azimuthLooks, num(p.get("sar:looks_azimuth")));
        if (pass == null) {
            pass = passLabel(str(p.get("sat:orbit_state")));
            if (pass != null) {
                passSource = "STAC sat:orbit_state";
            }
        }
        footprintLatLon = first(footprintLatLon, ring(json.get("geometry")));
        sceneCentreLatLon = first(sceneCentreLatLon, centroid(footprintLatLon));
    }

    // ---- derivations ----

    /** Pass from the sign of the ECEF Z velocity of the aperture reference point polynomial at time t. */
    static String passFromArp(final double[] zCoefs, final double t) {
        double vz = 0;
        for (int k = 1; k < zCoefs.length; k++) {
            vz += k * zCoefs[k] * Math.pow(t, k - 1);
        }
        return vz > 0 ? ASCENDING : DESCENDING;
    }

    /**
     * Pass from the snake_case geometry block. azimuth_angle is the SICD SCPCOA AzimAng (radians clockwise from
     * north of the line from the scene centre towards the platform's ground point). The platform heading is that
     * direction rotated by +90 deg for a right-looking and -90 deg for a left-looking collect. Squint makes this an
     * approximation, but for Umbra's near-polar orbits the north/south sign is robust; verified against the SICD
     * orbit of the 1.2.0 London (descending) and Madrid (ascending) deliveries.
     */
    static String passFromGeometry(final double azimuthRad, final String side) {
        final boolean right = side.toUpperCase(Locale.ROOT).startsWith("R");
        final double heading = azimuthRad + (right ? Math.PI / 2 : -Math.PI / 2);
        return Math.cos(heading) > 0 ? ASCENDING : DESCENDING;
    }

    /**
     * Parses the ISO-8601 variants found in Umbra metadata: "2023-04-01T02:38:32.735236+00:00",
     * "2025-01-14T10:33:27+00:00", "2025-01-14T10:33:32.200000Z", "2023-08-08T23:44:12" (UTC implied) and
     * "2024-09-28 14:56:06.199999+00:00". Fractional seconds are optional and kept to the microsecond.
     */
    static ProductData.UTC parseTime(final String text) {
        if (text == null || text.trim().isEmpty()) {
            return null;
        }
        String iso = text.trim().replace(' ', 'T');
        Instant instant;
        try {
            instant = OffsetDateTime.parse(iso).toInstant();
        } catch (DateTimeParseException e) {
            instant = LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC);
        }
        final long mjd2000Seconds = instant.getEpochSecond() - 946684800L;
        final int days = (int) Math.floorDiv(mjd2000Seconds, 86400L);
        final int seconds = (int) Math.floorMod(mjd2000Seconds, 86400L);
        final int micros = instant.getNano() / 1000;
        return new ProductData.UTC(days, seconds, micros);
    }

    private static ProductData.UTC time(final Object o) {
        try {
            return parseTime(str(o));
        } catch (DateTimeParseException e) {
            SystemUtils.LOG.warning("Umbra: unparseable time '" + o + "'");
            return null;
        }
    }

    private static String pol(final String p) {
        if (p == null) {
            return null;
        }
        final String s = p.replace(":", "").trim().toUpperCase(Locale.ROOT);
        return s.matches("[HV][HV]") ? s : null;
    }

    private static String look(final String s) {
        if (s == null || s.isEmpty()) {
            return null;
        }
        final char c = Character.toUpperCase(s.charAt(0));
        return c == 'L' ? "left" : c == 'R' ? "right" : null;
    }

    private static String passLabel(final String s) {
        if (s == null) {
            return null;
        }
        final String u = s.toUpperCase(Locale.ROOT);
        return u.startsWith("ASC") ? ASCENDING : u.startsWith("DESC") ? DESCENDING : null;
    }

    /** Outer ring of a GeoJSON Polygon / MultiPolygon as [lat, lon] pairs. */
    private static double[][] ring(final Object geometry) {
        if (!(geometry instanceof JSONObject)) {
            return null;
        }
        Object c = ((JSONObject) geometry).get("coordinates");
        // descend until c is a list of positions: [[lon, lat, h], ...]
        while (c instanceof JSONArray && !((JSONArray) c).isEmpty()
                && ((JSONArray) c).get(0) instanceof JSONArray
                && ((JSONArray) ((JSONArray) c).get(0)).get(0) instanceof JSONArray) {
            c = ((JSONArray) c).get(0);
        }
        if (!(c instanceof JSONArray) || ((JSONArray) c).isEmpty()) {
            return null;
        }
        final JSONArray positions = (JSONArray) c;
        final double[][] out = new double[positions.size()][];
        for (int i = 0; i < out.length; i++) {
            out[i] = lonLatToLatLon(positions.get(i));
            if (out[i] == null) {
                return null;
            }
        }
        return out;
    }

    /** Vertex mean of a ring (closing vertex excluded). */
    static double[] centroid(final double[][] ring) {
        if (ring == null || ring.length == 0) {
            return null;
        }
        int n = ring.length;
        if (n > 1 && ring[0][0] == ring[n - 1][0] && ring[0][1] == ring[n - 1][1]) {
            n--;
        }
        double lat = 0, lon = 0;
        for (int i = 0; i < n; i++) {
            lat += ring[i][0];
            lon += ring[i][1];
        }
        return new double[]{lat / n, lon / n};
    }

    private static double[] lonLatToLatLon(final Object position) {
        if (!(position instanceof JSONArray) || ((JSONArray) position).size() < 2) {
            return null;
        }
        final JSONArray a = (JSONArray) position;
        return new double[]{((Number) a.get(1)).doubleValue(), ((Number) a.get(0)).doubleValue()};
    }

    private static JSONObject firstObject(final Object o) {
        if (o instanceof JSONArray && !((JSONArray) o).isEmpty() && ((JSONArray) o).get(0) instanceof JSONObject) {
            return (JSONObject) ((JSONArray) o).get(0);
        }
        return o instanceof JSONObject ? (JSONObject) o : null;
    }

    private static String firstValue(final Object o) {
        if (o instanceof JSONArray) {
            return ((JSONArray) o).isEmpty() ? null : str(((JSONArray) o).get(0));
        }
        return str(o);
    }

    private static String str(final Object o) {
        return o == null ? null : o.toString();
    }

    private static Double num(final Object o) {
        if (o instanceof Number) {
            return ((Number) o).doubleValue();
        }
        if (o instanceof String) {
            try {
                return Double.parseDouble((String) o);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static Integer integer(final Object o) {
        final Double d = num(o);
        return d == null ? null : (int) Math.round(d);
    }

    private static <T> T first(final T current, final T candidate) {
        return current != null ? current : candidate;
    }
}
