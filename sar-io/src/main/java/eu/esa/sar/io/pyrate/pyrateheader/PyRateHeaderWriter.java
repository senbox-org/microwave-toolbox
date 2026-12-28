/*
 * Copyright (C) 2021 SkyWatch. https://www.skywatch.com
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
package eu.esa.sar.io.pyrate.pyrateheader;

import org.esa.snap.core.datamodel.ProductData;
import org.apache.commons.io.FileUtils;
import org.esa.snap.core.datamodel.GeoPos;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.StackUtils;

import java.io.File;
import java.io.IOException;
import java.text.ParseException;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;

import static eu.esa.snap.core.dataio.CfConstants.TITLE;

// Class & functions for writing out & modifying the GAMMA header files to work with the external PyRATE InSAR software
// Written by Alex McVittie April 2023.
public class PyRateHeaderWriter {

    private Product srcProduct;

    private ArrayList<String> bannedDates = new ArrayList<>();
    private MetadataElement[] roots;
    public PyRateHeaderWriter(Product product){
        this.srcProduct = product;
        final MetadataElement[] secondaryS = StackUtils.findSecondaryMetadataRoot(srcProduct).getElements();
        roots = new MetadataElement[secondaryS.length + 1];
        roots[0] = srcProduct.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
        System.arraycopy(secondaryS, 0, roots, 1, secondaryS.length);
    }


    // PyRate expects a couple extra pieces of metadata in the GAMMA headers. This method adjusts and adds these
    // missing fields.
    public static void adjustGammaHeader(Product product, File gammaHeader) throws IOException {
        String contents = FileUtils.readFileToString(gammaHeader, "utf-8");


        GeoPos geoPosUpperLeft = product.getSceneGeoCoding().getGeoPos( new PixelPos(0, 0), null);
        GeoPos geoPosLowerRight = product.getSceneGeoCoding().getGeoPos(new PixelPos(product.getSceneRasterWidth() - 1, product.getSceneRasterHeight() - 1), null);

        contents += "corner_lat:\t" + geoPosUpperLeft.lat + " decimal degrees";
        contents += "\ncorner_lon:\t" + geoPosUpperLeft.lon + " decimal degrees";
        contents += "\npost_lat:\t" + geoPosLowerRight.lat + " decimal degrees";
        contents += "\npost_lon:\t" + geoPosLowerRight.lon + " decimal degrees";
        contents += "\nellipsoid_name:\t WGS84";
        FileUtils.write(gammaHeader, contents);
    }

    // Lifted from org.esa.s1tbx.calibration.gpf.calibrators
    private double getSatelliteToEarthCenterDistance(MetadataElement root) {

        final MetadataElement orbit_state_vectors = root.getElement(AbstractMetadata.orbit_state_vectors);
        final MetadataElement orbit_vector = orbit_state_vectors.getElement(AbstractMetadata.orbit_vector + 3);
        final float xpos = (float)orbit_vector.getAttributeDouble("x_pos");
        final float ypos = (float)orbit_vector.getAttributeDouble("y_pos");
        final float zpos = (float)orbit_vector.getAttributeDouble("z_pos");

        final double rSat = Math.sqrt(xpos * xpos + ypos * ypos + zpos * zpos); // in m
        if (Double.compare(rSat, 0.0) == 0) {
            throw new OperatorException("x, y and z positions in orbit_state_vectors are all zeros");
        }

        return rSat;
    }



    /**
     * Mid-acquisition in GAMMA seconds of day (review B15: key "center_time:"; the mid time went through
     * SimpleDateFormat, which reads ".858421" as 858421 ms and uses the local time zone).
     */
    static String centerTimeOfDay(MetadataElement root) {
        final ProductData.UTC first = AbstractMetadata.parseUTC(root.getAttributeString("first_line_time"));
        final ProductData.UTC last = AbstractMetadata.parseUTC(root.getAttributeString("last_line_time"));
        final double firstOfDay = first.getSecondsFraction() + first.getMicroSecondsFraction() * 1e-6;
        final double center = firstOfDay + (last.getMJD() - first.getMJD()) * 86400.0 / 2.0;
        return String.format(java.util.Locale.ROOT, "%.6f   s", center);
    }

    /**
     * GAMMA times are seconds of day ("31510.858421   s"), which PyRate's GAMMA header parser reads as a float.
     * Review B16: the clock time "08:45:10.858421" was written instead.
     */
    static String utcDateToGAMMATime(String date){
        final String[] hms = date.trim().split("\\s+")[1].split(":");
        final double secondsOfDay = Integer.parseInt(hms[0]) * 3600.0 + Integer.parseInt(hms[1]) * 60.0
                + Double.parseDouble(hms[2]);
        return String.format(java.util.Locale.ROOT, "%.6f   s", secondsOfDay);
    }

    private String getSensorName(MetadataElement root){
        return root.getAttributeString("ACQUISITION_MODE") + " " +
                root.getAttributeString("SWATH") + " " + root.getAttributeString("mds1_tx_rx_polar");
    }





    // Write out the individual image metadata files as PyRate compatible metadata files,
    // store the file location in
    public File writeHeaderFiles(File destinationFolder, File headerListFile) throws ParseException, IOException {
        if(headerListFile == null){
            headerListFile = new File(destinationFolder.getParentFile(), "headers.txt");
        }
        StringBuilder allHeaderFiles = new StringBuilder();
        ArrayList<MetadataElement> acceptableMetadataElements = new ArrayList<>();

        // Key: range sample value. Value: # of occurrences
        HashMap<Integer, Integer> rangeSampleCounts = new HashMap<>();
        int mostConsistentRangeSampleValue = 0; // Most common range sample value. Don't write anything that isn't this value.

        HashMap<Double, Integer> rangePixelSpacingCounts = new HashMap<>();
        double mostConsistentRangePixelSpacingCountValue = 0;

        for(MetadataElement root : roots){
            int rangeSample = root.getAttributeInt("num_samples_per_line");
            if(rangeSampleCounts.containsKey(rangeSample)){
                rangeSampleCounts.replace(rangeSample, rangeSampleCounts.get(rangeSample) + 1);
            }else{
                rangeSampleCounts.put(rangeSample, 1);
            }

            double rangePixelSpacing = root.getAttributeDouble("range_spacing");
            if(rangePixelSpacingCounts.containsKey(rangePixelSpacing)){
                rangePixelSpacingCounts.replace(rangePixelSpacing, rangePixelSpacingCounts.get(rangePixelSpacing) + 1);
            }else{
                rangePixelSpacingCounts.put(rangePixelSpacing, 1);
            }
        }
        int x = 0;
        for(double key : rangePixelSpacingCounts.keySet()){
            if(rangePixelSpacingCounts.get(key) > x){
                mostConsistentRangePixelSpacingCountValue = key;
                x = rangePixelSpacingCounts.get(key);
            }
        }
        x = 0;
        for(int key : rangeSampleCounts.keySet()){
            if(rangeSampleCounts.get(key) > x){
                mostConsistentRangeSampleValue = key;
                x = rangeSampleCounts.get(key);
            }
        }

        for(MetadataElement root : roots){
            if (root.getAttributeInt("num_samples_per_line") == mostConsistentRangeSampleValue &&
                    root.getAttributeDouble("range_spacing") == mostConsistentRangePixelSpacingCountValue){
                acceptableMetadataElements.add(root);
            }else{
                bannedDates.add(bandNameDateToPyRateDate(root.getAttributeString("first_line_time").split(" ")[0].replace("-", ""), false));
            }

        }

        for(MetadataElement root : acceptableMetadataElements){
            String contents = convertMetadataRootToPyRateGamma(root);
            String fileNameDate = bandNameDateToPyRateDate(root.getAttributeString("first_line_time").split(" ")[0].replace("-", ""), false);
            String fileName = fileNameDate + ".par";
            FileUtils.write(new File(destinationFolder, fileName), contents);
            allHeaderFiles.append(destinationFolder.getName() + "/" + fileName + "\n");

        }
        FileUtils.write(headerListFile, allHeaderFiles.toString());
        return headerListFile;


    }

    // Convert abstracted metadata into file contents for .PAR header.
    private String convertMetadataRootToPyRateGamma(MetadataElement root) throws ParseException {
        StringBuilder contents = new StringBuilder("Gamma Interferometric SAR Processor (ISP) - Image Parameter File\n\n");
        String date = root.getAttributeString("first_line_time").split(" ")[0].replace("-", "");

        // String to store all GAMMA formatted orbit vectors into
        String stateVectors = "";

        // Count of the number of state vectors
        int numStateVectors = 0;

        // Store the first orbit vectors time in this string.
        String firstStateVectorTime = "";

        // GAMMA stores heading (antenna) angle as degrees. SNAP stores as right or left facing. Convert to an angle here.
        int antennaAngle;
        if(root.getAttributeString("antenna_pointing").equals("right")){
            antennaAngle = 90;
        }else{
            antennaAngle = -90;
        }

        // Format orbit vectors to how PyRATE wants them to be formatted in the GAMMA header.
        for (MetadataElement element : root.getElement("Orbit_State_Vectors").getElements()){
            if(element.getName().startsWith("orbit_vector")){
                String curStateVector = element.getName().replace("orbit_vector", "");
                if(curStateVector.equals("1")){
                    firstStateVectorTime = utcDateToGAMMATime(element.getAttributeString("time"));
                }
                String stateVectorPosition = element.getAttributeString("x_pos") + "\t" +
                        element.getAttributeString("y_pos") + "\t" +
                        element.getAttributeString("z_pos") + "\t" +
                        "m m m";
                String stateVectorVelocity = element.getAttributeString("x_vel") + "\t" +
                        element.getAttributeString("y_vel") + "\t" +
                        element.getAttributeString("z_vel") + "\t" +
                        "m/s m/s m/s";
                String vectorPositionName = "state_vector_position_" +
                        element.getName().replace("orbit_vector", "");
                String vectorVelocityName = "state_vector_velocity_" +
                        element.getName().replace("orbit_vector", "");
                stateVectors += vectorPositionName + ":\t" + stateVectorPosition + "\n";
                stateVectors += vectorVelocityName + ":\t" + stateVectorVelocity + "\n";
                numStateVectors++;
            }
        } // End of orbit formatting.

        // Initialize an array of strings for easy concatenation at the end.
        String [] contentLines = new String[]{
                createTabbedVariableLine(TITLE,root.getAttributeString("PRODUCT") ),

                createTabbedVariableLine("sensor", getSensorName(root)),

                createTabbedVariableLine("date", bandNameDateToPyRateDate(date, true)),

                createTabbedVariableLine("start_time", utcDateToGAMMATime(root.getAttributeString("first_line_time"))),

                createTabbedVariableLine("center_time", centerTimeOfDay(root)),

                createTabbedVariableLine("end_time", utcDateToGAMMATime(root.getAttributeString("last_line_time"))),

                createTabbedVariableLine("range_looks", String.valueOf(root.getAttributeInt("range_looks"))),

                createTabbedVariableLine("azimuth_looks", String.valueOf(root.getAttributeInt("azimuth_looks"))),

                createTabbedVariableLine("number_of_state_vectors", String.valueOf(numStateVectors)),

                createTabbedVariableLine("time_of_first_state_vector", firstStateVectorTime),

                createTabbedVariableLine("center_latitude", root.getAttributeString("centre_lat") + "\tdegrees"),

                createTabbedVariableLine("center_longitude", root.getAttributeString("centre_lon") + "\tdegrees"),

                createTabbedVariableLine("range_pixel_spacing", root.getAttributeString("range_spacing") + "\tm"),

                createTabbedVariableLine("azimuth_pixel_spacing", root.getAttributeString("azimuth_spacing") + "\tm"),

                createTabbedVariableLine("incidence_angle",
                        (root.getAttributeDouble("incidence_near") +
                                root.getAttributeDouble("incidence_far")) / 2 + "\tdegrees"), // Use average of near and far incidence angle.



                createTabbedVariableLine("radar_frequency",
                        root.getAttributeDouble("radar_frequency") * 1000000 + "\tHz"),    // Radar frequency is stored as MHz in abstracted metadata.
                // Convert to Hz by multiplying by 1 million.
                createTabbedVariableLine("adc_sampling_rate",
                        root.getAttributeDouble("range_sampling_rate") * 1000000 + "\tHz"),// See above - conversion from MHz to Hz.

                createTabbedVariableLine("chirp_bandwidth",
                        root.getAttributeDouble("range_bandwidth") * 1000000 + "\tHz"),

                createTabbedVariableLine("azimuth_proc_bandwidth",
                        root.getAttributeString("azimuth_bandwidth")),

                createTabbedVariableLine("image_format", "FLOAT"), // Not sure if this should be constant.
                // TODO determine if should be constant.

                createTabbedVariableLine("heading", root.getAttributeString("centre_heading2") + "\tdegrees"),

                createTabbedVariableLine("azimuth_angle", antennaAngle + " degrees"),

                createTabbedVariableLine("range_samples", root.getAttributeString("num_samples_per_line")),

                createTabbedVariableLine("azimuth_lines", root.getAttributeString("num_output_lines")),

                createTabbedVariableLine("prf", root.getAttributeString("pulse_repetition_frequency") + "\tHz"),

                createTabbedVariableLine("near_range_slc", root.getAttributeString("slant_range_to_first_pixel") + "\tm"),

                createTabbedVariableLine("earth_semi_major_axis", GeoUtils.WGS84.a + "\tm"),

                createTabbedVariableLine("earth_semi_minor_axis", GeoUtils.WGS84.b + "\tm"),

                createTabbedVariableLine("sar_to_earth_center", getSatelliteToEarthCenterDistance(root) + "\tm")


        };
        for (String line : contentLines){
            contents.append(line);
        }
        contents.append("\n"+ stateVectors);

        return contents.toString();
    }


    public ArrayList<String> getBannedDates() {
        return bannedDates;
    }

    public static String createTabbedVariableLine(String key, String value){
        return key + ":\t" + value + "\n";
    }

    // wrapper for createTabbedVariableLine(String, String)
    public static String createTabbedVariableLine(String key, int value){
        return createTabbedVariableLine(key, String.valueOf(value));
    }

    // wrapper for createTabbedVariableLine(String, String)
    public static String createTabbedVariableLine(String key, double value){
        return createTabbedVariableLine(key, String.valueOf(value));
    }

    // Converts format of 14May2020 to 20200414. or 2020 04 14 depending on if forPARFile is set to true or not.
    public static String bandNameDateToPyRateDate(String bandNameDate, boolean forPARFile){
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MMM").withLocale(Locale.ENGLISH);
        TemporalAccessor accessor = formatter.parse(toSentenceCase(bandNameDate.substring(2, 5)));
        int monthNumber = accessor.get(ChronoField.MONTH_OF_YEAR);
        String month = String.valueOf(monthNumber);
        if(monthNumber < 10){
            month = "0" + month;
        }
        // Formatted as YYYYMMDD if for band/product names, YYYY MM DD if for GAMMA PAR file contents.
        String delimiter = " ".substring(forPARFile ? 0: 1);
        return bandNameDate.substring(5) + delimiter +
                month + delimiter + bandNameDate.substring(0, 2);
    }

    // Makes first character upper case and the rest lowercase.
    // Convert string from HELLO to Hello. or hello to Hello.
    public static String toSentenceCase(String word){
        String firstCharacter = word.substring(0, 1);
        String rest = word.substring(1);
        return firstCharacter.toUpperCase() + rest.toLowerCase();
    }
}
