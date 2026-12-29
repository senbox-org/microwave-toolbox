/*
 * Copyright (C) 2025 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.iogdal.biomass;

import eu.esa.sar.commons.io.SARReader;
import eu.esa.sar.commons.io.XMLProductDirectory;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.MetadataAttribute;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.core.datamodel.VirtualBand;
import org.esa.snap.core.dataop.downloadable.XMLSupport;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dataio.gdal.reader.plugins.GTiffDriverProductReaderPlugIn;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.metadata.AbstractMetadataIO;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.util.ZipUtils;
import org.jdom2.Document;
import org.jdom2.Element;
import ucar.ma2.Array;
import ucar.ma2.DataType;
import ucar.nc2.Group;
import ucar.nc2.NetcdfFile;
import ucar.nc2.Variable;

import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.StringTokenizer;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.esa.snap.engine_utilities.datamodel.AbstractMetadata.NO_METADATA_STRING;

/**
 * This class represents a product directory.
 */
public class BiomassProductDirectory extends XMLProductDirectory {

    private static final GTiffDriverProductReaderPlugIn readerPlugin = new GTiffDriverProductReaderPlugIn();
    private final Map<String, ReaderData> bandProductMap = new TreeMap<>();

    // LinkedHashMap (not TreeMap): bands are assigned to source-image planes positionally by
    // iteration order, so that order must match the GeoTIFF band order. The product's declared
    // polarisation order (insertion order here) matches the measurement band order; an
    // alphabetical sort only coincidentally agreed and would silently mislabel polarisations
    // for any non-alphabetical acquisition order.
    private final transient Map<String, String> imgBandMetadataMap = new LinkedHashMap<>();
    private String productName = "";
    private String productType = "";
    private String annotationName = "";
    private File netCDFLUTFile;
    private double firstSampleSlantRangeTime;
    private double lastSampleSlantRangeTime;

    DateFormat biomassDateFormat = ProductData.UTC.createDateFormat("yyyy-MM-dd_HH:mm:ss");

    private final static Double NoDataValue = -9999.0;
    private final static String ABS = "ABS";
    private final static String PHASE = "PHASE";

    public static class ReaderData {
        ProductReader reader;
        Product bandProduct;
    }

    @Override
    public void close() throws IOException {
        super.close();
        for (ReaderData data : bandProductMap.values()) {
            if (data.bandProduct != null) {
                data.bandProduct.dispose();
            }
            data.reader.close();
        }
    }

    public BiomassProductDirectory(final File inputFile) {
        super(inputFile);
    }

    @Override
    protected String getHeaderFileName() {
        if (ZipUtils.isZip(productInputFile)) {
            ZipEntry entry = findInZip(productInputFile, "bio_", ".xml", "", "annot");
            if(entry != null) {
                if(entry.getName().contains("/")) {
                    return entry.getName().substring(entry.getName().indexOf("/") + 1);
                } else {
                    return entry.getName();
                }
            }
        }
        return productInputFile.getName();
    }

    private static ZipEntry findInZip(final File file, final String prefix, final String suffix, final String contains, final String exclude) {
        try (final ZipFile productZip = new ZipFile(file, ZipFile.OPEN_READ)) {

            final Optional<? extends ZipEntry> result = productZip.stream()
                    .filter(ze -> !ze.isDirectory())
                    .filter(ze -> ze.getName().toLowerCase().endsWith(suffix.toLowerCase()))
                    .filter(ze -> ze.getName().toLowerCase().startsWith(prefix.toLowerCase()))
                    .filter(ze -> ze.getName().toLowerCase().contains(contains.toLowerCase()))
                    .filter(ze -> exclude == null || exclude.isEmpty() || !ze.getName().toLowerCase().contains(exclude.toLowerCase()))
                    .findFirst();
            if(result.isPresent()) {
                return result.get();
            }
        } catch (Exception e) {
            SystemUtils.LOG.warning("unable to read zip file " + file + ": " + e.getMessage());
        }
        return null;
    }

    @Override
    protected String getRelativePathToImageFolder() {
        return getRootFolder() + "measurement" + '/';
    }

    protected void addImageFile(final String imgPath, final MetadataElement newRoot) throws IOException {
        final String name = getBandFileNameFromImage(imgPath);
        if ((name.endsWith("tiff"))) {
            try {
                ReaderData data = new ReaderData();
                data.reader = readerPlugin.createReaderInstance();

                if (isCompressed()) {
                    String zipPath = getBaseDir().getAbsolutePath().replace("\\", "/");
                    String entryPath = imgPath;
                    if (entryPath.startsWith(zipPath)) {
                        entryPath = entryPath.substring(zipPath.length());
                    }
                    if (entryPath.startsWith("/")) {
                        entryPath = entryPath.substring(1);
                    }
                    // Use GDAL's virtual file system for zip files
                    String vsizipPath = "/vsizip/" + zipPath + "/" + entryPath;

                    boolean success = false;
                    try {
                        // Try streaming with VSI
                        data.bandProduct = data.reader.readProductNodes(vsizipPath, null);
                        success = true;
                    } catch (Exception e) {
                        // Fallback if VSI fails (e.g. on Windows due to path validation in Java wrapper)
                    }

                    if (!success) {
                        // Extract to temp file
                        data.bandProduct = data.reader.readProductNodes(productDir.getFile(imgPath), null);
                    }
                } else {
                    // Don't gate on InputStream.available(): it is allowed to return 0 for a
                    // perfectly valid file, which would silently drop the band (and the stream
                    // was leaked on the success path). Check the file directly instead.
                    final File imgFile = productDir.getFile(imgPath);
                    if (imgFile == null || !imgFile.exists() || imgFile.length() <= 0) {
                        SystemUtils.LOG.warning("BIOMASS: measurement file missing or empty, skipping: " + imgPath);
                        return;
                    }
                    data.bandProduct = data.reader.readProductNodes(imgFile, null);
                }

                if (data.bandProduct != null) {
                    bandProductMap.put(name.endsWith("phase.tiff") ? PHASE : ABS, data);
                } else {
                    // Both /vsizip and temp-extract paths failed to yield a product.
                    // Without this warning, the user gets a Product with no bands and no clue.
                    SystemUtils.LOG.warning("BIOMASS: failed to load measurement file '" + imgPath +
                            "' — band will be missing from the product.");
                }

            } catch (Exception e) {
                throw new IOException(imgPath + " failed to open: " + e.getMessage(), e);
            }
        }
    }

