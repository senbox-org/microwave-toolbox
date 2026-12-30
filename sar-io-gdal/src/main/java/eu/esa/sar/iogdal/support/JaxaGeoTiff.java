/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.support;

import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the ALOS-2 and ALOS-4 GeoTIFF readers share: JAXA's summary.txt, one map-projected amplitude GeoTIFF per
 * polarisation ({@code IMG-<pol>-...tif}), read tile by tile, and the calibration LUT beside each one
 * ({@code LUT-<pol>-...txt}).
 */
public final class JaxaGeoTiff implements Closeable {

    private final List<GDALTileImages> images = new ArrayList<>();

    /** summary.txt: one {@code key="value"} per line. */
    public static Map<String, String> readSummary(final File summaryFile) throws IOException {
        final Map<String, String> metadata = new HashMap<>();
        try (BufferedReader br = Files.newBufferedReader(summaryFile.toPath(), StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = br.readLine()) != null) {
                final String[] parts = line.split("=", 2);
                if (parts.length == 2) {
                    metadata.put(parts[0].replace("\"", "").trim(), parts[1].replace("\"", "").trim());
                }
            }
        }
        return metadata;
    }

    /** "IMG-HV-ALOS2...tif" -> "HV" */
    public static String polarization(final String imageFileName) {
        final String upper = imageFileName.toUpperCase();
        final int idx = upper.indexOf("IMG-") + 4;
        if (idx < 4 || idx + 2 > upper.length()) {
            throw new IllegalArgumentException("No polarisation in the image file name " + imageFileName);
        }
        return upper.substring(idx, idx + 2);
    }

    /** Sets mds1..4_tx_rx_polar in the order of the bands. The summary's keys came out of a hash set unordered. */
    public static void setPolarizations(final org.esa.snap.core.datamodel.MetadataElement absRoot,
                                        final List<File> imageFiles) {
        for (int i = 0; i < Math.min(imageFiles.size(), AbstractMetadata.polarTags.length); i++) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.polarTags[i],
                    polarization(imageFiles.get(i).getName()));
        }
    }

    /** The scene size of the first image, which every other must share. */
    public GDALTileImages open(final File imageFile) throws IOException {
        final GDALTileImages image = new GDALTileImages(imageFile);
        images.add(image);
        if (images.size() > 1 && (image.getWidth() != images.get(0).getWidth()
                || image.getHeight() != images.get(0).getHeight())) {
            throw new IOException(imageFile.getName() + " is " + image.getWidth() + " x " + image.getHeight()
                    + " pixels, " + images.get(0).getWidth() + " x " + images.get(0).getHeight() + " expected");
        }
        return image;
    }

    /**
     * Adds an amplitude band and its virtual intensity band for each image file, in the order given.
     *
     * @return the map geocoding of the first image, which the product also gets; null when it has none
     */
    public GeoCoding addBands(final Product product, final List<File> imageFiles) throws IOException {
        GeoCoding geoCoding = null;
        for (int i = 0; i < imageFiles.size(); i++) {
            final File imageFile = imageFiles.get(i);
            final GDALTileImages image = i < images.size() ? images.get(i) : open(imageFile);
            if (i == 0) {
                geoCoding = image.getMapGeoCoding();
            }
            final String pol = polarization(imageFile.getName());
            final Band band = new Band("Amplitude_" + pol, image.getDataType(0), image.getWidth(), image.getHeight());
            band.setUnit(Unit.AMPLITUDE);
            band.setNoDataValue(0);
            band.setNoDataValueUsed(true);
            band.setSourceImage(image.getImage(0, geoCoding));
            product.addBand(band);
            SARReader.createVirtualIntensityBand(product, band, "_" + pol);
        }
        if (geoCoding != null) {
            product.setSceneGeoCoding(geoCoding);
        }
        return geoCoding;
    }

    /**
     * The calibration factor in dB, from the LUT JAXA delivers beside the image: sigma0 = DN^2 / LUT, so
     * CF = -10 log10(LUT), -83 dB for PALSAR-2 L1.5.
     *
     * @return null when there is no LUT
     */
    public static Double calibrationFactorDb(final File imageFile) throws IOException {
        final String name = imageFile.getName();
        final int img = name.toUpperCase().indexOf("IMG-");
        final int dot = name.lastIndexOf('.');
        if (img < 0 || dot < img) {
            return null;
        }
        final String lutName = (name.substring(0, img) + "LUT-" + name.substring(img + 4, dot)).toUpperCase();
        final File[] candidates = imageFile.getParentFile().listFiles(
                f -> f.getName().toUpperCase().equals(lutName + ".TXT"));
        if (candidates == null || candidates.length == 0) {
            return null;
        }
        return calibrationFactorDb(Files.readAllLines(candidates[0].toPath(), StandardCharsets.ISO_8859_1),
                candidates[0].getName());
    }

    /** The summary's Pdi_CalibrationFactor in dB, or null when it is absent, blank or not a number. */
    public static Double summaryCalibrationFactorDb(final Map<String, String> summary) {
        final String value = summary.get("Pdi_CalibrationFactor");
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            final double factor = Double.parseDouble(value.trim());
            return Double.isFinite(factor) ? factor : null;
        } catch (NumberFormatException e) {
            SystemUtils.LOG.warning("Pdi_CalibrationFactor is not a number: " + value);
            return null;
        }
    }

    static Double calibrationFactorDb(final List<String> lines, final String lutName) throws IOException {
        double min = Double.POSITIVE_INFINITY, max = 0, sum = 0;
        int n = 0;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            final double value;
            try {
                value = Double.parseDouble(line.trim());
            } catch (NumberFormatException e) {
                throw new IOException(lutName + ": not a number: " + line, e);
            }
            if (value > 0) {   // the first entry of the LUT is 0
                min = Math.min(min, value);
                max = Math.max(max, value);
                sum += value;
                ++n;
            }
        }
        if (n == 0) {
            throw new IOException(lutName + " holds no calibration coefficient");
        }
        if (max / min > 1.01) {   // 0.04 dB
            SystemUtils.LOG.warning(lutName + " varies across the image by " + 10 * Math.log10(max / min)
                    + " dB; one calibration factor, from its mean, is used");
        }
        return -10 * Math.log10(sum / n);
    }

    /** ALOS-2 product ID, e.g. UBDL1.5GUA: the fourth letter is the look side (L or R), the last the pass (A or D). */
    public static String lookSide(final String productId) {
        if (productId != null && productId.length() >= 4) {
            switch (productId.charAt(3)) {
                case 'L': return "left";
                case 'R': return "right";
            }
        }
        return null;
    }

    public static String pass(final String productId) {
        if (productId != null && !productId.isEmpty()) {
            switch (productId.charAt(productId.length() - 1)) {
                case 'A': return "ASCENDING";
                case 'D': return "DESCENDING";
            }
        }
        return null;
    }

    @Override
    public void close() throws IOException {
        IOException first = null;
        for (GDALTileImages image : images) {
            try {
                image.close();
            } catch (IOException e) {
                if (first == null) first = e; else first.addSuppressed(e);
            }
        }
        images.clear();
        if (first != null) {
            throw first;
        }
    }
}
