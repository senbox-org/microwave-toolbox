package eu.esa.sar.iogdal.iceye;

import eu.esa.sar.iogdal.support.GDALTileImages;
import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.multilevel.MultiLevelImage;
import com.bc.ceres.multilevel.support.DefaultMultiLevelImage;

import eu.esa.sar.commons.io.JSONProductDirectory;
import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.commons.product.Missions;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFIFD;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageMetadata;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReader;

import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata.DopplerCentroidCoefficientList;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.core.dataio.IllegalFileFormatException;
import org.esa.snap.core.dataio.ProductReaderPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.ProductData.UTC;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.w3c.dom.Document;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.esa.snap.core.datamodel.Product;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;



public abstract class IceyeAMLCPXProductReader extends SARReader {

    HashMap<Band, Integer> bandMap = new HashMap<>(4);
    int imageWidth, imageHeight;

    boolean lookLeft;
    private ImageInputStream inputStream;
    private JSONObject metadataJSON = null;

    GDALTileImages tileImages;

    public IceyeAMLCPXProductReader(ProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
    }

    @Override
    public synchronized Product readProductNodesImpl() throws IOException {
        try {
            final Path inputPath = ReaderUtils.getPathFromInput(getInput());
            if (inputPath == null) {
                close();
                throw new IllegalFileFormatException("File could not be interpreted by the reader.");
            }

            final File inputFile = inputPath.toFile();

            // Use ImageIO only for metadata extraction from TIFF tags
            inputStream = ImageIO.createImageInputStream(inputFile);
            Iterator<ImageReader> readers = ImageIO.getImageReaders(inputStream);
            TIFFImageReader tiffReader = null;
            while (readers.hasNext()) {
                ImageReader r = readers.next();
                if (r instanceof TIFFImageReader) {
                    tiffReader = (TIFFImageReader) r;
                    tiffReader.setInput(inputStream, false);
                    break;
                }
            }
            if (tiffReader == null) {
                close();
                throw new IllegalFileFormatException("TIFF reader not found.");
            }

            TIFFImageMetadata tiffMetadata = (TIFFImageMetadata) tiffReader.getImageMetadata(0);

            if (tiffMetadata == null) {
                close();
                throw new IllegalFileFormatException("File metadata could not be interpreted by the reader.");
            }

            TIFFIFD rootIFD = tiffMetadata.getRootIFD();

            String xmlString = rootIFD.getTIFFField(IceyeConstants.TIFFTagGDAL_METADATA).getAsString(0);
            Document xmlRoot = IceyeGRDProductReader.convertStringToXMLDocument(xmlString);

            if (xmlRoot == null || xmlRoot.getFirstChild() == null
                    || xmlRoot.getFirstChild().getChildNodes() == null) {
                close();
                throw new IllegalFileFormatException("No ICEYE metadata variables found.");
            }

            Node metadataXML = xmlRoot.getFirstChild();
            for (Node child = metadataXML.getFirstChild(); child != null; child = child.getNextSibling()) {
                NamedNodeMap attributes = child.getAttributes();
                // by name: item(0) is the first attribute in name order, "domain" before "name"
                final Node nameAttribute = attributes == null ? null : attributes.getNamedItem("name");
                if (nameAttribute != null && nameAttribute.getNodeValue().equals(IceyeConstants.METADATA_JSON)) {
                    metadataJSON = parseMetadataJSON(child.getTextContent());
                    break;
                }
            }

            if (metadataJSON == null) {
                close();
                throw new IllegalFileFormatException("Could not parse METADATA_JSON.");
            }

            // NOTE: ICEYE images are stored in shadows-down orientation
            imageHeight = rootIFD.getTIFFField(IceyeConstants.TIFFTagImageWidth).getAsInt(0);
            imageWidth = rootIFD.getTIFFField(IceyeConstants.TIFFTagImageLength).getAsInt(0);
            String productType = (String) getFromJSON(IceyeConstants.product_type);

            Product product = new Product(inputFile.getName(), productType, imageWidth, imageHeight, this);
            product.setFileLocation(inputFile);

            // Open via GDAL for raster data access
            tileImages = new GDALTileImages(inputFile);

            addMetadataToProduct(product);
            addBandsToProduct(product);
            addGeoCodingToProduct(product, tiffMetadata);
            // the TIFF tags are read: the stream held the file (a Windows lock) for the product's life
            tiffReader.dispose();
            inputStream.close();
            inputStream = null;
            addTiePointGridsToProduct(product);

            // Match resolution levels for COG pyramid compatibility with virtual bands
            final Band firstProductBand = product.getBandAt(0);
            if (firstProductBand != null && firstProductBand.isSourceImageSet()) {
                product.setNumResolutionsMax(firstProductBand.getSourceImage().getModel().getLevelCount());
            }

            addCommonSARMetadata(product);
            addDopplerCentroidCoefficients(product);

            product.setModified(false);
            File qlFile = getQuicklookFile(inputFile);
            if (qlFile != null)
                addQuicklook(product, qlFile.getName().endsWith(IceyeConstants.qlk_png) ? IceyeConstants.Quicklook
                        : IceyeConstants.Thumbnail, qlFile);

            return product;

        } catch (Exception e) {
            // raise with the cause: a null product surfaced as a bare NPE in AbstractProductReader (review X3)
            try {
                close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            handleReaderException(e);
        }

        return null;
    }

    private File getQuicklookFile(File inputFile) {
        File dir = inputFile.getParentFile();
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (String suffix : new String[] { IceyeConstants.qlk_png, IceyeConstants.thm_png }) {
            for (File f : files) {
                if (f.getName().toLowerCase().endsWith(suffix))
                    return f;
            }
        }
        return null;
    }

    private JSONObject parseMetadataJSON(String jsonString) throws Exception {
        jsonString = jsonString.replaceAll("&quot;", "\"");
        JSONParser parser = new JSONParser();
        return (JSONObject) parser.parse(jsonString);
    }

    /** As the Open Data reader's: the Z is optional and a seventh fractional digit is dropped, not the time. */
    static UTC parseUTC(String input) {
        return IceyeOpenDataMetadata.parseUTC(input);
    }

    @Override
    public synchronized void close() throws IOException {
        if (tileImages != null) {
            tileImages.close();
            tileImages = null;
        }
        if (inputStream != null) {
            inputStream.close();
            inputStream = null;
        }
        super.close();
    }

    void addMetadataToProduct(Product product) {
        MetadataElement root = product.getMetadataRoot();

        try {
            MetadataElement origMeta = AbstractMetadata.addOriginalProductMetadata(root);
            AbstractMetadataIO.AddXMLMetadata(
                    JSONProductDirectory.jsonToXML(IceyeConstants.ProductMetadata, metadataJSON),
                    origMeta);
        } catch (Exception e) {
            SystemUtils.LOG.severe("Error reading original metadata: " + e.getMessage());
        }

        MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);

        String productName = addMetaString(absRoot, AbstractMetadata.PRODUCT, IceyeConstants.product_name);
        String productType = addMetaString(absRoot, AbstractMetadata.PRODUCT_TYPE, IceyeConstants.product_type);

        product.setDescription(productName + " - " + productType + " - " + getFromJSON(IceyeConstants.platform));
        product.setStartTime(parseUTC((String) getFromJSON(IceyeConstants.acquisition_start_utc)));
        product.setEndTime(parseUTC((String) getFromJSON(IceyeConstants.acquisition_end_utc)));

        try {
            String acquisitionMode = (String) getFromJSON(IceyeConstants.acquisition_mode);
            if (acquisitionMode.equalsIgnoreCase(IceyeConstants.spot))
                acquisitionMode = IceyeConstants.spotlight;
            else if (acquisitionMode.equalsIgnoreCase(IceyeConstants.strip))
                acquisitionMode = IceyeConstants.stripmap;
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, acquisitionMode);
        } catch (Exception e) {
            SystemUtils.LOG.severe("Unable to set acquisition mode: " + e.getMessage());
        }