    @Override
    protected void addBands(final Product product) {

        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        int cnt = 0;
        for (String bandMetaName : imgBandMetadataMap.keySet()) {
            final MetadataElement bandMetadata = absRoot.getElement(bandMetaName);
            final String swath = bandMetadata.getAttributeString(AbstractMetadata.swath);
            final String pol = bandMetadata.getAttributeString(AbstractMetadata.polarization);
            final int width = bandMetadata.getAttributeInt(AbstractMetadata.num_samples_per_line);
            final int height = bandMetadata.getAttributeInt(AbstractMetadata.num_output_lines);

            String suffix = pol; //swath + '_' + pol;
            String bandName;

            if (isSLC()) {
                ReaderData absReaderData = bandProductMap.get(ABS);
                ReaderData phaseReaderData = bandProductMap.get(PHASE);
                if (absReaderData == null || phaseReaderData == null) {
                    SystemUtils.LOG.warning("BIOMASS: SLC product missing ABS or PHASE source; " +
                            "skipping band for '" + bandMetaName + "'.");
                    continue;
                }
                if (absReaderData.bandProduct.getNumBands() <= cnt ||
                        phaseReaderData.bandProduct.getNumBands() <= cnt) {
                    SystemUtils.LOG.warning("BIOMASS: ABS / PHASE band counts disagree at index " + cnt +
                            " (abs=" + absReaderData.bandProduct.getNumBands() +
                            ", phase=" + phaseReaderData.bandProduct.getNumBands() +
                            "); skipping '" + bandMetaName + "'.");
                    continue;
                }
                Band absBand = absReaderData.bandProduct.getBandAt(cnt);
                Band phaseBand = phaseReaderData.bandProduct.getBandAt(cnt);

                bandName = "Amplitude" + '_' + suffix;
                final Band newAbsBand = new Band(bandName, absBand.getDataType(), width, height);
                newAbsBand.setUnit(Unit.AMPLITUDE);
                newAbsBand.setNoDataValueUsed(true);
                newAbsBand.setNoDataValue(NoDataValue);
                newAbsBand.setSourceImage(absBand.getSourceImage());

                product.addBand(newAbsBand);
                AbstractMetadata.addBandToBandMap(bandMetadata, bandName);

                bandName = "Phase" + '_' + suffix;
                final Band newPhaseBand = new Band(bandName, phaseBand.getDataType(), width, height);
                newPhaseBand.setUnit(Unit.PHASE);
                newPhaseBand.setNoDataValueUsed(true);
                newPhaseBand.setNoDataValue(NoDataValue);
                newPhaseBand.setSourceImage(phaseBand.getSourceImage());

                product.addBand(newPhaseBand);
                AbstractMetadata.addBandToBandMap(bandMetadata, bandName);

                createVirtualIBand(product, newAbsBand, newPhaseBand, '_' + suffix);
                createVirtualQBand(product, newAbsBand, newPhaseBand, '_' + suffix);
                SARReader.createVirtualIntensityBand(product, newAbsBand, '_' + suffix);

            } else {

                ReaderData absReaderData = bandProductMap.get(ABS);
                if (absReaderData == null) {
                    SystemUtils.LOG.warning("BIOMASS: DGM product missing ABS source; " +
                            "skipping band for '" + bandMetaName + "'.");
                    continue;
                }
                if (absReaderData.bandProduct.getNumBands() <= cnt) {
                    SystemUtils.LOG.warning("BIOMASS: ABS band count (" +
                            absReaderData.bandProduct.getNumBands() + ") is fewer than the number of " +
                            "polarisation metadata entries; skipping '" + bandMetaName + "' at index " + cnt + ".");
                    continue;
                }
                Band absBand = absReaderData.bandProduct.getBandAt(cnt);
                bandName = "Amplitude" + '_' + suffix;
                final Band newAbsBand = new Band(bandName, absBand.getDataType(), width, height);
                newAbsBand.setUnit(Unit.AMPLITUDE);
                newAbsBand.setNoDataValueUsed(true);
                newAbsBand.setNoDataValue(NoDataValue);
                newAbsBand.setSourceImage(absBand.getSourceImage());
                product.addBand(newAbsBand);
                AbstractMetadata.addBandToBandMap(bandMetadata, bandName);

                SARReader.createVirtualIntensityBand(product, newAbsBand, '_' + suffix);
            }
            ++cnt;
        }
    }

    public static Band createVirtualIBand(final Product product, final Band newAbsBand, final Band newPhaseBand, final String suffix) {
        return createVirtualComplexComponent(product, newAbsBand, newPhaseBand, suffix, true);
    }

    public static Band createVirtualQBand(final Product product, final Band newAbsBand, final Band newPhaseBand, final String suffix) {
        return createVirtualComplexComponent(product, newAbsBand, newPhaseBand, suffix, false);
    }

    /**
     * Build a virtual {@code i} or {@code q} band from the amplitude/phase pair. The
     * expression guards on both the amplitude AND phase no-data values so a valid
     * amplitude paired with a no-data phase (or vice versa) still yields no-data,
     * not a numerically-valid-but-meaningless complex value.
     */
    private static Band createVirtualComplexComponent(final Product product, final Band newAbsBand,
                                                      final Band newPhaseBand, final String suffix,
                                                      final boolean realPart) {
        final String absBandName = newAbsBand.getName();
        final String phaseBandName = newPhaseBand.getName();
        final double absNoData = newAbsBand.getNoDataValue();
        final double phaseNoData = newPhaseBand.getNoDataValue();
        final String trig = realPart ? "cos" : "sin";
        final String expression =
                "(" + absBandName + " == " + absNoData + " || " + phaseBandName + " == " + phaseNoData + ")" +
                " ? " + absNoData + " : " + absBandName + " * " + trig + "(" + phaseBandName + ")";

        final String name = (realPart ? "i" : "q") + suffix;
        final VirtualBand virtBand = new VirtualBand(name,
                ProductData.TYPE_FLOAT32,
                newAbsBand.getRasterWidth(),
                newAbsBand.getRasterHeight(),
                expression);
        virtBand.setUnit(realPart ? Unit.REAL : Unit.IMAGINARY);
        virtBand.setDescription((realPart ? "Real" : "Imaginary") + " from complex data");
        virtBand.setNoDataValueUsed(true);
        virtBand.setNoDataValue(absNoData);

        if (newAbsBand.getGeoCoding() != product.getSceneGeoCoding()) {
            virtBand.setGeoCoding(newAbsBand.getGeoCoding());
        }

        product.addBand(virtBand);
        return virtBand;
    }

