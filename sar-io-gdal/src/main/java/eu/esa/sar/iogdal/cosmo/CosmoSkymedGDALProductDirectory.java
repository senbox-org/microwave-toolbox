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
package eu.esa.sar.iogdal.cosmo;

import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.commons.io.XMLProductDirectory;
import eu.esa.sar.iogdal.support.GDALTileImages;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.jdom2.Document;
import org.jdom2.Element;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.List;

/**
 * GDAL-backed product directory for COSMO-SkyMed GeoTIFF products. Uses the GDAL
 * GTiff driver so BigTIFF (>4 GB) products are supported.
 */
public class CosmoSkymedGDALProductDirectory extends XMLProductDirectory {

    private String productName = "CosmoSkymed";
    private String productType = "CosmoSkymed";
    private final String productDescription = "";
    private boolean isComplex = false;

    private final DateFormat standardDateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd_HH:mm:ss");

    /** An image file, read tile by tile: the GDAL product reader took over 1 GB of heap to open a large one. */
    private record ImageFile(String name, GDALTileImages images) {
    }

    private final List<ImageFile> imageFiles = new ArrayList<>();

    public CosmoSkymedGDALProductDirectory(final File headerFile) {
        super(headerFile);
    }

    @Override
    public void close() throws IOException {
        for (ImageFile imageFile : imageFiles) {
            imageFile.images().close();
        }
        imageFiles.clear();
        super.close();
    }

    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        final String name = getBandFileNameFromImage(imgPath).toLowerCase();
        if ((name.endsWith("tif") || name.endsWith("tiff")) && !name.contains("_browse") && !name.contains(".qlk.")) {
            final File file = getBaseDir().toPath().resolve(imgPath).toFile();
            if (file.exists() && file.length() > 0) {
                imageFiles.add(new ImageFile(name, new GDALTileImages(file)));
            }
        }
    }

    @Override
    protected Dimension getProductDimensions(final MetadataElement newRoot) {
        if (!imageFiles.isEmpty()) {
            final int sceneWidth = imageFiles.get(0).images().getWidth();
            final int sceneHeight = imageFiles.get(0).images().getHeight();
            final MetadataElement absRoot = newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);
            absRoot.setAttributeInt(AbstractMetadata.num_samples_per_line, sceneWidth);
            absRoot.setAttributeInt(AbstractMetadata.num_output_lines, sceneHeight);
            // the header computed it before the height was known, dividing by the NO_METADATA default (99999 lines)
            final ProductData.UTC first = absRoot.getAttributeUTC(AbstractMetadata.first_line_time, null);
            final ProductData.UTC last = absRoot.getAttributeUTC(AbstractMetadata.last_line_time, null);
            if (first != null && last != null && sceneHeight > 1) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                        ReaderUtils.getLineTimeInterval(first, last, sceneHeight));
            }
            return new Dimension(sceneWidth, sceneHeight);
        }
        return super.getProductDimensions(newRoot);
    }

    @Override
    protected void addBands(final Product trgProduct) {

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(trgProduct);
        final boolean isSLC = absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE, "").equalsIgnoreCase("COMPLEX");

        // Get per-band polarizations from metadata
        final String[] pols = new String[]{
                absRoot.getAttributeString(AbstractMetadata.mds1_tx_rx_polar, ""),
                absRoot.getAttributeString(AbstractMetadata.mds2_tx_rx_polar, ""),
                absRoot.getAttributeString(AbstractMetadata.mds3_tx_rx_polar, ""),
                absRoot.getAttributeString(AbstractMetadata.mds4_tx_rx_polar, "")
        };

        final GeoCoding mapGeoCoding = getMapGeoCoding();
        int polIdx = 0;
        for (ImageFile imageFile : imageFiles) {
            // Determine polarization for this image file
            String pol = null;
            if (polIdx < pols.length && !pols[polIdx].isEmpty()
                    && !pols[polIdx].equals(AbstractMetadata.NO_METADATA_STRING)) {
                pol = pols[polIdx];
            }
            // Fallback: extract from the file name
            if (pol == null) {
                final String bpName = imageFile.name().toUpperCase();
                if (bpName.contains("_HH")) pol = "HH";
                else if (bpName.contains("_HV")) pol = "HV";
                else if (bpName.contains("_VH")) pol = "VH";
                else if (bpName.contains("_VV")) pol = "VV";
            }
            if (pol == null) pol = "VV";
            polIdx++;

            if (isSLC && imageFile.images().getNumBands() >= 2) {
                // SLC: create I/Q band pairs
                final Band trgBandI = addBand(trgProduct, "i_" + pol, imageFile.images(), 0, mapGeoCoding);
                trgBandI.setUnit(Unit.REAL);
                trgBandI.setNoDataValue(0);
                trgBandI.setNoDataValueUsed(true);

                final Band trgBandQ = addBand(trgProduct, "q_" + pol, imageFile.images(), 1, mapGeoCoding);
                trgBandQ.setUnit(Unit.IMAGINARY);
                trgBandQ.setNoDataValue(0);
                trgBandQ.setNoDataValueUsed(true);

                ReaderUtils.createVirtualIntensityBand(trgProduct, trgBandI, trgBandQ, "_" + pol);
            } else {
                // GRD: create Amplitude band
                final Band trgBand = addBand(trgProduct, "Amplitude_" + pol, imageFile.images(), 0, mapGeoCoding);
                trgBand.setUnit(Unit.AMPLITUDE);
                trgBand.setNoDataValue(0);
                trgBand.setNoDataValueUsed(true);

                SARReader.createVirtualIntensityBand(trgProduct, trgBand, "_" + pol);
            }
        }
    }

    private static Band addBand(final Product product, final String name, final GDALTileImages images, final int index,
                                final GeoCoding mapGeoCoding) {
        final Band band = new Band(name, images.getDataType(index), images.getWidth(), images.getHeight());
        band.setSourceImage(images.getImage(index, mapGeoCoding));
        product.addBand(band);
        return band;
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) throws IOException {

        final String defStr = AbstractMetadata.NO_METADATA_STRING;
        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origProdRoot = AbstractMetadata.addOriginalProductMetadata(root);

        addDeliveryNote(origProdRoot, baseDir);

        final MetadataElement hdf5Attributes = origProdRoot.getElement("HDF5Attributes");
        // Handle both _Root_ (NetCDF reader) and _ROOT_ (GeoTIFF attribs.xml) element names
        MetadataElement rootElem = hdf5Attributes.getElement("_Root_");
        if (rootElem == null) {
            rootElem = hdf5Attributes.getElement("_ROOT_");
        }
        if (rootElem == null) {
            throw new IOException("Cannot find root metadata element in COSMO-SkyMed product");
        }
        final MetadataElement s01 = hdf5Attributes.getElement("S01");
        final MetadataElement img = hdf5Attributes.getElement("IMG");
        if (img == null) {
            // holds the pixel spacings and the rescaling factor: without it they were silently left unset
            throw new IOException("COSMO-SkyMed: no IMG attributes in " + productInputFile.getName());
        }
        final MetadataElement lrhm = hdf5Attributes.getElement("LRHM");

        convert(rootElem);
        if (s01 != null) convert(s01);
        if (img != null) convert(img);
        if (lrhm != null) convert(lrhm);

        productName = productInputFile.getName().substring(0, productInputFile.getName().lastIndexOf('.'));
        productType = rootElem.getAttributeString("Product Type");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, rootElem.getAttributeString("Product Type"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, rootElem.getAttributeString("Acquisition Mode"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, rootElem.getAttributeString("Orbit Direction"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ABS_ORBIT, getInt(rootElem, "Orbit Number"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.REL_ORBIT, getInt(rootElem, "Track Number"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "CSK");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, getSampleType(productType));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_near, getDouble(rootElem, "Near Incidence Angle"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.incidence_far, getDouble(rootElem, "Far Incidence Angle"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ProcessingSystemIdentifier, rootElem.getAttributeString("L1B Software Version", ""));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.algorithm, rootElem.getAttributeString("Focusing Algorithm ID"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, rootElem.getAttributeString("Look Side").toLowerCase());

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency,
                getRequiredDouble(rootElem, "Radar Frequency") / Constants.oneMillion);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.geo_ref_system,
                rootElem.getAttributeString("Ellipsoid_Designator", defStr));

        // DGM and SCS annotate "Projection ID" too ("GROUND RANGE/AZIMUTH", ...): only GEC and GTC are on a map grid
        final String mapProjectionName = getMapProjectionName(productType, rootElem.getAttributeString("Projection ID", ""));
        if (mapProjectionName != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.map_projection, mapProjectionName);
        }
        if (isTerrainCorrectedProductType(productType)) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        }

        if (img != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing, getDouble(img, "Column Spacing"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing, getDouble(img, "Line Spacing"));
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks,
                getDouble(rootElem, "Range Processing Number of Looks"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks,
                getDouble(rootElem, "Azimuth Processing Number of Looks"));

        final String rngSpreadComp = rootElem.getAttributeString("Range Spreading Loss Compensation Geometry", defStr);
        if (rngSpreadComp.equals("NONE"))
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spread_comp_flag, 0);
        else
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spread_comp_flag, 1);

        final String incAngComp = rootElem.getAttributeString("Incidence Angle Compensation Geometry", defStr);
        if (incAngComp.equals("NONE"))
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.inc_angle_comp_flag, 0);
        else
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.inc_angle_comp_flag, 1);

        final String antElevComp = rootElem.getAttributeString("Range Antenna Pattern Compensation Geometry", defStr);
        if (antElevComp.equals("NONE"))
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ant_elev_corr_flag, 0);
        else
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ant_elev_corr_flag, 1);

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.rescaling_factor,
                getRequiredDouble(img, "Rescaling Factor"));

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, rootElem.getAttributeString("Polarization"));

        ProductData.UTC startTime = getTime(rootElem, "Scene Sensing Start UTC");
        ProductData.UTC stopTime = getTime(rootElem, "Scene Sensing Stop UTC");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, stopTime);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                ReaderUtils.getLineTimeInterval(startTime, stopTime,
                        absRoot.getAttributeInt(AbstractMetadata.num_output_lines)));

        if (s01 != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.pulse_repetition_frequency, getDouble(s01, "PRF"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_sampling_rate,
                    perMillion(getDouble(s01, "Sampling Rate")));

            final double rangeBW = getDouble(s01, "Range Focusing Bandwidth"); // Hz
            final double azimuthBW = getDouble(s01, "Azimuth Focusing Bandwidth"); // Hz
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_bandwidth, perMillion(rangeBW));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_bandwidth, azimuthBW);
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 1);

        addOrbitStateVectors(absRoot, rootElem);
    }

    private static void addDeliveryNote(final MetadataElement origMeta, final File folder) {
        try {
            File dnFile = null;
            final File[] files = folder.listFiles();
            if (files != null) {
                for (File f : files) {
                    final String name = f.getName().toLowerCase();
                    if (name.startsWith("dfdn") && name.endsWith("xml")) {
                        dnFile = f;
                        break;
                    }
                }
            }
            if (dnFile != null) {
                final Document xmlDoc;
                try (final InputStream is = ProductUtils.getProductInputStream(dnFile)) {
                    xmlDoc = XMLSupport.LoadXML(is);
                }
                final Element rootElement = xmlDoc.getRootElement();

                AbstractMetadataIO.AddXMLMetadata(rootElement, origMeta);
            }
        } catch (IOException e) {
            SystemUtils.LOG.fine("Unable to read delivery note: " + e.getMessage());
        }
    }

    // a missing or malformed attribute was an NPE / NumberFormatException that aborted the open: it is now
    // NO_METADATA with a warning, as for the other readers' optional metadata (review 3f)
    static int getInt(MetadataElement elem, String tag) {
        final String value = getValue(elem, tag);
        try {
            return value == null ? AbstractMetadata.NO_METADATA : (int) Math.round(Double.parseDouble(value));
        } catch (NumberFormatException e) {
            SystemUtils.LOG.warning("COSMO-SkyMed: attribute '" + tag + "' is not a number: " + value);
            return AbstractMetadata.NO_METADATA;
        }
    }

    static double getDouble(MetadataElement elem, String tag) {
        final String value = getValue(elem, tag);
        try {
            return value == null ? AbstractMetadata.NO_METADATA : Double.parseDouble(value);
        } catch (NumberFormatException e) {
            SystemUtils.LOG.warning("COSMO-SkyMed: attribute '" + tag + "' is not a number: " + value);
            return AbstractMetadata.NO_METADATA;
        }
    }

    /** Calibration/geometry-critical attribute: missing or malformed raises instead of becoming NO_METADATA. */
    static double getRequiredDouble(MetadataElement elem, String tag) throws IOException {
        final double value = getDouble(elem, tag);
        if (value == AbstractMetadata.NO_METADATA) {
            throw new IOException("COSMO-SkyMed: required attribute '" + tag + "' is missing or not a number");
        }
        return value;
    }

    /** Hz to MHz, keeping NO_METADATA recognisable (-1 / 1e6 passed as a real value). */
    static double perMillion(final double value) {
        return value == AbstractMetadata.NO_METADATA ? AbstractMetadata.NO_METADATA : value / Constants.oneMillion;
    }

    private static String getValue(MetadataElement elem, String tag) {
        final org.esa.snap.core.datamodel.MetadataAttribute attribute = elem == null ? null : elem.getAttribute(tag);
        if (attribute == null) {
            SystemUtils.LOG.warning("COSMO-SkyMed: attribute '" + tag + "' not found");
            return null;
        }
        final String value = attribute.getData().getElemString().trim();
        return value.isEmpty() ? null : value;
    }

    private static void convert(final MetadataElement rootElem) {
        MetadataElement[] elems = rootElem.getElements();
        for (MetadataElement elem : elems) {
            if (elem.containsAttribute("Name")) {
                String name = elem.getAttributeString("Name");
                MetadataAttribute attrib = elem.getAttribute("Attribute");
                if (attrib != null) {
                    attrib.setName(name);
                    rootElem.addAttribute(attrib);
                    rootElem.removeElement(elem);
                }
            } else {
                convert(elem);
            }
        }
    }

    /**
     * True for the Level 1D GTC (Geocoded Terrain Corrected) product, which COSMO-SkyMed and
     * COSMO-SkyMed Second Generation orthorectify with a DEM. GEC (Level 1C) is projected onto
     * the ellipsoid only; SCS and DGM stay in radar geometry.
     */
    /** GEC (Level 1C) and GTC (Level 1D) are delivered on a map grid. */
    static boolean isMapProjectedProductType(final String productType) {
        if (productType == null) return false;
        final String t = productType.toUpperCase();
        return t.contains("GEC") || t.contains("GTC");
    }

    static boolean isTerrainCorrectedProductType(final String productType) {
        return productType != null && productType.toUpperCase().contains("GTC");
    }

    /**
     * The map projection of a GEC (Level 1C, ellipsoid corrected) or GTC (Level 1D, terrain corrected)
     * product, which are on a map grid but get a tie-point geo-coding from this reader; {@code null}
     * for a product in radar geometry (SCS, DGM/GRD), whatever its projection annotation says.
     * Never empty for a map-grid product.
     */
    static String getMapProjectionName(final String productType, final String projectionId) {
        if (productType == null) {
            return null;
        }
        final String type = productType.trim().toUpperCase();
        if (!(type.contains("GEC") || type.contains("GTC"))) {
            return null;
        }
        final String id = projectionId == null ? "" : projectionId.trim();
        return id.isEmpty() || id.equals(AbstractMetadata.NO_METADATA_STRING) ? productType.trim() + " map grid" : id;
    }

    private String getSampleType(final String productType) {
        if (productType.toUpperCase().contains("SCS")) {
            isComplex = true;
            return "COMPLEX";
        }
        isComplex = false;
        return "DETECTED";
    }

    private ProductData.UTC getTime(final MetadataElement elem, final String tag) {

        String start = elem.getAttributeString(tag, AbstractMetadata.NO_METADATA_STRING);
        start = start.replace("T", "_").replace(" ", "_");

        return AbstractMetadata.parseUTC(start, standardDateFormat);
    }

    private void addOrbitStateVectors(final MetadataElement absRoot, final MetadataElement globalElem) {

        final MetadataElement orbitVectorListElem = absRoot.getElement(AbstractMetadata.orbit_state_vectors);
        final ProductData.UTC referenceUTC = getTime(globalElem, "Reference UTC");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME, referenceUTC);

        final String stateVectorTimesStr = globalElem.getAttributeString("State Vectors Times").trim();
        final String posStr = globalElem.getAttributeString("ECEF Satellite Position").trim();
        final String velStr = globalElem.getAttributeString("ECEF Satellite Velocity").trim();

        double[] stateVectorTimes = StringUtils.toDoubleArray(stateVectorTimesStr, " ");
        double[] pos = StringUtils.toDoubleArray(posStr, " ");
        double[] vel = StringUtils.toDoubleArray(velStr, " ");

        for (int i = 0; i < stateVectorTimes.length; i++) {
            final double stateVectorTime = stateVectorTimes[i];
            final ProductData.UTC orbitTime =
                    new ProductData.UTC(referenceUTC.getMJD() + stateVectorTime / Constants.secondsInDay);

            final double satellitePositionX = pos[3 * i];
            final double satellitePositionY = pos[3 * i + 1];
            final double satellitePositionZ = pos[3 * i + 2];
            final double satelliteVelocityX = vel[3 * i];
            final double satelliteVelocityY = vel[3 * i + 1];
            final double satelliteVelocityZ = vel[3 * i + 2];

            final MetadataElement orbitVectorElem = new MetadataElement(AbstractMetadata.orbit_vector + (i + 1));

            orbitVectorElem.setAttributeUTC(AbstractMetadata.orbit_vector_time, orbitTime);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos, satellitePositionX);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos, satellitePositionY);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos, satellitePositionZ);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel, satelliteVelocityX);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel, satelliteVelocityY);
            orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel, satelliteVelocityZ);

            orbitVectorListElem.addElement(orbitVectorElem);
        }
    }

    /** The scene's geocoding when the product is on a map grid; null when it is not, or the file has none to use. */
    private GeoCoding getMapGeoCoding() {
        if (isMapProjectedProductType(productType) && !imageFiles.isEmpty()) {
            try {
                return imageFiles.get(0).images().getMapGeoCoding();
            } catch (IOException e) {
                SystemUtils.LOG.warning("COSMO " + productType + ": " + e.getMessage());
            }
        }
        return null;
    }

    @Override
    protected void addGeoCoding(final Product product) {

        if (product.getSceneGeoCoding() != null) {
            return;
        }

        // GEC / GTC are on a map grid: the GeoTIFF's own CRS geocoding is the georeferencing (review B9: the
        // edge-coordinate tie points below were used for them too, ~65 km off and mirrored on STRIPMAP GEC)
        final GeoCoding mapGeoCoding = getMapGeoCoding();
        if (mapGeoCoding != null) {
            product.setSceneGeoCoding(mapGeoCoding);
            return;
        }
        if (isMapProjectedProductType(productType)) {
            SystemUtils.LOG.warning("COSMO " + productType + ": GeoTIFF has no usable CRS; using the scene edge "
                    + "coordinates, which do not georeference a map grid accurately");
        }

        final MetadataElement origProdRoot = AbstractMetadata.getOriginalProductMetadata(product);
        final MetadataElement hdf5Attributes = origProdRoot.getElement("HDF5Attributes");
        if (hdf5Attributes == null) return;

        MetadataElement rootElem = hdf5Attributes.getElement("_Root_");
        if (rootElem == null) {
            rootElem = hdf5Attributes.getElement("_ROOT_");
        }
        if (rootElem == null) return;

        addGeocodingFromMetadata(product, rootElem);
    }

    @Override
    protected void addTiePointGrids(Product product) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        addIncidenceAngleGrid(product, productType, absRoot.getAttributeDouble(AbstractMetadata.incidence_near),
                absRoot.getAttributeDouble(AbstractMetadata.incidence_far));
    }

    /** As the HDF5 reader's: near to far range across the image. A map grid (GEC, GTC) has no such direction. */
    static void addIncidenceAngleGrid(final Product product, final String productType, final double near, final double far) {
        if (isMapProjectedProductType(productType) || near == AbstractMetadata.NO_METADATA || near == 0
                || far == AbstractMetadata.NO_METADATA || far == 0
                || product.getTiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE) != null) {
            return;
        }
        final int gridWidth = 11, gridHeight = 11;
        final float[] angles = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(2, 2, gridWidth, gridHeight,
                new float[]{(float) near, (float) far, (float) near, (float) far}, angles);
        final TiePointGrid grid = new TiePointGrid(OperatorUtils.TPG_INCIDENT_ANGLE, gridWidth, gridHeight, 0, 0,
                product.getSceneRasterWidth() / (double) (gridWidth - 1),
                product.getSceneRasterHeight() / (double) (gridHeight - 1), angles);
        grid.setUnit(Unit.DEGREES);
        product.addTiePointGrid(grid);
    }

    private static void addGeocodingFromMetadata(final Product product, final MetadataElement rootElem) {
        try {
            String nearCoordStr = rootElem.getAttributeString("Scene Near Edge Geodetic Coordinates").trim();
            String farCoordStr = rootElem.getAttributeString("Scene Far Edge Geodetic Coordinates").trim();

            float[] nearCoord = StringUtils.toFloatArray(nearCoordStr, " ");
            float[] farCoord = StringUtils.toFloatArray(farCoordStr, " ");

            final int numRows = nearCoord.length / 3;
            final int size = numRows * 2;
            float[] lats = new float[size];
            float[] lons = new float[size];
            int cnt = 0;
            for (int i = 0; i < nearCoord.length; i = i + 3) {
                lats[cnt] = nearCoord[i];
                lons[cnt] = nearCoord[i + 1];
                cnt++;
                lats[cnt] = farCoord[i];
                lons[cnt] = farCoord[i + 1];
                cnt++;
            }

            addGeoCoding(product, 2, numRows, lats, lons);

        } catch (Exception e) {
            SystemUtils.LOG.warning("Unable to add COSMO geocoding: " + e.getMessage());
        }
    }

    private static void addGeoCoding(final Product product,
                                     final int coarseGridWidth, final int coarseGridHeight,
                                     final float[] latCorners, final float[] lonCorners) {

        if (latCorners == null || lonCorners == null) return;

        final int gridWidth = Math.min(Math.max(10, coarseGridWidth), Math.max(2, product.getSceneRasterWidth()));
        final int gridHeight = Math.min(Math.max(10, coarseGridHeight), Math.max(2, product.getSceneRasterHeight()));

        final float[] fineLatTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(coarseGridWidth, coarseGridHeight, gridWidth, gridHeight, latCorners, fineLatTiePoints);

        double subSamplingX = product.getSceneRasterWidth() / (double) (gridWidth - 1);
        double subSamplingY = product.getSceneRasterHeight() / (double) (gridHeight - 1);
        if (subSamplingX == 0 || subSamplingY == 0)
            return;

        final TiePointGrid latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLatTiePoints);
        latGrid.setUnit(Unit.DEGREES);

        final float[] fineLonTiePoints = new float[gridWidth * gridHeight];
        ReaderUtils.createFineTiePointGrid(coarseGridWidth, coarseGridHeight, gridWidth, gridHeight, lonCorners, fineLonTiePoints);

        final TiePointGrid lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE, gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, fineLonTiePoints, TiePointGrid.DISCONT_AT_180);
        lonGrid.setUnit(Unit.DEGREES);

        final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);

        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(tpGeoCoding);
    }

    @Override
    protected String getProductName() {
        return productName;
    }

    @Override
    protected String getProductDescription() {
        return productDescription;
    }

    @Override
    protected String getProductType() {
        return productType;
    }
}
