/*
 * Copyright (C) 2014 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.sentinel1.gpf;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.sentinel1.gpf.etadcorrectors.ETADUtils;
import eu.esa.sar.insar.gpf.coregistration.CreateStackOp;
import eu.esa.sar.insar.gpf.coregistration.DEMAssistedCoregistrationOp;
import eu.esa.sar.commons.SARGeocoding;
import eu.esa.sar.commons.Sentinel1Utils;
import org.esa.snap.core.dataio.persistence.Attribute;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProducts;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.datamodel.ProductInformation;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.gpf.*;
import org.jlinda.core.delaunay.GridTriangleInterpolator;
import org.jlinda.core.delaunay.TriangleInterpolator;
import org.jlinda.core.geom.DemReadException;
import org.jlinda.core.geom.DemReader;

import java.awt.*;
import java.io.File;
import java.text.DateFormat;
import java.util.*;
import java.util.List;

/**
 * "Backgeocoding" + "Coregistration" processing blocks in The Sentinel-1 TOPS InSAR processing chain.
 * Burst co-registration is performed using orbits and DEM.
 */
@OperatorMetadata(alias = "Back-Geocoding",
        category = "Radar/Coregistration/S-1 TOPS Coregistration",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2014 by Array Systems Computing Inc.",
        description = "Bursts co-registration using orbit and DEM")
public final class BackGeocodingOp extends Operator {