    @Override
    protected void addAbstractedMetadataHeader(final MetadataElement root) throws IOException {

        final MetadataElement absRoot = AbstractMetadata.addAbstractedMetadataHeader(root);
        final MetadataElement origProdRoot = AbstractMetadata.addOriginalProductMetadata(root);

        final MetadataElement EarthObservation = origProdRoot.getElement("EarthObservation");
        MetadataElement metaDataProperty = EarthObservation.getElement("metaDataProperty");
        MetadataElement EarthObservationMetaData = metaDataProperty.getElement("EarthObservationMetaData");

        productName = EarthObservationMetaData.getAttributeString("identifier");
        productType = EarthObservationMetaData.getAttributeString("productType");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT, productName);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.MISSION, "BIOMASS");

        MetadataElement procedure = EarthObservation.getElement("procedure");
        MetadataElement EarthObservationEquipment = procedure.getElement("EarthObservationEquipment");
        MetadataElement sensor = EarthObservationEquipment.getElement("sensor");
        MetadataElement Sensor = sensor.getElement("Sensor");
        MetadataElement operationalMode = Sensor.getElement("operationalMode");
        MetadataElement swathIdentifier = Sensor.getElement("swathIdentifier");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ACQUISITION_MODE, operationalMode.getAttributeString("operationalMode"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SWATH, swathIdentifier.getAttributeString("swathIdentifier"));

        setSLC(!productType.contains("DGM"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SAMPLE_TYPE, isSLC() ? "COMPLEX" : "DETECTED");
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.srgr_flag, isSLC() ? 0 : 1);

        MetadataElement acquisitionParameters = EarthObservationEquipment.getElement("acquisitionParameters");
        MetadataElement Acquisition = acquisitionParameters.getElement("Acquisition");

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PASS, Acquisition.getAttributeString("orbitDirection"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.antenna_pointing, Acquisition.getAttributeString("antennaLookDirection").toLowerCase());
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.REL_ORBIT, Acquisition.getAttributeInt("orbitNumber"));
        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.SPH_DESCRIPTOR, Acquisition.getAttributeString("missionPhase"));

        String polarizations = Acquisition.getAttributeString("polarisationChannels");
        setPolarizations(absRoot, polarizations);

        // get metadata for each band
        addBandAbstractedMetadata(absRoot, origProdRoot);
    }

    private static void setPolarizations(MetadataElement absRoot, String polarizations) {
        StringTokenizer st = new StringTokenizer(polarizations, ",");
        int cnt = 1;
        while (st.hasMoreTokens()) {
            String pol = st.nextToken().trim();
            if (cnt == 1) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds1_tx_rx_polar, pol);
            } else if (cnt == 2) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds2_tx_rx_polar, pol);
            } else if (cnt == 3) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds3_tx_rx_polar, pol);
            } else if (cnt == 4) {
                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.mds4_tx_rx_polar, pol);
            }
            ++cnt;
        }
    }

    static boolean isAtOrUnder(final String file, final String path) {
        final String folder = path.endsWith("/") ? path : path + '/';
        return file.equals(path) || file.startsWith(folder);
    }

    @Override
    public boolean exists(final String path) {
        boolean found = getProductDir().exists(path);
        if(!found) {
            try {
                String[] files = productDir.listAllFiles();
                for (String file : files) {
                    // a folder: "annotation" matched "annotation_primary/..." too, so STA never read its primary
                    if (isAtOrUnder(file, path)) {
                        found = true;
                        break;
                    }
                }
            } catch (Exception ignored) {}
        }
        return found;
    }

    private void addBandAbstractedMetadata(final MetadataElement absRoot,
                                           final MetadataElement origProdRoot) throws IOException {

        final boolean isL1c = isL1C(origProdRoot);

        this.annotationName = "annotation";
        String annotFolder = getRootFolder() + annotationName;
        if(!exists(annotFolder)) {
            this.annotationName = "annotation_primary";
            annotFolder = getRootFolder() + annotationName;
        }

        MetadataElement annotationElement = origProdRoot.getElement(annotationName);
        if (annotationElement == null) {
            annotationElement = new MetadataElement(annotationName);
            origProdRoot.addElement(annotationElement);
        }

        boolean commonMetadataRetrieved = false;

        final String[] filenames = listFiles(annotFolder);
        if (filenames != null) {
            for (String metadataFile : filenames) {
                if(!metadataFile.endsWith(".xml")) {
                    continue;
                }
                final Document xmlDoc;
                try (final InputStream is = getInputStream(annotFolder + '/' + metadataFile)) {
                    xmlDoc = XMLSupport.LoadXML(is);
                }
                final Element rootElement = xmlDoc.getRootElement();
                final MetadataElement nameElem = new MetadataElement(metadataFile);
                annotationElement.addElement(nameElem);
                AbstractMetadataIO.AddXMLMetadata(rootElement, nameElem);

                if (!isL1c) {
                    commonMetadataRetrieved = addBandMetadata(absRoot, nameElem, metadataFile, commonMetadataRetrieved);
                }
            }

            netCDFLUTFile = findNetCDFLUTFile(filenames, annotFolder);
        }

        // coregistered
        String coregAnnotationName = "annotation_coregistered";
        String coregAnnotFolder = getRootFolder() + coregAnnotationName;
        if(exists(coregAnnotFolder)) {
            MetadataElement coregAnnotationElement = origProdRoot.getElement(coregAnnotationName);
            if (coregAnnotationElement == null) {
                coregAnnotationElement = new MetadataElement(coregAnnotationName);
                origProdRoot.addElement(coregAnnotationElement);
            }

            final String[] coregFilenames = listFiles(coregAnnotFolder);
            if (coregFilenames != null) {
                for (String metadataFile : coregFilenames) {
                    if (!metadataFile.endsWith(".xml")) {
                        continue;
                    }
                    final Document xmlDoc;
                    try (final InputStream is = getInputStream(coregAnnotFolder + '/' + metadataFile)) {
                        xmlDoc = XMLSupport.LoadXML(is);
                    }
                    final Element rootElement = xmlDoc.getRootElement();
                    final MetadataElement nameElem = new MetadataElement(metadataFile);
                    coregAnnotationElement.addElement(nameElem);
                    AbstractMetadataIO.AddXMLMetadata(rootElement, nameElem);

                    if (isL1c) {
                        commonMetadataRetrieved = addBandMetadata(absRoot, nameElem, metadataFile, commonMetadataRetrieved);
                    }
                }
            }

            if(netCDFLUTFile == null) {
                netCDFLUTFile = findNetCDFLUTFile(coregFilenames, coregAnnotFolder);
            }
        }

        AbstractMetadata.setAttribute(absRoot, AbstractMetadata.bistatic_correction_applied, 1);

        // Sidecar auxiliary annotation files. These are present in some L1 product layouts
        // (per the BIOMASS L1 PFD) and are crucial for downstream consumers — RFI in
        // particular, because P-band is heavily contaminated by terrestrial RFI and the
        // suppression flags drive what pixels are usable. Each method silently no-ops if
        // its folder doesn't exist; that's the right behaviour for older/simpler products.
        addCalibrationAuxAnnotation(origProdRoot);
        addNoiseAuxAnnotation(origProdRoot);
        addRFIAuxAnnotation(origProdRoot);

        cleanMetadata(origProdRoot);
    }

    /** Read radiometric-calibration LUT XML files from {@code annotation/calibration/}
     *  (and the {@code annotation_*} variants) and attach them under {@code calibration}. */
    private void addCalibrationAuxAnnotation(final MetadataElement origProdRoot) throws IOException {
        addAuxAnnotationFolder(origProdRoot, "calibration", "calibration");
    }

    /** Read noise (NESZ) annotation XML files from {@code annotation/noise/} and attach
     *  them under {@code noise}. */
    private void addNoiseAuxAnnotation(final MetadataElement origProdRoot) throws IOException {
        addAuxAnnotationFolder(origProdRoot, "noise", "noise");
    }

    /** Read RFI detection / suppression annotation XML files from {@code annotation/rfi/}
     *  and attach them under {@code rfi}. P-band only — silently absent on most other
     *  missions. */
    private void addRFIAuxAnnotation(final MetadataElement origProdRoot) throws IOException {
        addAuxAnnotationFolder(origProdRoot, "rfi", "rfi");
    }

    /**
     * Generic auxiliary-annotation loader: scans every plausible annotation folder layout
     * (the active {@code annotationName} plus {@code annotation_coregistered}) for a
     * named subfolder, reads every XML file there, and dumps each one as a nested
     * {@link MetadataElement} under {@code origProdRoot/<containerName>}. Mirrors the
     * pattern used by the Sentinel-1 reader.
     *
     * @param origProdRoot   original-metadata root
     * @param subFolder      subfolder under each annotation root (e.g. {@code "calibration"})
     * @param containerName  element name to use under {@code origProdRoot}
     */
    private void addAuxAnnotationFolder(final MetadataElement origProdRoot,
                                        final String subFolder, final String containerName) throws IOException {
        // Candidate paths in priority order. Any/all may exist; we merge into one container.
        final java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        if (annotationName != null) {
            candidates.add(getRootFolder() + annotationName + '/' + subFolder);
        }
        candidates.add(getRootFolder() + "annotation/" + subFolder);
        candidates.add(getRootFolder() + "annotation_primary/" + subFolder);
        candidates.add(getRootFolder() + "annotation_coregistered/" + subFolder);

        MetadataElement container = null;
        for (final String folder : candidates) {
            if (!exists(folder)) continue;
            final String[] filenames = listFiles(folder);
            if (filenames == null || filenames.length == 0) continue;

            if (container == null) {
                container = origProdRoot.getElement(containerName);
                if (container == null) {
                    container = new MetadataElement(containerName);
                    origProdRoot.addElement(container);
                }
            }

            for (final String metadataFile : filenames) {
                if (!metadataFile.toLowerCase().endsWith(".xml")) continue;
                final String elemName = container.containsElement(metadataFile)
                        ? metadataFile + '_' + System.identityHashCode(metadataFile) : metadataFile;
                try (final InputStream is = getInputStream(folder + '/' + metadataFile)) {
                    final Document xmlDoc = XMLSupport.LoadXML(is);
                    final Element rootElement = xmlDoc.getRootElement();
                    final MetadataElement nameElem = new MetadataElement(elemName);
                    container.addElement(nameElem);
                    AbstractMetadataIO.AddXMLMetadata(rootElement, nameElem);
                } catch (Exception e) {
                    SystemUtils.LOG.warning("BIOMASS: failed to parse " + containerName +
                            " annotation '" + folder + '/' + metadataFile + "': " + e.getMessage());
                }
            }
        }
    }

    private void cleanMetadata(final MetadataElement root) {
        if (root.getName().matches(".*[^a-zA-Z0-9_].*")) {
            root.setName(root.getName().replaceAll("[^a-zA-Z0-9_]", "_"));
        }

        MetadataElement[] elems = root.getElements();
        for(MetadataElement elem : elems) {
            cleanMetadata(elem);
        }

        MetadataAttribute[] attribs = root.getAttributes();
        for(MetadataAttribute attrib : attribs) {
            if (attrib.getName().matches(".*[^a-zA-Z0-9_].*")) {
                attrib.setName(attrib.getName().replaceAll("[^a-zA-Z0-9_]", "_"));
            }
        }

//        MetadataElement parent = root.getParentElement();
//        if (parent != null) {
//            for (MetadataAttribute attrib : root.getAttributes()) {
//                MetadataAttribute newAttrib = attrib.createDeepClone();
//                newAttrib.setName(root.getName() + "_" + attrib.getName());
//                parent.addAttribute(newAttrib);
//            }
//            parent.removeElement(root);
//        }
    }

    private boolean isL1C(final MetadataElement origProdRoot) {

        final MetadataElement EarthObservation = origProdRoot.getElement("EarthObservation");
        final MetadataElement metaDataProperty = EarthObservation.getElement("metaDataProperty");
        final MetadataElement EarthObservationMetaData = metaDataProperty.getElement("EarthObservationMetaData");
        final MetadataElement processing = EarthObservationMetaData.getElement("processing");
        final MetadataElement processingInformation = processing.getElement("ProcessingInformation");
        final String processingLevel = processingInformation.getAttributeString("processingLevel");
        return (processingLevel.toLowerCase().contains("l1c"));
    }

    private boolean addBandMetadata(MetadataElement absRoot, final MetadataElement nameElem,
                                    final String metadataFile, final boolean commonMetadataRetrieved) throws IOException {

        final MetadataElement mainAnnotation = nameElem.getElement("mainAnnotation");
        final MetadataElement acquisitionInformation = mainAnnotation.getElement("acquisitionInformation");
        final MetadataElement sarImage = mainAnnotation.getElement("sarImage");
        final MetadataElement processingParameters = mainAnnotation.getElement("processingParameters");
        final MetadataElement instrumentParameters = mainAnnotation.getElement("instrumentParameters");

        boolean commonMetadataAvailable = false;
        if (!commonMetadataRetrieved) {
            // these should be the same for all swaths
            // set to absRoot

            // acquisitionInformation
            productType = acquisitionInformation.getAttributeString("productType");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PRODUCT_TYPE, productType);

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ABS_ORBIT,
                    acquisitionInformation.getAttributeInt("absoluteOrbitNumber"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.REL_ORBIT,
                    acquisitionInformation.getAttributeInt("relativeOrbitNumber"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.CYCLE,
                    acquisitionInformation.getAttributeInt("majorCycleId"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.data_take_id,
                    acquisitionInformation.getAttributeInt("dataTakeId"));

            // sarImage
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_output_lines,
                    sarImage.getAttributeInt("numberOfLines"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.num_samples_per_line,
                    sarImage.getAttributeInt("numberOfSamples"));

            final MetadataElement firstSampleSlantRangeTimeElem = sarImage.getElement("firstSampleSlantRangeTime");
            final MetadataElement lastSampleSlantRangeTimeElem = sarImage.getElement("lastSampleSlantRangeTime");
            firstSampleSlantRangeTime = firstSampleSlantRangeTimeElem.getAttributeDouble("firstSampleSlantRangeTime");
            lastSampleSlantRangeTime = lastSampleSlantRangeTimeElem.getAttributeDouble("lastSampleSlantRangeTime");

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.slant_range_to_first_pixel,
                    firstSampleSlantRangeTime * Constants.halfLightSpeed);

            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.first_line_time,
                    getTime(sarImage, "firstLineAzimuthTime", biomassDateFormat));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.last_line_time,
                    getTime(sarImage, "lastLineAzimuthTime", biomassDateFormat));

            final MetadataElement rangePixelSpacing = sarImage.getElement("rangePixelSpacing");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_spacing,
                    rangePixelSpacing.getAttributeDouble("rangePixelSpacing"));
            final MetadataElement azimuthPixelSpacing = sarImage.getElement("azimuthPixelSpacing");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_spacing,
                    azimuthPixelSpacing.getAttributeDouble("azimuthPixelSpacing"));

            final MetadataElement azimuthTimeInterval = sarImage.getElement("azimuthTimeInterval");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.line_time_interval,
                    azimuthTimeInterval.getAttributeDouble("azimuthTimeInterval"));

            // processingParameters
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.ProcessingSystemIdentifier,
                    processingParameters.getAttributeString("processorVersion"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.PROC_TIME,
                    getTime(processingParameters, "productGenerationTime", biomassDateFormat));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.VECTOR_SOURCE,
                    processingParameters.getAttributeString("orbitSource"));

            final MetadataElement rangeProcessingParameters = processingParameters.getElement("rangeProcessingParameters");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_window_type,
                    rangeProcessingParameters.getAttributeString("windowType"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_window_coefficient,
                    rangeProcessingParameters.getAttributeDouble("windowCoefficient"));
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_looks,
                    rangeProcessingParameters.getAttributeDouble("numberOfLooks"));
            final MetadataElement rangeTotalBandwidth = rangeProcessingParameters.getElement("totalBandwidth");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_bandwidth,
                    rangeTotalBandwidth.getAttributeDouble("totalBandwidth") / Constants.oneMillion);

            final MetadataElement azimuthProcessingParameters = processingParameters.getElement("azimuthProcessingParameters");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_looks,
                    azimuthProcessingParameters.getAttributeDouble("numberOfLooks"));
            final MetadataElement azimuthTotalBandwidth = azimuthProcessingParameters.getElement("totalBandwidth");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.azimuth_bandwidth,
                    azimuthTotalBandwidth.getAttributeDouble("totalBandwidth"));

            // instrumentParameters
            final MetadataElement radarCarrierFrequency = instrumentParameters.getElement("radarCarrierFrequency");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.radar_frequency,
                    radarCarrierFrequency.getAttributeDouble("radarCarrierFrequency") / Constants.oneMillion);

            final MetadataElement prfList = instrumentParameters.getElement("prfList");
            final MetadataElement prf = prfList.getElement("prf");
            final MetadataElement value = prf.getElement("value");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.pulse_repetition_frequency,
                    value.getAttributeDouble("value"));

            MetadataElement rangeTimeIntervalElem = sarImage.getElement("rangeTimeInterval");
            double rangeTimeInterval = rangeTimeIntervalElem.getAttributeDouble("rangeTimeInterval");
            AbstractMetadata.setAttribute(absRoot, AbstractMetadata.range_sampling_rate,
                    (1.0/rangeTimeInterval) / Constants.oneMillion);

            readOrbitStateVectors(absRoot);

            final MetadataElement rangeCoordinateConversion = sarImage.getElement("rangeCoordinateConversion");
            addSRGRCoefficients(absRoot, rangeCoordinateConversion);

            final MetadataElement dopplerParameters = mainAnnotation.getElement("dopplerParameters");
            addDopplerCentroidCoefficients(absRoot, dopplerParameters);

            commonMetadataAvailable = true;
        }

        final MetadataElement polarisationList = acquisitionInformation.getElement("polarisationList");
        final String swath = acquisitionInformation.getAttributeString("swath");

        for(MetadataAttribute attrib : polarisationList.getAttributes()) {
            if (!attrib.getName().equals("polarisation")) {
                continue;
            }

            final String pol = attrib.getData().getElemString();
            final ProductData.UTC startTime = getTime(sarImage, "firstLineAzimuthTime", biomassDateFormat);
            final ProductData.UTC stopTime = getTime(sarImage, "lastLineAzimuthTime", biomassDateFormat);

            final String bandRootName = AbstractMetadata.BAND_PREFIX + swath + '_' + pol;
            final MetadataElement bandAbsRoot = AbstractMetadata.addBandAbstractedMetadata(absRoot, bandRootName);
            final String imgName = metadataFile.substring(0, metadataFile.lastIndexOf("_annot"));
            imgBandMetadataMap.put(bandRootName, imgName);

            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.SWATH, swath);
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.polarization, pol);
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.annotation, metadataFile);
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.first_line_time, startTime);
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.last_line_time, stopTime);

            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.num_samples_per_line,
                    sarImage.getAttributeInt("numberOfSamples"));
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.num_output_lines,
                    sarImage.getAttributeInt("numberOfLines"));

            final MetadataElement azimuthTimeInterval = sarImage.getElement("azimuthTimeInterval");
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.line_time_interval,
                    azimuthTimeInterval.getAttributeDouble("azimuthTimeInterval"));
            AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.SAMPLE_TYPE, isSLC() ? "COMPLEX" : "DETECTED");

            final MetadataElement radiometricCalibration = mainAnnotation.getElement("radiometricCalibration");
            final MetadataElement absoluteCalibrationConstantList = radiometricCalibration.getElement("absoluteCalibrationConstantList");
            for(MetadataElement absCalibConst : absoluteCalibrationConstantList.getElements()) {
                final String polarisation = absCalibConst.getAttributeString("polarisation");
                if(pol.equals(polarisation)) {
                    AbstractMetadata.setAttribute(bandAbsRoot, AbstractMetadata.calibration_factor,
                            absCalibConst.getAttributeDouble("absoluteCalibrationConstant", AbstractMetadata.NO_METADATA));
                }
            }

            // Aux annotation extraction (calibration / noise / RFI) is done once per
            // product in addAbstractedMetadataHeader, not per polarisation — see
            // addCalibrationAuxAnnotation / addNoiseAuxAnnotation / addRFIAuxAnnotation.
        }
        return commonMetadataAvailable;
    }

    private File findNetCDFLUTFile(final String[] filenames, final String annotFolder) throws IOException {
        for (String metadataFile : filenames) {
            if (metadataFile.endsWith(".nc")) { // netcdf annotations
                return getFile(annotFolder + '/' + metadataFile);
            }
        }
        return null;
    }

    private List<Variable> readNetCDFLUT(final NetcdfFile netcdfFile) {
        final List<Variable> rasters = new ArrayList<>();
        if (netcdfFile != null) {

            List<Group> groups = netcdfFile.getRootGroup().getGroups();
            for(Group group : groups) {
                final List<Variable> variables = group.getVariables();
                for (Variable variable : variables) {
                    final int rank = variable.getRank();
                    if (rank >= 2) {
                        rasters.add(variable);
                    }
                }
            }
        }
        return rasters;
    }

    private void readOrbitStateVectors(final MetadataElement absRoot) throws IOException {

        String navFolder = getRootFolder() + annotationName + "/navigation";
        if (!exists(navFolder)) {
            navFolder = getRootFolder() + "annotation_coregistered/navigation";
            if (!exists(navFolder)) {
                navFolder = getRootFolder() + "annotation_primary/navigation";
            }
        }
        if (!exists(navFolder)) {
            // Nothing to read; product had no navigation/ directory in any expected layout.
            return;
        }

        final String[] filenames = listFiles(navFolder);
        if (filenames != null) {
            int orbitVectorCount = 1;
            for (String metadataFile : filenames) {
                if (!metadataFile.endsWith("_orb.xml")) {
                    continue;
                }
                final Document xmlDoc;
                try (final InputStream is = getInputStream(navFolder + '/' + metadataFile)) {
                    xmlDoc = XMLSupport.LoadXML(is);
                }
                final Element rootElement = xmlDoc.getRootElement();
                final MetadataElement orbRoot = new MetadataElement(metadataFile);
                AbstractMetadataIO.AddXMLMetadata(rootElement, orbRoot);
                MetadataElement fileElem = orbRoot.getElement("Earth_Observation_File");
                MetadataElement dataBlock = fileElem.getElement("Data_Block");
                MetadataElement orbitList = dataBlock.getElement("List_of_OSVs");

                orbitVectorCount = addOrbitStateVectors(absRoot, orbitList, orbitVectorCount);
            }
        }
    }

    private int addOrbitStateVectors(final MetadataElement absRoot, final MetadataElement orbitList, int startCount) {
        final MetadataElement orbitVectorListElem = absRoot.getElement(AbstractMetadata.orbit_state_vectors);

        final MetadataElement[] stateVectorElems = orbitList.getElements();
        for (int i = 0; i < stateVectorElems.length; ++i) {
            addVector(AbstractMetadata.orbit_vector, orbitVectorListElem, stateVectorElems[i], startCount + i);
        }

        // set state vector time from the first vector of the first file
        if (startCount == 1 && stateVectorElems.length > 0) {
             if (absRoot.getAttributeUTC(AbstractMetadata.STATE_VECTOR_TIME, AbstractMetadata.NO_METADATA_UTC).
                equalElems(AbstractMetadata.NO_METADATA_UTC)) {

                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.STATE_VECTOR_TIME,
                                          getTime(stateVectorElems[0], "UTC", biomassDateFormat));
            }
        }
        return startCount + stateVectorElems.length;
    }

    private void addVector(final String name, final MetadataElement orbitVectorListElem,
                                  final MetadataElement orbitElem, final int num) {
        final MetadataElement orbitVectorElem = new MetadataElement(name + num);

        MetadataElement xElem = orbitElem.getElement("X");
        MetadataElement yElem = orbitElem.getElement("Y");
        MetadataElement zElem = orbitElem.getElement("Z");
        MetadataElement vxElem = orbitElem.getElement("VX");
        MetadataElement vyElem = orbitElem.getElement("VY");
        MetadataElement vzElem = orbitElem.getElement("VZ");

        orbitVectorElem.setAttributeUTC(AbstractMetadata.orbit_vector_time,
                                        getTime(orbitElem, "UTC", biomassDateFormat));

        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_pos,
                xElem.getAttributeDouble("X", 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_pos,
                yElem.getAttributeDouble("Y", 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_pos,
                zElem.getAttributeDouble("Z", 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_x_vel,
                vxElem.getAttributeDouble("VX", 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_y_vel,
                vyElem.getAttributeDouble("VY", 0));
        orbitVectorElem.setAttributeDouble(AbstractMetadata.orbit_vector_z_vel,
                vzElem.getAttributeDouble("VZ", 0));

        orbitVectorListElem.addElement(orbitVectorElem);
    }

    private void addSRGRCoefficients(final MetadataElement absRoot, final MetadataElement rangeCoordinateConversion) {

        int count = 0;
        if (rangeCoordinateConversion != null) {
            count = rangeCoordinateConversion.getAttributeInt("count", 0);
        }
        if (count < 1) { // one annotated polynomial is authoritative (was < 2: replaced by a spherical-Earth fit)
            calculateAndAddSRGRCoefficients(absRoot);
            return;
        }

        final MetadataElement[] coordinateConversionList = rangeCoordinateConversion.getElements();
        if (coordinateConversionList == null) return;

        final MetadataElement srgrCoefficientsElem = absRoot.getElement(AbstractMetadata.srgr_coefficients);

        int listCnt = 1;
        for (MetadataElement elem : coordinateConversionList) {
            final MetadataElement srgrListElem = new MetadataElement(AbstractMetadata.srgr_coef_list + '.' + listCnt);
            srgrCoefficientsElem.addElement(srgrListElem);
            ++listCnt;

            final ProductData.UTC utcTime = getTime(elem, "azimuthTime", biomassDateFormat);
            srgrListElem.setAttributeUTC(AbstractMetadata.srgr_coef_time, utcTime);

            final double grOrigin = elem.getElement("gr0").getAttributeDouble("gr0", 0);
            AbstractMetadata.addAbstractedAttribute(srgrListElem, AbstractMetadata.ground_range_origin,
                                                    ProductData.TYPE_FLOAT64, "m", "Ground Range Origin");
            AbstractMetadata.setAttribute(srgrListElem, AbstractMetadata.ground_range_origin, grOrigin);

            final String coeffStr = elem.getElement("groundToSlantCoefficients").
                    getAttributeString("groundToSlantCoefficients", "");
            if (!coeffStr.isEmpty()) {
                final double[] coeffs = srgrCoefficientsInMetres(coeffStr);
                int cnt = 1;
                for (double coefValue : coeffs) {

                    final MetadataElement coefElem = new MetadataElement(AbstractMetadata.coefficient + '.' + cnt);
                    srgrListElem.addElement(coefElem);
                    ++cnt;
                    AbstractMetadata.addAbstractedAttribute(coefElem, AbstractMetadata.srgr_coef,
                                                            ProductData.TYPE_FLOAT64, "", "SRGR Coefficient");
                    AbstractMetadata.setAttribute(coefElem, AbstractMetadata.srgr_coef, coefValue);
                }
            }
        }
    }

    /**
     * BIOMASS groundToSlantCoefficients give the two-way slant range TIME (s) as a polynomial of ground range (m):
     * c0 equals firstSampleSlantRangeTime. SNAP's srgr_coef give slant range in metres, so the coefficients are
     * scaled by c/2 (review B30: they were copied as they are, a ~5 mm slant range). Values already in metres
     * (c0 of hundreds of km) are kept.
     */
    static double[] srgrCoefficientsInMetres(final String coeffStr) {
        final double[] c = parseCoefficients(coeffStr);
        if (c.length > 0 && Math.abs(c[0]) < 1.0) {
            for (int i = 0; i < c.length; i++) {
                c[i] *= Constants.halfLightSpeed;
            }
        }
        return c;
    }

    static double[] parseCoefficients(final String coeffStr) {
        final StringTokenizer st = new StringTokenizer(coeffStr);
        final double[] c = new double[st.countTokens()];
        for (int i = 0; i < c.length; i++) {
            c[i] = Double.parseDouble(st.nextToken());
        }
        return c;
    }

    private void calculateAndAddSRGRCoefficients(final MetadataElement absRoot) {
        final MetadataElement srgrCoefficientsElem = absRoot.getElement(AbstractMetadata.srgr_coefficients);
        final MetadataElement orbitVectorListElem = absRoot.getElement(AbstractMetadata.orbit_state_vectors);

        if (orbitVectorListElem == null || orbitVectorListElem.getNumElements() == 0) {
            return;
        }

        final ProductData.UTC startTime = absRoot.getAttributeUTC(AbstractMetadata.first_line_time);
        final ProductData.UTC endTime = absRoot.getAttributeUTC(AbstractMetadata.last_line_time);

        if (startTime == null || endTime == null) {
            return;
        }

        final double tStart = startTime.getMJD();
        final double tEnd = endTime.getMJD();
        final double buffer = 10.0 / (24.0 * 3600.0); // 10 seconds

        int listCnt = 1;
        for (MetadataElement orbitElem : orbitVectorListElem.getElements()) {
            final ProductData.UTC time = orbitElem.getAttributeUTC(AbstractMetadata.orbit_vector_time);
            if (time.getMJD() < tStart - buffer || time.getMJD() > tEnd + buffer) {
                continue;
            }

            final double x = orbitElem.getAttributeDouble(AbstractMetadata.orbit_vector_x_pos);
            final double y = orbitElem.getAttributeDouble(AbstractMetadata.orbit_vector_y_pos);
            final double z = orbitElem.getAttributeDouble(AbstractMetadata.orbit_vector_z_pos);
            final double satRadius = Math.sqrt(x * x + y * y + z * z);

            final double a = 6378137.0; // WGS84 semi-major axis
            final double b = 6356752.314245; // WGS84 semi-minor axis
            final double f = (a - b) / a;
            final double e2 = f * (2.0 - f);

            // Iterative calculation of Geodetic Latitude for accurate Earth Radius (N)
            final double p = Math.sqrt(x * x + y * y);
            double phi = Math.atan2(z, p); // Initial guess (Geocentric)
            double N = a;
            for (int k = 0; k < 5; k++) {
                final double sinPhi = Math.sin(phi);
                N = a / Math.sqrt(1.0 - e2 * sinPhi * sinPhi);
                final double h = p / Math.cos(phi) - N;
                phi = Math.atan2(z, p * (1.0 - e2 * N / (N + h)));
            }
            final double earthRadius = N;

            final double srStart = firstSampleSlantRangeTime * Constants.halfLightSpeed;
            final double srEnd = lastSampleSlantRangeTime * Constants.halfLightSpeed;

            final int numPoints = 100;
            final double[] groundRanges = new double[numPoints];
            final double[] slantRanges = new double[numPoints];

            // Calculate Ground Range Origin (at srStart)
            double cosGamma0 = (satRadius * satRadius + earthRadius * earthRadius - srStart * srStart) / (2 * satRadius * earthRadius);
            cosGamma0 = Math.max(-1.0, Math.min(1.0, cosGamma0));
            final double gamma0 = Math.acos(cosGamma0);
            final double grOrigin = earthRadius * gamma0;

            for (int i = 0; i < numPoints; i++) {
                final double sr = srStart + (srEnd - srStart) * i / (numPoints - 1);
                double cosGamma = (satRadius * satRadius + earthRadius * earthRadius - sr * sr) / (2 * satRadius * earthRadius);
                cosGamma = Math.max(-1.0, Math.min(1.0, cosGamma));
                final double gamma = Math.acos(cosGamma);
                final double gr = earthRadius * gamma;

                groundRanges[i] = gr - grOrigin;
                slantRanges[i] = sr;
            }

            // Normalize ground ranges for numerical stability during fitting
            final double maxGR = groundRanges[numPoints - 1];
            final double scale = (maxGR > 1e-6) ? 1.0 / maxGR : 1.0;
            final double[] scaledGroundRanges = new double[numPoints];
            for (int i = 0; i < numPoints; i++) {
                scaledGroundRanges[i] = groundRanges[i] * scale;
            }

            final double[] scaledCoeffs = fitPolynomial(scaledGroundRanges, slantRanges, 3);
            final double[] coeffs = new double[scaledCoeffs.length];
            for (int k = 0; k < scaledCoeffs.length; k++) {
                coeffs[k] = scaledCoeffs[k] * Math.pow(scale, k);
            }

            final MetadataElement srgrListElem = new MetadataElement(AbstractMetadata.srgr_coef_list + '.' + listCnt);
            srgrCoefficientsElem.addElement(srgrListElem);
            ++listCnt;

            srgrListElem.setAttributeUTC(AbstractMetadata.srgr_coef_time, time);
            AbstractMetadata.addAbstractedAttribute(srgrListElem, AbstractMetadata.ground_range_origin,
                    ProductData.TYPE_FLOAT64, "m", "Ground Range Origin");
            // the polynomial is in ground range from the first pixel (P(0) = near slant range); SNAP evaluates
            // P(ground_range_origin + col * spacing), so the origin is 0 (review B30: it held the nadir-to-near
            // arc, which shifted every lookup by ~300 km of ground range)
            AbstractMetadata.setAttribute(srgrListElem, AbstractMetadata.ground_range_origin, 0.0);

            for (int k = 0; k < coeffs.length; k++) {
                final MetadataElement coefElem = new MetadataElement(AbstractMetadata.coefficient + '.' + (k + 1));
                srgrListElem.addElement(coefElem);
                AbstractMetadata.addAbstractedAttribute(coefElem, AbstractMetadata.srgr_coef,
                        ProductData.TYPE_FLOAT64, "", "SRGR Coefficient");
                AbstractMetadata.setAttribute(coefElem, AbstractMetadata.srgr_coef, coeffs[k]);
            }
        }
    }

    private static double[] fitPolynomial(double[] x, double[] y, int degree) {
        int n = x.length;
        int m = degree + 1;
        double[][] A = new double[m][m];
        double[] B = new double[m];

        for (int i = 0; i < n; i++) {
            double val = 1.0;
            for (int j = 0; j < m; j++) {
                double val2 = 1.0;
                for (int k = 0; k < m; k++) {
                    A[j][k] += val * val2;
                    val2 *= x[i];
                }
                B[j] += val * y[i];
                val *= x[i];
            }
        }
        return solveLinearSystem(A, B);
    }

    private static double[] solveLinearSystem(double[][] A, double[] B) {
        int n = B.length;
        for (int i = 0; i < n; i++) {
            int max = i;
            for (int j = i + 1; j < n; j++) {
                if (Math.abs(A[j][i]) > Math.abs(A[max][i])) {
                    max = j;
                }
            }
            double[] temp = A[i]; A[i] = A[max]; A[max] = temp;
            double t = B[i]; B[i] = B[max]; B[max] = t;

            for (int j = i + 1; j < n; j++) {
                double factor = A[j][i] / A[i][i];
                B[j] -= factor * B[i];
                for (int k = i; k < n; k++) {
                    A[j][k] -= factor * A[i][k];
                }
            }
        }

        double[] solution = new double[n];
        for (int i = n - 1; i >= 0; i--) {
            double sum = 0.0;
            for (int j = i + 1; j < n; j++) {
                sum += A[i][j] * solution[j];
            }
            solution[i] = (B[i] - sum) / A[i][i];
        }
        return solution;
    }

    private void addDopplerCentroidCoefficients(final MetadataElement absRoot, final MetadataElement dopplerCentroid) {
        if (dopplerCentroid == null) return;
        final MetadataElement dcEstimateList = dopplerCentroid.getElement("dcEstimateList");
        if (dcEstimateList == null) return;

        final MetadataElement dopplerCentroidCoefficientsElem = absRoot.getElement(AbstractMetadata.dop_coefficients);

        int listCnt = 1;
        for (MetadataElement elem : dcEstimateList.getElements()) {
            final MetadataElement dopplerListElem = new MetadataElement(AbstractMetadata.dop_coef_list + '.' + listCnt);
            dopplerCentroidCoefficientsElem.addElement(dopplerListElem);
            ++listCnt;

            final ProductData.UTC utcTime = getTime(elem, "azimuthTime", biomassDateFormat);
            dopplerListElem.setAttributeUTC(AbstractMetadata.dop_coef_time, utcTime);

            MetadataElement t0Elem = elem.getElement("t0");
            final double refTime = t0Elem.getAttributeDouble("t0", 0) * 1e9; // s to ns
            AbstractMetadata.addAbstractedAttribute(dopplerListElem, AbstractMetadata.slant_range_time,
                                                    ProductData.TYPE_FLOAT64, "ns", "Slant Range Time");
            AbstractMetadata.setAttribute(dopplerListElem, AbstractMetadata.slant_range_time, refTime);

            final String coeffStr = elem.getElement("geometryDcPolynomial").getAttributeString("geometryDcPolynomial", "");
            if (!coeffStr.isEmpty()) {
                // Hz (per powers of slant range time): taken as they are. The SRGR time-to-metres scaling was applied
                // here too, multiplying every Doppler coefficient by c/2 whenever |c0| < 1 Hz (review round 2)
                final double[] coeffs = parseCoefficients(coeffStr);
                int cnt = 1;
                for (double coefValue : coeffs) {

                    final MetadataElement coefElem = new MetadataElement(AbstractMetadata.coefficient + '.' + cnt);
                    dopplerListElem.addElement(coefElem);
                    ++cnt;
                    AbstractMetadata.addAbstractedAttribute(coefElem, AbstractMetadata.dop_coef,
                                                            ProductData.TYPE_FLOAT64, "", "Doppler Centroid Coefficient");
                    AbstractMetadata.setAttribute(coefElem, AbstractMetadata.dop_coef, coefValue);
                }
            }
        }
    }

    @Override
    protected void addGeoCoding(final Product product) {
        final TiePointGrid latGrid = product.getTiePointGrid(OperatorUtils.TPG_LATITUDE);
        final TiePointGrid lonGrid = product.getTiePointGrid(OperatorUtils.TPG_LONGITUDE);

        if (latGrid != null && lonGrid != null) {
            final TiePointGeoCoding tpGeoCoding = new TiePointGeoCoding(latGrid, lonGrid);
            product.setSceneGeoCoding(tpGeoCoding);
        }
    }

    @Override
    protected void addTiePointGrids(final Product product) throws IOException {

        if(netCDFLUTFile != null) {
            try (final NetcdfFile netcdfFile = NetcdfFile.open(netCDFLUTFile.getAbsolutePath())) {
                final List<Variable> rasters = readNetCDFLUT(netcdfFile);
                final LutRegistration registration = LutRegistration.create(netcdfFile, product, isSLC(),
                        firstSampleSlantRangeTime, lastSampleSlantRangeTime);
                for(Variable variable : rasters) {
                    try {
                        String name = variable.getShortName();
                        final int rank = variable.getRank();
                        int gridWidth = variable.getDimension(rank - 1).getLength();
                        int gridHeight = variable.getDimension(rank - 2).getLength();

                        Array dataArray;
                        if (rank > 2) {
                            // Read only the first 2D spatial slice for higher-dimensional variables
                            final int[] origin = new int[rank];
                            final int[] shape = variable.getShape();
                            for (int d = 0; d < rank - 2; d++) {
                                shape[d] = 1;
                            }
                            dataArray = variable.read(origin, shape).reduce();
                        } else {
                            dataArray = variable.read();
                        }
                        // Convert array data to a 1D float array, regardless of original type.
                        float[] floatData = (float[]) dataArray.get1DJavaArray(DataType.FLOAT);
                        final boolean isLatLon = name.equals(OperatorUtils.TPG_LATITUDE)
                                || name.equals(OperatorUtils.TPG_LONGITUDE);
                        if (!isLatLon) {
                            // NaN and the variable's own fill were interpolated into valid pixels: only -9999 was
                            // masked. Packed values are unpacked, as netCDF's scale_factor / add_offset ask.
                            floatData = unpack(variable, floatData, NoDataValue.floatValue());
                            floatData = fillNoDataNodes(floatData, gridWidth, gridHeight, NoDataValue);
                        }

                        // Review B8: the LUT nodes sit on the LUT's own (azimuth time, slant range time) axes,
                        // which extend seconds beyond the image; resample onto an image-aligned grid.
                        final int lutWidth = gridWidth, lutHeight = gridHeight;
                        final float[] lutData = floatData;
                        double offset = 0.5;
                        double subSamplingX = (double) product.getSceneRasterWidth() / (gridWidth - 1);
                        double subSamplingY = (double) product.getSceneRasterHeight() / (gridHeight - 1);
                        final float[] registered = registration == null ? null : registration.resample(
                                variable, lutData, lutWidth, lutHeight,
                                name.equals(OperatorUtils.TPG_LONGITUDE));
                        if (registered != null) {
                            gridWidth = registration.gridWidth;
                            gridHeight = registration.gridHeight;
                            subSamplingX = registration.subSamplingX;
                            subSamplingY = registration.subSamplingY;
                            floatData = registered;
                        } else if (registration != null && LutRegistration.isOnLutAxes(variable)) {
                            // spread evenly over the image the LUT was seconds (~14 km) off: review B8, silently
                            throw new IOException("LUT " + name + " has no usable time / range axes");
                        } else if (registration != null) {
                            SystemUtils.LOG.warning("BIOMASS: " + name + " is not on the LUT time / range axes; "
                                    + "its nodes are spread evenly over the image");
                        } else {
                            SystemUtils.LOG.warning("BIOMASS: no reference azimuth time or line timing to place the "
                                    + "LUTs with; LUT " + name + " is spread evenly over the image");
                        }

                        if(name.equals(OperatorUtils.TPG_LATITUDE)) {

                            TiePointGrid latGrid = product.getTiePointGrid(OperatorUtils.TPG_LATITUDE);
                            if (latGrid == null) {
                                latGrid = new TiePointGrid(OperatorUtils.TPG_LATITUDE,
                                        gridWidth, gridHeight, offset, offset, subSamplingX, subSamplingY, floatData);
                                latGrid.setUnit(Unit.DEGREES);
                                product.addTiePointGrid(latGrid);
                            }
                        } else if(name.equals(OperatorUtils.TPG_LONGITUDE)) {

                            TiePointGrid lonGrid = product.getTiePointGrid(OperatorUtils.TPG_LONGITUDE);
                            if (lonGrid == null) {
                                lonGrid = new TiePointGrid(OperatorUtils.TPG_LONGITUDE,
                                        gridWidth, gridHeight, offset, offset, subSamplingX, subSamplingY, floatData, TiePointGrid.DISCONT_AT_180);
                                lonGrid.setUnit(Unit.DEGREES);
                                product.addTiePointGrid(lonGrid);
                            }
                        } else {
                            // Neutralise the product no-data fill (-9999) before this grid becomes a
                            // TiePointGrid or is averaged for avg_scene_height. A TiePointGrid has no
                            // concept of no-data, so raw fill blended by bilinear interpolation yields
                            // physically-impossible values along the swath boundary: NEGATIVE
                            // backscatter for the radiometric LUTs (sigma/gamma/beta/NESZ) and corrupt
                            // incidence / elevation / terrain-slope angles, which feed the
                            // K/sin(theta), K/cos(theta) calibration fallback and geometric correction.
                            // The reference PFD v1.6.1 Sec.4.3.2 processor masks the fill before
                            // interpolating; we do the same. lat/lon are built in their own branch
                            // above and are intentionally left untouched (see TestBiomassLutNoData).
                            if(name.equalsIgnoreCase("incidenceangle")) {
                                name = OperatorUtils.TPG_INCIDENT_ANGLE;
                            } else if(name.equalsIgnoreCase("elevationangle")) {
                                name = OperatorUtils.TPG_ELEVATION_ANGLE;
                            } else if(name.equalsIgnoreCase("terrainslope")) {
                                name = "terrain_slope";
                            }
                            final String unit = getTiePointGridUnit(name);   // before a group prefix hides the name
                            if (product.getTiePointGrid(name) != null) {
                                // the same name in two groups: addTiePointGrid threw, and the open failed
                                name = variable.getParentGroup().getShortName() + '_' + name;
                            } else if(name.equalsIgnoreCase("height")) {   // the first height grid only
                                double sum = 0;
                                for(float val : floatData) {
                                    sum += val;
                                }
                                double avgHeight = sum / floatData.length;
                                MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
                                AbstractMetadata.setAttribute(absRoot, AbstractMetadata.avg_scene_height, avgHeight);
                            }
                            if (product.getTiePointGrid(name) != null) {
                                throw new IOException("two LUTs named " + name);
                            }
                            final TiePointGrid tpg = new TiePointGrid(name,
                                    gridWidth, gridHeight, offset, offset, subSamplingX, subSamplingY, floatData);
                            tpg.setUnit(unit);
                            product.addTiePointGrid(tpg);
                        }
                    } catch (Exception e) {
                        // raise: a lost lat/lon or calibration grid opened "fine" behind a warning (review 3b)
                        throw new IOException("BIOMASS: error reading LUT variable " + variable.getShortName()
                                + " from " + netCDFLUTFile.getName() + ": " + e.getMessage(), e);
                    }
                }

            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("BIOMASS: error reading LUT file " + netCDFLUTFile.getName() + ": " + e.getMessage(), e);
            }
        }
        
        addSlantRangeTimeTPG(product);
    }

    /**
     * Pick the right unit for a LUT-derived tie-point grid by (already-normalised) name.
     * Geometry grids are angles ({@code deg}); {@code height} is metres; the radiometric
     * ({@code sigmaNought}, {@code gammaNought}, {@code betaNought}) and noise
     * ({@code denoising*} / NESZ) grids are linear backscatter values, not angles — tagging
     * those as "deg" was misleading.
     */
    private static String getTiePointGridUnit(final String name) {
        final String n = name.toLowerCase();
        if (n.equals("height")) {
            return Unit.METERS;
        }
        if (n.contains("sigma") || n.contains("gamma") || n.contains("beta")
                || n.contains("denoising") || n.contains("noise")) {
            return Unit.INTENSITY;
        }
        // incidence / elevation / terrain-slope and other geometry grids are angles
        return Unit.DEGREES;
    }

    /** NaN and the variable's _FillValue / missing_value become noData; scale_factor and add_offset are applied. */
    static float[] unpack(final Variable variable, final float[] data, final float noData) {
        final float fill = attributeValue(variable, "_FillValue", attributeValue(variable, "missing_value", Float.NaN));
        final float scale = attributeValue(variable, "scale_factor", 1f);
        final float offset = attributeValue(variable, "add_offset", 0f);
        final float[] out = data.clone();
        for (int k = 0; k < out.length; k++) {
            final float v = out[k];
            if (Float.isNaN(v) || v == fill || v == noData) {
                out[k] = noData;
            } else {
                out[k] = v * scale + offset;
            }
        }
        return out;
    }

    private static float attributeValue(final Variable variable, final String name, final float defaultValue) {
        final ucar.nc2.Attribute attribute = variable.findAttribute(name);
        if (attribute == null || attribute.getNumericValue() == null) {
            return defaultValue;
        }
        return attribute.getNumericValue().floatValue();
    }

    /**
     * Replace no-data nodes ({@code value == noDataValue}) in a sub-sampled LUT with the mean of
     * their valid 4-connected neighbours, iterating (nearest-valid diffusion) until no fillable
     * no-data node remains. A {@link TiePointGrid} has no notion of no-data, so leaving the raw
     * {@code -9999} fill in place lets bilinear interpolation blend it into neighbouring pixels
     * and produce negative backscatter along the swath boundary. Returns a sanitised copy; the
     * input array is not modified. If the LUT contains no fill (the common case) the clone is
     * returned unchanged; if the whole grid is fill it is returned as-is.
     *
     * @param src          row-major tie-point data of length {@code w*h}
     * @param w            grid width  (fastest-varying / column index)
     * @param h            grid height (row index)
     * @param noDataValue  the fill value to replace
     * @return a copy with fill nodes replaced by valid-neighbour means
     */
    static float[] fillNoDataNodes(final float[] src, final int w, final int h, final double noDataValue) {
        final float noData = (float) noDataValue;
        final float[] out = src.clone();

        boolean anyFill = false;
        for (float v : out) {
            if (v == noData) {
                anyFill = true;
                break;
            }
        }
        if (!anyFill) {
            return out;
        }

        final int[] dx = {-1, 1, 0, 0};
        final int[] dy = {0, 0, -1, 1};
        boolean changed = true;
        while (changed) {
            changed = false;
            final float[] prev = out.clone();
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    final int idx = y * w + x;
                    if (prev[idx] != noData) {
                        continue;
                    }
                    double sum = 0.0;
                    int cnt = 0;
                    for (int k = 0; k < 4; k++) {
                        final int nx = x + dx[k];
                        final int ny = y + dy[k];
                        if (nx < 0 || nx >= w || ny < 0 || ny >= h) {
                            continue;
                        }
                        final float nv = prev[ny * w + nx];
                        if (nv != noData) {
                            sum += nv;
                            ++cnt;
                        }
                    }
                    if (cnt > 0) {
                        out[idx] = (float) (sum / cnt);
                        changed = true;
                    }
                }
            }
        }
        return out;
    }

    private void addSlantRangeTimeTPG(final Product product) {
        final int gridWidth = 4;
        final int gridHeight = 4;
        final double subSamplingX = (double) product.getSceneRasterWidth() / (gridWidth - 1);
        final double subSamplingY = (double) product.getSceneRasterHeight() / (gridHeight - 1);

        final double firstSample = firstSampleSlantRangeTime * 1e9; // s to ns
        final double lastSample = lastSampleSlantRangeTime * 1e9; // s to ns

        final double[] slantRangeCorners = new double[4];
        slantRangeCorners[0] = firstSample;
        slantRangeCorners[1] = lastSample;
        slantRangeCorners[2] = slantRangeCorners[0];
        slantRangeCorners[3] = slantRangeCorners[1];

        if (product.getTiePointGrid(OperatorUtils.TPG_SLANT_RANGE_TIME) == null) {
            final float[] fineSlantRangeTimes = new float[gridWidth * gridHeight];
            ReaderUtils.createFineTiePointGrid(
                    2, 2, gridWidth, gridHeight, slantRangeCorners, fineSlantRangeTimes);

            final TiePointGrid slantRangeTimeGrid = new TiePointGrid(
                    OperatorUtils.TPG_SLANT_RANGE_TIME, gridWidth, gridHeight, 0, 0,
                    subSamplingX, subSamplingY, fineSlantRangeTimes);

            slantRangeTimeGrid.setUnit(Unit.NANOSECONDS);
            product.addTiePointGrid(slantRangeTimeGrid);
        }
    }

    @Override
    protected String getProductName() {
        return productName;
    }

    protected String getProductType() {
        return productType;
    }

    public static ProductData.UTC getTime(final MetadataElement elem, final String tag, final DateFormat dateFormat) {

        String start = elem.getAttributeString(tag, NO_METADATA_STRING);
        if (start.isEmpty() || NO_METADATA_STRING.equals(start)) {
             return AbstractMetadata.NO_METADATA_UTC;
        }
        start = start.replace("UTC=", "").replace("T", "_");

        return AbstractMetadata.parseUTC(start, dateFormat);
    }

    @Override
    public Product createProduct() throws IOException {

        final MetadataElement newRoot = addMetaData();

        final boolean isMonitoringProd = isMonitoringProd();
        if (!isMonitoringProd) {
            findImages(newRoot);
        }

        final MetadataElement absRoot = newRoot.getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT);

        final int sceneWidth = absRoot.getAttributeInt(AbstractMetadata.num_samples_per_line);
        final int sceneHeight = absRoot.getAttributeInt(AbstractMetadata.num_output_lines);

        final Product product = new Product(getProductName(), getProductType(), sceneWidth, sceneHeight);
        updateProduct(product, newRoot);

        if (!isMonitoringProd) {
            addBands(product);
        }
        addTiePointGrids(product);
        addGeoCoding(product);
        setLatLongMetadata(product);

        ReaderUtils.addMetadataIncidenceAngles(product);
        ReaderUtils.addMetadataProductSize(product);

        return product;
    }

    private boolean isMonitoringProd() {
        return productName.toLowerCase().contains("__1m");
    }
}
