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
package eu.esa.sar.io.nisar.subreaders;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.product.Missions;
import eu.esa.sar.io.netcdf.NetCDFUtils;
import eu.esa.sar.io.netcdf.NetcdfConstants;
import eu.esa.sar.io.nisar.util.NisarXConstants;
import eu.esa.sar.io.pcidsk.UTM2LatLon;
import eu.esa.snap.core.dataio.cache.CacheDataProvider;
import eu.esa.snap.core.dataio.cache.CacheManager;
import eu.esa.snap.core.dataio.cache.DataBuffer;
import eu.esa.snap.core.dataio.cache.ProductCache;
import eu.esa.snap.core.dataio.cache.VariableDescriptor;
import org.esa.snap.core.dataio.IllegalFileFormatException;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.GeoCoding;
import org.esa.snap.core.datamodel.Mask;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.RasterDataNode;
import org.esa.snap.core.datamodel.StxFactory;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.util.StopWatch;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.geotiff.EPSGCodes;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import ucar.ma2.Array;
import ucar.ma2.ArrayStructure;
import ucar.ma2.ArrayStructureBB;
import ucar.ma2.DataType;
import ucar.ma2.InvalidRangeException;
import ucar.ma2.Range;
import ucar.ma2.StructureMembers;
import ucar.nc2.Attribute;
import ucar.nc2.Group;
import ucar.nc2.NetcdfFile;
import ucar.nc2.Variable;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static eu.esa.snap.core.dataio.CfConstants.TITLE;
import static eu.esa.snap.core.dataio.CfConstants.UNITS;
import static ucar.ma2.DataType.STRUCTURE;

public abstract class NisarSubReader implements CacheDataProvider {

    protected final Map<Band, Variable> bandMap = new HashMap<>();

    // Reverse lookup: band name → Variable, used by ProductCache
    private final Map<String, Variable> bandNameToVariable = new HashMap<>();

    // Tracks which complex bands want the imaginary component (vs real)
    private final java.util.Set<String> imaginaryBandNames = new java.util.HashSet<>();

    /** Suffix of the bands and masks of frequency B, the narrow second band. */
    protected static final String FREQUENCY_B_SUFFIX = "_S";

    /** Height layer of the metadata grid used for the tie-point grids, see {@link #ellipsoidLayer}. */
    private int gridLayer = 0;
    /** The metadata grid's incidence angle before it is placed on an image, for bands on their own grid. */
    private TiePointGrid unplacedIncidenceAngle;

    // Row-strip LRU cache for compound/Structure reads.
    // SNAP requests tiles from many Y positions concurrently (multi-threaded),
    // so we cache multiple strips to avoid thrashing.
    private static final int STRIP_HEIGHT = 512;
    private static final int MAX_CACHED_STRIPS = 8;

    // System property to toggle between ProductCache (true) and direct reads (false)
    // for non-STRUCTURE variables. Set -Dnisar.useProductCache=true to enable.
    public static boolean USE_PRODUCT_CACHE =
            Boolean.parseBoolean(System.getProperty("nisar.useProductCache", "true"));

    // volatile: close() runs on the closing thread while JAI tile threads may still be reading (review X6)
    private volatile ProductCache productCache;

    private static class StripData {
        final float[] real;
        final float[] imag;
        final int startRow, endRow, width;
        StripData(float[] real, float[] imag, int startRow, int endRow, int width) {
            this.real = real;
            this.imag = imag;
            this.startRow = startRow;
            this.endRow = endRow;
            this.width = width;
        }
    }