    @SourceProducts
    private Product[] sourceProduct;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The digital elevation model.",
            defaultValue = "Copernicus 30m Global DEM", label = "Digital Elevation Model")
    private String demName = "Copernicus 30m Global DEM";

    @Parameter(defaultValue = ResamplingFactory.BICUBIC_INTERPOLATION_NAME,
            label = "DEM Resampling Method")
    private String demResamplingMethod = ResamplingFactory.BICUBIC_INTERPOLATION_NAME;

    @Parameter(label = "External DEM")
    private File externalDEMFile = null;

    @Parameter(label = "DEM No Data Value", defaultValue = "0")
    private double externalDEMNoDataValue = 0;

    @Parameter(defaultValue = ResamplingFactory.BISINC_5_POINT_INTERPOLATION_NAME,
            description = "The method to be used when resampling the secondary grid onto the reference grid.",
            label = "Resampling Type")
    private String resamplingType = ResamplingFactory.BISINC_5_POINT_INTERPOLATION_NAME;

    @Parameter(defaultValue = "true", label = "Mask out areas with no elevation")
    private boolean maskOutAreaWithoutElevation = true;

    @Parameter(defaultValue = "false", label = "Output Range and Azimuth Offset")
    private boolean outputRangeAzimuthOffset = false;

    @Parameter(defaultValue = "false", label = "Output Deramp and Demod Phase")
    private boolean outputDerampDemodPhase = false;

    @Parameter(defaultValue = "false", label = "Disable Reramp")
    private boolean disableReramp = false;

    private Resampling selectedResampling = null;

    private Product referenceProduct = null;
    private List<SecondaryData> secondaryDataList = new ArrayList<>();

    private Sentinel1Utils mSU = null;
    private Sentinel1Utils.SubSwathInfo[] mSubSwath = null;
    private String refSuffix = null;

    private ElevationModel dem = null;
    private boolean isElevationModelAvailable = false;
    private double demNoDataValue = 0; // no data value for DEM
    private double demSamplingLat = 0.0;
    private double demSamplingLon = 0.0;
    private double noDataValue = 0.0;

    private int subSwathIndex = 0;
    private boolean burstOffsetComputed = false;
    private String swathIndexStr = null;
    private String swathID = null;

    private final HashMap<Band, Band> targetBandToSecondaryBandMap = new HashMap<>(2);
    private final HashMap<Band, SecondaryData> targetBandToSecondaryDataMap = new HashMap<>(2);

    private static final double invalidIndex = -9999.0;

    private static final String ETAD_PHASE_CORRECTION = "etadPhaseCorrection";
    private static final String ETAD_HEIGHT = "etadHeight";
    private static final String ETAD_GRADIENT = "etadGradient";
    private static final String PRODUCT_SUFFIX = "_Stack";

    private boolean outputDEM = false;

    /**
     * System property selecting how the DEM-grid positions are interpolated onto the radar grid:
     * "grid" (default) triangulates the DEM grid cells directly, "delaunay" builds a Delaunay triangulation of
     * the projected DEM points (the original method).
     */
    static final String INTERPOLATION_PROPERTY = "sar.backgeocoding.interpolation";

    private final boolean useDelaunay =
            "delaunay".equalsIgnoreCase(System.getProperty(INTERPOLATION_PROPERTY, "grid").trim());

    /** Test hook: receives the inputs of every DEM-to-radar-grid interpolation. */
    interface TileGridListener {
        void onTileGrid(double[][] referenceAz, double[][] referenceRg, TriangleInterpolator.ZData[] dataList,
                        org.jlinda.core.Window tileWindow, double rgAzRatio);
    }

    static volatile TileGridListener tileGridListener = null;

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public BackGeocodingOp() {
    }

    /**
     * Initializes this operator and sets the one and only target product.
     * <p>The target product can be either defined by a field of type {@link Product} annotated with the
     * {@link TargetProduct TargetProduct} annotation or
     * by calling {@link #setTargetProduct} method.</p>
     * <p>The framework calls this method after it has created this operator.
     * Any client code that must be performed before computation of tile data
     * should be placed here.</p>
     *
     * @throws OperatorException If an error occurs during operator initialisation.
     * @see #getTargetProduct()
     */
    @Override
    public void initialize() throws OperatorException {

        try {
            if (sourceProduct == null) {
                return;
            }

            checkSourceProductValidity();

            referenceProduct = sourceProduct[0];
            mSU = new Sentinel1Utils(referenceProduct);
            mSubSwath = mSU.getSubSwath();
            mSU.computeDopplerRate();
            mSU.computeReferenceTime();

            for(Product product : sourceProduct) {
                if(product.equals(referenceProduct))
                    continue;
                secondaryDataList.add(new SecondaryData(product));
            }

            final String[] mSubSwathNames = mSU.getSubSwathNames();
            final String[] mPolarizations = mSU.getPolarizations();

            for(SecondaryData secondaryData : secondaryDataList) {
                final String[] sSubSwathNames = secondaryData.sSU.getSubSwathNames();
                if (mSubSwathNames.length != 1 || sSubSwathNames.length != 1) {
                    throw new OperatorException("Split product is expected.");
                }

                if (!mSubSwathNames[0].equals(sSubSwathNames[0])) {
                    throw new OperatorException("Same sub-swath is expected.");
                }

                final String[] sPolarizations = secondaryData.sSU.getPolarizations();
                if (!StringUtils.containsIgnoreCase(sPolarizations, mPolarizations[0])) {
                    throw new OperatorException("Same polarization is expected.");
                }
            }

            subSwathIndex = 1; // subSwathIndex is always 1 because of split product
            swathIndexStr = mSubSwathNames[0].substring(2);
            swathID = mSubSwathNames[0];

            if (externalDEMFile == null) {
                DEMFactory.checkIfDEMInstalled(demName);
            }

            DEMFactory.validateDEM(demName, referenceProduct);

            selectedResampling = ResamplingFactory.createResampling(resamplingType);
            if(selectedResampling == null) {
                throw new OperatorException("Resampling method "+ resamplingType + " is invalid");
            }

            createTargetProduct();

            final List<String> referenceProductBands = new ArrayList<>();
            for (String bandName : referenceProduct.getBandNames()) {
                if (referenceProduct.getBand(bandName) instanceof VirtualBand) {
                    continue;
                }
                referenceProductBands.add(bandName + refSuffix);
            }

            StackUtils.saveReferenceProductBandNames(targetProduct,
                    referenceProductBands.toArray(new String[0]));
            StackUtils.saveSecondaryProductNames(sourceProduct, targetProduct,
                    referenceProduct, targetBandToSecondaryBandMap);

            updateTargetProductMetadata();

            final Band referenceBandI = getBand(referenceProduct, "i_", swathIndexStr, mSU.getPolarizations()[0]);
            if(referenceBandI != null && referenceBandI.isNoDataValueUsed()) {
                noDataValue = referenceBandI.getNoDataValue();
            }

            // coregister reference and secondary TPGs if ETAD data is found in TPGs
            if (findETADTPG()) {
                final String[] tgtSlvTPGList = getTargetSlvTPGList();
                final boolean tgtSlvTPGCreated = checkTargetTPG(tgtSlvTPGList);
                if (!tgtSlvTPGCreated) {
                    coregisterETADTPG();
                }
                saveReferenceETADTPG();
                saveSecondaryETADTPG(tgtSlvTPGList);
                saveSecondaryBurstIndexArray();
            }

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    //vvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvvv
    private boolean findETADTPG() {

        boolean foundETADTPG = false;
        for(SecondaryData secondaryData : secondaryDataList) {
            final TiePointGrid[] tpgs = secondaryData.secondaryProduct.getTiePointGrids();
            for (TiePointGrid tpg : tpgs) {
                final String tpgName = tpg.getName();
                if (tpgName.contains(ETAD_PHASE_CORRECTION)) {
                    secondaryData.foundETADCorrection = true;
                } else if (tpg.getName().contains(ETAD_HEIGHT)) {
                    secondaryData.foundETADHeight = true;
                } else if (tpg.getName().contains(ETAD_GRADIENT)) {
                    secondaryData.foundETADGradient = true;
                }
            }
            if (!foundETADTPG && secondaryData.foundETADCorrection && secondaryData.foundETADHeight && secondaryData.foundETADGradient) {
                foundETADTPG = true;
            }
        }
        return foundETADTPG;
    }

    private void coregisterETADTPG() throws Exception {

        Resampling resampling = ResamplingFactory.createResampling(ResamplingFactory.BILINEAR_INTERPOLATION_NAME);
        if (resampling == null) {
            return;
        }

        TPGManager.instance().removeAllTPGs(); // need this line, otherwise cached data from previous run is used

        final String demName = "Copernicus 90m Global DEM";
        final ElevationModel dem;
        try {
            dem = DEMFactory.createElevationModel(demName, ResamplingFactory.BILINEAR_INTERPOLATION_NAME);
        } catch (Exception e) {
            DemReadException.rethrow(e);
            throw new DemReadException("Unable to load elevation model '" + demName + "': " + e.getMessage(), e);
        }
        final double demNoDataValue = dem.getDescriptor().getNoDataValue();
        final double demSamplingLat = (double)dem.getDescriptor().getTileWidthInDegrees() /
                (double)dem.getDescriptor().getTileWidth();
        final double demSamplingLon = demSamplingLat;

        int i = 1;
        for(SecondaryData secondaryData : secondaryDataList) {
            final String secSuffix = StackUtils.SEC + i + StackUtils.createBandTimeStamp(secondaryData.secondaryProduct);
            final List<Integer> secBurstIndexList = getBurstIndexList(secondaryData.secondaryProduct);

            final int[] secBurstIndexArray = new int[secBurstIndexList.size()];
            final int[] refBurstIndexArray = new int[secBurstIndexList.size()];
            int bc = 0;
            for (final int secBurstIndex : secBurstIndexList) {
                final ETADUtils.Burst secBurst = getBurst(secBurstIndex, secondaryData.secondaryProduct.getMetadataRoot());
                final int refBurstIndex = findReferenceBurstIndex(secBurst, referenceProduct.getMetadataRoot());
                secBurstIndexArray[bc] = secBurstIndex;
                refBurstIndexArray[bc++] = refBurstIndex;
                if (refBurstIndex == -1) {
                    continue;
                }
                final ETADUtils.Burst refBurst = getBurst(refBurstIndex, referenceProduct.getMetadataRoot());

                final PixelPos[][] secondaryBurstPointPos = computeSecondaryBurstPointPosition(secondaryData, secBurst, refBurst,
                        dem, demNoDataValue, demSamplingLat, demSamplingLon);

                if (secondaryBurstPointPos == null) {
                    continue;
                }

                final TiePointGrid[] secTpgs = secondaryData.secondaryProduct.getTiePointGrids();
                for (TiePointGrid secTpg : secTpgs) {
                    final String tpgName = secTpg.getName();
                    if (!tpgName.startsWith("etad") || !tpgName.endsWith("_" + secBurstIndex)) {
                        continue;
                    }

                    final float[] coregisteredSecondaryBurst = computeCoregisteredSecondaryETADBurst(
                            secTpg, secondaryBurstPointPos, resampling);

                    TPGManager.instance().setTPG(tpgName + secSuffix, refBurst.rangeExtent,
                            refBurst.azimuthExtent, coregisteredSecondaryBurst);
                }
            }
            // save refBurstIndexArray and secBurstIndexArray to memory
            final String refSuffix = StackUtils.REF + i + StackUtils.createBandTimeStamp(referenceProduct);
            TPGManager.instance().setBurstIndexArray(refSuffix, refBurstIndexArray);
            TPGManager.instance().setBurstIndexArray(secSuffix, secBurstIndexArray);
            ++i;
        }
    }

    private String[] getTargetSlvTPGList() {

        List<String> list = new LinkedList<String>();
        int i = 1;
        for(SecondaryData secondaryData : secondaryDataList) {
            final String secSuffix = StackUtils.SEC + i + StackUtils.createBandTimeStamp(secondaryData.secondaryProduct);
            final List<Integer> burstIndexList = getBurstIndexList(secondaryData.secondaryProduct);
            for (final int burstIndex : burstIndexList) {
                final TiePointGrid[] tpgs = secondaryData.secondaryProduct.getTiePointGrids();
                for (TiePointGrid tpg : tpgs) {
                    final String tpgName = tpg.getName();
                    if (tpgName.startsWith("etad") && tpgName.endsWith("_" + burstIndex)) {
                        list.add(tpgName + secSuffix);
                    }
                }
            }
            ++i;
        }

        return list.toArray(new String[0]);
    }

    private boolean checkTargetTPG(final String[] tgtTPGList) {

        for (String tpgName : tgtTPGList) {
            if (TPGManager.instance().getTPG(tpgName) == null) {
                return false;
            }
        }
        return true;
    }

    private void saveReferenceETADTPG() {

        final String refSuffix = StackUtils.REF + StackUtils.createBandTimeStamp(referenceProduct);
        final TiePointGrid[] tpgsMst = referenceProduct.getTiePointGrids();
        for (TiePointGrid tpgMst : tpgsMst) {
            final String tpgName = tpgMst.getName();
            if (!tpgName.startsWith("etad")) {
                continue;
            }

            final TiePointGrid tgtTPG = targetProduct.getTiePointGrid(tpgName);
            if (tgtTPG != null) {
                targetProduct.removeTiePointGrid(tgtTPG);
            }

            // Clone first, then rename the clone — mutating the source's TPG name in place corrupted
            // the input product and made the operator non-idempotent (suffix was appended on every rerun).
            final TiePointGrid clone = tpgMst.cloneTiePointGrid();
            clone.setName(tpgName + refSuffix);
            targetProduct.addTiePointGrid(clone);
        }
    }

    private void saveSecondaryETADTPG(final String[] tgtSlvTPGList) {

        for (String tpgName : tgtSlvTPGList) {
            final TiePointGrid tpg = TPGManager.instance().getTPG(tpgName);
            if (tpg == null) {
                continue;
            }

            final String tpgNameInProduct = tpgName.substring(0, tpgName.indexOf("_sec"));
            final TiePointGrid oldTPG = targetProduct.getTiePointGrid(tpgNameInProduct);
            if (oldTPG != null) {
                targetProduct.removeTiePointGrid(oldTPG);
            }
            targetProduct.addTiePointGrid(new TiePointGrid(tpgName, tpg.getGridWidth(), tpg.getGridHeight(),
                    0, 0, 1, 1, tpg.getTiePoints()));
        }
    }

    private void saveSecondaryBurstIndexArray() {

        int i = 1;
        for(SecondaryData secondaryData : secondaryDataList) {
            final String secSuffix = StackUtils.SEC + i + StackUtils.createBandTimeStamp(secondaryData.secondaryProduct);
            final String refSuffix = StackUtils.REF + i + StackUtils.createBandTimeStamp(referenceProduct);
            final int[] refBurstIndexArray = TPGManager.instance().getBurstIndexArray(refSuffix);
            final int[] secBurstIndexArray = TPGManager.instance().getBurstIndexArray(secSuffix);
            saveSecondaryBurstIndexArray(refBurstIndexArray, secBurstIndexArray, secondaryData.secondaryProduct);
            ++i;
        }
    }

    /**
     * Space-separated list of {@code values[i]} for every index where {@code refFilter[i] != -1}, i.e.
     * every reference burst that found a match. Trailing space retained: that is the historical format
     * and {@code InterferogramOp.parseRefSecBurstMap} splits on whitespace.
     * <p>
     * Returns an <b>empty string</b> when nothing matched. Callers must not write that into a metadata
     * attribute — {@code ProductData.ASCII.setElems} rejects a zero-length value and throws.
     *
     * @param values    indices to emit
     * @param refFilter reference indices; an entry of -1 means that burst had no match
     */
    static String joinMatchedBurstIndices(final int[] values, final int[] refFilter) {
        if (values == null || refFilter == null) {
            return "";
        }
        final StringBuilder sb = new StringBuilder();
        final int n = Math.min(values.length, refFilter.length);
        for (int i = 0; i < n; ++i) {
            if (refFilter[i] != -1) {
                sb.append(values[i]).append(' ');
            }
        }
        return sb.toString();
    }

    private void saveSecondaryBurstIndexArray(final int[] refBurstIndexArray, final int[] secBurstIndexArray,
                                          final Product secondaryProduct) {

        MetadataElement secondaryElem = StackUtils.findSecondaryMetadataRoot(targetProduct);
        if (secondaryElem == null) {
            return;
        }
        final MetadataElement[] secondaryRoot = secondaryElem.getElements();
        for (MetadataElement meta : secondaryRoot) {
            if(meta.getName().contains(secondaryProduct.getName())) {
                final String refBursts = joinMatchedBurstIndices(refBurstIndexArray, refBurstIndexArray);
                final String secBursts = joinMatchedBurstIndices(secBurstIndexArray, refBurstIndexArray);

                // No burst of the secondary matched one of the reference. Writing the element with
                // empty strings would throw: ProductData.ASCII.setElems rejects a zero-length value,
                // so setAttributeString("reference_bursts", "") raises IllegalArgumentException and
                // aborts coregistration inside what is only a bookkeeping step. Omit the element
                // instead — InterferogramOp.parseRefSecBurstMap treats a missing one as "no mapping
                // available", which is exactly the truth here.
                if (refBursts.isEmpty() || secBursts.isEmpty()) {
                    SystemUtils.LOG.warning("BackGeocodingOp: no ETAD burst of secondary '"
                            + secondaryProduct.getName() + "' matched a reference burst; omitting "
                            + "ETAD_Burst_Index_Array. Any downstream ETAD phase correction for this "
                            + "pair will be skipped.");
                    continue;
                }

                final MetadataElement etadBurstsElem = new MetadataElement("ETAD_Burst_Index_Array");
                etadBurstsElem.setAttributeString("reference_bursts", refBursts);
                etadBurstsElem.setAttributeString("secondary_bursts", secBursts);
                meta.addElement(etadBurstsElem);
            }
        }
    }

    private List<Integer> getBurstIndexList(final Product product) {

        final List<Integer> burstIndexList = new ArrayList<>();
        final TiePointGrid[] tpgs = product.getTiePointGrids();
        for (TiePointGrid tpg : tpgs) {
            final String tpgName = tpg.getName();
            if (tpgName.contains(ETAD_PHASE_CORRECTION)) {
                final int burstIndex = Integer.parseInt(tpgName.substring(tpgName.lastIndexOf('_') + 1));
                if (!burstIndexList.contains(burstIndex)) {
                    burstIndexList.add(burstIndex);
                }
            }
        }
        return burstIndexList;
    }

    private ETADUtils.Burst getBurst(final int burstIndex, final MetadataElement metadataRoot) {

        final MetadataElement etadElem = metadataRoot.getElement("ETAD_Product_Metadata");
        final MetadataElement annotationElem = etadElem.getElement("annotation");
        return ETADUtils.createBurst(burstIndex, annotationElem);
    }

    private int findReferenceBurstIndex(final ETADUtils.Burst secBurst, final MetadataElement refMetadataRoot) {

        final MetadataElement etadElem = refMetadataRoot.getElement("ETAD_Product_Metadata");
        final MetadataElement annotationElem = etadElem.getElement("annotation");
        final MetadataElement etadProductElem = annotationElem.getElement("etadProduct");
        final MetadataElement etadBurstListElem = etadProductElem.getElement("etadBurstList");
        final MetadataElement[] elements = etadBurstListElem.getElements();

        for (MetadataElement elem : elements) {
            // ID information
            final MetadataElement burstDataElem = elem.getElement("burstData");
            final int sIdx = Integer.parseInt(burstDataElem.getAttributeString("sIndex"));
            if (sIdx != secBurst.sIndex) {
                continue;
            }

            // coverage information
            final MetadataElement burstCoverageElem = elem.getElement("burstCoverage");
            final MetadataElement spacialCoverageElem = burstCoverageElem.getElement("spatialCoverage");
            final MetadataElement[] coordinatesElemList = spacialCoverageElem.getElements();

            double maxLatError = 0.0, maxLonError = 0.0;
            for (MetadataElement coordinatesElem : coordinatesElemList) {
                final MetadataElement latitudeElem = coordinatesElem.getElement("latitude");
                final MetadataElement longitudeElem = coordinatesElem.getElement("longitude");
                final double lat = Double.parseDouble(latitudeElem.getAttributeString("latitude"));
                final double lon = Double.parseDouble(longitudeElem.getAttributeString("longitude"));
                final String corner = coordinatesElem.getAttributeString("corner");
                switch (corner) {
                    case "EarlyAzimuthNearRange":
                        maxLatError = Math.max(maxLatError, Math.abs(secBurst.EarlyAzimuthNearRangeLat - lat));
                        maxLonError = Math.max(maxLonError, Math.abs(secBurst.EarlyAzimuthNearRangeLon - lon));
                        break;
                    case "EarlyAzimuthFarRange":
                        maxLatError = Math.max(maxLatError, Math.abs(secBurst.EarlyAzimuthFarRangeLat - lat));
                        maxLonError = Math.max(maxLonError, Math.abs(secBurst.EarlyAzimuthFarRangeLon - lon));
                        break;
                    case "LateAzimuthNearRange":
                        maxLatError = Math.max(maxLatError, Math.abs(secBurst.LateAzimuthNearRangeLat - lat));
                        maxLonError = Math.max(maxLonError, Math.abs(secBurst.LateAzimuthNearRangeLon - lon));
                        break;
                    case "LateAzimuthFarRange":
                        maxLatError = Math.max(maxLatError, Math.abs(secBurst.LateAzimuthFarRangeLat - lat));
                        maxLonError = Math.max(maxLonError, Math.abs(secBurst.LateAzimuthFarRangeLon - lon));
                        break;
                }
            }

            if (maxLatError < 0.1 && maxLonError < 0.1) {
                return Integer.parseInt(burstDataElem.getAttributeString("bIndex"));
            }
        }
        return -1;
    }

    private PixelPos[][] computeSecondaryBurstPointPosition(final SecondaryData secondaryData, final ETADUtils.Burst secBurst,
                                                        final ETADUtils.Burst refBurst,
                                                        final ElevationModel dem, final double demNoDataValue,
                                                        final double demSamplingLat, final double demSamplingLon)
            throws Exception {

        final double[] latLonMinMax = new double[4];
        computeBurstGeoBoundary(refBurst, latLonMinMax);

        final int[] latLonDEMIndices = getBoundaryInDEM(latLonMinMax, dem, demSamplingLat, demSamplingLon);
        final int latMinIdx = latLonDEMIndices[0];
        final int latMaxIdx = latLonDEMIndices[1];
        final int lonMinIdx = latLonDEMIndices[2];
        final int lonMaxIdx = latLonDEMIndices[3];

        final int numLines = latMinIdx - latMaxIdx;
        final int numPixels = lonMaxIdx - lonMinIdx;
        double[][] referenceAz = new double[numLines][numPixels];
        double[][] referenceRg = new double[numLines][numPixels];
        double[][] secondaryAz = new double[numLines][numPixels];
        double[][] secondaryRg = new double[numLines][numPixels];
        double[][] lat = new double[numLines][numPixels];
        double[][] lon = new double[numLines][numPixels];

        final boolean noValidSecondaryPixPos = computeReferenceSecondaryPositions(latMaxIdx, lonMinIdx, numLines, numPixels,
                secondaryData, refBurst, secBurst, dem, demNoDataValue, referenceAz, referenceRg, secondaryAz, secondaryRg, lat, lon);

        if (noValidSecondaryPixPos) {
            return null;
        }

        final org.jlinda.core.Window tileWindow = new org.jlinda.core.Window(
                0, refBurst.azimuthExtent - 1, 0, refBurst.rangeExtent - 1);

        final double rgAzRatio = mSU.rangeSpacing / mSU.azimuthSpacing;
        final double[][] latArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
        final double[][] lonArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
        final double[][] azArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
        final double[][] rgArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
        for (double[] data : azArray) {
            Arrays.fill(data, invalidIndex);
        }
        for (double[] data : rgArray) {
            Arrays.fill(data, invalidIndex);
        }

        TriangleInterpolator.ZData[] dataList = new TriangleInterpolator.ZData[] {
                new TriangleInterpolator.ZData(secondaryAz, azArray),
                new TriangleInterpolator.ZData(secondaryRg, rgArray),
                new TriangleInterpolator.ZData(lat, latArray),
                new TriangleInterpolator.ZData(lon, lonArray)
        };

        interpolateToTile(referenceAz, referenceRg, dataList, tileWindow, rgAzRatio);

        final PixelPos[][] secondaryBurstPointPos = new PixelPos[refBurst.azimuthExtent][refBurst.rangeExtent];
        for(int yy = 0; yy < refBurst.azimuthExtent; ++yy) {
            for (int xx = 0; xx < refBurst.rangeExtent; xx++) {
                if (rgArray[yy][xx] == invalidIndex || azArray[yy][xx] == invalidIndex) {
                    secondaryBurstPointPos[yy][xx] = null;
                } else {
                    secondaryBurstPointPos[yy][xx] = new PixelPos(rgArray[yy][xx], azArray[yy][xx]);
                }
            }
        }

        return secondaryBurstPointPos;
    }

    private int[] getBoundaryInDEM(final double[] latLonMinMax, final ElevationModel dem, final double demSamplingLat,
                                   final double demSamplingLon) throws Exception {

        final double delta = Math.max(demSamplingLat, demSamplingLon);
        final double extralat = 20*delta;
        final double extralon = 20*delta;

        final double latMin = latLonMinMax[0] - extralat;
        final double latMax = latLonMinMax[1] + extralat;
        final double lonMin = latLonMinMax[2] - extralon;
        final double lonMax = latLonMinMax[3] + extralon;

        final PixelPos upperLeft = dem.getIndex(new GeoPos(latMax, lonMin));
        final PixelPos lowerRight = dem.getIndex(new GeoPos(latMin, lonMax));
        final int latMaxIdx = (int)Math.floor(upperLeft.getY());
        final int latMinIdx = (int)Math.ceil(lowerRight.getY());
        final int lonMinIdx = (int)Math.floor(upperLeft.getX());
        final int lonMaxIdx = (int)Math.ceil(lowerRight.getX());

        return new int[]{latMinIdx, latMaxIdx, lonMinIdx, lonMaxIdx};
    }

    private void computeBurstGeoBoundary(final ETADUtils.Burst burst, final double[] latLonMinMax) {

        final double[] lats = {burst.EarlyAzimuthNearRangeLat, burst.EarlyAzimuthFarRangeLat,
                burst.LateAzimuthNearRangeLat, burst.LateAzimuthFarRangeLat};

        final double[] lons = {burst.EarlyAzimuthNearRangeLon, burst.EarlyAzimuthFarRangeLon,
                burst.LateAzimuthNearRangeLon, burst.LateAzimuthFarRangeLon};

        getLatLonMinMax(lats, lons, latLonMinMax);
    }

    private boolean computeReferenceSecondaryPositions(final int latMaxIdx, final int lonMinIdx,
                                                final int numLines, final int numPixels, final SecondaryData secondaryData,
                                                final ETADUtils.Burst refBurst, final ETADUtils.Burst secBurst,
                                                final ElevationModel dem, final double demNoDataValue,
                                                final double[][] referenceAz, final double[][] referenceRg,
                                                final double[][] secondaryAz, final double[][] secondaryRg,
                                                final double[][] lat, final double[][] lon) throws Exception {

        final PositionData posData = new PositionData();
        final PixelPos pix = new PixelPos();
        final GeoidModel egm = DEMFactory.getGeoidModel(dem);   // EGM2008 for the Copernicus DEM
        final double[][] egmWorkspace = new double[4][4];   // reused for every sea pixel

        boolean noValidSecondaryPixPos = true;
        for (int l = 0; l < numLines; ++l) {
            for (int p = 0; p < numPixels; ++p) {

                pix.setLocation(lonMinIdx + p, latMaxIdx + l);
                GeoPos gp = dem.getGeoPos(pix);
                lat[l][p] = gp.lat;
                lon[l][p] = gp.lon;

                Double alt = DemReader.getElevation(dem, gp);
                if (alt.equals(demNoDataValue) && !maskOutAreaWithoutElevation) { // get corrected elevation for 0
                    alt = (double)egm.getEGM(gp.lat, gp.lon, egmWorkspace);
                }

                if (!alt.equals(demNoDataValue)) {
                    GeoUtils.geo2xyzWGS84(gp.lat, gp.lon, alt, posData.earthPoint);
                    if(getPosition(refBurst, mSU, posData)) {

                        referenceAz[l][p] = posData.azimuthIndex;
                        referenceRg[l][p] = posData.rangeIndex;
                        if (getPosition(secBurst, secondaryData.sSU, posData)) {

                            secondaryAz[l][p] = posData.azimuthIndex;
                            secondaryRg[l][p] = posData.rangeIndex;
                            noValidSecondaryPixPos = false;
                            continue;
                        }
                    }
                }
                referenceAz[l][p] = invalidIndex;
                referenceRg[l][p] = invalidIndex;
            }
        }
        return noValidSecondaryPixPos;
    }

    private static boolean getPosition(final ETADUtils.Burst burst, final Sentinel1Utils su, final PositionData data) {

        try {
            final double zeroDopplerTimeInDays = SARGeocoding.getZeroDopplerTime(
                    su.lineTimeInterval, su.wavelength, data.earthPoint, su.getOrbit());

            if (zeroDopplerTimeInDays == SARGeocoding.NonValidZeroDopplerTime) {
                return false;
            }

            final double zeroDopplerTime = zeroDopplerTimeInDays * Constants.secondsInDay;
            data.azimuthIndex = (zeroDopplerTime - burst.azimuthTimeMin) / burst.gridSamplingAzimuth;

            final double slantRangeTime = SARGeocoding.computeSlantRange(
                    zeroDopplerTimeInDays, su.getOrbit(), data.earthPoint, data.sensorPos) / Constants.lightSpeed;

            data.rangeIndex = (2.0*slantRangeTime - burst.rangeTimeMin) / burst.gridSamplingRange;

            if (!su.nearRangeOnLeft) {
                data.rangeIndex = burst.rangeExtent - 1 - data.rangeIndex;
            }
            return true;
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("getPosition", e);
        }
        return false;
    }

    private double[][] oneD2TwoD( final float[] oneD, final int rows, final int cols ) {

        if (oneD.length != (rows*cols)) {
            throw new IllegalArgumentException("Invalid array length");
        }
        double[][] twoD = new double[rows][cols];
        for ( int r = 0; r < rows; ++r) {
            for (int c = 0; c < cols; ++c) {
                twoD[r][c] = oneD[r*cols + c];
            }
        }
        return twoD;
    }

    private float[] twoD2OneD(final double[][] twoD) {

        final int rows = twoD.length;
        final int cols = twoD[0].length;
        final float[] oneD = new float[rows*cols];
        for (int r = 0; r < rows; ++r) {
            for (int c = 0; c < cols; ++c) {
                oneD[r*cols + c] = (float)twoD[r][c];
            }
        }
        return oneD;
    }

    private float[] computeCoregisteredSecondaryETADBurst(final TiePointGrid tpgSecondaryETADBurst,
                                                      final PixelPos[][] secondaryBurstPointPos,
                                                      final Resampling resampling) throws Exception{

        final int sbh = tpgSecondaryETADBurst.getGridHeight();
        final int sbw = tpgSecondaryETADBurst.getGridWidth();
        final double[][] secondaryBurst = oneD2TwoD(tpgSecondaryETADBurst.getTiePoints(), sbh, sbw);

        final BurstResamplingRaster resamplingRaster = new BurstResamplingRaster(0.0, secondaryBurst);
        final Resampling.Index resamplingIndex = resampling.createIndex();

        final int mbh = secondaryBurstPointPos.length;
        final int mbw = secondaryBurstPointPos[0].length;
        final double[][] coregisteredSecBurst = new double[mbh][mbw];
        for (int yy = 0; yy < mbh; ++yy) {
            for (int xx = 0; xx < mbw; ++xx) {
                final PixelPos secondaryPointPos = secondaryBurstPointPos[yy][xx];
                if (secondaryPointPos == null || secondaryPointPos.x < 0 || secondaryPointPos.x >= sbw ||
                        secondaryPointPos.y < 0 || secondaryPointPos.y >= sbh) {
                    coregisteredSecBurst[yy][xx] = noDataValue;
                    continue;
                }
                resampling.computeCornerBasedIndex(secondaryPointPos.x, secondaryPointPos.y, sbw, sbh, resamplingIndex);
                coregisteredSecBurst[yy][xx] = resampling.resample(resamplingRaster, resamplingIndex);
            }
        }
        return twoD2OneD(coregisteredSecBurst);
    }

    private static class BurstResamplingRaster implements Resampling.Raster {

        private final double[][] data;
        private final double noDataValue;

        public BurstResamplingRaster(final double noDataValue, final double[][] data) {
            this.data = data;
            this.noDataValue = noDataValue;
        }

        public final int getWidth() {
            return data[0].length;
        }

        public final int getHeight() {
            return data.length;
        }

        public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws Exception {
            boolean allValid = true;

            try {
                double val;
                int i = 0;
                while (i < y.length) {
                    int j = 0;
                    while (j < x.length) {
                        val = data[y[i]][x[j]];
                        if (noDataValue == val) {
                            val = Double.NaN;
                            allValid = false;
                        }
                        samples[i][j] = val;
                        ++j;
                    }
                    ++i;
                }
            } catch (Exception e) {
                SystemUtils.LOG.severe(e.getMessage());
                allValid = false;
            }
            return allValid;
        }
    }

    //^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^

    /**
     * Check source product validity.
     */
    private void checkSourceProductValidity() throws OperatorException {

        final MetadataElement mAbsRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct[0]);
        if(mAbsRoot == null) {
            throw new OperatorException("Abstracted Metadata not found");
        }
        final String mAcquisitionMode = mAbsRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE);
        for(Product product : sourceProduct) {
            final InputProductValidator validator1 = new InputProductValidator(product);
            validator1.checkIfSARProduct();
            validator1.checkIfSentinel1Product();
            validator1.checkIfSLC();
            // Coregistration here is burst-domain: computeTileStack walks numOfBursts and deramps
            // each burst, and the source bands are looked up as i_<swath>_<pol>. A debursted
            // product - or a polarimetric matrix built from one, which still declares SAMPLE_TYPE
            // COMPLEX and so passes checkIfSLC - has no burst geometry left to work with.
            validator1.checkIfTOPSARBurstProduct(true);

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            if(absRoot == null) {
                throw new OperatorException("Abstracted Metadata not found");
            }
            final String acquisitionMode = absRoot.getAttributeString(AbstractMetadata.ACQUISITION_MODE);
            if (!mAcquisitionMode.equals(acquisitionMode)) {
                throw new OperatorException("Source products should have the same acquisition modes");
            }
        }
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {

        targetProduct = new Product(
                referenceProduct.getName() + PRODUCT_SUFFIX,
                referenceProduct.getProductType(),
                referenceProduct.getSceneRasterWidth(),
                referenceProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(referenceProduct, targetProduct);

        final String[] referenceBandNames = referenceProduct.getBandNames();
        refSuffix = StackUtils.REF + StackUtils.createBandTimeStamp(referenceProduct);
        for (String bandName : referenceBandNames) {
            final Band srcBand = referenceProduct.getBand(bandName);
            if (srcBand instanceof VirtualBand) {
                continue;
            }

            Band targetBand;
            if (disableReramp) {
                targetBand = new Band(bandName + refSuffix, ProductData.TYPE_FLOAT32,
                        srcBand.getRasterWidth(), srcBand.getRasterHeight());

                targetBand.setUnit(srcBand.getUnit());
                targetBand.setDescription(srcBand.getDescription());
                if (srcBand.isNoDataValueUsed()) {
                    targetBand.setNoDataValue(srcBand.getNoDataValue());
                } else {
                    targetBand.setNoDataValue(noDataValue);
                }
                targetBand.setNoDataValueUsed(true);
                targetProduct.addBand(targetBand);

            } else {
                targetBand = ProductUtils.copyBand(bandName, referenceProduct, bandName + refSuffix,
                        targetProduct, true);
            }

            if(targetBand != null && targetBand.getUnit() != null && targetBand.getUnit().equals(Unit.IMAGINARY)) {
                int idx = targetProduct.getBandIndex(targetBand.getName());
                ReaderUtils.createVirtualIntensityBand(targetProduct, targetProduct.getBandAt(idx-1), targetBand, refSuffix);
            }
        }

        final Band referenceBand = referenceProduct.getBand(referenceBandNames[0]);
        final int referenceBandWidth = referenceBand.getRasterWidth();
        final int referenceBandHeight = referenceBand.getRasterHeight();

        if (outputDerampDemodPhase) {
            final Band refPhaseBand = new Band(
                    "derampDemodPhase" + refSuffix,
                    ProductData.TYPE_FLOAT32,
                    referenceBandWidth,
                    referenceBandHeight);

            refPhaseBand.setUnit("radian");
            refPhaseBand.setNoDataValue(Double.NaN);
            refPhaseBand.setNoDataValueUsed(true);
            targetProduct.addBand(refPhaseBand);
        }

        int i = 1;
        for(SecondaryData secondaryData : secondaryDataList) {
            final String[] secondaryBandNames = secondaryData.secondaryProduct.getBandNames();
            final String secSuffix = StackUtils.SEC + i + StackUtils.createBandTimeStamp(secondaryData.secondaryProduct);
            secondaryData.secSuffix = secSuffix;
            for (String bandName : secondaryBandNames) {
                final Band srcBand = secondaryData.secondaryProduct.getBand(bandName);
                if (srcBand instanceof VirtualBand) {
                    continue;
                }

                final Band targetBand = new Band(
                        bandName + secSuffix,
                        ProductData.TYPE_FLOAT32,
                        referenceBandWidth,
                        referenceBandHeight);

                targetBand.setUnit(srcBand.getUnit());
                targetBand.setDescription(srcBand.getDescription());
                // performInterpolation writes `noDataValue` for invalid positions regardless of maskOutAreaWithoutElevation,
                // so the no-data flag must always be set or downstream operators treat the sentinel as real data.
                targetBand.setNoDataValueUsed(true);
                targetBand.setNoDataValue(noDataValue);
                targetProduct.addBand(targetBand);
                targetBandToSecondaryBandMap.put(targetBand, srcBand);

                if (targetBand.getUnit().equals(Unit.IMAGINARY)) {
                    int idx = targetProduct.getBandIndex(targetBand.getName());
                    ReaderUtils.createVirtualIntensityBand(targetProduct, targetProduct.getBandAt(idx - 1), targetBand, secSuffix);
                }

                targetBandToSecondaryDataMap.put(targetBand, secondaryData);
            }

            copySecondaryMetadata(secondaryData.secondaryProduct);

            if (outputRangeAzimuthOffset) {
                final Band azOffsetBand = new Band(
                        "azOffset" + secSuffix,
                        ProductData.TYPE_FLOAT32,
                        referenceBandWidth,
                        referenceBandHeight);

                azOffsetBand.setUnit("Index");
                azOffsetBand.setNoDataValue(Double.NaN);
                azOffsetBand.setNoDataValueUsed(true);
                targetProduct.addBand(azOffsetBand);

                final Band rgOffsetBand = new Band(
                        "rgOffset" + secSuffix,
                        ProductData.TYPE_FLOAT32,
                        referenceBandWidth,
                        referenceBandHeight);

                rgOffsetBand.setUnit("Index");
                rgOffsetBand.setNoDataValue(Double.NaN);
                rgOffsetBand.setNoDataValueUsed(true);
                targetProduct.addBand(rgOffsetBand);
            }

            if (outputDerampDemodPhase) {
                final Band secPhaseBand = new Band(
                        "derampDemodPhase" + secSuffix,
                        ProductData.TYPE_FLOAT32,
                        referenceBandWidth,
                        referenceBandHeight);

                secPhaseBand.setUnit("radian");
                secPhaseBand.setNoDataValue(Double.NaN);
                secPhaseBand.setNoDataValueUsed(true);
                targetProduct.addBand(secPhaseBand);
            }
            ++i;
        }

        // set non-elevation areas to no data value for the reference bands using the secondary bands
        DEMAssistedCoregistrationOp.setReferenceValidPixelExpression(targetProduct, maskOutAreaWithoutElevation);

        if (outputDEM) {
            final Band elevBand = new Band(
                    "elevation",
                    ProductData.TYPE_FLOAT32,
                    referenceBandWidth,
                    referenceBandHeight);

            elevBand.setUnit(Unit.METERS);
            elevBand.setNoDataValue(demNoDataValue);
            elevBand.setNoDataValueUsed(true);
            targetProduct.addBand(elevBand);
        }
    }

    private void copySecondaryMetadata(final Product secondaryProduct) {

        final MetadataElement targetSecondaryMetadataRoot = AbstractMetadata.getSecondaryMetadata(targetProduct.getMetadataRoot());
        final MetadataElement secAbsMetadata = AbstractMetadata.getAbstractedMetadata(secondaryProduct);
        if (secAbsMetadata != null) {
            final String timeStamp = StackUtils.createBandTimeStamp(secondaryProduct);
            final MetadataElement targetSecondaryMetadata = new MetadataElement(secondaryProduct.getName() + timeStamp);
            targetSecondaryMetadataRoot.addElement(targetSecondaryMetadata);
            ProductUtils.copyMetadata(secAbsMetadata, targetSecondaryMetadata);
        }
    }

    /**
     * Update target product metadata.
     */
    private void updateTargetProductMetadata() {

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.coregistered_stack, 1);

        final MetadataElement inputElem = ProductInformation.getInputProducts(targetProduct);
        for(SecondaryData secondaryData : secondaryDataList) {
            final MetadataElement secInputElem = ProductInformation.getInputProducts(secondaryData.secondaryProduct);
            final MetadataAttribute[] secInputProductAttrbList = secInputElem.getAttributes();
            for (MetadataAttribute attrib : secInputProductAttrbList) {
                final MetadataAttribute inputAttrb = AbstractMetadata.addAbstractedAttribute(
                        inputElem, "InputProduct", ProductData.TYPE_ASCII, "", "");
                inputAttrb.getData().setElems(attrib.getData().getElemString());
            }
        }

        CreateStackOp.getBaselines(sourceProduct, targetProduct);
    }

    /**
     * Called by the framework in order to compute a tile for the given target band.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetTileMap   The target tiles associated with all target bands to be computed.
     * @param targetRectangle The rectangle of target tile.
     * @param pm              A progress monitor which should be used to determine computation cancelation requests.
     * @throws OperatorException
     *          If an error occurs during computation of the target raster.
     */
    @Override
     public void computeTileStack(Map<Band, Tile> targetTileMap, Rectangle targetRectangle, ProgressMonitor pm)
             throws OperatorException {

        try {
            final int tx0 = targetRectangle.x;
            final int ty0 = targetRectangle.y;
            final int tw = targetRectangle.width;
            final int th = targetRectangle.height;
            final int tyMax = ty0 + th;
            //System.out.println("tx0 = " + tx0 + ", ty0 = " + ty0 + ", tw = " + tw + ", th = " + th);

            if (!isElevationModelAvailable) {
                getElevationModel();
            }

            if (!burstOffsetComputed) {
                computeBurstOffset();
            }

            for (int burstIndex = 0; burstIndex < mSubSwath[subSwathIndex - 1].numOfBursts; burstIndex++) {
                final int firstLineIdx = burstIndex*mSubSwath[subSwathIndex - 1].linesPerBurst;
                final int lastLineIdx = firstLineIdx + mSubSwath[subSwathIndex - 1].linesPerBurst - 1;

                if (tyMax <= firstLineIdx || ty0 > lastLineIdx) {
                    continue;
                }

                final int ntx0 = tx0;
                final int ntw = tw;
                final int nty0 = Math.max(ty0, firstLineIdx);
                final int ntyMax = Math.min(tyMax, lastLineIdx + 1);
                final int nth = ntyMax - nty0;
                //System.out.println("burstIndex = " + burstIndex + ": ntx0 = " + ntx0 + ", nty0 = " + nty0 + ", ntw = " + ntw + ", nth = " + nth);

                double[] extendedAmount = {0.0, 0.0, 0.0, 0.0};
                computeExtendedAmount(ntx0, nty0, ntw, nth, extendedAmount);

                for(SecondaryData secondaryData : secondaryDataList) {
                    //secondaryData.print();

                    computePartialTile(subSwathIndex, burstIndex, ntx0, nty0, ntw, nth, targetTileMap,
                            secondaryData, extendedAmount);
                }
            }

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /**
     * Get elevation model.
     *
     * @throws Exception The exceptions.
     */
    private synchronized void getElevationModel() throws Exception {

        if (isElevationModelAvailable) return;
        try {
            if (externalDEMFile != null) { // if external DEM file is specified by user
                dem = new FileElevationModel(externalDEMFile, demResamplingMethod, externalDEMNoDataValue);
                demNoDataValue = externalDEMNoDataValue;
                demName = externalDEMFile.getPath();
                try {
                    demSamplingLat = Math.abs(dem.getGeoPos(new PixelPos(0, 1)).getLat() -
                            dem.getGeoPos(new PixelPos(0, 0)).getLat());

                    demSamplingLon = Math.abs(dem.getGeoPos(new PixelPos(1, 0)).getLon() -
                            dem.getGeoPos(new PixelPos(0, 0)).getLon());
                } catch (Exception e) {
                    throw new OperatorException("The DEM '" + demName + "' cannot be properly interpreted.");
                }

            } else {
                dem = DEMFactory.createElevationModel(demName, demResamplingMethod);
                demNoDataValue = dem.getDescriptor().getNoDataValue();
                demSamplingLat = (double)dem.getDescriptor().getTileWidthInDegrees() /
                        (double)dem.getDescriptor().getTileWidth();
                demSamplingLon = demSamplingLat;
            }
        } catch (Exception e) {
            DemReadException.rethrow(e);
            // Do NOT flag the DEM as available — downstream callers dereference `dem` and would NPE silently.
            throw new DemReadException("Unable to load elevation model '" +
                    (externalDEMFile != null ? externalDEMFile.getPath() : demName) + "': " + e.getMessage(), e);
        }
        isElevationModelAvailable = true;
    }

    private synchronized void computeBurstOffset() throws Exception {

        if (burstOffsetComputed) return;
        try {
            final int h = mSubSwath[subSwathIndex - 1].latitude.length;
            final int w = mSubSwath[subSwathIndex - 1].latitude[0].length;
            final PosVector earthPoint = new PosVector();
            // Reuse one GeoPos across the h*w tiepoint grid sweep — avoids ~h*w heap allocations.
            final GeoPos demGeoPos = new GeoPos();
            for (int i = 0; i < h; i++) {
                for (int j = 0; j < w; j++) {
                    final double lat = mSubSwath[subSwathIndex - 1].latitude[i][j];
                    final double lon = mSubSwath[subSwathIndex - 1].longitude[i][j];
                    demGeoPos.setLocation(lat, lon);
                    final double alt = DemReader.getElevation(dem, demGeoPos);
                    if (Double.isNaN(alt) || alt == demNoDataValue) {
                        continue;
                    }
                    GeoUtils.geo2xyzWGS84(lat, lon, alt, earthPoint);
                    final BurstIndices mBurstIndices = getBurstIndices(subSwathIndex, mSU, earthPoint);

                    if (mBurstIndices == null) {
                        continue;
                    }

                    for(SecondaryData secondaryData : secondaryDataList) {
                        if(secondaryData.burstOffset != -9999)
                            continue;

                        final Sentinel1Utils sSU = secondaryData.sSU;
                        final BurstIndices sBurstIndices = getBurstIndices(subSwathIndex, sSU, earthPoint);
                        if (mBurstIndices == null || sBurstIndices == null ||
                                (mBurstIndices.firstBurstIndex == -1 && mBurstIndices.secondBurstIndex == -1) ||
                                (sBurstIndices.firstBurstIndex == -1 && sBurstIndices.secondBurstIndex == -1)) {
                            continue;
                        }

                        if (mBurstIndices.inUpperPartOfFirstBurst == sBurstIndices.inUpperPartOfFirstBurst) {
                            secondaryData.burstOffset = sBurstIndices.firstBurstIndex - mBurstIndices.firstBurstIndex;
                        } else if (sBurstIndices.secondBurstIndex != -1 &&
                                mBurstIndices.inUpperPartOfFirstBurst == sBurstIndices.inUpperPartOfSecondBurst) {
                            secondaryData.burstOffset = sBurstIndices.secondBurstIndex - mBurstIndices.firstBurstIndex;
                        } else if (mBurstIndices.secondBurstIndex != -1 &&
                                mBurstIndices.inUpperPartOfSecondBurst == sBurstIndices.inUpperPartOfFirstBurst) {
                            secondaryData.burstOffset = sBurstIndices.firstBurstIndex - mBurstIndices.secondBurstIndex;
                        } else if (mBurstIndices.secondBurstIndex != -1 && sBurstIndices.secondBurstIndex != -1 &&
                                mBurstIndices.inUpperPartOfSecondBurst == sBurstIndices.inUpperPartOfSecondBurst) {
                            secondaryData.burstOffset = sBurstIndices.secondBurstIndex - mBurstIndices.secondBurstIndex;
                        }
                    }

                    boolean allComputed = true;
                    for(SecondaryData secondaryData : secondaryDataList) {
                        if (secondaryData.burstOffset == -9999) {
                            allComputed = false;
                            break;
                        }
                    }
                    if(!allComputed)
                        continue;

                    burstOffsetComputed = true;
                    return;
                }
            }

            for(SecondaryData secondaryData : secondaryDataList) {
                secondaryData.burstOffset = 0;
            }
            burstOffsetComputed = true;

        } catch (Throwable t) {
            DemReadException.rethrow(t);
            // Previously swallowed via printStackTrace(); that left burstOffsetComputed=false and the next
            // invocation re-ran the same broken computation. Surface as an OperatorException instead.
            throw new OperatorException("computeBurstOffset failed: " + t.getMessage(), t);
        }
    }

    private static BurstIndices getBurstIndices(final int subSwathIndex, final Sentinel1Utils su,
                                                final PosVector earthPoint) {

        try {
            Sentinel1Utils.SubSwathInfo subSwath = su.getSubSwath()[subSwathIndex - 1];

            final double zeroDopplerTimeInDays = SARGeocoding.getZeroDopplerTime(
                    su.lineTimeInterval, su.wavelength, earthPoint, su.getOrbit());

            if (zeroDopplerTimeInDays == SARGeocoding.NonValidZeroDopplerTime) {
                return null;
            }

            final double zeroDopplerTime = zeroDopplerTimeInDays * Constants.secondsInDay;

            BurstIndices burstIndices = new BurstIndices();
            int k = 0;
            for (int i = 0; i < subSwath.numOfBursts; i++) {
                if (zeroDopplerTime >= subSwath.burstFirstLineTime[i] && zeroDopplerTime < subSwath.burstLastLineTime[i]) {
                    boolean inUpperPartOfBurst = (zeroDopplerTime >=
                            (subSwath.burstFirstLineTime[i] + subSwath.burstLastLineTime[i])/2.0);

                    if (k == 0) {
                        burstIndices.firstBurstIndex = i;
                        burstIndices.inUpperPartOfFirstBurst = inUpperPartOfBurst;
                    } else {
                        burstIndices.secondBurstIndex = i;
                        burstIndices.inUpperPartOfSecondBurst = inUpperPartOfBurst;
                        break;
                    }
                    ++k;
                }
            }
            return burstIndices;

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("getBurstIndices", e);
        }
        return null;
    }

    private void computeExtendedAmount(final int x0, final int y0, final int w, final int h,
                                       final double[] extendedAmount)
            throws Exception {

        final GeoidModel egm = DEMFactory.getGeoidModel(dem);   // EGM2008 for the Copernicus DEM
        final double[][] egmWorkspace = new double[4][4];   // reused for every sea pixel

        final GeoPos geoPos = new GeoPos();
        final PositionData posData = new PositionData();
        double azExtendedAmountMax = -Double.MAX_VALUE;
        double azExtendedAmountMin = Double.MAX_VALUE;
        double rgExtendedAmountMax = -Double.MAX_VALUE;
        double rgExtendedAmountMin = Double.MAX_VALUE;

        for (int y = y0; y < y0 + h; y += 20) {
            final int burstIndex = getBurstIndex(y);

            for (int x = x0; x < x0 + w; x += 20) {
                final double azTime = getAzimuthTime(y, burstIndex);
                final double rgTime = getSlantRangeTime(x);
                final double lat = mSU.getLatitude(azTime, rgTime, subSwathIndex);
                final double lon = mSU.getLongitude(azTime, rgTime, subSwathIndex);
                geoPos.setLocation(lat, lon);
                Double alt = DemReader.getElevation(dem, geoPos);
                if (alt.equals(demNoDataValue)) {
                    alt = (double)egm.getEGM(lat, lon, egmWorkspace);
                }

                GeoUtils.geo2xyzWGS84(geoPos.getLat(), geoPos.getLon(), alt, posData.earthPoint);

                if (getPosition(subSwathIndex, burstIndex, mSU, posData)) {
                    double azExtendedAmount = posData.azimuthIndex - y;
                    double rgExtendedAmount = posData.rangeIndex - x;
                    if (azExtendedAmount > azExtendedAmountMax) {
                        azExtendedAmountMax = azExtendedAmount;
                    }
                    if (azExtendedAmount < azExtendedAmountMin) {
                        azExtendedAmountMin = azExtendedAmount;
                    }
                    if (rgExtendedAmount > rgExtendedAmountMax) {
                        rgExtendedAmountMax = rgExtendedAmount;
                    }
                    if (rgExtendedAmount < rgExtendedAmountMin) {
                        rgExtendedAmountMin = rgExtendedAmount;
                    }
                }
            }
        }

        if (azExtendedAmountMin != Double.MAX_VALUE && azExtendedAmountMin < 0.0) {
            extendedAmount[0] = azExtendedAmountMin;
        } else {
            extendedAmount[0] = 0.0;
        }

        if (azExtendedAmountMax != -Double.MAX_VALUE && azExtendedAmountMax > 0.0) {
            extendedAmount[1] = azExtendedAmountMax;
        } else {
            extendedAmount[1] = 0.0;
        }

        if (rgExtendedAmountMin != Double.MAX_VALUE && rgExtendedAmountMin < 0.0) {
            extendedAmount[2] = rgExtendedAmountMin;
        } else {
            extendedAmount[2] = 0.0;
        }

        if (rgExtendedAmountMax != -Double.MAX_VALUE && rgExtendedAmountMax > 0.0) {
            extendedAmount[3] = rgExtendedAmountMax;
        } else {
            extendedAmount[3] = 0.0;
        }
    }

    private int getBurstIndex(final int y) {
        for (int burstIndex = 0; burstIndex < mSubSwath[subSwathIndex - 1].numOfBursts; burstIndex++) {
            final int firstLineIdx = burstIndex*mSubSwath[subSwathIndex - 1].linesPerBurst;
            final int lastLineIdx = firstLineIdx + mSubSwath[subSwathIndex - 1].linesPerBurst - 1;
            if (y >= firstLineIdx && y <= lastLineIdx) {
                return burstIndex;
            }
        }
        return -1;
    }

    private double getAzimuthTime(final int y, final int burstIndex) {
        final Sentinel1Utils.SubSwathInfo subSwath = mSubSwath[subSwathIndex - 1];
        return subSwath.burstFirstLineTime[burstIndex] +
                (y - burstIndex * subSwath.linesPerBurst) * subSwath.azimuthTimeInterval;
    }

    private double getSlantRangeTime(final int x) {
        return mSubSwath[subSwathIndex - 1].slrTimeToFirstPixel + x * mSU.rangeSpacing / Constants.lightSpeed;
    }

    private void computePartialTile(final int subSwathIndex, final int mBurstIndex,
                                    final int x0, final int y0, final int w, final int h,
                                    final Map<Band, Tile> targetTileMap, final SecondaryData secondaryData,
                                    final double[] extendedAmount)
            throws Exception {

        final int sBurstIndex = mBurstIndex + secondaryData.burstOffset;
        if (sBurstIndex < 0 || sBurstIndex >= secondaryData.sSU.getSubSwath()[subSwathIndex - 1].numOfBursts) {
            return;
        }

        double[][] elevation = null;
        if (outputDEM) {
            elevation = new double[h][w];
        }

        final PixelPos[][] secondaryPixPos = new PixelPos[h][w];
        final boolean isSuccessful = computeSecondaryPixPos(
                subSwathIndex, mBurstIndex, sBurstIndex, x0, y0, w, h, extendedAmount, secondaryPixPos, secondaryData, elevation);

        if (!isSuccessful) {
            return;
        }

        if (outputRangeAzimuthOffset) {
            outputRangeAzimuthOffsets(x0, y0, w, h, targetTileMap, secondaryPixPos, subSwathIndex, secondaryData,
                    mBurstIndex, sBurstIndex);
        }

        if (outputDEM) {
            outputDEM(x0, y0, w, h, targetTileMap, elevation);
        }

        final int margin = selectedResampling.getKernelSize();
        final Rectangle sourceRectangle = getBoundingBox(secondaryPixPos, margin, subSwathIndex, sBurstIndex,
                secondaryData.sSU.getSubSwath());

        if (sourceRectangle == null) {
            return;
        }

        final double[][] secDerampDemodPhase = secondaryData.sSU.computeDerampDemodPhase(secondaryData.sSU.getSubSwath(),
                subSwathIndex, sBurstIndex, sourceRectangle);

        if (secDerampDemodPhase == null) {
            return;
        }

        final Rectangle targetRectangle = new Rectangle(x0, y0, w, h);
        final double[][] refDerampDemodPhase = mSU.computeDerampDemodPhase(mSubSwath,
                subSwathIndex, mBurstIndex, targetRectangle);

        if (refDerampDemodPhase == null) {
            return;
        }

        for(String polarization : mSU.getPolarizations()) {

            // reference bands
            if (disableReramp) {
                final Band referenceBandI = getBand(referenceProduct, "i_", swathIndexStr, polarization);
                final Band referenceBandQ = getBand(referenceProduct, "q_", swathIndexStr, polarization);
                final Tile referenceTileI = getSourceTile(referenceBandI, targetRectangle);
                final Tile referenceTileQ = getSourceTile(referenceBandQ, targetRectangle);

                if (referenceTileI == null || referenceTileQ == null) {
                    return;
                }

                final double[][] refDerampDemodI = new double[targetRectangle.height][targetRectangle.width];
                final double[][] refDerampDemodQ = new double[targetRectangle.height][targetRectangle.width];

                performDerampDemod(referenceTileI, referenceTileQ, targetRectangle, refDerampDemodPhase,
                        refDerampDemodI, refDerampDemodQ);

                saveReferenceBands(x0, y0, w, h, targetTileMap, refDerampDemodPhase, refDerampDemodI,
                        refDerampDemodQ, polarization);
            }

            // secondary bands
            final Band secondaryBandI = getBand(secondaryData.secondaryProduct, "i_", swathIndexStr, polarization);
            final Band secondaryBandQ = getBand(secondaryData.secondaryProduct, "q_", swathIndexStr, polarization);
            final Tile secondaryTileI = getSourceTile(secondaryBandI, sourceRectangle);
            final Tile secondaryTileQ = getSourceTile(secondaryBandQ, sourceRectangle);

            if (secondaryTileI == null || secondaryTileQ == null) {
                return;
            }

            final double[][] secDerampDemodI = new double[sourceRectangle.height][sourceRectangle.width];
            final double[][] secDerampDemodQ = new double[sourceRectangle.height][sourceRectangle.width];

            performDerampDemod(secondaryTileI, secondaryTileQ, sourceRectangle, secDerampDemodPhase,
                    secDerampDemodI, secDerampDemodQ);

            performInterpolation(x0, y0, w, h, sourceRectangle, secondaryTileI, secondaryTileQ, targetTileMap, secDerampDemodPhase,
                    secDerampDemodI, secDerampDemodQ, secondaryPixPos, subSwathIndex, sBurstIndex, secondaryData, polarization);
        }

    }

    private boolean computeSecondaryPixPos(final int subSwathIndex, final int mBurstIndex, final int sBurstIndex,
                                       final int x0, final int y0, final int w, final int h,
                                       final double[] extendedAmount, final PixelPos[][] secondaryPixelPos,
                                       final SecondaryData secondaryData,
                                       final double[][] elevation)
            throws Exception {

        try {
            final int xmin = x0 - (int)extendedAmount[3];
            final int ymin = y0 - (int)extendedAmount[1];
            final int ymax = y0 + h + (int)Math.abs(extendedAmount[0]);
            final int xmax = x0 + w + (int)Math.abs(extendedAmount[2]);

            // Compute lat/lon boundaries (with extensions) for target tile
            final double[] latLonMinMax = new double[4];
            computeImageGeoBoundary(subSwathIndex, mBurstIndex, xmin, xmax, ymin, ymax, latLonMinMax);

            final int[] latLonDEMIndices = getBoundaryInDEM(latLonMinMax);
            final int latMinIdx = latLonDEMIndices[0];
            final int latMaxIdx = latLonDEMIndices[1];
            final int lonMinIdx = latLonDEMIndices[2];
            final int lonMaxIdx = latLonDEMIndices[3];

            // Loop through all DEM points bounded by the indices computed above. For each point,
            // get its lat/lon and its azimuth/range indices in target image;
            final int numLines = latMinIdx - latMaxIdx;
            final int numPixels = lonMaxIdx - lonMinIdx;
            double[][] referenceAz = new double[numLines][numPixels];
            double[][] referenceRg = new double[numLines][numPixels];
            double[][] secondaryAz = new double[numLines][numPixels];
            double[][] secondaryRg = new double[numLines][numPixels];
            double[][] lat = new double[numLines][numPixels];
            double[][] lon = new double[numLines][numPixels];
            final PositionData posData = new PositionData();
            final PixelPos pix = new PixelPos();

            final GeoidModel egm = DEMFactory.getGeoidModel(dem);   // EGM2008 for the Copernicus DEM
            final double[][] egmWorkspace = new double[4][4];   // reused for every sea pixel

            boolean noValidSecondaryPixPos = true;
            for (int l = 0; l < numLines; l++) {
                for (int p = 0; p < numPixels; p++) {

                    pix.setLocation(lonMinIdx + p, latMaxIdx + l);
                    GeoPos gp = dem.getGeoPos(pix);
                    lat[l][p] = gp.lat;
                    lon[l][p] = gp.lon;

                    Double alt = DemReader.getElevation(dem, gp);
                    if (alt.equals(demNoDataValue) && !maskOutAreaWithoutElevation) { // get corrected elevation for 0
                        alt = (double)egm.getEGM(gp.lat, gp.lon, egmWorkspace);
                    }

                    if (!alt.equals(demNoDataValue)) {
                        GeoUtils.geo2xyzWGS84(gp.lat, gp.lon, alt, posData.earthPoint);
                        if(getPosition(subSwathIndex, mBurstIndex, mSU, posData)) {

                            referenceAz[l][p] = posData.azimuthIndex;
                            referenceRg[l][p] = posData.rangeIndex;
                            if (getPosition(subSwathIndex, sBurstIndex, secondaryData.sSU, posData)) {

                                secondaryAz[l][p] = posData.azimuthIndex;
                                secondaryRg[l][p] = posData.rangeIndex;
                                noValidSecondaryPixPos = false;
                                continue;
                            }
                        }
                    }

                    referenceAz[l][p] = invalidIndex;
                    referenceRg[l][p] = invalidIndex;
                }
            }

            if (noValidSecondaryPixPos) {
                return false;
            }

            // Compute azimuth/range offsets for pixels in target tile using Delaunay interpolation
            final org.jlinda.core.Window tileWindow = new org.jlinda.core.Window(y0, y0 + h - 1, x0, x0 + w - 1);

            //final double rgAzRatio = computeRangeAzimuthSpacingRatio(w, h, latLonMinMax);
            final double rgAzRatio = mSU.rangeSpacing / mSU.azimuthSpacing;

            final double[][] latArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
            final double[][] lonArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
            final double[][] azArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
            final double[][] rgArray = new double[(int)tileWindow.lines()][(int)tileWindow.pixels()];
            for (double[] data : azArray) {
                Arrays.fill(data, invalidIndex);
            }
            for (double[] data : rgArray) {
                Arrays.fill(data, invalidIndex);
            }

            TriangleInterpolator.ZData[] dataList = new TriangleInterpolator.ZData[] {
                    new TriangleInterpolator.ZData(secondaryAz, azArray),
                    new TriangleInterpolator.ZData(secondaryRg, rgArray),
                    new TriangleInterpolator.ZData(lat, latArray),
                    new TriangleInterpolator.ZData(lon, lonArray)
            };

            interpolateToTile(referenceAz, referenceRg, dataList, tileWindow, rgAzRatio);

            boolean allElementsAreNull = true;
            // Reuse one GeoPos for the entire w*h DEM sweep instead of allocating per pixel.
            final GeoPos demGeoPos = new GeoPos();
            for(int yy = 0; yy < h; yy++) {
                for (int xx = 0; xx < w; xx++) {
                    if (rgArray[yy][xx] == invalidIndex || azArray[yy][xx] == invalidIndex) {
                        secondaryPixelPos[yy][xx] = null;
                    } else {
                        if (maskOutAreaWithoutElevation || elevation != null) {
                            demGeoPos.setLocation(latArray[yy][xx], lonArray[yy][xx]);
                            final double alt = DemReader.getElevation(dem, demGeoPos);
                            if(elevation != null) {
                                elevation[yy][xx] = alt;
                            }
                            if (!Double.isNaN(alt) && alt != demNoDataValue) {
                                secondaryPixelPos[yy][xx] = new PixelPos(rgArray[yy][xx], azArray[yy][xx]);
                                allElementsAreNull = false;
                            } else {
                                secondaryPixelPos[yy][xx] = null;
                            }
                        } else {
                            secondaryPixelPos[yy][xx] = new PixelPos(rgArray[yy][xx], azArray[yy][xx]);
                            allElementsAreNull = false;
                        }
                    }
                }
            }

            return !allElementsAreNull;

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException("computeSecondaryPixPos", e);
        }

        return false;
    }

    /**
     * Linearly interpolate the quantities in dataList, known at the DEM grid points whose reference image
     * positions are referenceAz/referenceRg, onto the pixels of tileWindow.
     */
    private void interpolateToTile(final double[][] referenceAz, final double[][] referenceRg,
                                   final TriangleInterpolator.ZData[] dataList,
                                   final org.jlinda.core.Window tileWindow, final double rgAzRatio) throws Exception {

        final TileGridListener listener = tileGridListener;
        if (listener != null) {
            listener.onTileGrid(referenceAz, referenceRg, dataList, tileWindow, rgAzRatio);
        }
        if (useDelaunay) {
            TriangleInterpolator.gridDataLinear(referenceAz, referenceRg, dataList,
                    tileWindow, rgAzRatio, 1, 1, invalidIndex, 0);
        } else {
            GridTriangleInterpolator.gridDataLinear(referenceAz, referenceRg, dataList,
                    tileWindow, rgAzRatio, 1, 1, invalidIndex, 0);
        }
    }

    /**
     * Compute source image geodetic boundary (minimum/maximum latitude/longitude) from the its corner
     * latitude/longitude.
     *
     * @throws Exception The exceptions.
     */
    private void computeImageGeoBoundary(final int subSwathIndex, final int burstIndex,
                                         final int xMin, final int xMax, final int yMin, final int yMax,
                                         double[] latLonMinMax) throws Exception {

        final Sentinel1Utils.SubSwathInfo subSwath = mSubSwath[subSwathIndex - 1];

        final double azTimeMin = subSwath.burstFirstLineTime[burstIndex] +
                (yMin - burstIndex * subSwath.linesPerBurst) * subSwath.azimuthTimeInterval;

        final double azTimeMax = subSwath.burstFirstLineTime[burstIndex] +
                (yMax - burstIndex * subSwath.linesPerBurst) * subSwath.azimuthTimeInterval;

        final double rgTimeMin = subSwath.slrTimeToFirstPixel + xMin * mSU.rangeSpacing / Constants.lightSpeed;

        final double rgTimeMax = subSwath.slrTimeToFirstPixel + xMax * mSU.rangeSpacing / Constants.lightSpeed;

        final double latUL = mSU.getLatitude(azTimeMin, rgTimeMin, subSwathIndex);
        final double lonUL = mSU.getLongitude(azTimeMin, rgTimeMin, subSwathIndex);
        final double latUR = mSU.getLatitude(azTimeMin, rgTimeMax, subSwathIndex);
        final double lonUR = mSU.getLongitude(azTimeMin, rgTimeMax, subSwathIndex);
        final double latLL = mSU.getLatitude(azTimeMax, rgTimeMin, subSwathIndex);
        final double lonLL = mSU.getLongitude(azTimeMax, rgTimeMin, subSwathIndex);
        final double latLR = mSU.getLatitude(azTimeMax, rgTimeMax, subSwathIndex);
        final double lonLR = mSU.getLongitude(azTimeMax, rgTimeMax, subSwathIndex);

        final double[] lats = {latUL, latUR, latLL, latLR};
        final double[] lons = {lonUL, lonUR, lonLL, lonLR};
        getLatLonMinMax(lats, lons, latLonMinMax);
    }

    private void getLatLonMinMax(final double[] lats, final double[] lons, final double[] latLonMinMax) {
        double latMin = 90.0;
        double latMax = -90.0;
        for (double lat : lats) {
            if (lat < latMin) {
                latMin = lat;
            }
            if (lat > latMax) {
                latMax = lat;
            }
        }

        double lonMin = 180.0;
        double lonMax = -180.0;
        for (double lon : lons) {
            if (lon < lonMin) {
                lonMin = lon;
            }
            if (lon > lonMax) {
                lonMax = lon;
            }
        }

        latLonMinMax[0] = latMin;
        latLonMinMax[1] = latMax;
        latLonMinMax[2] = lonMin;
        latLonMinMax[3] = lonMax;
    }

    private int[] getBoundaryInDEM(final double[] latLonMinMax) throws Exception {

        final double delta = Math.max(demSamplingLat, demSamplingLon);
        final double extralat = 20*delta;
        final double extralon = 20*delta;

        final double latMin = latLonMinMax[0] - extralat;
        final double latMax = latLonMinMax[1] + extralat;
        final double lonMin = latLonMinMax[2] - extralon;
        final double lonMax = latLonMinMax[3] + extralon;

        // Compute lat/lon indices in DEM for the boundaries;
        final PixelPos upperLeft = dem.getIndex(new GeoPos(latMax, lonMin));
        final PixelPos lowerRight = dem.getIndex(new GeoPos(latMin, lonMax));
        final int latMaxIdx = (int)Math.floor(upperLeft.getY());
        final int latMinIdx = (int)Math.ceil(lowerRight.getY());
        final int lonMinIdx = (int)Math.floor(upperLeft.getX());
        final int lonMaxIdx = (int)Math.ceil(lowerRight.getX());

        return new int[]{latMinIdx, latMaxIdx, lonMinIdx, lonMaxIdx};
    }

    /**
     * Compute azimuth and range indices in SAR image for a given target point on the Earth's surface.
     */
    private static boolean getPosition(final int subSwathIndex, final int burstIndex, final Sentinel1Utils su,
                                       final PositionData data) {

        try {
            Sentinel1Utils.SubSwathInfo subSwath = su.getSubSwath()[subSwathIndex - 1];

            final double zeroDopplerTimeInDays = SARGeocoding.getZeroDopplerTime(
                    su.lineTimeInterval, su.wavelength, data.earthPoint, su.getOrbit());

            if (zeroDopplerTimeInDays == SARGeocoding.NonValidZeroDopplerTime) {
                return false;
            }

            final double zeroDopplerTime = zeroDopplerTimeInDays * Constants.secondsInDay;

            data.azimuthIndex = burstIndex * subSwath.linesPerBurst +
                    (zeroDopplerTime - subSwath.burstFirstLineTime[burstIndex]) / subSwath.azimuthTimeInterval;

            final double slantRange = SARGeocoding.computeSlantRange(
                    zeroDopplerTimeInDays, su.getOrbit(), data.earthPoint, data.sensorPos);

            if (!su.srgrFlag) {
                data.rangeIndex = (slantRange - subSwath.slrTimeToFirstPixel*Constants.lightSpeed) / su.rangeSpacing;
            } else {
                data.rangeIndex = SARGeocoding.computeRangeIndex(
                        su.srgrFlag, su.sourceImageWidth, su.firstLineUTC, su.lastLineUTC,
                        su.rangeSpacing, zeroDopplerTimeInDays, slantRange, su.nearEdgeSlantRange, su.srgrConvParams);
            }

            if (!su.nearRangeOnLeft) {
                data.rangeIndex = su.sourceImageWidth - 1 - data.rangeIndex;
            }
            return true;
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("getPosition", e);
        }
        return false;
    }

    /**
     * Get the source rectangle in secondary image that contains all the given pixels.
     */
    public static Rectangle getBoundingBox(
            final PixelPos[][] secondaryPixPos, final int margin, final int subSwathIndex, final int sBurstIndex,
            Sentinel1Utils.SubSwathInfo[] sSubswath) {

        final int firstLineIndex = sBurstIndex*sSubswath[subSwathIndex - 1].linesPerBurst;
        final int lastLineIndex = firstLineIndex + sSubswath[subSwathIndex - 1].linesPerBurst - 1;
        final int firstPixelIndex = 0;
        final int lastPixelIndex = sSubswath[subSwathIndex - 1].samplesPerBurst - 1;

        int minX = Integer.MAX_VALUE;
        int maxX = -Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxY = -Integer.MAX_VALUE;

        for (PixelPos[] secondaryPixPo : secondaryPixPos) {
            for (int j = 0; j < secondaryPixPos[0].length; j++) {
                if (secondaryPixPo[j] != null) {
                    final int x = (int) Math.floor(secondaryPixPo[j].getX());
                    final int y = (int) Math.floor(secondaryPixPo[j].getY());

                    if (x < minX) {
                        minX = x;
                    }
                    if (x > maxX) {
                        maxX = x;
                    }
                    if (y < minY) {
                        minY = y;
                    }
                    if (y > maxY) {
                        maxY = y;
                    }
                }
            }
        }

        minX = Math.max(minX - margin, firstPixelIndex);
        maxX = Math.min(maxX + margin, lastPixelIndex);
        minY = Math.max(minY - margin, firstLineIndex);
        maxY = Math.min(maxY + margin, lastLineIndex);

        if (minX > maxX || minY > maxY) {
            return null;
        }

        return new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    public static void performDerampDemod(final Tile tileI, final Tile tileQ,
                                   final Rectangle rectangle, final double[][] derampDemodPhase,
                                   final double[][] derampDemodI, final double[][] derampDemodQ) {

        try {
            final int x0 = rectangle.x;
            final int y0 = rectangle.y;
            final int xMax = x0 + rectangle.width;
            final int yMax = y0 + rectangle.height;

            final ProductData dataI = tileI.getDataBuffer();
            final ProductData dataQ = tileQ.getDataBuffer();
            final TileIndex index = new TileIndex(tileI);

            for (int y = y0; y < yMax; y++) {
                index.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < xMax; x++) {
                    final int idx = index.getIndex(x);
                    final int xx = x - x0;
                    final double valueI = dataI.getElemDoubleAt(idx);
                    final double valueQ = dataQ.getElemDoubleAt(idx);
                    final double cosPhase = Math.cos(derampDemodPhase[yy][xx]);
                    final double sinPhase = Math.sin(derampDemodPhase[yy][xx]);
                    derampDemodI[yy][xx] = valueI*cosPhase - valueQ*sinPhase;
                    derampDemodQ[yy][xx] = valueI*sinPhase + valueQ*cosPhase;
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("performDerampDemod", e);
        }
    }

    private void saveReferenceBands(final int x0, final int y0, final int w, final int h,
                                 final Map<Band, Tile> targetTileMap, final double[][] refDerampDemodPhase,
                                 final double[][] refDerampDemodI, final double[][] refDerampDemodQ,
                                 final String polarization) throws OperatorException {

        try {
            final Band iBand = getTargetBand("i_", refSuffix, polarization);
            final Band qBand = getTargetBand("q_", refSuffix, polarization);

            if (iBand == null || qBand == null) {
                throw new OperatorException("Unable to find reference target band i_/q_ with suffix '" + refSuffix +
                        "' for polarization " + polarization);
            }

            final Tile tgtTileI = targetTileMap.get(iBand);
            final Tile tgtTileQ = targetTileMap.get(qBand);
            final ProductData tgtBufferI = tgtTileI.getDataBuffer();
            final ProductData tgtBufferQ = tgtTileQ.getDataBuffer();
            final TileIndex tgtIndex = new TileIndex(tgtTileI);

            Tile tgtTilePhase;
            ProductData tgtBufferPhase = null;
            if (outputDerampDemodPhase) {
                final Band phaseBand = getTargetBand("derampDemodPhase", refSuffix, null);
                if(phaseBand == null) {
                    throw new OperatorException("derampDemodPhase not found");
                }
                tgtTilePhase = targetTileMap.get(phaseBand);
                tgtBufferPhase = tgtTilePhase.getDataBuffer();
            }

            for (int y = y0; y < y0 + h; y++) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < x0 + w; x++) {
                    final int xx = x - x0;
                    final int tgtIdx = tgtIndex.getIndex(x);
                    tgtBufferI.setElemDoubleAt(tgtIdx, refDerampDemodI[yy][xx]);
                    tgtBufferQ.setElemDoubleAt(tgtIdx, refDerampDemodQ[yy][xx]);

                    if (outputDerampDemodPhase && tgtBufferPhase != null) {
                        tgtBufferPhase.setElemFloatAt(tgtIdx, (float)refDerampDemodPhase[yy][xx]);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("saveReferenceBands", e);
        }
    }

    private void performInterpolation(final int x0, final int y0, final int w, final int h,
                                      final Rectangle sourceRectangle, final Tile secondaryTileI, final Tile secondaryTileQ,
                                      final Map<Band, Tile> targetTileMap, final double[][] derampDemodPhase,
                                      final double[][] derampDemodI, final double[][] derampDemodQ,
                                      final PixelPos[][] secondaryPixPos, final int subswathIndex, final int sBurstIndex,
                                      final SecondaryData secondaryData, final String polarization) throws OperatorException {

        try {
            final ResamplingRaster resamplingRasterI = new ResamplingRaster(secondaryTileI, derampDemodI);
            final ResamplingRaster resamplingRasterQ = new ResamplingRaster(secondaryTileQ, derampDemodQ);
            final ResamplingRaster resamplingRasterPhase = new ResamplingRaster(secondaryTileI, derampDemodPhase);

            final Band iBand = getTargetBand("i_", secondaryData.secSuffix, polarization);
            final Band qBand = getTargetBand("q_", secondaryData.secSuffix, polarization);

            if (iBand == null || qBand == null) {
                throw new OperatorException("Unable to find secondary target band i_/q_ with suffix '" +
                        secondaryData.secSuffix + "' for polarization " + polarization);
            }

            final Tile tgtTileI = targetTileMap.get(iBand);
            final Tile tgtTileQ = targetTileMap.get(qBand);
            final ProductData tgtBufferI = tgtTileI.getDataBuffer();
            final ProductData tgtBufferQ = tgtTileQ.getDataBuffer();
            final TileIndex tgtIndex = new TileIndex(tgtTileI);

            Tile tgtTilePhase;
            ProductData tgtBufferPhase = null;
            if (outputDerampDemodPhase) {
                final Band phaseBand = getTargetBand("derampDemodPhase", secondaryData.secSuffix, null);
                if(phaseBand == null) {
                    throw new OperatorException("derampDemodPhase not found");
                }
                tgtTilePhase = targetTileMap.get(phaseBand);
                tgtBufferPhase = tgtTilePhase.getDataBuffer();
            }

            final Resampling.Index resamplingIndex = selectedResampling.createIndex();

            final int sxMin = sourceRectangle.x;
            final int syMin = sourceRectangle.y;
            final int sxMax = sourceRectangle.x + sourceRectangle.width - 1;
            final int syMax = sourceRectangle.y + sourceRectangle.height - 1;

            for (int y = y0; y < y0 + h; y++) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < x0 + w; x++) {
                    final int xx = x - x0;
                    final int tgtIdx = tgtIndex.getIndex(x);
                    final PixelPos secondaryPixelPos = secondaryPixPos[yy][xx];

                    if (secondaryPixelPos == null || secondaryPixelPos.x < sxMin || secondaryPixelPos.x > sxMax ||
                            secondaryPixelPos.y < syMin || secondaryPixelPos.y > syMax) {

                        tgtBufferI.setElemDoubleAt(tgtIdx, noDataValue);
                        tgtBufferQ.setElemDoubleAt(tgtIdx, noDataValue);

                        if (outputDerampDemodPhase) {
                            tgtBufferPhase.setElemFloatAt(tgtIdx, (float)noDataValue);
                        }
                        continue;
                    }

                    selectedResampling.computeCornerBasedIndex(
                            secondaryPixelPos.x - sourceRectangle.x, secondaryPixelPos.y - sourceRectangle.y,
                            sourceRectangle.width, sourceRectangle.height, resamplingIndex);

                    final double samplePhase = selectedResampling.resample(resamplingRasterPhase, resamplingIndex);
                    final double cosPhase = Math.cos(samplePhase);
                    final double sinPhase = Math.sin(samplePhase);
                    double sampleI = selectedResampling.resample(resamplingRasterI, resamplingIndex);
                    double sampleQ = selectedResampling.resample(resamplingRasterQ, resamplingIndex);

                    double rerampRemodI;
                    if (Double.isNaN(sampleI)) {
                        sampleI = noDataValue;
                        rerampRemodI = noDataValue;
                    } else {
                        rerampRemodI = sampleI * cosPhase + sampleQ * sinPhase;
                    }

                    double rerampRemodQ;
                    if (Double.isNaN(sampleQ)) {
                        sampleQ = noDataValue;
                        rerampRemodQ = noDataValue;
                    } else {
                        rerampRemodQ = -sampleI * sinPhase + sampleQ * cosPhase;
                    }

                    if (disableReramp) {
                        tgtBufferI.setElemDoubleAt(tgtIdx, sampleI);
                        tgtBufferQ.setElemDoubleAt(tgtIdx, sampleQ);
                    } else {
                        tgtBufferI.setElemDoubleAt(tgtIdx, rerampRemodI);
                        tgtBufferQ.setElemDoubleAt(tgtIdx, rerampRemodQ);
                    }

                    if (outputDerampDemodPhase) {
                        tgtBufferPhase.setElemFloatAt(tgtIdx, (float)samplePhase);
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("performInterpolation", e);
        }
    }

    private void performInterpolationOnETADBand(
            final int x0, final int y0, final int w, final int h, final Rectangle sourceRectangle,
            final Map<Band, Tile> targetTileMap, final PixelPos[][] secPixPos, final SecondaryData secData,
            final String bandName) throws OperatorException {

        try {
            final Band secETADBand = secData.secondaryProduct.getBand(bandName);
            final Tile secETADTile = getSourceTile(secETADBand, sourceRectangle);
            final double[][] secETADData = getETADData(secETADTile, sourceRectangle);

            final Band tgtETADBand = getTargetBand(bandName, secData.secSuffix, null);
            final Tile tgtETADTile = targetTileMap.get(tgtETADBand);
            final ProductData tgtETADBuffer = tgtETADTile.getDataBuffer();
            final TileIndex tgtIndex = new TileIndex(tgtETADTile);

            final ResamplingRaster resamplingRaster = new ResamplingRaster(secETADTile, secETADData);
            final Resampling.Index resamplingIndex = selectedResampling.createIndex();

            final int sxMin = sourceRectangle.x;
            final int syMin = sourceRectangle.y;
            final int sxMax = sourceRectangle.x + sourceRectangle.width - 1;
            final int syMax = sourceRectangle.y + sourceRectangle.height - 1;

            for (int y = y0; y < y0 + h; ++y) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;

                for (int x = x0; x < x0 + w; ++x) {
                    final int xx = x - x0;
                    final int tgtIdx = tgtIndex.getIndex(x);

                    final PixelPos secPixelPos = secPixPos[yy][xx];
                    if (secPixelPos == null || secPixelPos.x < sxMin || secPixelPos.x > sxMax ||
                            secPixelPos.y < syMin || secPixelPos.y > syMax) {

                        tgtETADBuffer.setElemDoubleAt(tgtIdx, noDataValue);
                        continue;
                    }

                    selectedResampling.computeCornerBasedIndex(
                            secPixelPos.x - sourceRectangle.x, secPixelPos.y - sourceRectangle.y,
                            sourceRectangle.width, sourceRectangle.height, resamplingIndex);

                    double sample = selectedResampling.resample(resamplingRaster, resamplingIndex);

                    tgtETADBuffer.setElemDoubleAt(tgtIdx, sample);
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("performInterpolationOnETADCorrection", e);
        }
    }

    static double[][] getETADData(final Tile tile, final Rectangle rectangle) {

        try {
            final int x0 = rectangle.x;
            final int y0 = rectangle.y;
            final int xMax = x0 + rectangle.width;
            final int yMax = y0 + rectangle.height;
            final double[][] corr = new double[rectangle.height][rectangle.width];

            final ProductData data = tile.getDataBuffer();
            final TileIndex index = new TileIndex(tile);

            for (int y = y0; y < yMax; y++) {
                index.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < xMax; x++) {
                    final int idx = index.getIndex(x);
                    corr[yy][x - x0] = data.getElemDoubleAt(idx);
                }
            }
            return corr;

        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("getETADCorrection", e);
        }
        return null;
    }

    public static Band getBand(
            final Product product, final String prefix, final String swathIndexStr, final String polarization) {

        final String[] bandNames = product.getBandNames();
        for (String bandName:bandNames) {
            if (bandName.contains(prefix) && bandName.contains(swathIndexStr) && bandName.contains(polarization)) {
                return product.getBand(bandName);
            }
        }
        return null;
    }

    private boolean isSecondaryPixPosValid(final PixelPos secondaryPixPos, final int subswathIndex, final int sBurstIndex,
                                       final Sentinel1Utils.SubSwathInfo[] sSubswath) {
        return (secondaryPixPos != null &&
                secondaryPixPos.y >= sSubswath[subswathIndex - 1].linesPerBurst*sBurstIndex &&
                secondaryPixPos.y < sSubswath[subswathIndex - 1].linesPerBurst*(sBurstIndex+1));
    }

    private void outputRangeAzimuthOffsets(final int x0, final int y0, final int w, final int h,
                                           final Map<Band, Tile> targetTileMap, final PixelPos[][] secondaryPixPos,
                                           final int subSwathIndex, final SecondaryData secondaryData,
                                           final int mBurstIndex, final int sBurstIndex) {

        try {
            final Band azOffsetBand = getTargetBand("azOffset", secondaryData.secSuffix, null);
            final Band rgOffsetBand = getTargetBand("rgOffset", secondaryData.secSuffix, null);

            if (azOffsetBand == null || rgOffsetBand == null) {
                return;
            }

            //Sentinel1Utils.SubSwathInfo mSubSwath = mSU.getSubSwath()[subSwathIndex - 1];
            //Sentinel1Utils.SubSwathInfo sSubSwath = secondaryData.sSU.getSubSwath()[subSwathIndex - 1];

            final Tile tgtTileAzOffset = targetTileMap.get(azOffsetBand);
            final Tile tgtTileRgOffset = targetTileMap.get(rgOffsetBand);
            final ProductData tgtBufferAzOffset = tgtTileAzOffset.getDataBuffer();
            final ProductData tgtBufferRgOffset = tgtTileRgOffset.getDataBuffer();
            final TileIndex tgtIndex = new TileIndex(tgtTileAzOffset);

            for (int y = y0; y < y0 + h; y++) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < x0 + w; x++) {
                    final int tgtIdx = tgtIndex.getIndex(x);
                    final int xx = x - x0;

                    if (secondaryPixPos[yy][xx] == null) {
                        tgtBufferAzOffset.setElemFloatAt(tgtIdx, (float) noDataValue);
                        tgtBufferRgOffset.setElemFloatAt(tgtIdx, (float) noDataValue);
                    } else {
/*
                        final double mta = mSubSwath.burstFirstLineTime[mBurstIndex] +
                                (y - mBurstIndex*mSubSwath.linesPerBurst)*mSubSwath.azimuthTimeInterval;

                        final double mY = (mta - mSubSwath.burstFirstLineTime[0]) / mSubSwath.azimuthTimeInterval;

                        final double sta = sSubSwath.burstFirstLineTime[sBurstIndex] +
                                (secondaryPixPos[yy][xx].y - sBurstIndex*sSubSwath.linesPerBurst)*sSubSwath.azimuthTimeInterval;

                        final double sY = (sta - sSubSwath.burstFirstLineTime[0]) / sSubSwath.azimuthTimeInterval;

                        final float yOffset = (float)(mY - sY);

                        tgtBufferAzOffset.setElemFloatAt(tgtIdx, yOffset);
                        tgtBufferRgOffset.setElemFloatAt(tgtIdx, (float)(x - secondaryPixPos[yy][xx].x));
*/
                        //tgtBufferAzOffset.setElemFloatAt(tgtIdx, (float)(y - secondaryPixPos[yy][xx].y));
                        //tgtBufferRgOffset.setElemFloatAt(tgtIdx, (float)(x - secondaryPixPos[yy][xx].x));
                        tgtBufferAzOffset.setElemFloatAt(tgtIdx, (float)(secondaryPixPos[yy][xx].y));
                        tgtBufferRgOffset.setElemFloatAt(tgtIdx, (float)(secondaryPixPos[yy][xx].x));
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("outputRangeAzimuthOffsets", e);
        }
    }

    private void outputDEM(final int x0, final int y0, final int w, final int h,
                           final Map<Band, Tile> targetTileMap, final double[][] elevation) {

        try {
            final Band elevBand = getTargetBand("elevation", null, null);
            if (elevBand == null) {
                return;
            }

            final Tile tgtTileElev = targetTileMap.get(elevBand);
            final ProductData tgtBufferElev = tgtTileElev.getDataBuffer();
            final TileIndex tgtIndex = new TileIndex(tgtTileElev);

            for (int y = y0; y < y0 + h; y++) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < x0 + w; x++) {
                    final int tgtIdx = tgtIndex.getIndex(x);
                    final int xx = x - x0;
                    tgtBufferElev.setElemFloatAt(tgtIdx, (float)(elevation[yy][xx]));
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("outputDEM", e);
        }
    }

    private Band getTargetBand(final String name, final String tag, final String pol) {

        final Band[] targetBands = targetProduct.getBands();
        for (Band band : targetBands) {
            final String bandName = band.getName();
            if (bandName.contains(name)) {
                if (tag != null) {
                    if(bandName.contains(tag)) {
                        if (pol == null) {
                            return band;
                        } else if (bandName.contains(pol)) {
                            return band;
                        }
                    }
                } else {
                    if (pol == null) {
                        return band;
                    } else if (bandName.contains(pol)) {
                        return band;
                    }
                }
            }
        }
        return null;
    }

    private static class PositionData {
        final PosVector earthPoint = new PosVector();
        final PosVector sensorPos = new PosVector();
        double azimuthIndex;
        double rangeIndex;
    }

    public static class ResamplingRaster implements Resampling.Raster {

        private final Tile tile;
        private final double[][] data;
        private final boolean usesNoData;
        private final double noDataValue;

        public ResamplingRaster(final Tile tile, final double[][] data) {
            this.tile = tile;
            this.data = data;
            final RasterDataNode rasterDataNode = tile.getRasterDataNode();
            this.usesNoData = rasterDataNode.isNoDataValueUsed();
            this.noDataValue = rasterDataNode.getNoDataValue();
        }

        public final int getWidth() {
            return tile.getWidth();
        }

        public final int getHeight() {
            return tile.getHeight();
        }

        public boolean getSamples(final int[] x, final int[] y, final double[][] samples) throws Exception {
            boolean allValid = true;

            try {
                double val;
                int i = 0;
                while (i < y.length) {
                    int j = 0;
                    while (j < x.length) {
                        val = data[y[i]][x[j]];

                        if (usesNoData) {
                            if (noDataValue == val) {
                                val = Double.NaN;
                                allValid = false;
                            }
                        }
                        samples[i][j] = val;
                        ++j;
                    }
                    ++i;
                }
            } catch (Exception e) {
                SystemUtils.LOG.severe(e.getMessage());
                allValid = false;
            }

            return allValid;
        }
    }

    private static class BurstIndices {
        int firstBurstIndex = -1;
        int secondBurstIndex = -1;
        boolean inUpperPartOfFirstBurst = false;
        boolean inUpperPartOfSecondBurst = false;
    }

    private static class SecondaryData {
        Product secondaryProduct;
        Sentinel1Utils sSU;
        int burstOffset = -9999;
        String secSuffix;
        boolean foundETADCorrection = false;
        boolean foundETADHeight = false;
        boolean foundETADGradient = false;

        SecondaryData(final Product product) throws Exception {
            this.secondaryProduct = product;
            this.sSU = new Sentinel1Utils(product);

            sSU.computeDopplerRate();
            sSU.computeReferenceTime();
        }

        public void print() {
            SystemUtils.LOG.info(secSuffix +" burstOffset="+burstOffset);
        }
    }

    /**
     * The SPI is used to register this operator in the graph processing framework
     * via the SPI configuration file
     * {@code META-INF/services/org.esa.snap.core.gpf.OperatorSpi}.
     * This class may also serve as a factory for new operator instances.
     *
     * @see OperatorSpi#createOperator()
     * @see OperatorSpi#createOperator(java.util.Map, java.util.Map)
     */
    public static class Spi extends OperatorSpi {
        public Spi() {
            super(BackGeocodingOp.class);
        }
    }
}