        addMetaString(absRoot, AbstractMetadata.SPH_DESCRIPTOR, IceyeConstants.product_type);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, Missions.ICEYE);
        addMetaLong(absRoot, AbstractMetadata.data_take_id, IceyeConstants.data_take_id);

        addMetaString(absRoot, AbstractMetadata.antenna_pointing, IceyeConstants.antenna_pointing);
        lookLeft = absRoot.getAttributeString(AbstractMetadata.antenna_pointing).equalsIgnoreCase(IceyeConstants.left);

        addMetaString(absRoot, AbstractMetadata.PASS, IceyeConstants.PASS);
        addMetaUTC(absRoot, AbstractMetadata.PROC_TIME, IceyeConstants.PROC_TIME);
        addMetaString(absRoot, AbstractMetadata.ProcessingSystemIdentifier, IceyeConstants.ProcessingSystemIdentifier);
        addMetaDouble(absRoot, AbstractMetadata.incidence_near, IceyeConstants.incidence_near);
        addMetaDouble(absRoot, AbstractMetadata.incidence_far, IceyeConstants.incidence_far);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.geo_ref_system, IceyeConstants.geo_ref_system_default);
        // required: the geometry is timed by them (they were logged and left unset)
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time,
                requiredUTC(IceyeConstants.first_line_time));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time,
                requiredUTC(IceyeConstants.last_line_time));

        final String polarization = polarization(getFromJSON(IceyeConstants.polarization));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, polarization);

        addMetaLong(absRoot, AbstractMetadata.azimuth_looks, IceyeConstants.azimuth_looks);
        addMetaLong(absRoot, AbstractMetadata.range_looks, IceyeConstants.range_looks);
        addMetaDouble(absRoot, AbstractMetadata.azimuth_spacing, IceyeConstants.azimuth_spacing);
        addMetaDouble(absRoot, AbstractMetadata.range_spacing, IceyeConstants.range_spacing);

        final Double prf = addMetaDouble(absRoot, AbstractMetadata.pulse_repetition_frequency,
                IceyeConstants.pulse_repetition_frequency);
        // the time between lines of the image, not between pulses: a ground range product is resampled in azimuth
        // (1/PRF was half the interval of a stripmap GRD)
        final double lineTimeInterval = lineTimeInterval(parseUTC(getString(IceyeConstants.first_line_time)),
                parseUTC(getString(IceyeConstants.last_line_time)), imageHeight, prf);
        if (lineTimeInterval > 0) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval, lineTimeInterval);
        }
        addMetaMHz(absRoot, AbstractMetadata.radar_frequency, IceyeConstants.radar_frequency);

        double totalSize = product.getFileLocation().length() / (1024.0f * 1024.0f);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.TOT_SIZE, totalSize);

        addMetaLong(absRoot, AbstractMetadata.num_samples_per_line, IceyeConstants.num_samples_per_line);
        addMetaLong(absRoot, AbstractMetadata.num_output_lines, IceyeConstants.num_output_lines);
        // subset_offset_x and subset_offset_y set to zero by default
        String projection = (String) getFromJSON(IceyeConstants.projection_plane);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.srgr_flag,
                projection.equals(IceyeConstants.ground) ? 1 : 0);

        addMetaDouble(absRoot, AbstractMetadata.avg_scene_height, IceyeConstants.avg_scene_height);
        // lat_pixel_res and lon_pixel_res set to 99999.0 by default
        addMetaDouble(absRoot, AbstractMetadata.slant_range_to_first_pixel, IceyeConstants.slant_range_to_first_pixel);

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ant_elev_corr_flag,
                IceyeConstants.ANT_ELEV_CORR_FLAG_DEFAULT_VALUE);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spread_comp_flag,
                IceyeConstants.RANGE_SPREAD_COMP_FLAG_DEFAULT_VALUE);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.replica_power_corr_flag,
                IceyeConstants.REPLICA_POWER_CORR_FLAG_DEFAULT_VALUE);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.abs_calibration_flag,
                IceyeConstants.ABS_CALIBRATION_FLAG_DEFAULT_VALUE);

        Double calibration_factor = addMetaDouble(absRoot, AbstractMetadata.calibration_factor,
                IceyeConstants.calibration_factor); // for SNAP version
        AbstractMetadata.setAttribute(AbstractMetadata.getOriginalProductMetadata(product),
                AbstractMetadata.calibration_factor,
                calibration_factor); // for SNAP version <= 9.0.4

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.inc_angle_comp_flag,
                IceyeConstants.INC_ANGLE_COMP_FLAG_DEFAULT_VALUE);
        // ref_inc_angle set to 99999.0 by default
        // ref_slant_range set to 99999.0 by default
        // ref_slant_range_exp set to 99999.0 by default
        // rescaling_factor set to 99999.0 by default
        addMetaMHz(absRoot, AbstractMetadata.range_sampling_rate, IceyeConstants.range_sampling_rate);
        addMetaMHz(absRoot, AbstractMetadata.range_bandwidth, IceyeConstants.range_bandwidth);
        addMetaDouble(absRoot, AbstractMetadata.azimuth_bandwidth, IceyeConstants.azimuth_bandwidth);

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.coregistered_stack,
                IceyeConstants.COREGISTERED_STACK_DEFAULT_VALUE);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied,
                IceyeConstants.BISTATIC_CORRECTION_APPLIED_DEFAULT);

        addOrbitStateVectors(absRoot);
        addProductSpecificMetadata(absRoot);
    }

    abstract void addProductSpecificMetadata(MetadataElement absRoot);

    /** @return seconds from line to line, from the zero-Doppler times of the first and last lines; 1/PRF without them */
    static double lineTimeInterval(final UTC first, final UTC last, final int lines, final Double prf) {
        if (first != null && last != null && lines > 1) {
            final double interval = (last.getMJD() - first.getMJD()) * Constants.secondsInDay / (lines - 1);
            if (interval > 0) {
                return interval;
            }
        }
        return prf != null && prf > 0 ? 1 / prf : 0;
    }

    private String getString(final String keyString) {
        final Object value = getFromJSON(keyString);
        return value == null ? null : value.toString();
    }

    /** A number the product cannot do without. */
    double requiredDouble(final String keyString) {
        final Double value = toDouble(getFromJSON(keyString));
        if (value == null) {
            throw new IllegalArgumentException("ICEYE: " + keyString + " is missing from the metadata");
        }
        return value;
    }

    /** json-simple reads 28 as a Long and 28.0 as a Double; a cast to Double dropped the first. */
    static Double toDouble(final Object value) {
        return value instanceof Number ? ((Number) value).doubleValue() : null;
    }

    private void addOrbitStateVectors(MetadataElement meta) {
        try {
            MetadataElement list = meta.getElement(AbstractMetadata.orbit_state_vectors);

            JSONArray states = (JSONArray) getFromJSON(IceyeConstants.orbit_states);
            for (int i = 0; i < states.size(); i++) {
                MetadataElement vector = new MetadataElement(AbstractMetadata.orbit_vector + (i + 1));
                JSONObject state = (JSONObject) states.get(i);

                UTC time = parseUTC((String) state.get(IceyeConstants.time));
                vector.setAttributeUTC(AbstractMetadata.orbit_vector_time, time);
                if (i == 0)
                    meta.setAttributeUTC(AbstractMetadata.STATE_VECTOR_TIME, time);

                JSONArray pos = (JSONArray) getFromJSON(state, IceyeConstants.position);
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos, toDouble(pos.get(0)));
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos, toDouble(pos.get(1)));
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos, toDouble(pos.get(2)));

                JSONArray vel = (JSONArray) getFromJSON(state, IceyeConstants.velocity);
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel, toDouble(vel.get(0)));
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel, toDouble(vel.get(1)));
                vector.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel, toDouble(vel.get(2)));

                list.addElement(vector);
            }
        } catch (Exception e) {
            // geometry needs it: logged and dropped, the product opened and failed later in TC (review 2)
            throw new IllegalArgumentException("ICEYE: orbit state vectors: " + e.getMessage(), e);
        }
    }

    private UTC requiredUTC(final String keyString) {
        final UTC time = parseUTC(getString(keyString));
        if (time == null) {
            throw new IllegalArgumentException("ICEYE: no " + keyString + " in the metadata");
        }
        return time;
    }

    /** ["VV"] or "VV": a plain string was a bare ClassCastException. */
    static String polarization(final Object value) {
        final Object pol = value instanceof JSONArray && !((JSONArray) value).isEmpty() ? ((JSONArray) value).get(0)
                : value;
        if (!(pol instanceof String) || ((String) pol).isBlank()) {
            throw new IllegalArgumentException("ICEYE: no polarization in the metadata");
        }
        return (String) pol;
    }

    private void addMetaUTC(MetadataElement meta, String tag, String keyString) {
        try {
            AbstractMetadata.setAttribute(meta, tag, parseUTC((String) getFromJSON(keyString)));
        } catch (Exception e) {
            SystemUtils.LOG.severe("Unable to parse UTC from metadata :: tag: " + tag);
        }
    }

    private String addMetaString(MetadataElement meta, String tag, String keyString) {
        try {
            String value = (String) getFromJSON(keyString);
            AbstractMetadata.setAttribute(meta, tag, value);
            return value;
        } catch (Exception e) {
            SystemUtils.LOG.severe("Unable to parse string from metadata :: tag: " + tag);
        }
        return null;
    }

    private void addMetaLong(MetadataElement meta, String tag, String keyString) {
        final Object value = getFromJSON(keyString);
        if (value instanceof Number) {
            AbstractMetadata.setAttribute(meta, tag, ((Number) value).longValue());
        }
    }

    private Double addMetaDouble(MetadataElement meta, String tag, String keyString) {
        final Double value = toDouble(getFromJSON(keyString));
        if (value != null) {
            AbstractMetadata.setAttribute(meta, tag, value);
        }
        return value;
    }

    private void addMetaMHz(MetadataElement meta, String tag, String keyString) {
        final Double value = toDouble(getFromJSON(keyString));
        if (value != null) {
            AbstractMetadata.setAttribute(meta, tag, value / Constants.oneMillion);
        }
    }

    Object getFromJSON(String keyString) {
        return getFromJSON(metadataJSON, keyString);
    }

    static Object getFromJSON(JSONObject obj, String keyString) {
        String[] keys = keyString.split(IceyeConstants.SEP);
        int i = 0;
        // a missing key on the way used to spin here for ever: i only moved on while obj was not null
        for (; i < keys.length - 1 && obj != null; ++i) {
            final Object child = obj.get(keys[i]);
            obj = child instanceof JSONObject ? (JSONObject) child : null;
        }
        if (obj == null) {
            SystemUtils.LOG.warning("ICEYE: key not found in metadata: " + keyString);
            return null;
        }
        return obj.get(keys[i]);
    }

    private void addGeoCodingToProduct(Product product, TIFFImageMetadata tiffMetadata) {
        double[] tr = tiffMetadata.getRootIFD().getTIFFField(IceyeConstants.TIFFTagModelTransformation).getAsDoubles();
        double lonUL, latUL, lonUR, latUR, lonLL, latLL, lonLR, latLR;

        // compute corner coordinates using affine transformation from geotiff
        if (lookLeft) {
            lonUL = tr[0] * imageHeight + tr[3];
            latUL = tr[4] * imageHeight + tr[7];
            lonUR = tr[0] * imageHeight + tr[1] * imageWidth + tr[3];
            latUR = tr[4] * imageHeight + tr[5] * imageWidth + tr[7];
            lonLL = tr[3];
            latLL = tr[7];
            lonLR = tr[1] * imageWidth + tr[3];
            latLR = tr[5] * imageWidth + tr[7];
        } else {
            lonUL = tr[3];
            latUL = tr[7];
            lonUR = tr[1] * imageWidth + tr[3];
            latUR = tr[5] * imageWidth + tr[7];
            lonLL = tr[0] * imageHeight + tr[3];
            latLL = tr[4] * imageHeight + tr[7];
            lonLR = tr[0] * imageHeight + tr[1] * imageWidth + tr[3];
            latLR = tr[4] * imageHeight + tr[5] * imageWidth + tr[7];
        }

        double[] latCorners = new double[] { latUL, latUR, latLL, latLR };
        double[] lonCorners = new double[] { lonUL, lonUR, lonLL, lonLR };

        ReaderUtils.addGeoCoding(product, latCorners, lonCorners);

        MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeDouble(AbstractMetadata.first_near_lat, latUL);
        absRoot.setAttributeDouble(AbstractMetadata.first_near_long, lonUL);
        absRoot.setAttributeDouble(AbstractMetadata.first_far_lat, latUR);
        absRoot.setAttributeDouble(AbstractMetadata.first_far_long, lonUR);
        absRoot.setAttributeDouble(AbstractMetadata.last_near_lat, latLL);
        absRoot.setAttributeDouble(AbstractMetadata.last_near_long, lonLL);
        absRoot.setAttributeDouble(AbstractMetadata.last_far_lat, latLR);
        absRoot.setAttributeDouble(AbstractMetadata.last_far_long, lonLR);
    }

    void addBandsToProduct(Product product) {
        String polarization = (String) ((JSONArray) getFromJSON(IceyeConstants.polarization)).get(0);
        String bandName = IceyeConstants.amplitude_band_prefix + polarization;

        final Band ampBand = new Band(bandName, tileImages.getDataType(IceyeConstants.AMPLITUDE_BAND_INDEX),
                imageWidth, imageHeight);
        ampBand.setUnit(Unit.AMPLITUDE);
        ampBand.setNoDataValue(0);
        ampBand.setNoDataValueUsed(true);
        ampBand.setSourceImage(transpose(IceyeConstants.AMPLITUDE_BAND_INDEX));
        product.addBand(ampBand);
        bandMap.put(ampBand, IceyeConstants.AMPLITUDE_BAND_INDEX);

        addProductSpecificBands(product, polarization);
    }

    abstract void addProductSpecificBands(Product product, String polarization);

    /**
     * ICEYE stores these products shadows-down, with azimuth along the TIFF
     * columns and range along the rows, so the GDAL image is the transpose of
     * the band SNAP declares. Handing the GDAL image over untransposed only
     * happens to look right on a square frame; on any other it is wrong in both
     * axes. See {@link IceyeTransposedMultiLevelSource}.
     */
    MultiLevelImage transpose(final int gdalBandIndex) {
        return new DefaultMultiLevelImage(new IceyeTransposedMultiLevelSource(
                tileImages.getImage(gdalBandIndex), imageWidth, imageHeight, lookLeft));
    }

    void addTiePointGridsToProduct(Product product) {

        final int gridWidth = 11;
        final int gridHeight = 11;
        final int subSamplingX = (int) ((float) imageWidth / (float) (gridWidth - 1));
        final int subSamplingY = (int) ((float) imageHeight / (float) (gridHeight - 1));
        float[] incidenceAngleList = new float[gridWidth * gridHeight];

        try {
            double[] coeffs = getDoublesFromJSON(IceyeConstants.inc_angle_coeffs);
            if (coeffs.length == 0) {
                throw new IllegalArgumentException("no incidence angle coefficients");
            }
            for (int i = 0; i < gridHeight; i++) {
                for (int j = 0; j < gridWidth; j++) {
                    incidenceAngleList[i * gridWidth + j] = (float) applyPolynomial(coeffs, j * subSamplingX);
                }
            }

            final TiePointGrid incidentAngleGrid = new TiePointGrid(
                    OperatorUtils.TPG_INCIDENT_ANGLE, gridWidth, gridHeight, 0, 0,
                    subSamplingX, subSamplingY, incidenceAngleList);
            incidentAngleGrid.setUnit(Unit.DEGREES);
            product.addTiePointGrid(incidentAngleGrid);
        } catch (Exception e) {
            // geometry needs it: logged and dropped, the product opened and failed later in TC (review 2)
            throw new IllegalArgumentException("ICEYE: incidence angle: " + e.getMessage(), e);
        }

        try {
            float[] slantRangeTimeList = getSlantRangeTimeList(gridWidth, gridHeight, subSamplingX);
            final TiePointGrid slantRangeTimeGrid = new TiePointGrid(
                    OperatorUtils.TPG_SLANT_RANGE_TIME, gridWidth, gridHeight, 0, 0,
                    subSamplingX, subSamplingY, slantRangeTimeList);
            slantRangeTimeGrid.setUnit(Unit.NANOSECONDS);
            product.addTiePointGrid(slantRangeTimeGrid);
        } catch (Exception e) {
            // geometry needs it: logged and dropped, the product opened and failed later in TC (review 2)
            throw new IllegalArgumentException("ICEYE: slant range time: " + e.getMessage(), e);
        }
    }

    abstract float[] getSlantRangeTimeList(int gridWidth, int gridHeight, int subSamplingX);

    double[] getDoublesFromJSON(String keyString) {
        return getDoublesFromJSON(metadataJSON, keyString);
    }

    private static double[] getDoublesFromJSON(JSONObject json, String keyString) {
        JSONArray jsonarray = (JSONArray) getFromJSON(json, keyString);
        if (jsonarray == null) {
            // an empty array made an SRGR list without coefficients, and applyPolynomial threw later
            throw new IllegalArgumentException("ICEYE: no " + keyString + " in the metadata");
        }
        double[] coeffs = new double[jsonarray.size()];
        for (int i = 0; i < jsonarray.size(); i++) {
            final Double value = toDouble(jsonarray.get(i));
            if (value == null) {
                throw new IllegalArgumentException("ICEYE: " + keyString + " holds " + jsonarray.get(i));
            }
            coeffs[i] = value;   // an integer coefficient was read as 0
        }
        return coeffs;
    }

    static double applyPolynomial(double[] coeffs, double t) {
        double sum = coeffs[coeffs.length - 1];
        for (int i = coeffs.length-1; i > 0 ; i--) {
            sum = sum * t + coeffs[i-1];
        }
        return sum;
    }

    /**
     * The Doppler centroid estimates: required for a complex product (Demodulate, InSAR), optional for a detected one,
     * which terrain correction does not need them for. Spotlight products get the centroid model Demodulate reads.
     */
    private void addDopplerCentroidCoefficients(Product product) {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final boolean complex = IceyeConstants.COMPLEX.equals(absRoot.getAttributeString(AbstractMetadata.SAMPLE_TYPE));
        final JSONArray centroidEstimates = (JSONArray) getFromJSON(IceyeConstants.centroid_estimates);
        if (centroidEstimates == null || centroidEstimates.isEmpty()) {
            if (complex) {
                throw new IllegalArgumentException("ICEYE: no Doppler centroid estimates in the metadata");
            }
            SystemUtils.LOG.warning("ICEYE: no Doppler centroid estimates in the metadata");
            return;
        }
        final DopplerCentroidCoefficientList[] dopList = new DopplerCentroidCoefficientList[centroidEstimates.size()];
        for (int i = 0; i < dopList.length; i++) {
            final DopplerCentroidCoefficientList dop = new DopplerCentroidCoefficientList();
            dopList[i] = dop;
            final JSONObject estimate = (JSONObject) centroidEstimates.get(i);
            dop.time = parseUTC((String) estimate.get(IceyeConstants.time));
            if (dop.time == null) {
                throw new IllegalArgumentException("ICEYE: Doppler centroid estimate " + i + " has no time");
            }
            dop.timeMJD = dop.time.getMJD();
            dop.coefficients = getDoublesFromJSON(estimate, IceyeConstants.coeffs);
        }
        AbstractMetadata.setDopplerCentroidCoefficients(absRoot, dopList);

        if (complex && IceyeConstants.spotlight.equalsIgnoreCase(
                absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE))) {
            addSpotlightCentroidModel(absRoot, dopList);
        }
    }

    /**
     * As Demodulate reads it: the centroid at mid-aperture and its rate, one value per range sample, and the first
     * line's time from mid-aperture (negative). It wrote the Doppler rate polynomial's coefficients as the rate and one
     * centroid per estimate: Demodulate indexed one by the other's length, and the offset had its sign flipped.
     * The rate is the slope of the centroid estimates, as in the sar-io and Open Data readers: doppler_rate_coeffs is
     * a target's rate, whose sign differs between processor versions. With one (placeholder) estimate, that and half
     * the line rate stand in, as in the sar-io reader.
     */
    private void addSpotlightCentroidModel(final MetadataElement absRoot, final DopplerCentroidCoefficientList[] dops) {
        final UTC first = absRoot.getAttributeUTC(AbstractMetadata.first_line_time, null);
        final UTC last = absRoot.getAttributeUTC(AbstractMetadata.last_line_time, null);
        if (first == null || last == null) {
            throw new IllegalArgumentException("ICEYE spotlight: no first or last line time");
        }
        final double midAperture = 0.5 * (first.getMJD() + last.getMJD());
        final double[] seconds = new double[dops.length];
        final double[] centroids = new double[dops.length];
        for (int i = 0; i < dops.length; i++) {
            seconds[i] = (dops[i].timeMJD - midAperture) * Constants.secondsInDay;
            centroids[i] = dops[i].coefficients[0];
        }
        double[] model = IceyeOpenDataMetadata.fitCentroid(seconds, centroids);
        if (model == null) {
            final double[] rate = getDoublesFromJSON(IceyeConstants.doppler_rate_coffs);
            final double lineTimeInterval = absRoot.getAttributeDouble(AbstractMetadata.line_time_interval, 0);
            if (rate.length == 0 || !(lineTimeInterval > 0)) {
                throw new IllegalArgumentException("ICEYE spotlight: no Doppler centroid model");
            }
            model = new double[]{0.5 / lineTimeInterval, rate[0]};
        }
        IceyeOpenDataMetadata.writeSpotlightCentroidModel(absRoot, model[0], model[1], imageWidth,
                (first.getMJD() - midAperture) * Constants.secondsInDay);
    }

    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY,
            int sourceWidth, int sourceHeight,
            int sourceStepX, int sourceStepY,
            Band destBand,
            int destOffsetX, int destOffsetY,
            int destWidth, int destHeight,
            ProductData destBuffer, ProgressMonitor pm) throws IOException {
        // was empty: a band without a source image read as zeros
        throw new IOException("ICEYE: " + destBand.getName() + " is read through its source image");
    }
}