    // Key: variableIdentity | stripIndex — preserves LRU access order
    @SuppressWarnings("serial")
    private final Map<Long, StripData> stripCache = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, StripData> eldest) {
            return size() > MAX_CACHED_STRIPS;
        }
    };
    protected final DateFormat standardDateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd HH:mm:ss");
    protected volatile NetcdfFile netcdfFile = null;
    protected Product product = null;
    protected String productType;
    protected boolean isComplex = true;

    /** The open file, to lock on for a read; "Product closed" (was an NPE on the nulled field) after close(). */
    private NetcdfFile openFile() throws IOException {
        final NetcdfFile file = netcdfFile;
        if (file == null) {
            throw new IOException("Product closed");
        }
        return file;
    }

    private void ensureOpen() throws IOException {
        if (netcdfFile == null) {
            throw new IOException("Product closed");
        }
    }

    public void close() throws IOException {
        synchronized (stripCache) {
            stripCache.clear(); // served decoded strips after close
        }
        final ProductCache cache = productCache;
        productCache = null;
        if (cache != null) {
            CacheManager.getInstance().remove(cache);
        }
        bandNameToVariable.clear();
        final NetcdfFile file = netcdfFile;
        if (file != null) {
            // reads lock on the file: a read in flight completes before the file is closed under it (review X6)
            synchronized (file) {
                netcdfFile = null;
                file.close();
            }
        }
    }

    protected void open(final File inputFile) throws IOException {
        this.netcdfFile = NetcdfFile.open(inputFile.getPath());
        if (netcdfFile == null) {
            close();
            throw new IllegalFileFormatException(inputFile.getName() +
                    " Could not be interpreted by the reader.");
        }

        if (netcdfFile.getRootGroup().getGroups().isEmpty()) {
            close();
            throw new IllegalFileFormatException("No netCDF groups found.");
        }
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p/>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     */
    public Product readProduct(final ProductReader reader, final File inputFile) throws IOException {
        open(inputFile);

        try {
            final Group groupSAR = getSARGroup();
            final Group groupID = getIdentificationGroup(groupSAR);
            
            Group groupFrequency = getFrequencyAGroup(groupSAR);
            if (groupFrequency == null) {
                groupFrequency = getFrequencyBGroup(groupSAR);
            }
            
            if (groupFrequency == null) {
                 throw new IOException("No frequency group found (A or B)");
            }

            Variable[] rasterVariables = getRasterVariables(groupFrequency);
            if (rasterVariables.length == 0) {
                throw new IOException("No raster variables found in frequency group for product type " + productType);
            }

            final int rasterHeight = rasterVariables[0].getDimension(0).getLength();
            final int rasterWidth = rasterVariables[0].getDimension(1).getLength();
            productType = getProductType(groupID);

            product = new Product(inputFile.getName(),
                    productType,
                    rasterWidth, rasterHeight,
                    reader);
            product.setFileLocation(inputFile);

            addMetadataToProduct();
            addBandsToProduct();
            addTiePointGridsToProduct();
            addDopplerMetadata();

            // Build reverse lookup (bandName → Variable) and track imaginary bands
            for (Map.Entry<Band, Variable> entry : bandMap.entrySet()) {
                final Band band = entry.getKey();
                bandNameToVariable.put(band.getName(), entry.getValue());
                if (Unit.IMAGINARY.equals(band.getUnit()) || band.getName().startsWith("q_")) {
                    imaginaryBandNames.add(band.getName());
                }
            }
            if (USE_PRODUCT_CACHE) {
                productCache = new ProductCache(this);
                CacheManager.getInstance().register(productCache);
                SystemUtils.LOG.info("NISAR ProductCache enabled for " + inputFile.getName());
            }

            // Set Stx for all bands that don't have it set yet
            // This must happen after all product setup is complete as some operations can clear Stx
            for (Band band : product.getBands()) {
                if (!band.isStxSet()) {
                    Variable var = bandMap.get(band);
                    if (var != null) {
                        setStxFromAttributes(band, var);
                    }
                    if (!band.isStxSet()) {
                        band.setStx(new StxFactory().withMinimum(0).withMaximum(1)
                                .withIntHistogram(false).withHistogramBins(new int[512]).create());
                    }
                }
            }

            return product;
        } catch (Exception e) {
            SystemUtils.LOG.severe(e.getMessage());
            throw new IOException(e);
        }
    }

    protected Group getSARGroup() {
        final Group groupScience = this.netcdfFile.getRootGroup().findGroup("science");
        Group sarGroup = groupScience.findGroup("LSAR");
        if (sarGroup == null) {
            sarGroup = groupScience.findGroup("SSAR");
        }
        return sarGroup;
    }

    protected Group getIdentificationGroup(final Group groupLSAR) {
        return groupLSAR.findGroup("identification");
    }

    protected Group getFrequencyAGroup(final Group groupLSAR) {
        final Group groupProductType = groupLSAR.findGroup(productType);
        final Group groupSwaths = groupProductType.findGroup("swaths");
        return groupSwaths.findGroup("frequencyA");
    }

    protected Group getFrequencyBGroup(final Group groupLSAR) {
        final Group groupProductType = groupLSAR.findGroup(productType);
        final Group groupSwaths = groupProductType.findGroup("swaths");
        return groupSwaths.findGroup("frequencyB");
    }

    protected abstract Variable[] getRasterVariables(final Group group);

    protected String getProductType(Group groupID) throws Exception {
        return groupID.findVariable(NisarXConstants.PRODUCT_TYPE).readScalarString();
    }

    protected String getDescription(String filename, Group groupID) throws Exception {
        final String productType = getProductType(groupID);
        final Variable missionID = groupID.findVariable(NisarXConstants.MISSION);
        String description = filename + " - " + productType;
        if (missionID != null) {
            description += " - " + missionID.readScalarString();
        }
        return description;
    }

    protected void addBandsToProduct() {
        final Group groupSAR = getSARGroup();

        Group groupFreqA = getFrequencyAGroup(groupSAR);
        if (groupFreqA != null) {
            addBandsForFrequency(groupFreqA, "");
        }

        Group groupFreqB = getFrequencyBGroup(groupSAR);
        if (groupFreqB != null) {
            addBandsForFrequency(groupFreqB, FREQUENCY_B_SUFFIX);
        }
    }

    protected abstract void addBandsForFrequency(Group groupFrequency, String suffix);

    protected void addMetadataToProduct() throws Exception {

        final MetadataElement origMetadataRoot = AbstractMetadata.addOriginalProductMetadata(product.getMetadataRoot());
        NetCDFUtils.addAttributes(origMetadataRoot, NetcdfConstants.GLOBAL_ATTRIBUTES_NAME,
                netcdfFile.getGlobalAttributes());

        for (Variable variable : netcdfFile.getVariables()) {
            try {
                NetCDFUtils.addVariableMetadata(origMetadataRoot, variable, 5000);
            } catch (Exception e) {
                SystemUtils.LOG.warning("Error reading metadata " + e.getMessage());
            }
        }

        // NISAR HDF5 fixed-length string attributes can carry padding bytes
        // (form feeds, NULs, etc.) past the value. Strip XML-illegal control
        // chars before any consumer (e.g., DIMAP writer) tries to serialize them.
        sanitizeXmlStrings(origMetadataRoot);

        addAbstractedMetadataHeader(product.getMetadataRoot());
    }

    private static void sanitizeXmlStrings(final MetadataElement element) {
        for (MetadataAttribute attr : element.getAttributes()) {
            final ProductData data = attr.getData();
            if (data instanceof ProductData.ASCII) {
                final String original = data.getElemString();
                final String cleaned = stripIllegalXmlChars(original);
                if (cleaned != original) {
                    // The MetadataAttribute is created read-only by NetCDFUtils,
                    // so attr.setData(...) would throw. Mutate the ProductData
                    // in place — setElems on ASCII rewrites the backing byte[].
                    // setElems rejects empty strings, so fall back to a space.
                    data.setElems(cleaned.isEmpty() ? " " : cleaned);
                }
            }
        }
        for (MetadataElement child : element.getElements()) {
            sanitizeXmlStrings(child);
        }
    }

    /**
     * Returns a string with characters illegal in XML 1.0 removed. Returns the
     * input reference unchanged when nothing needs stripping (cheap fast path).
     */
    private static String stripIllegalXmlChars(final String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            final boolean legal = c == 0x09 || c == 0x0A || c == 0x0D
                    || (c >= 0x20 && c <= 0xD7FF)
                    || (c >= 0xE000 && c <= 0xFFFD);
            if (!legal) {
                if (sb == null) {
                    sb = new StringBuilder(s.length());
                    sb.append(s, 0, i);
                }
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? s : sb.toString();
    }

    /**
     * True for the NISAR Level 2 products, which are geocoded on a DEM: GSLC, GCOV, GUNW and GOFF all
     * carry metadata/processingInformation/inputs/demSource (the NISAR Copernicus-based DEM) and
     * identification/isGeocoded = True, and GCOV additionally applies radiometric terrain correction.
     * The Level 1 products (RSLC, RIFG, RUNW, ROFF) are in radar geometry. The Level 3 soil-moisture
     * product is resampled onto an EASE-2 grid and is not flagged here.
     */
    static boolean isTerrainCorrectedProductType(final String productType) {
        if (productType == null) {
            return false;
        }
        switch (productType.trim().toUpperCase()) {
            case "GSLC":
            case "GCOV":
            case "GUNW":
            case "GOFF":
                return true;
            default:
                return false;
        }
    }

    protected void addAbstractedMetadataHeader(final MetadataElement root) throws Exception {

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origMeta = AbstractMetadata.getOriginalProductMetadata(product);

        MetadataElement globals = origMeta.getElement("Global_Attributes");
        MetadataElement science = origMeta.getElement("science");
        final boolean isLSAR = science.containsElement("LSAR");
        MetadataElement sar = isLSAR ? science.getElement("LSAR") : science.getElement("SSAR");
        MetadataElement identification = sar.getElement("identification");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, product.getName());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, Missions.NISAR);

        // Not every NISAR product carries a global 'title' attribute.
        final String title = globals != null ? globals.getAttributeString(TITLE, productType) : productType;
        product.setDescription(title);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, title);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        if (isTerrainCorrectedProductType(productType)) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.is_terrain_corrected, 1);
        }

        MetadataElement lookDirection = identification.getElement("lookDirection");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing,
                lookDirection.getAttributeString("lookDirection").toLowerCase());

        MetadataElement trackNumber = identification.getElement("trackNumber");
        if (trackNumber != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.REL_ORBIT,
                    trackNumber.getAttributeInt("trackNumber"));
        }

        // absoluteOrbitNumber - for interferometric products, falls back to referenceAbsoluteOrbitNumber
        MetadataElement absoluteOrbitNumber = identification.getElement("absoluteOrbitNumber");
        if(absoluteOrbitNumber != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ABS_ORBIT,
                    absoluteOrbitNumber.getAttributeInt("absoluteOrbitNumber"));
        } else {
            MetadataElement refOrbit = identification.getElement("referenceAbsoluteOrbitNumber");
            if(refOrbit != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ABS_ORBIT,
                        refOrbit.getAttributeInt("referenceAbsoluteOrbitNumber"));
            }
        }

        MetadataElement orbitPassDirection = identification.getElement("orbitPassDirection");
        if(orbitPassDirection != null) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS,
                    getOrbitPass(orbitPassDirection.getAttributeString("orbitPassDirection")));
        }

        // Processing time
        MetadataElement processingDateTime = identification.getElement("processingDateTime");
        if(processingDateTime != null) {
            ProductData.UTC procTime = parseNisarTime(processingDateTime, "processingDateTime");
            if(procTime != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PROC_TIME, procTime);
            }
        }

        // Zero Doppler times - for interferometric products, fall back to reference times
        ProductData.UTC startTime = getTimeFromElement(identification,
                "zeroDopplerStartTime", "referenceZeroDopplerStartTime");
        if(startTime != null) {
            product.setStartTime(startTime);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time, startTime);
        }

        ProductData.UTC endTime = getTimeFromElement(identification,
                "zeroDopplerEndTime", "referenceZeroDopplerEndTime");
        if(endTime != null) {
            product.setEndTime(endTime);
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time, endTime);
        }

        // Set ACQUISITION_MODE — try the HDF5 metadata first, fall back to "Stripmap"
        // which is the most common NISAR mode. NISAR also flies "Sweep SAR" / "DBF" for
        // wider-swath modes; identification/radarMode (or listOfRadarModes for stack
        // products) reports it explicitly when populated.
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE,
                resolveAcquisitionMode(identification));

        // Populate per-band polarisation list (mds1..mds4_tx_rx_polar). We don't know
        // ahead of time which polarisations are present in a given product, so probe
        // the frequencyA / frequencyB groups under the SAR group.
        populatePolarisations(absRoot, sar);

        // Set sample type based on product type
        if(productType.equals("RSLC") || productType.equals("GSLC")) {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "COMPLEX");
        } else {
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, "DETECTED");
        }

        // Set raster dimensions
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines, product.getSceneRasterHeight());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line, product.getSceneRasterWidth());

        // Extract SAR parameters from frequency group
        addSARParameters(absRoot, sar);

        // Remove troublesome inputs elements that contain null-separated file paths
        // (demFiles, calFiles, antPatternFiles, etc.) which are illegal in XML
        MetadataElement productTypeElem = sar.getElement(productType);
        if(productTypeElem != null) {
            MetadataElement metadataElem = productTypeElem.getElement("metadata");
            if(metadataElem != null) {
                MetadataElement processingInformation = metadataElem.getElement("processingInformation");
                if(processingInformation != null) {
                    MetadataElement inputs = processingInformation.getElement("inputs");
                    if(inputs != null) {
                        String[] inputElementNames = inputs.getElementNames();
                        for(String name : inputElementNames) {
                            inputs.removeElement(inputs.getElement(name));
                        }
                    }
                }
            }
        }

        // Add orbit state vectors
        addOrbitStateVectors(absRoot);

    }

    /**
     * Resolve {@code ACQUISITION_MODE} by probing common NISAR metadata locations.
     * Falls back to "Stripmap" — the science-quality baseline mode.
     */
    private static String resolveAcquisitionMode(final MetadataElement identification) {
        if (identification == null) return "Stripmap";
        for (final String elemName : new String[]{"radarMode", "imagingMode", "diagnosticModeFlag"}) {
            final MetadataElement elem = identification.getElement(elemName);
            if (elem == null) continue;
            for (final String attrName : new String[]{elemName, "value"}) {
                final String value = elem.getAttributeString(attrName, "");
                if (value != null && !value.isEmpty()) {
                    // Normalise common spellings.
                    final String upper = value.toUpperCase();
                    if (upper.contains("STRIPMAP")) return "Stripmap";
                    if (upper.contains("SWEEP") || upper.contains("DBF")) return "Sweep SAR";
                    if (upper.contains("QUASI")) return "Quasi Quad-Pol";
                    return value;
                }
            }
        }
        return "Stripmap";
    }

    /**
     * Set {@code mds1_tx_rx_polar} … {@code mds4_tx_rx_polar} on the abstracted-metadata
     * root by scanning the polarisation subgroups present under each frequency. NISAR
     * supports HH / HV / VH / VV in any combination per frequency.
     */
    private void populatePolarisations(final MetadataElement absRoot, final MetadataElement sar) {
        final java.util.LinkedHashSet<String> pols = new java.util.LinkedHashSet<>(readListOfPolarizations());
        try {
            final MetadataElement productTypeElem = sar.getElement(productType);
            if (pols.isEmpty() && productTypeElem != null) {
                // Two layouts: RSLC uses /swaths/frequencyX/<POL>; geocoded products use
                // /grids/frequencyX/<POL>. Look under both, ignoring missing branches.
                for (final String container : new String[]{"swaths", "grids"}) {
                    final MetadataElement containerElem = productTypeElem.getElement(container);
                    if (containerElem == null) continue;
                    for (final String freq : new String[]{"frequencyA", "frequencyB"}) {
                        final MetadataElement freqElem = containerElem.getElement(freq);
                        if (freqElem == null) continue;
                        for (final MetadataElement child : freqElem.getElements()) {
                            final String name = child.getName();
                            if (isPolName(name)) {
                                pols.add(name.toUpperCase());
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            SystemUtils.LOG.fine("NISAR: failed to probe polarisations: " + e.getMessage());
        }

        int idx = 1;
        for (final String pol : pols) {
            switch (idx) {
                case 1: AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, pol); break;
                case 2: AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds2_tx_rx_polar, pol); break;
                case 3: AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds3_tx_rx_polar, pol); break;
                case 4: AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds4_tx_rx_polar, pol); break;
                default: /* no-op: NISAR has at most 4 polarisations */
            }
            idx++;
        }
    }

    /**
     * Polarisations listed in the {@code listOfPolarizations} dataset of each frequency group, in product
     * order. Covers products whose layers are not named after a single polarisation (GCOV terms such as
     * HHHH, compact-pol RH/RV).
     */
    private List<String> readListOfPolarizations() {
        final List<String> pols = new ArrayList<>();
        try {
            final Group sarGroup = getSARGroup();
            if (sarGroup == null) return pols;
            for (Group freqGroup : new Group[]{getFrequencyAGroup(sarGroup), getFrequencyBGroup(sarGroup)}) {
                pols.addAll(readStringList(freqGroup, "listOfPolarizations"));
            }
        } catch (RuntimeException e) {
            // Product types without the usual group layout fall back to probing layer names.
            SystemUtils.LOG.fine("NISAR: no listOfPolarizations: " + e.getMessage());
        }
        return pols;
    }

    /**
     * Reads a 1-D list of fixed-length strings (e.g. {@code listOfCovarianceTerms}) from a group.
     *
     * @return the trimmed, upper-case values, or an empty list if the dataset is missing or unreadable
     */
    protected static List<String> readStringList(final Group group, final String name) {
        final List<String> values = new ArrayList<>();
        final Variable var = group == null ? null : group.findVariable(name);
        if (var == null) return values;
        try {
            final Array array = var.read();
            if (array instanceof ucar.ma2.ArrayChar) {
                final ucar.ma2.ArrayChar.StringIterator it = ((ucar.ma2.ArrayChar) array).getStringIterator();
                while (it.hasNext()) {
                    addTrimmed(values, it.next());
                }
            } else {
                for (int i = 0; i < array.getSize(); i++) {
                    addTrimmed(values, String.valueOf(array.getObject(i)));
                }
            }
        } catch (IOException e) {
            SystemUtils.LOG.warning("NISAR: cannot read " + name + ": " + e.getMessage());
        }
        return values;
    }

    private static void addTrimmed(final List<String> values, final String value) {
        final String v = value.trim().toUpperCase();
        if (!v.isEmpty()) values.add(v);
    }

    private static boolean isPolName(final String name) {
        if (name == null || name.length() != 2) return false;
        final String n = name.toUpperCase();
        return n.equals("HH") || n.equals("HV") || n.equals("VH") || n.equals("VV");
    }

    private void addSARParameters(final MetadataElement absRoot, final MetadataElement sar) {
        try {
            final Group groupSAR = getSARGroup();
            final Group groupProductType = groupSAR.findGroup(productType);
            if(groupProductType == null) return;

            // Find swaths or grids group
            Group swathsOrGrids = groupProductType.findGroup("swaths");
            if(swathsOrGrids == null) {
                swathsOrGrids = groupProductType.findGroup("grids");
            }
            if(swathsOrGrids == null) return;

            // Get frequency group
            Group freqGroup = swathsOrGrids.findGroup("frequencyA");
            if(freqGroup == null) {
                freqGroup = swathsOrGrids.findGroup("frequencyB");
            }
            if(freqGroup == null) return;

            // Radar frequency
            Variable centerFreq = freqGroup.findVariable("acquiredCenterFrequency");
            if(centerFreq == null) {
                centerFreq = freqGroup.findVariable("processedCenterFrequency");
            }
            if(centerFreq == null) {
                centerFreq = freqGroup.findVariable("centerFrequency");
            }
            if(centerFreq == null) {
                // operational L2 products keep it with the source swaths
                final Group sourceFreq = netcdfFile.findGroup(groupProductType.getFullName()
                        + "/metadata/sourceData/swaths/" + freqGroup.getShortName());
                centerFreq = sourceFreq == null ? null : sourceFreq.findVariable("centerFrequency");
            }
            if(centerFreq != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency,
                        centerFreq.readScalarDouble() / 1.0e6); // Hz to MHz
            }

            // PRF - search in frequency group and sub-groups
            Variable prf = findVariableInGroupTree(freqGroup, "nominalAcquisitionPRF");
            if(prf != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.pulse_repetition_frequency,
                        prf.readScalarDouble());
            }

            // Slant range to first pixel - from slantRange array (first element)
            Variable slantRange = findSlantRangeVariable(swathsOrGrids, freqGroup, groupProductType);
            if(slantRange != null) {
                Array slantRangeArray = slantRange.read();
                double slantRangeToFirstPixel = slantRangeArray.getDouble(0);
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.slant_range_to_first_pixel,
                        slantRangeToFirstPixel);
            }

            // Range spacing - search in frequency group tree, then processing parameters
            Variable rangeSpacing = findVariableInGroupTree(freqGroup, "slantRangeSpacing");
            if(rangeSpacing == null) {
                rangeSpacing = findVariableInGroupTree(freqGroup, "sceneCenterGroundRangeSpacing");
            }
            if(rangeSpacing == null) {
                rangeSpacing = findVariableInGroupTree(freqGroup, "xCoordinateSpacing");
            }
            if(rangeSpacing == null) {
                rangeSpacing = findInProcessingParams(groupProductType, "slantRangeSpacing");
            }
            if(rangeSpacing != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing,
                        Math.abs(rangeSpacing.readScalarDouble()));
            }

            // Azimuth spacing - search in frequency group tree, then processing parameters
            Variable azSpacing = findVariableInGroupTree(freqGroup, "sceneCenterAlongTrackSpacing");
            if(azSpacing == null) {
                azSpacing = findVariableInGroupTree(freqGroup, "yCoordinateSpacing");
            }
            if(azSpacing != null) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing,
                        Math.abs(azSpacing.readScalarDouble()));
            }

            // Line time interval (zeroDopplerTimeSpacing) - search multiple locations
            Variable timeSpacing = findZeroDopplerTimeSpacing(swathsOrGrids, freqGroup, groupProductType);
            if(timeSpacing != null) {
                double spacing = timeSpacing.readScalarDouble();
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval, spacing);

                // If PRF not found, compute from zeroDopplerTimeSpacing
                if(prf == null && spacing > 0) {
                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.pulse_repetition_frequency,
                            1.0 / spacing);
                }
            }

            // Log critical SAR parameters for diagnostics
            SystemUtils.LOG.info("NISAR SAR params:" +
                    " slant_range_to_first_pixel=" + absRoot.getAttributeDouble(AbstractMetadata.slant_range_to_first_pixel) +
                    " range_spacing=" + absRoot.getAttributeDouble(AbstractMetadata.range_spacing) +
                    " azimuth_spacing=" + absRoot.getAttributeDouble(AbstractMetadata.azimuth_spacing) +
                    " line_time_interval=" + absRoot.getAttributeDouble(AbstractMetadata.line_time_interval) +
                    " radar_frequency=" + absRoot.getAttributeDouble(AbstractMetadata.radar_frequency) +
                    " prf=" + absRoot.getAttributeDouble(AbstractMetadata.pulse_repetition_frequency));

            // For interferometric products, try to get looks from processing parameters
            Group metadataGroup = groupProductType.findGroup("metadata");
            if(metadataGroup != null) {
                Group procInfo = metadataGroup.findGroup("processingInformation");
                if(procInfo != null) {
                    Group params = procInfo.findGroup("parameters");
                    if(params != null) {
                        // Try interferogram parameters first
                        Group ifgParams = params.findGroup("interferogram");
                        if(ifgParams != null) {
                            Group ifgFreq = ifgParams.findGroup("frequencyA");
                            if(ifgFreq == null) ifgFreq = ifgParams.findGroup("frequencyB");
                            if(ifgFreq != null) {
                                Variable azLooks = ifgFreq.findVariable("numberOfAzimuthLooks");
                                Variable rgLooks = ifgFreq.findVariable("numberOfRangeLooks");
                                if(azLooks != null) {
                                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks,
                                            azLooks.readScalarInt());
                                }
                                if(rgLooks != null) {
                                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks,
                                            rgLooks.readScalarInt());
                                }
                            }
                        }
                    }
                }
            }

            // Default looks for SLC products
            if(productType.equals("RSLC") || productType.equals("GSLC")) {
                if(absRoot.getAttributeDouble(AbstractMetadata.range_looks) == AbstractMetadata.NO_METADATA) {
                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, 1);
                }
                if(absRoot.getAttributeDouble(AbstractMetadata.azimuth_looks) == AbstractMetadata.NO_METADATA) {
                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, 1);
                }
            }

            // For non-SLC, try to get looks from the frequency group or interferogram subgroup
            if(absRoot.getAttributeDouble(AbstractMetadata.range_looks) == AbstractMetadata.NO_METADATA) {
                // For geocoded products, check the interferogram or pixelOffsets subgroups
                for(Group sub : freqGroup.getGroups()) {
                    Variable azLooks = sub.findVariable("numberOfAzimuthLooks");
                    Variable rgLooks = sub.findVariable("numberOfRangeLooks");
                    if(azLooks != null) {
                        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks,
                                azLooks.readScalarInt());
                    }
                    if(rgLooks != null) {
                        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks,
                                rgLooks.readScalarInt());
                    }
                    if(azLooks != null || rgLooks != null) break;
                }
            }

            // Final fallback for looks
            if(absRoot.getAttributeDouble(AbstractMetadata.range_looks) == AbstractMetadata.NO_METADATA) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks, 1);
            }
            if(absRoot.getAttributeDouble(AbstractMetadata.azimuth_looks) == AbstractMetadata.NO_METADATA) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks, 1);
            }

        } catch (Exception e) {
            SystemUtils.LOG.warning("Error reading SAR parameters: " + e.getMessage());
        }
    }

    private static Variable findInProcessingParams(Group groupProductType, String varName) {
        Group metadata = groupProductType.findGroup("metadata");
        if(metadata == null) return null;
        Group procInfo = metadata.findGroup("processingInformation");
        if(procInfo == null) return null;
        Group params = procInfo.findGroup("parameters");
        if(params == null) return null;
        Group refGroup = params.findGroup("reference");
        if(refGroup == null) return null;
        Group refFreq = refGroup.findGroup("frequencyA");
        if(refFreq == null) refFreq = refGroup.findGroup("frequencyB");
        if(refFreq == null) return null;
        return refFreq.findVariable(varName);
    }

    private static Variable findVariableInGroupTree(Group group, String varName) {
        return findVariableInGroupTree(group, varName, 4);
    }

    private static Variable findVariableInGroupTree(Group group, String varName, int maxDepth) {
        Variable v = group.findVariable(varName);
        if(v != null) return v;
        if(maxDepth <= 0) return null;
        for(Group sub : group.getGroups()) {
            v = findVariableInGroupTree(sub, varName, maxDepth - 1);
            if(v != null) return v;
        }
        return null;
    }

    private Variable findZeroDopplerTimeSpacing(Group swathsOrGrids, Group freqGroup, Group groupProductType) {
        // 1. Direct child of swaths/grids (RSLC)
        Variable v = swathsOrGrids.findVariable("zeroDopplerTimeSpacing");
        if(v != null) return v;

        // 2. In frequency group (GSLC)
        v = freqGroup.findVariable("zeroDopplerTimeSpacing");
        if(v != null) return v;

        // 3. In sub-groups of frequency group (interferogram, pixelOffsets, etc.)
        for(Group sub : freqGroup.getGroups()) {
            v = sub.findVariable("zeroDopplerTimeSpacing");
            if(v != null) return v;
        }

        // 4. In metadata/processingInformation/parameters/reference/frequencyA (GOFF, GUNW)
        Group metadataGroup = groupProductType.findGroup("metadata");
        if(metadataGroup != null) {
            Group procInfo = metadataGroup.findGroup("processingInformation");
            if(procInfo != null) {
                Group params = procInfo.findGroup("parameters");
                if(params != null) {
                    // Try reference/frequencyA
                    Group refGroup = params.findGroup("reference");
                    if(refGroup != null) {
                        Group refFreq = refGroup.findGroup("frequencyA");
                        if(refFreq == null) refFreq = refGroup.findGroup("frequencyB");
                        if(refFreq != null) {
                            v = refFreq.findVariable("zeroDopplerTimeSpacing");
                            if(v != null) return v;
                        }
                    }
                }
            }
            // 5. In metadata/sourceData/swaths (GCOV)
            Group sourceData = metadataGroup.findGroup("sourceData");
            if(sourceData != null) {
                Group srcSwaths = sourceData.findGroup("swaths");
                if(srcSwaths != null) {
                    v = srcSwaths.findVariable("zeroDopplerTimeSpacing");
                    if(v != null) return v;
                }
            }
        }

        return null;
    }

    private Variable findSlantRangeVariable(Group swathsOrGrids, Group freqGroup, Group groupProductType) {
        // 1. Direct child of swaths/grids (RSLC, RIFG, ROFF, RUNW)
        Variable v = swathsOrGrids.findVariable("slantRange");
        if(v != null) return v;

        // 2. In frequency group
        v = freqGroup.findVariable("slantRange");
        if(v != null) return v;

        // 3. In sub-groups of frequency group (interferogram, pixelOffsets, etc.)
        for(Group sub : freqGroup.getGroups()) {
            v = sub.findVariable("slantRange");
            if(v != null) return v;
        }

        // 4. In metadata/sourceData/swaths (GCOV and other geocoded products)
        Group metadataGroup = groupProductType.findGroup("metadata");
        if(metadataGroup != null) {
            Group sourceData = metadataGroup.findGroup("sourceData");
            if(sourceData != null) {
                Group srcSwaths = sourceData.findGroup("swaths");
                if(srcSwaths != null) {
                    v = srcSwaths.findVariable("slantRange");
                    if(v != null) return v;
                }
            }
            // 5. In metadata/processingInformation/parameters/reference/frequencyA
            Group procInfo = metadataGroup.findGroup("processingInformation");
            if(procInfo != null) {
                Group params = procInfo.findGroup("parameters");
                if(params != null) {
                    Group refGroup = params.findGroup("reference");
                    if(refGroup != null) {
                        Group refFreq = refGroup.findGroup("frequencyA");
                        if(refFreq == null) refFreq = refGroup.findGroup("frequencyB");
                        if(refFreq != null) {
                            v = refFreq.findVariable("slantRange");
                            if(v != null) return v;
                        }
                    }
                }
            }
        }

        return null;
    }

    private TiePointGrid createTiePointGrid(final Variable var) throws IOException {
        final int rank = var.getRank();
        final int gridWidth = var.getDimension(rank - 1).getLength();
        int gridHeight = var.getDimension(rank - 2).getLength();
        if (rank >= 3 && gridHeight <= 1)
            gridHeight = var.getDimension(rank - 3).getLength();
        final TiePointGrid grid = NetCDFUtils.createTiePointGrid(var, gridWidth, gridHeight,
                product.getSceneRasterWidth(), product.getSceneRasterHeight());
        if (rank != 3 || gridLayer == 0) {
            return grid;
        }
        final TiePointGrid layer = new TiePointGrid(grid.getName(), gridWidth, gridHeight, grid.getOffsetX(),
                grid.getOffsetY(), grid.getSubSamplingX(), grid.getSubSamplingY(), readGridLayer(var));
        layer.setUnit(grid.getUnit());
        layer.setDescription(grid.getDescription());
        return layer;
    }

    /** Layer {@link #gridLayer} of a (height, azimuth, range) metadata grid; a 2-D grid whole. */
    private float[] readGridLayer(final Variable var) throws IOException {
        try {
            final Array data = var.getRank() == 3
                    ? var.read(new int[]{gridLayer, 0, 0},
                            new int[]{1, var.getDimension(1).getLength(), var.getDimension(2).getLength()})
                    : var.read();
            return (float[]) data.get1DJavaArray(DataType.FLOAT);
        } catch (ucar.ma2.InvalidRangeException e) {
            throw new IOException(e);
        }
    }

    /**
     * The layer of the metadata grid at the ellipsoid (height 0 m), or the first layer if the grid has no
     * heights. The grids list positions for a set of heights from below the ellipsoid (-500 m) upwards;
     * the first layer is up to hundreds of metres from the ellipsoid position.
     */
    private static int ellipsoidLayer(final Group grid) throws IOException {
        try {
            final Variable heights = grid.findVariable("heightAboveEllipsoid");
            if (heights == null || heights.getRank() != 1) {
                return 0;
            }
            final double[] h = (double[]) heights.read().get1DJavaArray(DataType.DOUBLE);
            int best = 0;
            for (int i = 1; i < h.length; i++) {
                if (Math.abs(h[i]) < Math.abs(h[best])) {
                    best = i;
                }
            }
            return best;
        } catch (IOException e) {
            // raise: the first layer can be hundreds of metres off the ellipsoid (review 3b)
            throw new IOException("NISAR: cannot read the geolocation grid heights: " + e.getMessage(), e);
        }
    }

    private static class Grids {
        TiePointGrid latGrid;
        TiePointGrid lonGrid;
    }

    /** Projected (x, y) pairs in EPSG {@code epsg} to WGS84 latitude / longitude. */
    static void projectedToLatLon(final int epsg, final double[] xy, final float[] lat, final float[] lon)
            throws IOException {
        try {
            final org.opengis.referencing.crs.CoordinateReferenceSystem crs =
                    org.geotools.referencing.CRS.decode("EPSG:" + epsg, true); // longitude/easting first
            final org.opengis.referencing.operation.MathTransform toWgs84 = org.geotools.referencing.CRS.findMathTransform(
                    crs, org.geotools.referencing.crs.DefaultGeographicCRS.WGS84, true);
            final double[] lonLat = new double[xy.length];
            toWgs84.transform(xy, 0, lonLat, 0, xy.length / 2);
            for (int i = 0; i < lat.length; i++) {
                lon[i] = (float) lonLat[2 * i];
                lat[i] = (float) lonLat[2 * i + 1];
            }
        } catch (Exception e) {
            throw new IOException("NISAR: cannot transform EPSG:" + epsg + " coordinates to latitude/longitude: "
                    + e.getMessage(), e);
        }
    }

    private static Grids toGrids(final int gridWidth, final int gridHeight, final double subSamplingX,
                                 final double subSamplingY, final float[] lat, final float[] lon) {
        final Grids grids = new Grids();
        grids.latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lat);
        grids.latGrid.setUnit(Unit.DEGREES);
        grids.lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lon, TiePointGrid.DISCONT_AT_180);
        grids.lonGrid.setUnit(Unit.DEGREES);
        return grids;
    }

    private Grids createTiePointGridFromUTM(final int epsg, final Variable varX, final Variable varY) throws IOException {
        final int rank = varX.getRank();
        final int gridWidth = varX.getDimension(rank - 1).getLength();
        int gridHeight = varX.getDimension(rank - 2).getLength();
        if (rank >= 3 && gridHeight <= 1)
            gridHeight = varX.getDimension(rank - 3).getLength();
        final int sceneWidth = product.getSceneRasterWidth();
        final int sceneHeight = product.getSceneRasterHeight();
        final double subSamplingX = (double) sceneWidth / (double) (gridWidth - 1);
        final double subSamplingY = (double) sceneHeight / (double) (gridHeight - 1);

        TiePointGrid eastingTPG = NetCDFUtils.createTiePointGrid(varX, gridWidth, gridHeight, sceneWidth, sceneHeight);
        TiePointGrid northingTPG = NetCDFUtils.createTiePointGrid(varY, gridWidth, gridHeight, sceneWidth, sceneHeight);

        final int length = gridWidth * gridHeight;
        float[] easting = rank == 3 ? readGridLayer(varX) : eastingTPG.getTiePoints();
        float[] northing = rank == 3 ? readGridLayer(varY) : northingTPG.getTiePoints();
        final float[] latTiePoints = new float[length];
        final float[] lonTiePoints = new float[length];

        String epsgName = EPSGCodes.getInstance().getName(epsg);
        if(epsgName == null || !epsgName.contains("UTM")) {
            // not UTM (polar stereographic L1 products): transform with GeoTools (was: no geocoding, review 3b)
            final double[] xy = new double[2 * length];
            for (int i = 0; i < length; ++i) {
                xy[2 * i] = easting[i];
                xy[2 * i + 1] = northing[i];
            }
            projectedToLatLon(epsg, xy, latTiePoints, lonTiePoints);
            return toGrids(gridWidth, gridHeight, subSamplingX, subSamplingY, latTiePoints, lonTiePoints);
        }
        String zone = epsgName.substring(epsgName.lastIndexOf("_") + 1);
        String row = "N";
        if (zone.endsWith("S")) {
            row = "A";  // southern rows
        }
        zone = zone.substring(0, zone.length() - 1);

        UTM2LatLon conv = new UTM2LatLon();
        for (int i = 0; i < length; ++i) {
            final String utmStr = zone + " " + row + " " + easting[i] + " " + northing[i];
            final double latlon[] = conv.convertUTMToLatLong(utmStr);
            latTiePoints[i] = (float) latlon[0];
            lonTiePoints[i] = (float) latlon[1];
        }

        Grids grids = new Grids();
        grids.latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, latTiePoints);
        grids.latGrid.setUnit(Unit.DEGREES);

        grids.lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lonTiePoints, TiePointGrid.DISCONT_AT_180);
        grids.lonGrid.setUnit(Unit.DEGREES);

        return grids;
    }

    /**
     * The 1-D projected coordinates (pixel-centre eastings, northings) of the image grid itself: the
     * xCoordinates / yCoordinates in the frequency group (or below it) whose lengths match the raster.
     * Null for products that have none, such as the radar-geometry L1 products.
     */
    private Variable[] findImageCoordinates() {
        try {
            final Group groupSAR = getSARGroup();
            Group freq = getFrequencyAGroup(groupSAR);
            if (freq == null) {
                freq = getFrequencyBGroup(groupSAR);
            }
            if (freq == null) {
                return null;
            }
            // the axes beside the scene's own raster variable; any of the scene's size in the frequency otherwise
            final Variable[] rasters = getRasterVariables(freq);
            Variable x = rasters.length > 0 ? findAxis(rasters[0], "xCoordinates", product.getSceneRasterWidth()) : null;
            Variable y = rasters.length > 0 ? findAxis(rasters[0], "yCoordinates", product.getSceneRasterHeight()) : null;
            if (x == null || y == null) {
                x = findVectorOfLength(freq, "xCoordinates", product.getSceneRasterWidth());
                y = findVectorOfLength(freq, "yCoordinates", product.getSceneRasterHeight());
            }
            return x != null && y != null ? new Variable[]{x, y} : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Variable findVectorOfLength(final Group group, final String name, final int length) {
        final Variable v = group.findVariable(name);
        if (v != null && v.getRank() == 1 && v.getDimension(0).getLength() == length) {
            return v;
        }
        for (Group sub : group.getGroups()) {
            final Variable found = findVectorOfLength(sub, name, length);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    /**
     * Where the metadata cube's 1-D lattice lies on the image grid, as TiePointGrid offsets and
     * sub-sampling {offsetX, offsetY, subSamplingX, subSamplingY} in image pixels (pixel i is centred on i + 0.5).
     * Null if the cube has no 1-D projected coordinates.
     */
    private double[] cubePlacement(final Group cube, final Variable[] image) throws IOException {
        final Variable cubeX = findVariable(cube, "coordinateX", "xCoordinates");
        final Variable cubeY = findVariable(cube, "coordinateY", "yCoordinates");
        if (cubeX == null || cubeY == null || cubeX.getRank() != 1 || cubeY.getRank() != 1) {
            return null;
        }
        return placement(cubeX, cubeY, image[0], image[1]);
    }

    /**
     * Where the L1 metadata grid's (zeroDopplerTime, slantRange) lattice lies on the radar image of the
     * given frequency, from the image's own time and range axes; see {@link #cubePlacement}. Null if the
     * axes are not found with the image's dimensions.
     */
    private double[] radarGridPlacement(final Group grid, final Group freq, final int width, final int height)
            throws IOException {
        if (freq == null) {
            return null;
        }
        final Variable gridTime = grid.findVariable("zeroDopplerTime");
        final Variable gridRange = grid.findVariable("slantRange");
        final Variable range = findVectorOfLength(freq, "slantRange", width);
        final Variable time = freq.getParentGroup() == null ? null
                : findVectorOfLength(freq.getParentGroup(), "zeroDopplerTime", height);
        if (gridTime == null || gridRange == null || range == null || time == null
                || gridTime.getRank() != 1 || gridRange.getRank() != 1
                || !sameUnits(gridTime, time) || !sameUnits(gridRange, range)) {
            return null;
        }
        return placement(gridRange, gridTime, range, time);
    }

    /**
     * Same units, or either unknown. "seconds since 2008-10-12 00:00:00.000000000" is the same as
     * "seconds since 2008-10-12T00:00:00".
     */
    private static boolean sameUnits(final Variable a, final Variable b) {
        final Attribute ua = a.findAttribute(UNITS), ub = b.findAttribute(UNITS);
        return ua == null || ub == null
                || normalisedUnits(ua.getStringValue()).equals(normalisedUnits(ub.getStringValue()));
    }

    static String normalisedUnits(final String units) {
        return String.valueOf(units).trim()
                .replaceAll("(\\d{4}-\\d{2}-\\d{2})[T ]+(\\d{2}:)", "$1 $2")
                .replaceAll("(\\d{2}:\\d{2}:\\d{2})\\.0+\\b", "$1")
                .replaceAll("\\s+", " ");
    }

    /**
     * TiePointGrid {offsetX, offsetY, subSamplingX, subSamplingY} for a grid lattice on (gridX, gridY)
     * over an image whose pixel centres are (imageX, imageY); pixel i is centred on i + 0.5.
     */
    private static double[] placement(final Variable gridX, final Variable gridY,
                                      final Variable imageX, final Variable imageY) throws IOException {
        final double[] cx = (double[]) gridX.read().get1DJavaArray(DataType.DOUBLE);
        final double[] cy = (double[]) gridY.read().get1DJavaArray(DataType.DOUBLE);
        final double[] ix = (double[]) imageX.read().get1DJavaArray(DataType.DOUBLE);
        final double[] iy = (double[]) imageY.read().get1DJavaArray(DataType.DOUBLE);
        if (cx.length < 2 || cy.length < 2 || ix.length < 2 || iy.length < 2) {
            return null;
        }
        final double stepX = ix[1] - ix[0], stepY = iy[1] - iy[0];
        if (stepX == 0 || stepY == 0) {
            return null;
        }
        return new double[]{
                (cx[0] - ix[0]) / stepX + 0.5, (cy[0] - iy[0]) / stepY + 0.5,
                (cx[1] - cx[0]) / stepX, (cy[1] - cy[0]) / stepY};
    }

    /** The tie-point grid with its tie points placed per {@link #cubePlacement}, or unchanged if that is null. */
    private static TiePointGrid placeOnImage(final TiePointGrid grid, final double[] placement) {
        if (grid == null || placement == null) {
            return grid;
        }
        final TiePointGrid placed = new TiePointGrid(grid.getName(), grid.getGridWidth(), grid.getGridHeight(),
                placement[0], placement[1], placement[2], placement[3], grid.getTiePoints(), grid.getDiscontinuity());
        placed.setUnit(grid.getUnit());
        placed.setDescription(grid.getDescription());
        return placed;
    }

    protected void addTiePointGridsToProduct() throws IOException {

        try {
            Group metadataGroup = netcdfFile.findGroup("/science/LSAR/" + productType + "/metadata");
            if (metadataGroup == null) {
                metadataGroup = netcdfFile.findGroup("/science/SSAR/" + productType + "/metadata");
            }
            if(metadataGroup == null) return;

            Group gridGroup = findGridGroup(metadataGroup);
            if(gridGroup == null) return;

            gridLayer = ellipsoidLayer(gridGroup);

            // The metadata grid is a coarse lattice over a larger area than the image: place it on the
            // image from the image grid's coordinates (L2) or its time and range axes (L1).
            final Variable[] imageCoordinates = findImageCoordinates();
            final double[] cubePlacement = imageCoordinates != null
                    ? cubePlacement(gridGroup, imageCoordinates)
                    : radarGridPlacement(gridGroup, sceneFrequencyGroup(),
                            product.getSceneRasterWidth(), product.getSceneRasterHeight());

            if (cubePlacement == null) {
                SystemUtils.LOG.warning("NISAR: cannot place the metadata grid " + gridGroup.getShortName()
                        + " on the image from its axes; it is stretched over the image instead, and positions"
                        + " can be kilometres off");
            }

            Variable incidenceAngleVar = gridGroup.findVariable("incidenceAngle");
            if (incidenceAngleVar != null) {
                unplacedIncidenceAngle = createTiePointGrid(incidenceAngleVar);
                TiePointGrid incidenceAngleGrid = placeOnImage(unplacedIncidenceAngle, cubePlacement);
                incidenceAngleGrid.setName(OperatorUtils.TPG_INCIDENT_ANGLE);
                product.addTiePointGrid(incidenceAngleGrid);
            }

            Variable coordYVar = findVariable(gridGroup, "coordinateY", "yCoordinates");
            Variable coordXVar = findVariable(gridGroup, "coordinateX", "xCoordinates");
            if (coordYVar != null && coordXVar != null) {
                Attribute unitsAttr = coordYVar.findAttribute(UNITS);
                String unit = unitsAttr != null ? unitsAttr.getStringValue() : "";

                TiePointGrid latGrid, lonGrid;
                boolean exactCrsSet = false;
                if (unit.contains("meter") || unit.equals("m")) {
                    // Projected coordinates - find EPSG code
                    int epsg = 0;
                    Variable epsgVar = gridGroup.findVariable("epsg");
                    if (epsgVar != null) {
                        epsg = epsgVar.readScalarInt();
                    } else {
                        Variable projection = gridGroup.findVariable("projection");
                        if(projection != null) {
                            // projection may be a scalar integer (EPSG code) or have an epsg_code attribute
                            try {
                                epsg = projection.readScalarInt();
                            } catch (Exception e) {
                                Attribute epsgAttr = projection.findAttribute("epsg_code");
                                if(epsgAttr != null) {
                                    epsg = epsgAttr.getNumericValue().intValue();
                                }
                            }
                        }
                    }

                    if(epsg == 0) {
                        // was a warning and a product without geocoding (review 3b)
                        throw new IOException("NISAR: projected grid coordinates in " + gridGroup.getFullName()
                                + " but no EPSG code");
                    }

                    Grids grids;
                    if(coordXVar.getRank() == 1 && coordYVar.getRank() == 1) {
                        // A 1-D projected grid is a regular lattice, so an affine CrsGeoCoding
                        // describes it exactly. Prefer it over interpolated tie-points.
                        // The image grid's own coordinates give it; the cube's only if they are the image grid.
                        if (imageCoordinates != null) {
                            exactCrsSet = setProjectedCrsGeoCoding(epsg, imageCoordinates[0], imageCoordinates[1]);
                            setBandCrsGeoCodings(epsg, imageCoordinates, gridGroup);
                        } else if (coordXVar.getDimension(0).getLength() == product.getSceneRasterWidth()
                                && coordYVar.getDimension(0).getLength() == product.getSceneRasterHeight()) {
                            exactCrsSet = setProjectedCrsGeoCoding(epsg, coordXVar, coordYVar);
                        }
                        grids = createTiePointGridFrom1DProjected(epsg, coordXVar, coordYVar);
                    } else {
                        grids = createTiePointGridFromUTM(epsg, coordXVar, coordYVar);
                    }
                    latGrid = grids.latGrid;
                    lonGrid = grids.lonGrid;
                } else {
                    if(coordXVar.getRank() == 1 && coordYVar.getRank() == 1) {
                        // 1D lat/lon arrays - create 2D mesh
                        Grids grids = createTiePointGridFrom1DGeographic(coordXVar, coordYVar);
                        latGrid = grids.latGrid;
                        lonGrid = grids.lonGrid;
                    } else {
                        latGrid = createTiePointGrid(coordYVar);
                        latGrid.setName(OperatorUtils.TPG_LATITUDE);

                        lonGrid = createTiePointGrid(coordXVar);
                        lonGrid.setName(OperatorUtils.TPG_LONGITUDE);
                    }
                }

                latGrid = placeOnImage(latGrid, cubePlacement);
                lonGrid = placeOnImage(lonGrid, cubePlacement);
                product.addTiePointGrid(latGrid);
                product.addTiePointGrid(lonGrid);

                // The lat/lon tie-point grids stay for operators that look them up by name, but an
                // exact CrsGeoCoding must not be replaced by an interpolated approximation of itself.
                if (!exactCrsSet) {
                    final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);
                    product.setSceneGeoCoding(tpGeoCoding);
                    if (imageCoordinates == null) {
                        setBandRadarGeoCodings(gridGroup, latGrid, lonGrid);
                    }
                }
            }
        } catch (Exception e) {
            // raise: the product opened without geocoding and only a log line said why (review 3b)
            throw new IOException("NISAR: error creating the geocoding: " + e.getMessage(), e);
        }
    }

    /**
     * Build an exact {@link CrsGeoCoding} for a 1-D projected coordinate grid.
     * <p>
     * NISAR L2 products (GSLC, GCOV, GUNW) sample a regular lattice in a projected CRS, listing
     * pixel-centre eastings in {@code xCoordinates} and northings in {@code yCoordinates}. That is
     * an affine image-to-map transform, which a {@code CrsGeoCoding} represents exactly while
     * interpolated tie-points only approximate.
     * <p>
     * It also matters functionally, not just for accuracy: the InSAR chain detects geocoded
     * products by testing for a {@code CrsGeoCoding}, and reference-grid locking in
     * {@code CreateStackOp} reads {@code getMapCRS()} / {@code getImageToMapTransform()}. With a
     * {@code TiePointGeoCoding} those checks fail, and a NISAR GSLC is routed through the
     * slant-range coregistration path instead of the geocoded one — silently.
     *
     * @return true if the geocoding was set; false to fall back to tie-points.
     */
    private boolean setProjectedCrsGeoCoding(final int epsg, final Variable varX, final Variable varY) {
        final CrsGeoCoding geoCoding = createProjectedCrsGeoCoding(epsg, varX, varY);
        if (geoCoding == null) {
            return false;
        }
        product.setSceneGeoCoding(geoCoding);
        return true;
    }

    /**
     * Bands on a grid other than the scene's get the geocoding of their own grid: frequency B of an L2
     * product (for example 80 m under a 20 m GCOV) and the 20 m wrapped interferogram under an 80 m GUNW.
     * A band's grid is the {@code xCoordinates}/{@code yCoordinates} pair of its size nearest its variable.
     */
    private void setBandCrsGeoCodings(final int epsg, final Variable[] sceneAxes, final Group grid) {
        setBandGeoCodings("xCoordinates", "yCoordinates", sceneAxes[0], sceneAxes[1], (x, y) -> {
            final CrsGeoCoding geoCoding = createProjectedCrsGeoCoding(epsg, x, y);
            if (geoCoding != null) {
                addIncidenceAngle(gridTag(x), cubePlacement(grid, new Variable[]{x, y}), geoCoding, x);
            }
            return geoCoding;
        });
    }

    /** Builds the geocoding of a grid from its x (column) and y (row) axes; null if it cannot. */
    private interface GridGeoCoder {
        GeoCoding create(Variable x, Variable y) throws IOException;
    }

    /**
     * Gives each band whose own axes (the vectors named xName and yName of its width and height nearest
     * its variable) differ from the scene's the geocoding of its own grid, one per distinct grid, then
     * passes it on to the virtual bands and masks built from it. A band that cannot get one is reported.
     */
    private void setBandGeoCodings(final String xName, final String yName, final Variable sceneX,
                                   final Variable sceneY, final GridGeoCoder coder) {
        if (sceneX == null || sceneY == null) {
            SystemUtils.LOG.warning("NISAR: the scene's " + xName + "/" + yName + " are not found; bands on"
                    + " other grids are geolocated as the scene");
            return;
        }
        final Map<String, GeoCoding> byGrid = new HashMap<>();
        for (Band band : product.getBands()) {
            final Variable var = bandMap.get(band);
            if (var == null) {
                continue;
            }
            try {
                final Variable x = findAxis(var, xName, band.getRasterWidth());
                final Variable y = findAxis(var, yName, band.getRasterHeight());
                if (x == null || y == null) {
                    if (!isSceneSize(band)) {
                        warnNotGeocoded(band, "no " + xName + "/" + yName + " of its size");
                    }
                    continue;
                }
                if (sameAxis(x, sceneX) && sameAxis(y, sceneY)) {
                    continue;
                }
                final String key = axisKey(x) + '|' + axisKey(y);
                if (!byGrid.containsKey(key)) {
                    byGrid.put(key, coder.create(x, y));
                }
                final GeoCoding geoCoding = byGrid.get(key);
                if (geoCoding != null) {
                    band.setGeoCoding(geoCoding);
                } else {
                    warnNotGeocoded(band, "its grid cannot be geocoded");
                }
            } catch (IOException e) {
                warnNotGeocoded(band, e.toString());
            }
        }
        shareGeoCodingWithDerivedNodes();
    }

    /** The frequency group the scene raster comes from: A, or B in a product without A. */
    private Group sceneFrequencyGroup() {
        final Group groupSAR = getSARGroup();
        final Group freqA = getFrequencyAGroup(groupSAR);
        return freqA != null ? freqA : getFrequencyBGroup(groupSAR);
    }

    /**
     * Bands of an L1 product sampled other than the scene (frequency B's coarser range, the pixel offsets
     * of RIFG and RUNW) get a tie-point geocoding from the same lat/lon lattice placed on their own
     * zero-Doppler time and slant range axes.
     * <p>
     * SNAP binds a TiePointGeoCoding to its grids by name when it copies, subsets or saves a product, so
     * each such grid has its own name and is in the product. Its own geocoding is the band's, so a
     * multi-size subset cuts it with the band's region.
     */
    private void setBandRadarGeoCodings(final Group grid, final TiePointGrid lat, final TiePointGrid lon) {
        final Group sceneFreq = sceneFrequencyGroup();
        final Variable sceneRange = sceneFreq == null ? null
                : findVectorOfLength(sceneFreq, "slantRange", product.getSceneRasterWidth());
        final Variable sceneTime = sceneFreq == null || sceneFreq.getParentGroup() == null ? null
                : findVectorOfLength(sceneFreq.getParentGroup(), "zeroDopplerTime", product.getSceneRasterHeight());
        setBandGeoCodings("slantRange", "zeroDopplerTime", sceneRange, sceneTime,
                (range, time) -> createRadarGeoCoding(grid, lat, lon, range, time));
    }

    private TiePointGeoCoding createRadarGeoCoding(final Group grid, final TiePointGrid lat, final TiePointGrid lon,
                                                   final Variable range, final Variable time) throws IOException {
        final Variable gridTime = grid.findVariable("zeroDopplerTime");
        final Variable gridRange = grid.findVariable("slantRange");
        if (gridTime == null || gridRange == null || gridTime.getRank() != 1 || gridRange.getRank() != 1
                || !sameUnits(gridTime, time) || !sameUnits(gridRange, range)) {
            return null;
        }
        final double[] placement = placement(gridRange, gridTime, range, time);
        if (placement == null) {
            return null;
        }
        final String tag = gridTag(range);
        final TiePointGrid latBand = placeOnImage(lat, placement);
        final TiePointGrid lonBand = placeOnImage(lon, placement);
        latBand.setName(uniqueTiePointGridName(lat.getName() + tag));
        lonBand.setName(uniqueTiePointGridName(lon.getName() + tag));
        latBand.setDescription("Latitude on the " + range.getParentGroup().getShortName() + " pixel grid");
        lonBand.setDescription("Longitude on the " + range.getParentGroup().getShortName() + " pixel grid");
        product.addTiePointGrid(latBand);
        product.addTiePointGrid(lonBand);
        final TiePointGeoCoding geoCoding = new TiePointGeoCoding(latBand, lonBand);
        latBand.setGeoCoding(geoCoding);
        lonBand.setGeoCoding(geoCoding);
        addIncidenceAngle(tag, placement, geoCoding, range);
        return geoCoding;
    }

    /**
     * Calibration and other operators read the incidence angle at a band's own pixel: a grid other than the
     * scene's gets its own, "incident_angle" with the grid's tag (incident_angle_S for frequency B).
     */
    private void addIncidenceAngle(final String tag, final double[] placement, final GeoCoding geoCoding,
                                   final Variable axis) {
        if (unplacedIncidenceAngle == null || placement == null || tag.isEmpty()) {
            return;
        }
        final TiePointGrid incidence = placeOnImage(unplacedIncidenceAngle, placement);
        incidence.setName(uniqueTiePointGridName(OperatorUtils.TPG_INCIDENT_ANGLE + tag));
        incidence.setDescription("Incidence angle on the " + axis.getParentGroup().getShortName() + " pixel grid");
        product.addTiePointGrid(incidence);
        incidence.setGeoCoding(geoCoding);
    }

    /** "_S" for frequency B's own grid, "_pixelOffsets" or "_pixelOffsets_S" for a grid inside a frequency. */
    private static String gridTag(final Variable axis) {
        final StringBuilder tag = new StringBuilder();
        boolean frequencyB = false;
        for (Group g = axis.getParentGroup(); g != null; g = g.getParentGroup()) {
            final String name = g.getShortName();
            if (name.startsWith("frequency")) {
                frequencyB = name.equals("frequencyB");
                break;
            }
            tag.insert(0, "_" + name);
        }
        return frequencyB ? tag + FREQUENCY_B_SUFFIX : tag.toString();
    }

    private String uniqueTiePointGridName(final String name) {
        String unique = name;
        for (int i = 2; product.containsTiePointGrid(unique); i++) {
            unique = name + "_" + i;
        }
        return unique;
    }

    /**
     * The 1-D axis of the given length nearest a variable: in its own group, else in the closest group
     * above it (RSLC bands find slantRange in their frequency group and zeroDopplerTime in swaths).
     */
    private static Variable findAxis(final Variable var, final String name, final int length) {
        for (Group g = var.getParentGroup(); g != null; g = g.getParentGroup()) {
            final Variable axis = g.findVariable(name);
            if (axis != null && axis.getRank() == 1 && axis.getDimension(0).getLength() == length) {
                return axis;
            }
        }
        return null;
    }

    /** Same length, first and last value, to a millionth of a sample. */
    private static boolean sameAxis(final Variable a, final Variable b) throws IOException {
        if (a == b) {
            return true;
        }
        final double[] va = (double[]) a.read().get1DJavaArray(DataType.DOUBLE);
        final double[] vb = (double[]) b.read().get1DJavaArray(DataType.DOUBLE);
        if (va.length != vb.length || va.length < 2) {
            return false;
        }
        final double tolerance = Math.abs(va[1] - va[0]) * 1e-6;
        return Math.abs(va[0] - vb[0]) <= tolerance && Math.abs(va[va.length - 1] - vb[vb.length - 1]) <= tolerance;
    }

    private static String axisKey(final Variable axis) throws IOException {
        final double[] v = (double[]) axis.read().get1DJavaArray(DataType.DOUBLE);
        return v.length + ":" + v[0] + ":" + v[v.length - 1];
    }

    private boolean isSceneSize(final Band band) {
        return band.getRasterWidth() == product.getSceneRasterWidth()
                && band.getRasterHeight() == product.getSceneRasterHeight();
    }

    private static void warnNotGeocoded(final Band band, final String reason) {
        SystemUtils.LOG.warning("NISAR: no geocoding of its own for " + band.getName() + " ("
                + band.getRasterWidth() + " x " + band.getRasterHeight() + "): " + reason
                + "; it is not on the scene grid, so it is geolocated wrongly");
    }

    /** Virtual bands and masks take the geocoding of the first same-size raster their expression uses. */
    private void shareGeoCodingWithDerivedNodes() {
        final List<RasterDataNode> nodes = new ArrayList<>();
        for (Band band : product.getBands()) {
            if (!bandMap.containsKey(band)) {
                nodes.add(band);
            }
        }
        nodes.addAll(Arrays.asList(product.getMaskGroup().toArray(new Mask[0])));
        for (RasterDataNode node : nodes) {
            final String expression = node instanceof VirtualBand ? ((VirtualBand) node).getExpression()
                    : node instanceof Mask && ((Mask) node).getImageType() == Mask.BandMathsType.INSTANCE
                    ? Mask.BandMathsType.getExpression((Mask) node) : null;
            if (expression == null) {
                continue;
            }
            try {
                for (RasterDataNode ref : BandArithmetic.getRefRasters(expression, product)) {
                    if (ref != node && ref.getRasterWidth() == node.getRasterWidth()
                            && ref.getRasterHeight() == node.getRasterHeight()) {
                        if (ref.getGeoCoding() != product.getSceneGeoCoding()) {
                            node.setGeoCoding(ref.getGeoCoding());
                        }
                        break;
                    }
                }
            } catch (ParseException e) {
                SystemUtils.LOG.warning("NISAR: cannot parse the expression of " + node.getName() + ": " + e.getMessage());
            }
        }
    }

    /** An exact CrsGeoCoding for the 1-D projected pixel-centre coordinates, or null if they are not a uniform lattice. */
    private CrsGeoCoding createProjectedCrsGeoCoding(final int epsg, final Variable varX, final Variable varY) {
        try {
            final double[] x = (double[]) varX.read().get1DJavaArray(double.class);
            final double[] y = (double[]) varY.read().get1DJavaArray(double.class);
            if (x.length < 2 || y.length < 2) {
                return null;
            }
            final double stepX = x[1] - x[0];
            final double stepY = y[1] - y[0];
            if (stepX == 0 || stepY == 0) {
                return null;
            }
            // Reject a non-uniform lattice rather than misrepresenting it as affine.
            if (!isUniformLattice(x, stepX) || !isUniformLattice(y, stepY)) {
                SystemUtils.LOG.warning("NISAR: projected coordinates are not a uniform lattice — " +
                        "using tie-point geocoding instead of an affine CrsGeoCoding");
                return null;
            }
            // CrsGeoCoding assumes northings DESCEND with image row. Ascending northings would mean
            // row 0 is the southernmost line, which cannot be expressed by the northing/step pair
            // alone — fall back rather than emit a vertically flipped geocoding.
            if (stepY > 0) {
                SystemUtils.LOG.warning("NISAR: yCoordinates ascend (row 0 is the southernmost line) — " +
                        "using tie-point geocoding to avoid a flipped CrsGeoCoding");
                return null;
            }

            final org.opengis.referencing.crs.CoordinateReferenceSystem crs =
                    org.geotools.referencing.CRS.decode("EPSG:" + epsg, true);

            // x[0]/y[0] are pixel CENTRES, which is exactly what referencePixel (0.5, 0.5) denotes.
            // The step magnitudes are passed positive; CrsGeoCoding applies the northing sign itself.
            final CrsGeoCoding geoCoding = new CrsGeoCoding(crs, x.length, y.length,
                    x[0], y[0], Math.abs(stepX), Math.abs(stepY), 0.5, 0.5);

            SystemUtils.LOG.info(String.format(
                    "NISAR: exact CrsGeoCoding from EPSG:%d — origin (%.3f, %.3f), step %.6f x %.6f",
                    epsg, x[0], y[0], Math.abs(stepX), Math.abs(stepY)));
            return geoCoding;
        } catch (Exception e) {
            SystemUtils.LOG.warning("NISAR: could not build a CrsGeoCoding from EPSG " + epsg +
                    " (" + e.getMessage() + ") — falling back to tie-point geocoding");
            return null;
        }
    }

    /** True if {@code v} is an arithmetic progression of {@code step}, to within 1 ppm of the step. */
    private static boolean isUniformLattice(final double[] v, final double step) {
        final double tol = Math.abs(step) * 1.0e-6;
        for (int i = 1; i < v.length; i++) {
            if (Math.abs((v[i] - v[i - 1]) - step) > tol) {
                return false;
            }
        }
        return true;
    }

    private Grids createTiePointGridFrom1DProjected(final int epsg, final Variable varX, final Variable varY) throws IOException {
        float[] xValues = (float[]) varX.read().get1DJavaArray(DataType.FLOAT);
        float[] yValues = (float[]) varY.read().get1DJavaArray(DataType.FLOAT);
        final int gridWidth = xValues.length;
        final int gridHeight = yValues.length;
        final int sceneWidth = product.getSceneRasterWidth();
        final int sceneHeight = product.getSceneRasterHeight();
        final double subSamplingX = (double) sceneWidth / (double) (gridWidth - 1);
        final double subSamplingY = (double) sceneHeight / (double) (gridHeight - 1);

        final int length = gridWidth * gridHeight;
        final float[] latTiePoints = new float[length];
        final float[] lonTiePoints = new float[length];

        String epsgName = EPSGCodes.getInstance().getName(epsg);
        if(epsgName != null && epsgName.contains("UTM")) {
            // UTM projection - use UTM2LatLon converter
            String zone = epsgName.substring(epsgName.lastIndexOf("_") + 1);
            String row = "N";
            if (zone.endsWith("S")) {
                row = "A";
            }
            zone = zone.substring(0, zone.length() - 1);

            UTM2LatLon conv = new UTM2LatLon();
            for (int j = 0; j < gridHeight; ++j) {
                for (int i = 0; i < gridWidth; ++i) {
                    final String utmStr = zone + " " + row + " " + xValues[i] + " " + yValues[j];
                    final double[] latlon = conv.convertUTMToLatLong(utmStr);
                    latTiePoints[j * gridWidth + i] = (float) latlon[0];
                    lonTiePoints[j * gridWidth + i] = (float) latlon[1];
                }
            }
        } else {
            // polar stereographic (EPSG 3413/3031: L1 products over the poles) and any other projection: transform with
            // GeoTools; the products used to open silently without geocoding (review 3b)
            final double[] xy = new double[2 * length];
            for (int j = 0; j < gridHeight; ++j) {
                for (int i = 0; i < gridWidth; ++i) {
                    xy[2 * (j * gridWidth + i)] = xValues[i];
                    xy[2 * (j * gridWidth + i) + 1] = yValues[j];
                }
            }
            projectedToLatLon(epsg, xy, latTiePoints, lonTiePoints);
        }

        Grids grids = new Grids();
        grids.latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, latTiePoints);
        grids.latGrid.setUnit(Unit.DEGREES);

        grids.lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lonTiePoints, TiePointGrid.DISCONT_AT_180);
        grids.lonGrid.setUnit(Unit.DEGREES);

        return grids;
    }

    private Grids createTiePointGridFrom1DGeographic(final Variable varX, final Variable varY) throws IOException {
        float[] lonValues = (float[]) varX.read().get1DJavaArray(DataType.FLOAT);
        float[] latValues = (float[]) varY.read().get1DJavaArray(DataType.FLOAT);
        final int gridWidth = lonValues.length;
        final int gridHeight = latValues.length;
        final int sceneWidth = product.getSceneRasterWidth();
        final int sceneHeight = product.getSceneRasterHeight();
        final double subSamplingX = (double) sceneWidth / (double) (gridWidth - 1);
        final double subSamplingY = (double) sceneHeight / (double) (gridHeight - 1);

        final int length = gridWidth * gridHeight;
        final float[] latTiePoints = new float[length];
        final float[] lonTiePoints = new float[length];

        for (int j = 0; j < gridHeight; ++j) {
            for (int i = 0; i < gridWidth; ++i) {
                latTiePoints[j * gridWidth + i] = latValues[j];
                lonTiePoints[j * gridWidth + i] = lonValues[i];
            }
        }

        Grids grids = new Grids();
        grids.latGrid = new TiePointGrid("latitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, latTiePoints);
        grids.latGrid.setUnit(Unit.DEGREES);

        grids.lonGrid = new TiePointGrid("longitude", gridWidth, gridHeight, 0.5f, 0.5f,
                subSamplingX, subSamplingY, lonTiePoints, TiePointGrid.DISCONT_AT_180);
        grids.lonGrid.setUnit(Unit.DEGREES);

        return grids;
    }

    private ProductData.UTC getTimeFromElement(MetadataElement identification,
                                               String primaryName, String fallbackName) {
        MetadataElement elem = identification.getElement(primaryName);
        if(elem == null && fallbackName != null) {
            elem = identification.getElement(fallbackName);
            primaryName = fallbackName;
        }
        if(elem == null) return null;
        return parseNisarTime(elem, primaryName);
    }

    private ProductData.UTC parseNisarTime(MetadataElement elem, String attrName) {
        if(elem == null) return null;
        try {
            String timeStr = elem.getAttributeString(attrName, "");
            if(timeStr.isEmpty()) {
                // Try first available attribute
                String[] names = elem.getAttributeNames();
                if(names.length > 0) {
                    timeStr = elem.getAttributeString(names[0], "");
                }
            }
            if(timeStr.isEmpty()) return null;

            return parseNisarTimeString(timeStr);
        } catch (Exception e) {
            SystemUtils.LOG.warning("Failed to parse time from " + attrName + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Parses a NISAR time string preserving fractional seconds.
     * Input format: "2008-10-12T06:09:11.487618" or "2008-10-12 06:09:11.487618"
     * Fractional seconds are critical for orbit interpolation accuracy.
     */
    private ProductData.UTC parseNisarTimeString(String timeStr) throws java.text.ParseException {
        timeStr = timeStr.replace("T", " ").trim();

        // Split at decimal point to preserve fractional seconds
        double fracSeconds = 0.0;
        String mainPart = timeStr;
        final int dotPos = timeStr.indexOf('.');
        if(dotPos > 0) {
            mainPart = timeStr.substring(0, dotPos);
            fracSeconds = Double.parseDouble("0" + timeStr.substring(dotPos));
        }

        ProductData.UTC utc = ProductData.UTC.parse(mainPart, standardDateFormat);
        if(fracSeconds > 0.0) {
            // Add fractional seconds as fraction of a day to the MJD
            utc = new ProductData.UTC(utc.getMJD() + fracSeconds / 86400.0);
        }
        return utc;
    }

    private static String getOrbitPass(String pass) {
        return pass.toUpperCase().contains("ASC") ? "ASCENDING" : "DESCENDING";
    }

    protected Band createBand(final String bandName, final int width, final int height, final String unit, final Variable var) {
        final Band band = new Band(bandName, ProductData.TYPE_FLOAT32, width, height);
        band.setDescription(var.getDescription());
        band.setUnit(unit);
        band.setNoDataValue(0);
        band.setNoDataValueUsed(true);

        setStxFromAttributes(band, var);
        if (!band.isStxSet()) {
            band.setStx(new StxFactory().withMinimum(0).withMaximum(1)
                    .withIntHistogram(false).withHistogramBins(new int[512]).create());
        }
        product.addBand(band);
        bandMap.put(band, var);

        return band;
    }

    protected Band createBand(Group polGroup, String variableName, String bandName, String bandUnit, float nodatavalue) {
        final Variable var = polGroup.findVariable(variableName);
        if (var != null) {
            int rasterHeight = var.getDimension(0).getLength();
            int rasterWidth = var.getDimension(1).getLength();
            Band band = createBand(bandName, rasterWidth, rasterHeight, bandUnit, var);
            band.setNoDataValue(nodatavalue);
            band.setNoDataValueUsed(true);
            return band;
        }
        return null;
    }

    protected static void setStxFromAttributes(final Band band, final Variable var) {
        // complex variables carry statistics per part: the imaginary band takes the imaginary ones
        final String part = Unit.IMAGINARY.equals(band.getUnit()) || band.getName().startsWith("q_")
                || band.getName().contains("_imag") ? "imag" : "real";
        try {
            Attribute minAt = var.findAttribute("min_value");
            Attribute maxAt = var.findAttribute("max_value");
            if (minAt == null) minAt = var.findAttribute("min_" + part + "_value");
            if (maxAt == null) maxAt = var.findAttribute("max_" + part + "_value");
            if (minAt != null && maxAt != null) {
                double min = minAt.getNumericValue().doubleValue();
                double max = maxAt.getNumericValue().doubleValue();
                band.setStx(new StxFactory().withMinimum(min).withMaximum(max)
                        .withIntHistogram(false).withHistogramBins(new int[512]).create());
                return;
            }

            // Fallback: try mean +/- 3*stddev
            Attribute meanAt = var.findAttribute("mean_value");
            if (meanAt == null) meanAt = var.findAttribute("mean_" + part + "_value");
            Attribute stdAt = var.findAttribute("sample_stddev");
            if (stdAt == null) stdAt = var.findAttribute("sample_stddev_" + part);
            if (meanAt != null && stdAt != null) {
                double mean = meanAt.getNumericValue().doubleValue();
                double std = stdAt.getNumericValue().doubleValue();
                band.setStx(new StxFactory().withMinimum(mean - 3 * std).withMaximum(mean + 3 * std)
                        .withIntHistogram(false).withHistogramBins(new int[512]).create());
            }
        } catch (Exception e) {
            // ignore
        }
    }

    private Variable findVariable(Group group, String... names) {
        for (String name : names) {
            Variable var = group.findVariable(name);
            if (var != null) {
                return var;
            }
        }
        return null;
    }

    private Group findGridGroup(final Group group) {
        Group gridGroup = group.findGroup("geolocationGrid");
        if (gridGroup == null) {
            gridGroup = group.findGroup("radarGrid");
        }
        return gridGroup;
    }

    protected static String getPolarization(final Product product, NetcdfFile netcdfFile) {

        final MetadataElement globalElem = AbstractMetadata.getOriginalProductMetadata(product).getElement(
                NetcdfConstants.GLOBAL_ATTRIBUTES_NAME);

        try {
            if (globalElem != null) {
                final String polStr = netcdfFile.getRootGroup().findVariable(NisarXConstants.MDS1_TX_RX_POLAR).
                        readScalarString();

                if (!polStr.isEmpty())
                    return polStr;
            }
        } catch (IOException e) {
            SystemUtils.LOG.severe(e.getMessage());

        }
        return null;
    }

    protected String getSampleType() {

        try {
            if (NisarXConstants.SLC.equalsIgnoreCase(netcdfFile.getRootGroup().findVariable(
                    NisarXConstants.SPH_DESCRIPTOR).readScalarString())) {

                isComplex = true;
                return NisarXConstants.COMPLEX;
            }
        } catch (IOException e) {
            SystemUtils.LOG.severe(e.getMessage());
        }
        isComplex = false;
        return NisarXConstants.DETECTED;
    }

    protected void addOrbitStateVectors(final MetadataElement absRoot) throws IOException {

        try {
            // Find orbit group: science/[LSAR|SSAR]/[productType]/metadata/orbit
            String sarBand = netcdfFile.findGroup("/science/LSAR") != null ? "LSAR" : "SSAR";
            String orbitPath = "/science/" + sarBand + "/" + productType + "/metadata/orbit";
            Group orbitGroup = netcdfFile.findGroup(orbitPath);
            if(orbitGroup == null) {
                SystemUtils.LOG.warning("NISAR orbit group not found at " + orbitPath);
                return;
            }

            // For interferometric products, orbit data may be under reference/ subgroup
            Group dataGroup = orbitGroup.findGroup("reference");
            if(dataGroup == null) {
                dataGroup = orbitGroup;
            }

            Variable posVar = dataGroup.findVariable("position");
            Variable velVar = dataGroup.findVariable("velocity");
            Variable timeVar = dataGroup.findVariable("time");
            if(posVar == null || velVar == null || timeVar == null) {
                SystemUtils.LOG.warning("NISAR orbit: missing position/velocity/time variables in " + dataGroup.getFullName());
                return;
            }

            // Parse epoch from time variable units attribute (e.g. "seconds since 2008-10-12T00:00:00.00000000")
            Attribute unitsAttr = timeVar.findAttribute(UNITS);
            if(unitsAttr == null) {
                SystemUtils.LOG.warning("NISAR orbit: time variable has no 'units' attribute");
                return;
            }
            String unitsStr = unitsAttr.getStringValue();
            String epochStr = unitsStr.replace("seconds since ", "").trim();
            final ProductData.UTC epoch = parseNisarTimeString(epochStr);
            final double epochMJD = epoch.getMJD();

            // Read orbit arrays — handle both float and double storage
            final Array timeArray = timeVar.read();
            final Array posArray = posVar.read();
            final Array velArray = velVar.read();

            final int[] posShape = posArray.getShape();
            final int[] velShape = velArray.getShape();
            final int numPoints = (int) timeArray.getSize();

            SystemUtils.LOG.info("NISAR orbit: " + numPoints + " points, position shape=" +
                    java.util.Arrays.toString(posShape) + ", velocity shape=" + java.util.Arrays.toString(velShape));

            // Determine array layout: [N,3] or [3,N]
            final boolean transposed = posShape.length == 2 && posShape[0] == 3 && posShape[1] != 3;

            final MetadataElement orbitVectorListElem = absRoot.getElement(AbstractMetadata.orbit_state_vectors);

            for (int i = 0; i < numPoints; i++) {
                double timeSec = timeArray.getDouble(i);
                ProductData.UTC vectorUTC = new ProductData.UTC(epochMJD + timeSec / 86400.0);

                double xPos, yPos, zPos, xVel, yVel, zVel;
                if (transposed) {
                    // Shape [3, N]: row 0=x, row 1=y, row 2=z
                    int idx0 = 0 * posShape[1] + i;
                    int idx1 = 1 * posShape[1] + i;
                    int idx2 = 2 * posShape[1] + i;
                    xPos = posArray.getDouble(idx0);
                    yPos = posArray.getDouble(idx1);
                    zPos = posArray.getDouble(idx2);
                    xVel = velArray.getDouble(idx0);
                    yVel = velArray.getDouble(idx1);
                    zVel = velArray.getDouble(idx2);
                } else {
                    // Shape [N, 3]: row i = [x, y, z]
                    int idx0 = i * 3;
                    xPos = posArray.getDouble(idx0);
                    yPos = posArray.getDouble(idx0 + 1);
                    zPos = posArray.getDouble(idx0 + 2);
                    xVel = velArray.getDouble(idx0);
                    yVel = velArray.getDouble(idx0 + 1);
                    zVel = velArray.getDouble(idx0 + 2);
                }

                if (i == 0) {
                    AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME, vectorUTC);
                    SystemUtils.LOG.info("NISAR orbit[0]: time=" + vectorUTC.format() +
                            " pos=[" + xPos + "," + yPos + "," + zPos + "]" +
                            " vel=[" + xVel + "," + yVel + "," + zVel + "]");
                }

                final MetadataElement orbitVectorElem = new MetadataElement(AbstractMetadata.orbit_vector + (i + 1));
                orbitVectorElem.setAttributeUTC(AbstractMetadata.orbit_vector_time, vectorUTC);

                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos, xPos);
                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos, yPos);
                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos, zPos);
                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel, xVel);
                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel, yVel);
                orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel, zVel);

                orbitVectorListElem.addElement(orbitVectorElem);
            }

            ProductData.UTC lastVectorUTC = new ProductData.UTC(epochMJD + timeArray.getDouble(numPoints - 1) / 86400.0);
            double spacingSec = numPoints > 1 ? (timeArray.getDouble(1) - timeArray.getDouble(0)) : 0;
            ProductData.UTC firstLineTime = absRoot.getAttributeUTC(AbstractMetadata.first_line_time);
            ProductData.UTC lastLineTime = absRoot.getAttributeUTC(AbstractMetadata.last_line_time);

            SystemUtils.LOG.info("NISAR orbit: " + numPoints + " vectors, spacing=" + spacingSec + "s" +
                    ", orbit_range=[" + new ProductData.UTC(epochMJD + timeArray.getDouble(0) / 86400.0).format() +
                    " → " + lastVectorUTC.format() + "]" +
                    ", acquisition=[" + firstLineTime.format() + " → " + lastLineTime.format() + "]");

            // Warn if orbit doesn't cover acquisition
            if (firstLineTime.getMJD() < (epochMJD + timeArray.getDouble(0) / 86400.0) ||
                    lastLineTime.getMJD() > (epochMJD + timeArray.getDouble(numPoints - 1) / 86400.0)) {
                SystemUtils.LOG.warning("NISAR orbit state vectors do NOT span the acquisition time range!");
            }

        } catch (Exception e) {
            // raise: an orbit that is present but unreadable left a partial or empty state-vector list behind a log
            // line (review 3b); a product without an orbit group still opens (returns above)
            throw new IOException("Error reading NISAR orbit state vectors: " + e.getMessage(), e);
        }
    }

    protected void addDopplerMetadata() {
        try {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            final MetadataElement dopplerCentroidCoefficientsElem =
                    absRoot.getElement(AbstractMetadata.dop_coefficients);
            final ProductData.UTC firstLineTime = absRoot.getAttributeUTC(
                    AbstractMetadata.first_line_time, AbstractMetadata.NO_METADATA_UTC);
            final double slantRangeToFirstPixel = absRoot.getAttributeDouble(
                    AbstractMetadata.slant_range_to_first_pixel, 0.0);
            final double srtRefNs = (slantRangeToFirstPixel > 0.0)
                    ? (2.0 * slantRangeToFirstPixel / 299792458.0) * 1.0e9
                    : 0.0;

            // Try to read Doppler centroid values from the HDF5 processing parameters.
            // The 2-D dopplerCentroid variable is (azimuth_time, slant_range). For
            // long acquisitions the Doppler varies in azimuth, so emit one
            // dop_coef_list.N per time sample (azimuth-time-varying Doppler) instead
            // of collapsing to a single row.
            final String sarBand = netcdfFile.findGroup("/science/LSAR") != null ? "LSAR" : "SSAR";
            final String paramPath = "/science/" + sarBand + "/" + productType +
                    "/metadata/processingInformation/parameters";
            final Group paramsGroup = netcdfFile.findGroup(paramPath);

            boolean coeffsAdded = false;
            if (paramsGroup != null) {
                Group freqParams = paramsGroup.findGroup("frequencyA");
                if (freqParams == null) freqParams = paramsGroup.findGroup("frequencyB");

                if (freqParams != null) {
                    final Variable dopCentroid = freqParams.findVariable("dopplerCentroid");
                    if (dopCentroid != null) {
                        coeffsAdded = addDopplerCoefficientsPerAzimuthTime(
                                dopCentroid, paramsGroup, freqParams,
                                dopplerCentroidCoefficientsElem, firstLineTime, srtRefNs);
                    }
                }
            }

            // Fall back to a single zero-Doppler entry when the HDF5 doesn't carry the
            // dopplerCentroid LUT (e.g. derived products like GUNW).
            if (!coeffsAdded) {
                final MetadataElement dopplerListElem =
                        new MetadataElement(AbstractMetadata.dop_coef_list + ".1");
                dopplerCentroidCoefficientsElem.addElement(dopplerListElem);
                dopplerListElem.setAttributeUTC(AbstractMetadata.dop_coef_time, firstLineTime);
                AbstractMetadata.addAbstractedAttribute(dopplerListElem,
                        AbstractMetadata.slant_range_time,
                        ProductData.TYPE_FLOAT64, "ns", "Slant Range Time");
                AbstractMetadata.setAttribute(dopplerListElem,
                        AbstractMetadata.slant_range_time, srtRefNs);

                final MetadataElement coefElem =
                        new MetadataElement(AbstractMetadata.coefficient + ".1");
                dopplerListElem.addElement(coefElem);
                AbstractMetadata.addAbstractedAttribute(coefElem, AbstractMetadata.dop_coef,
                        ProductData.TYPE_FLOAT64, "", "Doppler Centroid Coefficient");
                AbstractMetadata.setAttribute(coefElem, AbstractMetadata.dop_coef, 0.0);
            }
        } catch (Exception e) {
            SystemUtils.LOG.warning("Error reading Doppler metadata: " + e.getMessage());
        }
    }

    /**
     * Read a (time × range) {@code dopplerCentroid} LUT and emit one
     * {@code dop_coef_list.N} entry per azimuth-time sample. Returns {@code true} if
     * at least one entry was added.
     */
    private boolean addDopplerCoefficientsPerAzimuthTime(
            final Variable dopCentroid, final Group paramsGroup, final Group freqParams,
            final MetadataElement dopplerCentroidCoefficientsElem,
            final ProductData.UTC firstLineTime, final double srtRefNs) throws IOException {

        final int[] shape = dopCentroid.getShape();
        if (shape.length < 2) return false;
        final int numTime = shape[0];
        final int numRange = shape[1];

        final double[] allValues = (double[]) dopCentroid.read().get1DJavaArray(DataType.DOUBLE);

        // Azimuth time axis: look for a parallel "zeroDopplerTime" / "azimuthTime"
        // variable next to dopplerCentroid. If not present, distribute samples evenly
        // across the acquisition.
        double[] azTimesSec = null;
        ProductData.UTC epoch = null;
        for (final String name : new String[]{"zeroDopplerTime", "azimuthTime", "time"}) {
            final Variable v = freqParams.findVariable(name);
            if (v == null) continue;
            try {
                azTimesSec = (double[]) v.read().get1DJavaArray(DataType.DOUBLE);
                final Attribute units = v.findAttribute(UNITS);
                if (units != null) {
                    final String us = units.getStringValue();
                    if (us != null && us.startsWith("seconds since ")) {
                        epoch = parseNisarTimeString(us.substring("seconds since ".length()).trim());
                    }
                }
                break;
            } catch (Exception e) {
                SystemUtils.LOG.fine("NISAR Doppler: unable to read azimuth-time axis '" + name + "': "
                        + e.getMessage());
            }
        }

        // The LUT holds Doppler values (Hz) on its own slant-range axis; SNAP's dop_coef are polynomial coefficients
        // in (two-way slant-range time - slant_range_time) seconds. Fit one polynomial per LUT row (review 2d: the
        // values themselves were written as coefficients, and slant_range_time was the image's first pixel).
        Variable rangeAxis = freqParams.findVariable("slantRange");
        if (rangeAxis == null) rangeAxis = paramsGroup.findVariable("slantRange");
        if (rangeAxis == null || rangeAxis.getSize() != numRange) {
            SystemUtils.LOG.warning("NISAR Doppler: no slant-range axis of length " + numRange
                    + " next to dopplerCentroid; Doppler not set");
            return false;
        }
        final double[] rangeM = (double[]) rangeAxis.read().get1DJavaArray(DataType.DOUBLE);
        final double tauRef = 2.0 * rangeM[numRange / 2] / 299792458.0;
        final double[] tau = new double[numRange];
        for (int r = 0; r < numRange; r++) {
            tau[r] = 2.0 * rangeM[r] / 299792458.0 - tauRef;
        }
        final int degree = Math.min(DOPPLER_FIT_DEGREE, numRange - 1);

        for (int t = 0; t < numTime; t++) {
            final MetadataElement dopplerListElem =
                    new MetadataElement(AbstractMetadata.dop_coef_list + '.' + (t + 1));
            dopplerCentroidCoefficientsElem.addElement(dopplerListElem);

            final ProductData.UTC tUtc = sampleAzimuthTime(epoch, azTimesSec, t, firstLineTime);
            dopplerListElem.setAttributeUTC(AbstractMetadata.dop_coef_time, tUtc);

            AbstractMetadata.addAbstractedAttribute(dopplerListElem,
                    AbstractMetadata.slant_range_time,
                    ProductData.TYPE_FLOAT64, "ns", "Slant Range Time");
            AbstractMetadata.setAttribute(dopplerListElem,
                    AbstractMetadata.slant_range_time, tauRef * 1.0e9);

            final double[] row = Arrays.copyOfRange(allValues, t * numRange, (t + 1) * numRange);
            final double[] coeffs = fitPolynomial(tau, row, degree);
            for (int j = 0; j < coeffs.length; j++) {
                final MetadataElement coefElem =
                        new MetadataElement(AbstractMetadata.coefficient + '.' + (j + 1));
                dopplerListElem.addElement(coefElem);
                AbstractMetadata.addAbstractedAttribute(coefElem, AbstractMetadata.dop_coef,
                        ProductData.TYPE_FLOAT64, "", "Doppler Centroid Coefficient");
                AbstractMetadata.setAttribute(coefElem, AbstractMetadata.dop_coef, coeffs[j]);
            }
        }
        return numTime > 0;
    }

    static final int DOPPLER_FIT_DEGREE = 3;

    /**
     * Least-squares polynomial c[0] + c[1] x + ... + c[degree] x^degree through (x, y). The fit is done on x scaled
     * to [-1, 1] (normal equations stay well conditioned for x ~ 1e-4 s) and the coefficients are scaled back.
     */
    static double[] fitPolynomial(final double[] x, final double[] y, final int degree) {
        final int n = degree + 1;
        double scale = 0;
        for (double v : x) scale = Math.max(scale, Math.abs(v));
        if (scale == 0) scale = 1;
        final double[][] a = new double[n][n + 1];
        for (int i = 0; i < x.length; i++) {
            if (Double.isNaN(y[i])) continue;
            final double u = x[i] / scale;
            final double[] pw = new double[2 * n - 1];
            pw[0] = 1;
            for (int k = 1; k < pw.length; k++) pw[k] = pw[k - 1] * u;
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) a[r][c] += pw[r + c];
                a[r][n] += pw[r] * y[i];
            }
        }
        for (int col = 0; col < n; col++) { // Gauss-Jordan with partial pivoting
            int piv = col;
            for (int r = col + 1; r < n; r++) if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r;
            final double[] tmp = a[col]; a[col] = a[piv]; a[piv] = tmp;
            for (int r = 0; r < n; r++) {
                if (r == col || a[col][col] == 0) continue;
                final double f = a[r][col] / a[col][col];
                for (int c = col; c <= n; c++) a[r][c] -= f * a[col][c];
            }
        }
        final double[] coeffs = new double[n];
        double s = 1;
        for (int j = 0; j < n; j++) {
            coeffs[j] = (a[j][j] == 0 ? 0 : a[j][n] / a[j][j]) / s;
            s *= scale;
        }
        return coeffs;
    }

    private static ProductData.UTC sampleAzimuthTime(final ProductData.UTC epoch,
                                                     final double[] azTimesSec, final int idx,
                                                     final ProductData.UTC fallback) {
        if (epoch != null && azTimesSec != null && idx < azTimesSec.length) {
            return new ProductData.UTC(epoch.getMJD() + azTimesSec[idx] / 86400.0);
        }
        return fallback;
    }

    /**
     * {@inheritDoc}
     */
    public void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                       int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                       int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                       ProgressMonitor pm) throws IOException {
//        StopWatch stopWatch = new StopWatch();
//        stopWatch.start();
//        System.out.println("Requesting " +
//            " sourceOffsetX=" + sourceOffsetX + " sourceOffsetY=" + sourceOffsetY +
//            " sourceWidth=" + sourceWidth + " sourceHeight=" + sourceHeight +
//            " sourceStepX=" + sourceStepX + " sourceStepY=" + sourceStepY +
//            " destBand=" + destBand.getName() +
//            " destOffsetX=" + destOffsetX + " destOffsetY=" + destOffsetY +
//            " destWidth=" + destWidth + " destHeight=" + destHeight);

        final int sceneHeight = destBand.getRasterHeight();
        final int sceneWidth = destBand.getRasterWidth();

        final Variable variable = bandMap.get(destBand);

        // Clamp dimensions
        int readHeight = Math.min(sourceHeight, sceneHeight - sourceOffsetY);
        int readWidth = Math.min(sourceWidth, sceneWidth - sourceOffsetX);

        if (readHeight <= 0 || readWidth <= 0) {
            return;
        }

        pm.beginTask("Reading band " + destBand.getName(), 1);
        try {
            final boolean noDecimation = sourceStepX == 1 && sourceStepY == 1;
            if (noDecimation && productCache != null && variable.getDataType() == STRUCTURE) {
                // Route complex compound reads through ProductCache
                readFromProductCache(destBand.getName(), sourceOffsetX, sourceOffsetY, destWidth, destHeight, destBuffer);
            } else if (variable.getDataType() == STRUCTURE) {
                // Fallback: strip cache for complex compound types (ProductCache disabled or decimated read)
                readComplexBandTile(variable, destBand, sceneWidth, sceneHeight,
                        sourceOffsetX, sourceOffsetY, sourceStepX, sourceStepY,
                        destWidth, destHeight, destBuffer);
            } else if (noDecimation && productCache != null) {
                // Route through ProductCache for tile-based caching with global memory management
                readFromProductCache(destBand.getName(), sourceOffsetX, sourceOffsetY, destWidth, destHeight, destBuffer);
            } else {
                // Direct read from NetCDF — no caching (also used for decimated reads the cache can't service)
                readFloatBandDirect(variable, sourceOffsetX, sourceOffsetY, readWidth, readHeight,
                        sourceStepX, sourceStepY, destWidth, destHeight, destBuffer);
            }
            pm.worked(1);
        } catch (Exception e) {
            SystemUtils.LOG.severe(e.getMessage());
            throw new IOException(e);
        } finally {
            pm.done();
        }

//        stopWatch.stop();
//        System.out.println("readBandRasterDataImpl sourceOffsetY="+sourceOffsetY+" in " + stopWatch.getTimeDiffString());
    }

    /**
     * Read a standard float band tile directly from NetCDF without caching.
     */
    private void readFloatBandDirect(Variable variable, int sourceOffsetX, int sourceOffsetY,
                                     int readWidth, int readHeight, int sourceStepX, int sourceStepY,
                                     int destWidth, int destHeight, ProductData destBuffer) throws IOException {
        final List<Range> tileRanges = new ArrayList<>();
        try {
            tileRanges.add(new Range(sourceOffsetY, sourceOffsetY + readHeight - 1, sourceStepY));
            tileRanges.add(new Range(sourceOffsetX, sourceOffsetX + readWidth - 1, sourceStepX));
        } catch (InvalidRangeException e) {
            throw new IOException(e);
        }

        final Array array;
        try {
            synchronized (openFile()) {
                ensureOpen(); // a read waiting on the lock may get it after close()
                array = variable.read(tileRanges);
            }
        } catch (InvalidRangeException e) {
            throw new IOException(e);
        }

        final float[] tempArray = toFloatArray(array);
        final int actualHeight = array.getShape()[0];
        final int actualWidth = array.getShape()[1];

        if (actualWidth == destWidth) {
            System.arraycopy(tempArray, 0, destBuffer.getElems(), 0, tempArray.length);
        } else {
            for (int y = 0; y < actualHeight; y++) {
                if (y >= destHeight) break;
                System.arraycopy(tempArray, y * actualWidth, destBuffer.getElems(), y * destWidth,
                        Math.min(actualWidth, destWidth));
            }
        }
    }

    /**
     * Read a band tile through the ProductCache.
     */
    private void readFromProductCache(String bandName, int x, int y, int w, int h,
                                      ProductData destBuffer) throws IOException {
        final int[] offsets = new int[]{y, x};
        final int[] shapes = new int[]{h, w};
        final DataBuffer target = new DataBuffer(destBuffer, offsets, shapes);
        final ProductCache cache = productCache;
        if (cache == null) {
            throw new IOException("Product closed: cannot read " + bandName); // was an NPE after close (review X6)
        }
        cache.read(bandName, offsets, shapes, target);
    }

    // --- CacheDataProvider implementation ---

    @Override
    public VariableDescriptor getVariableDescriptor(String variableName) throws IOException {
        final Variable variable = bandNameToVariable.get(variableName);
        if (variable == null) {
            throw new IOException("Variable not known: " + variableName);
        }

        final VariableDescriptor desc = new VariableDescriptor();
        desc.name = variableName;
        desc.dataType = ProductData.TYPE_FLOAT32;
        desc.layers = -1;

        final int[] shape = variable.getShape();
        if (shape.length >= 2) {
            desc.height = shape[0];
            desc.width = shape[1];
        } else {
            // STRUCTURE variables may report rank=0; use band dimensions from the product
            final Band band = product.getBand(variableName);
            if (band != null) {
                desc.height = band.getRasterHeight();
                desc.width = band.getRasterWidth();
            } else {
                throw new IOException("Cannot determine dimensions for variable: " + variableName);
            }
        }

        // Use HDF5 chunk sizes for tile dimensions if available, otherwise default to 512
        final Attribute chunkSizes = variable.findAttribute("_ChunkSizes");
        if (chunkSizes != null && chunkSizes.getLength() >= 2) {
            final ucar.ma2.Array chunkValues = chunkSizes.getValues();
            desc.tileHeight = chunkValues.getInt(0);
            desc.tileWidth = chunkValues.getInt(1);
        } else {
            desc.tileHeight = Math.min(512, desc.height);
            desc.tileWidth = Math.min(512, desc.width);
        }

        return desc;
    }

    @SuppressWarnings("SynchronizeOnNonFinalField")
    @Override
    public DataBuffer readCacheBlock(String variableName, int[] offsets, int[] shapes,
                                     ProductData targetData) throws IOException {
        final Variable variable = bandNameToVariable.get(variableName);
        if (variable == null) {
            throw new IOException("Variable not known: " + variableName);
        }

        final int numPixels = shapes[0] * shapes[1];

        // CacheData2D calls with targetData=null — allocate the buffer
        if (targetData == null) {
            targetData = ProductData.createInstance(ProductData.TYPE_FLOAT32, numPixels);
        }

        if (variable.getDataType() == STRUCTURE) {
            readStructureCacheBlock(variable, variableName, offsets, shapes, numPixels, targetData);
        } else {
            final Array rawBuffer;
            synchronized (openFile()) {
                ensureOpen(); // a read waiting on the lock may get it after close()
                try {
                    rawBuffer = variable.read(offsets, shapes);
                } catch (InvalidRangeException e) {
                    throw new IOException(e);
                }
            }
            targetData.setElems(toFloatArray(rawBuffer));
        }

        return new DataBuffer(targetData, offsets, shapes);
    }

    /**
     * Read a tile from an HDF5 compound/STRUCTURE variable and extract the real or imaginary component.
     */
    private void readStructureCacheBlock(Variable variable, String bandName,
                                         int[] offsets, int[] shapes, int numPixels,
                                         ProductData targetData) throws IOException {
        final boolean wantImag = imaginaryBandNames.contains(bandName);
        final int rowStart = offsets[0];
        final int colStart = offsets[1];
        final int tileHeight = shapes[0];
        final int tileWidth = shapes[1];

        final float[] result = new float[numPixels];

        try {
            if (variable.getRank() >= 2) {
                final List<Range> tileRanges = new ArrayList<>();
                tileRanges.add(new Range(rowStart, rowStart + tileHeight - 1));
                tileRanges.add(new Range(colStart, colStart + tileWidth - 1));

                final ArrayStructure structArray;
                synchronized (openFile()) {
                    ensureOpen(); // a read waiting on the lock may get it after close()
                    structArray = (ArrayStructure) variable.read(tileRanges);
                }
                extractStructureComponent(structArray, wantImag, result, 0, numPixels, complexZeroIsFill());
            } else if (variable instanceof ucar.nc2.Structure) {
                // rank-0 fallback: read each tile row separately so we don't wrap past
                // column tileWidth into the next row's pixels when tileWidth < sceneRasterWidth.
                // the band's own width: a band on another grid (frequency B) is not scene-sized
                final Band band = product.getBand(bandName);
                final int sceneWidth = band != null ? band.getRasterWidth() : product.getSceneRasterWidth();
                final ucar.nc2.Structure struct = (ucar.nc2.Structure) variable;
                synchronized (openFile()) {
                    ensureOpen(); // a read waiting on the lock may get it after close()
                    for (int r = 0; r < tileHeight; r++) {
                        final int rowStartLinear = linearIndex((long) (rowStart + r) * sceneWidth + colStart, bandName);
                        final ArrayStructure rowArray = struct.readStructure(rowStartLinear, tileWidth);
                        extractStructureComponent(rowArray, wantImag, result, r * tileWidth, tileWidth, complexZeroIsFill());
                    }
                }
            } else {
                throw new IOException("Unsupported STRUCTURE variable layout for " + bandName);
            }

            targetData.setElems(result);

        } catch (InvalidRangeException e) {
            throw new IOException(e);
        }
    }

    private static void extractStructureComponent(ArrayStructure structArray, boolean wantImag,
                                                  float[] dest, int destOffset, int count, boolean zeroIsFill) {
        if (structArray instanceof ArrayStructureBB) {
            final ArrayStructureBB bbArray = (ArrayStructureBB) structArray;
            final ByteBuffer bb = bbArray.getByteBuffer();
            bb.order(ByteOrder.nativeOrder());

            final StructureMembers members = bbArray.getStructureMembers();
            final int elementSize = members.getStructureSize();
            final int[] offsets = findRealImagOffsets(members);
            final int realOffset = offsets[0];
            final int imagOffset = offsets[1];

            decodeComplexBuffer(bb, elementSize, realOffset, imagOffset, count,
                    wantImag ? null : dest, wantImag ? dest : null, destOffset, zeroIsFill);
        } else {
            final StructureMembers members = structArray.getStructureMembers();
            StructureMembers.Member realMember = null, imagMember = null;
            for (StructureMembers.Member m : members.getMembers()) {
                final String n = m.getName().toLowerCase();
                if (n.equals("r") || n.equals("real") || n.endsWith("_r")) {
                    realMember = m;
                } else if (n.equals("i") || n.equals("imag") || n.equals("imaginary") || n.endsWith("_i")) {
                    imagMember = m;
                }
            }
            final StructureMembers.Member targetMember = wantImag ? imagMember : realMember;
            if (targetMember != null) {
                for (int idx = 0; idx < count; idx++) {
                    float v = structArray.getScalarFloat(idx, targetMember);
                    if (zeroIsFill && v == 0f && realMember != null && imagMember != null
                            && structArray.getScalarFloat(idx, wantImag ? realMember : imagMember) == 0f) {
                        v = Float.NaN;
                    }
                    dest[destOffset + idx] = v;
                }
            }
        }
    }

    /**
     * Returns {@code [realOffset, imagOffset]} for a complex compound structure.
     * Falls back to the float32 layout {0, 4} when members can't be matched —
     * which is also what ucar.nc2 reports for NISAR float16 complex (it doesn't
     * decode hdf float16 so the structure looks degenerate). The float16 case is
     * recognised in {@link #decodeComplexBuffer} via {@code elementSize == 4}.
     */
    private static int[] findRealImagOffsets(StructureMembers members) {
        int realOffset = 0;
        int imagOffset = 4;
        for (StructureMembers.Member m : members.getMembers()) {
            final String n = m.getName().toLowerCase();
            if (n.equals("r") || n.equals("real") || n.endsWith("_r")) {
                realOffset = m.getDataParam();
            } else if (n.equals("i") || n.equals("imag") || n.equals("imaginary") || n.endsWith("_i")) {
                imagOffset = m.getDataParam();
            }
        }
        return new int[]{realOffset, imagOffset};
    }

    /**
     * Converts a raster array to float, keeping unsigned integer layers (e.g. the uint8 GCOV mask)
     * unsigned: a plain FLOAT conversion turns mask value 255 into -1.
     */
    static float[] toFloatArray(final Array array) {
        if (!array.getDataType().isUnsigned()) {
            return (float[]) array.get1DJavaArray(DataType.FLOAT);
        }
        final int n = (int) array.getSize();
        final float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            out[i] = DataType.widenNumberIfNegative((Number) array.getObject(i)).floatValue();
        }
        return out;
    }

    /**
     * Decode a complex compound ByteBuffer into real/imag float arrays. Pass
     * {@code null} for either array to skip that component.
     *
     * <p>Two layouts handled:
     * <ul>
     *   <li>{@code elementSize >= 8}: standard float32 complex; reads at the
     *       supplied {@code realOffset} / {@code imagOffset} via {@code getFloat}.</li>
     *   <li>{@code elementSize == 4}: NISAR's float16 complex
     *       ({@code {float16 r; float16 i;}}). ucar.nc2 cannot decode hdf
     *       float16 (logs <i>"not handling hdf float type with size= 2"</i>),
     *       so we read the raw shorts and convert via
     *       {@link Float#float16ToFloat(short)}.</li>
     * </ul>
     */
    private static void decodeComplexBuffer(ByteBuffer bb, int elementSize,
                                            int realOffset, int imagOffset, int count,
                                            float[] realArr, float[] imagArr, int destOffset,
                                            boolean zeroIsFill) {
        if (elementSize <= 0) {
            return;
        }
        final int safeCount = Math.min(count, bb.limit() / elementSize);

        if (elementSize >= 8) {
            final boolean realIn = realOffset + 4 <= elementSize, imagIn = imagOffset + 4 <= elementSize;
            final boolean realOk = realArr != null && realIn;
            final boolean imagOk = imagArr != null && imagIn;
            final boolean checkFill = zeroIsFill && realIn && imagIn;
            for (int idx = 0; idx < safeCount; idx++) {
                final int base = idx * elementSize;
                float r = realIn ? bb.getFloat(base + realOffset) : 0f;
                float im = imagIn ? bb.getFloat(base + imagOffset) : 0f;
                if (checkFill && r == 0f && im == 0f) {
                    r = Float.NaN;
                    im = Float.NaN;
                }
                if (realOk) realArr[destOffset + idx] = r;
                if (imagOk) imagArr[destOffset + idx] = im;
            }
        } else if (elementSize == 4) {
            // NISAR float16 complex: { float16 r; float16 i; }
            for (int idx = 0; idx < safeCount; idx++) {
                final int base = idx * elementSize;
                float r = Float.float16ToFloat(bb.getShort(base));
                float im = Float.float16ToFloat(bb.getShort(base + 2));
                if (zeroIsFill && r == 0f && im == 0f) {
                    r = Float.NaN;
                    im = Float.NaN;
                }
                if (realArr != null) realArr[destOffset + idx] = r;
                if (imagArr != null) imagArr[destOffset + idx] = im;
            }
        } else {
            SystemUtils.LOG.warning("NISAR complex structure has unexpected elementSize=" + elementSize
                    + " — affected band will read as zero");
        }
    }

    /**
     * Returns the cache key for a given variable and strip index.
     */
    private static long stripCacheKey(Variable variable, int stripIndex) {
        return ((long) System.identityHashCode(variable) << 32) | (stripIndex & 0xFFFFFFFFL);
    }

    /**
     * Returns the cached StripData for the given row, reading from disk if needed.
     * Uses a multi-entry LRU cache so concurrent tile requests from different
     * Y positions don't thrash a single-entry cache.
     */
    private StripData getStrip(Variable variable, int sceneWidth, int sceneHeight,
                               int sourceOffsetY) throws IOException {

        final int stripIndex = sourceOffsetY / STRIP_HEIGHT;
        final long key = stripCacheKey(variable, stripIndex);

        // Fast check: is this strip already cached?
        synchronized (stripCache) {
            StripData cached = stripCache.get(key);
            if (cached != null) return cached;
        }

        // Cache miss — read the strip from disk
        final int stripStart = stripIndex * STRIP_HEIGHT;
        final int stripEnd = Math.min(stripStart + STRIP_HEIGHT, sceneHeight);
        if (stripEnd <= stripStart) return null;

        final int stripRows = stripEnd - stripStart;
        final int numPixels = stripRows * sceneWidth;

        try {
            final ArrayStructure structArray;

            if (variable.getRank() >= 2) {
                final List<Range> stripRanges = new ArrayList<>();
                stripRanges.add(new Range(stripStart, stripEnd - 1));
                stripRanges.add(new Range(0, sceneWidth - 1));

                synchronized (openFile()) {

                    ensureOpen(); // a read waiting on the lock may get it after close()
                    structArray = (ArrayStructure) variable.read(stripRanges);
                }
            } else if (variable instanceof ucar.nc2.Structure) {
                final ucar.nc2.Structure struct = (ucar.nc2.Structure) variable;
                final int linearStart = linearIndex((long) stripStart * sceneWidth, variable.getFullName());

                synchronized (openFile()) {

                    ensureOpen(); // a read waiting on the lock may get it after close()
                    structArray = struct.readStructure(linearStart, numPixels);
                }
            } else {
                return null;
            }

            final float[] realArr = new float[numPixels];
            final float[] imagArr = new float[numPixels];

            if (structArray instanceof ArrayStructureBB) {
                final ArrayStructureBB bbArray = (ArrayStructureBB) structArray;
                final ByteBuffer bb = bbArray.getByteBuffer();
                bb.order(ByteOrder.nativeOrder());

                final StructureMembers members = bbArray.getStructureMembers();
                final int elementSize = members.getStructureSize();
                final int[] offsets = findRealImagOffsets(members);

                decodeComplexBuffer(bb, elementSize, offsets[0], offsets[1], numPixels,
                        realArr, imagArr, 0, complexZeroIsFill());
            } else {
                final StructureMembers members = structArray.getStructureMembers();
                StructureMembers.Member realMember = null, imagMember = null;
                for (StructureMembers.Member m : members.getMembers()) {
                    final String n = m.getName().toLowerCase();
                    if (n.equals("r") || n.equals("real") || n.endsWith("_r")) {
                        realMember = m;
                    } else if (n.equals("i") || n.equals("imag") || n.equals("imaginary") || n.endsWith("_i")) {
                        imagMember = m;
                    }
                }
                final boolean zeroIsFill = complexZeroIsFill() && realMember != null && imagMember != null;
                for (int idx = 0; idx < numPixels; idx++) {
                    if (realMember != null) realArr[idx] = structArray.getScalarFloat(idx, realMember);
                    if (imagMember != null) imagArr[idx] = structArray.getScalarFloat(idx, imagMember);
                    if (zeroIsFill && realArr[idx] == 0f && imagArr[idx] == 0f) {
                        realArr[idx] = Float.NaN;
                        imagArr[idx] = Float.NaN;
                    }
                }
            }

            final StripData strip = new StripData(realArr, imagArr, stripStart, stripEnd, sceneWidth);

            synchronized (stripCache) {
                stripCache.put(key, strip);
            }

            return strip;

        } catch (InvalidRangeException e) {
            throw new IOException(e);
        }
    }

    private void readComplexBandTile(Variable variable, Band destBand, int sceneWidth, int sceneHeight,
                                     int sourceOffsetX, int sourceOffsetY, int sourceStepX, int sourceStepY,
                                     int destWidth, int destHeight, ProductData destBuffer) throws IOException {

        final boolean wantImag = Unit.IMAGINARY.equals(destBand.getUnit()) || destBand.getName().startsWith("q_");

        final float[] dest = (float[]) destBuffer.getElems();

        // A tile can span several strips (sub-sampled reads, or tiles crossing a strip boundary):
        // fetch the strip of each line.
        StripData strip = null;
        for (int tileY = 0; tileY < destHeight; tileY++) {
            final int srcRow = sourceOffsetY + tileY * sourceStepY;
            if (srcRow >= sceneHeight) break;
            if (strip == null || srcRow < strip.startRow || srcRow >= strip.endRow) {
                strip = getStrip(variable, sceneWidth, sceneHeight, srcRow);
                if (strip == null) return;
            }
            final float[] stripData = wantImag ? strip.imag : strip.real;
            final int stripRowOffset = (srcRow - strip.startRow) * strip.width + sourceOffsetX;
            if (sourceStepX == 1) {
                System.arraycopy(stripData, stripRowOffset, dest, tileY * destWidth, destWidth);
            } else {
                for (int tileX = 0; tileX < destWidth; tileX++) {
                    dest[tileY * destWidth + tileX] = stripData[stripRowOffset + tileX * sourceStepX];
                }
            }
        }
    }

    /**
     * True when an exact 0+0j complex sample is fill. GSLC: netCDF-Java returns 0+0j instead of the NaN+NaNj
     * _FillValue in chunks that were never written, so the same fill had two values (review N6).
     */
    protected boolean complexZeroIsFill() {
        return false;
    }

    /**
     * Rank-0 STRUCTURE variables are read by linear element index, which netCDF-Java takes as an int: refuse
     * positions past 2^31 rather than wrap to another row (review §1e).
     */
    private static int linearIndex(final long index, final String bandName) throws IOException {
        if (index > Integer.MAX_VALUE) {
            throw new IOException("rank-0 STRUCTURE variable " + bandName + " is too large to read by linear index ("
                    + index + " > 2^31-1)");
        }
        return (int) index;
    }
}
