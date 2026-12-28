/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.io.gamma.header;

import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.ByteOrder;
import java.util.Map;

public class Header {

    private static final String UNKNOWN_SENSOR_TYPE = "Unknown Sensor Type";
    private final HeaderParser headerParser;


    public Header(final BufferedReader reader) throws IOException {
        headerParser = HeaderParser.parse(reader);
    }

    public ByteOrder getJavaByteOrder() {
        if (getByteOrder() == 0) {
            return ByteOrder.BIG_ENDIAN;
        } else {
            return ByteOrder.LITTLE_ENDIAN;
        }
    }

    public String getName() {
        return headerParser.getString(GammaConstants.HEADER_KEY_NAME, "");
    }

    public int getNumSamples() {
        int val = headerParser.getInt(GammaConstants.HEADER_KEY_SAMPLES, 0);
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_SAMPLES1, 0);
        }
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_WIDTH, 0);
        }
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_NCOLUMNS);
        }
        return val;
    }

    public int getNumLines() {
        int val = headerParser.getInt(GammaConstants.HEADER_KEY_LINES, 0);
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_LINES1, 0);
        }
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_HEIGHT, 0);
        }
        if (val == 0) {
            val = headerParser.getInt(GammaConstants.HEADER_KEY_NLINES);
        }
        return val;
    }

    public int getNumBands() {
        return headerParser.getInt(GammaConstants.HEADER_KEY_BANDS, 0);
    }

    public int getHeaderOffset() {
        return headerParser.getInt(GammaConstants.HEADER_KEY_HEADER_OFFSET, 0);
    }

    public String getDataType() {
        return headerParser.getString(GammaConstants.HEADER_KEY_DATA_TYPE, "Unknown");
    }

    public String getSensorType() {
        return headerParser.getString(GammaConstants.HEADER_KEY_SENSOR_TYPE, UNKNOWN_SENSOR_TYPE);
    }

    public int getByteOrder() {
        return headerParser.getInt(GammaConstants.HEADER_KEY_BYTE_ORDER, 0);
    }

    public String[] getBandNames() {
        return headerParser.getStrings(GammaConstants.HEADER_KEY_BAND_NAMES);
    }

    public String getDescription() {
        return headerParser.getString(GammaConstants.HEADER_KEY_DESCRIPTION, null);
    }

    public double getRadarFrequency() {
        return headerParser.getDouble(GammaConstants.HEADER_KEY_RADAR_FREQUENCY, 0);
    }

    public double getPRF() {
        return headerParser.getDouble(GammaConstants.HEADER_KEY_PRF, 0);
    }

    public int getRangeLooks() {
        return headerParser.getInt(GammaConstants.HEADER_KEY_RANGE_LOOKS, 1);
    }

    public int getAzimuthLooks() {
        return headerParser.getInt(GammaConstants.HEADER_KEY_AZIMUTH_LOOKS, 1);
    }

    public double getLineTimeInterval() {
        return headerParser.getDouble((GammaConstants.HEADER_KEY_LINE_TIME_INTERVAL), 0);
    }

    public ProductData.UTC getStartTime() {
        return getTime(GammaConstants.HEADER_KEY_START_TIME);
    }

    public ProductData.UTC getEndTime() {
        return getTime(GammaConstants.HEADER_KEY_END_TIME);
    }

    /**
     * "date: 2003  3  9" (fields separated by runs of blanks) plus the key's value in seconds of day. Review B13:
     * the date was split on single blanks (empty fields broke it) and the seconds of day went through a
     * millisecond date pattern, so every product started at 01-JAN-2000.
     */
    private ProductData.UTC getTime(final String secondsOfDayKey) {
        final String dateStr = headerParser.getString(GammaConstants.HEADER_KEY_DATE, null);
        if (dateStr == null) {
            return AbstractMetadata.NO_METADATA_UTC;
        }
        final String[] fields = dateStr.trim().split("\\s+");
        if (fields.length < 3) {
            return AbstractMetadata.NO_METADATA_UTC;
        }
        try {
            final java.time.LocalDate date = java.time.LocalDate.of(Integer.parseInt(fields[0]),
                    Integer.parseInt(fields[1]), Integer.parseInt(fields[2]));
            final double secondsOfDay = headerParser.getDouble(secondsOfDayKey);
            long micros = Math.round(secondsOfDay * 1e6);
            final long days = java.time.temporal.ChronoUnit.DAYS.between(java.time.LocalDate.of(2000, 1, 1), date)
                    + Math.floorDiv(micros, 86_400_000_000L);
            micros = Math.floorMod(micros, 86_400_000_000L);
            return new ProductData.UTC((int) days, (int) (micros / 1_000_000L), (int) (micros % 1_000_000L));
        } catch (RuntimeException e) {
            return AbstractMetadata.NO_METADATA_UTC;
        }
    }

    public MetadataElement getAsMetadata() {
        MetadataElement headerElem = new MetadataElement("Header");
        for (Map.Entry<String, String> entry : headerParser.getHeaderEntries()) {
            // empty strings are not allowed
            String value = entry.getValue().isEmpty() ? " " : entry.getValue();
            headerElem.setAttributeString(entry.getKey(), value);
        }
        return headerElem;
    }

    public double getAzimuthSpacing() {
        return headerParser.getDouble(GammaConstants.HEADER_KEY_AZIMUTH_PIXEL_SPACING, 0);
    }

    public double getRangeSpacing() {
        return headerParser.getDouble(GammaConstants.HEADER_KEY_RANGE_PIXEL_SPACING, 0);
    }
}

