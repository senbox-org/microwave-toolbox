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
package eu.esa.sar.insar.gpf.coregistration;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.OrbitStateVectors;
import eu.esa.sar.commons.SARGeocoding;
import eu.esa.sar.insar.gpf.support.SARPosition;
import eu.esa.sar.commons.SARUtils;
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
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.dem.dataio.DEMFactory;
import org.esa.snap.dem.dataio.GeoidModel;
import org.esa.snap.dem.dataio.FileElevationModel;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.OrbitStateVector;
import org.esa.snap.engine_utilities.datamodel.ProductInformation;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.datamodel.PosVector;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.eo.GeoUtils;
import org.esa.snap.engine_utilities.util.Maths;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.gpf.StackUtils;
import org.esa.snap.engine_utilities.gpf.TileIndex;
import org.jlinda.core.delaunay.TriangleInterpolator;
import org.jlinda.core.geom.DemReadException;

import java.awt.*;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Co-registering non-burst products based on orbits and DEM.
 */
@OperatorMetadata(alias = "DEM-Assisted-Coregistration",
        category = "Radar/Coregistration",
        authors = "Jun Lu, Luis Veci",
        version = "1.0",
        copyright = "Copyright (C) 2016 by Array Systems Computing Inc.",
        description = "Orbit and DEM based co-registration")
public final class DEMAssistedCoregistrationOp extends Operator {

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

    @Parameter(label = "Tile Extension [%]", description = "Margin around each tile for the triangulation of the DEM, in percent of the tile size. "
            + "It is at least five cells of the DEM.", interval = "[0, *)",
            defaultValue = "50")
    private int tileExtensionPercent = 50;

    @Parameter(defaultValue = "true", label = "Mask out areas with no elevation")
    private boolean maskOutAreaWithoutElevation = true;

    @Parameter(defaultValue = "false", label = "Output Range and Azimuth Offset")
    private boolean outputRangeAzimuthOffset = false;

    private Resampling selectedResampling;
    private Product referenceProduct;
    private Product[] secondaryProducts;
    private Metadata refMetadata = new Metadata();
    private Metadata[] secMetadatas;
    private volatile ElevationModel dem = null;
    private volatile boolean isElevationModelAvailable = false;
    private double demNoDataValue = 0; // no data value for DEM
    private double noDataValue = 0.0;
    private GeoCoding targetGeoCoding = null;
    private final HashMap<Band, Band> secondaryBandToTargetBandMap = new HashMap<>(2);
    private double[] sceneHeightRange = null;
    private static final double invalidIndex = -9999.0;
    private static final int MIN_MARGIN_DEM_CELLS = 5;
    private static final int HEIGHT_SAMPLES = 200;   // along the longer side
    private static final double LOWEST_TERRAIN = -600;   // metres above the ellipsoid
    private static final double HIGHEST_TERRAIN = 9000;
    private static final int OUTLINE_STEPS = 8;   // points on each side of a tile
    private final AtomicBoolean warnedOfEmptyTile = new AtomicBoolean();

    private static final String PRODUCT_SUFFIX = "_Stack";

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public DEMAssistedCoregistrationOp() {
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

            if (sourceProduct.length < 2) {
                throw new OperatorException("Please select two or more source products");
            }

            if (checkIfS1SLCProduct()) {
                throw new OperatorException("For coregistration of S-1 TOPS SLC products, please use S-1 Back Geocoding");
            }

            referenceProduct = sourceProduct[0];
            secondaryProducts = new Product[sourceProduct.length-1];
            System.arraycopy(sourceProduct, 1, secondaryProducts, 0, secondaryProducts.length);

            getProductMetadata(referenceProduct, refMetadata);
            secMetadatas = new Metadata[secondaryProducts.length];
            int i=0;
            for(Product secondaryProduct : secondaryProducts) {
                secMetadatas[i] = new Metadata();
                getProductMetadata(secondaryProduct, secMetadatas[i]);
                ++i;
            }

            if (externalDEMFile == null) {
                DEMFactory.checkIfDEMInstalled(demName);
            }

            DEMFactory.validateDEM(demName, referenceProduct);

            selectedResampling = ResamplingFactory.createResampling(resamplingType);
            if(selectedResampling == null) {
                throw new OperatorException("Resampling method "+ resamplingType + " is invalid");
            }

            createTargetProduct();

            updateTargetProductMetadata();

            noDataValue = referenceProduct.getBandAt(0).getNoDataValue();

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private boolean checkIfS1SLCProduct() throws OperatorException {
        final MetadataElement mAbsRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct[0]);
        if (mAbsRoot == null) {
            throw new OperatorException("Cannot find the abstracted metadata for product "+ sourceProduct[0].getName());
        }
        String mission = mAbsRoot.getAttributeString(AbstractMetadata.MISSION);
        String productType = mAbsRoot.getAttributeString(AbstractMetadata.PRODUCT_TYPE, "");
        return mission != null && productType != null && mission.startsWith("SENTINEL-1") && productType.equals("SLC");
    }

    static void getProductMetadata(final Product sourceProduct, final Metadata metadata) throws Exception {

        metadata.product = sourceProduct;

        readMetadata(AbstractMetadata.getAbstractedMetadata(sourceProduct),
                sourceProduct.getSceneRasterWidth(), sourceProduct.getSceneRasterHeight(), metadata);

        final TiePointGrid incidenceAngle = OperatorUtils.getIncidenceAngle(sourceProduct);
        metadata.nearRangeOnLeft = SARGeocoding.isNearRangeOnLeft(incidenceAngle, metadata.sourceImageWidth);
    }

    /** All but the side near range is on, which only a product's tie points tell. */
    static void readMetadata(final MetadataElement absRoot, final int width, final int height,
                             final Metadata metadata) throws Exception {

        metadata.sourceImageWidth = width;
        metadata.sourceImageHeight = height;

        metadata.absRoot = absRoot;

        metadata.srgrFlag = AbstractMetadata.getAttributeBoolean(metadata.absRoot, AbstractMetadata.srgr_flag);

        metadata.wavelength = SARUtils.getRadarWavelength(metadata.absRoot);

        metadata.rangeSpacing = AbstractMetadata.getAttributeDouble(
                metadata.absRoot, AbstractMetadata.range_spacing);

        metadata.azimuthSpacing = AbstractMetadata.getAttributeDouble(
                metadata.absRoot, AbstractMetadata.azimuth_spacing);

        metadata.firstLineTime = AbstractMetadata.parseUTC(
                metadata.absRoot.getAttributeString(AbstractMetadata.first_line_time)).getMJD(); // in days

        metadata.lastLineTime = AbstractMetadata.parseUTC(
                metadata.absRoot.getAttributeString(AbstractMetadata.last_line_time)).getMJD(); // in days

        metadata.lineTimeInterval = metadata.absRoot.getAttributeDouble(
                AbstractMetadata.line_time_interval) / Constants.secondsInDay; // s to day

        OrbitStateVector[] orbitStateVectors = AbstractMetadata.getOrbitStateVectors(
                metadata.absRoot);

        metadata.orbit = new OrbitStateVectors(
                orbitStateVectors, metadata.firstLineTime, metadata.lineTimeInterval, metadata.sourceImageHeight);


        if (metadata.srgrFlag) {
            metadata.srgrConvParams = AbstractMetadata.getSRGRCoefficients(metadata.absRoot);
        } else {
            metadata.nearEdgeSlantRange = AbstractMetadata.getAttributeDouble(
                    metadata.absRoot, AbstractMetadata.slant_range_to_first_pixel);
        }
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() throws Exception {

        targetProduct = new Product(
                OperatorUtils.createProductName(referenceProduct.getName(), PRODUCT_SUFFIX),
                referenceProduct.getProductType(),
                referenceProduct.getSceneRasterWidth(),
                referenceProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(referenceProduct, targetProduct);

        final java.util.List<String> referenceProductBands = new ArrayList<>(referenceProduct.getNumBands());
        final String[] referenceBandNames = referenceProduct.getBandNames();
        final String refSuffix = StackUtils.REF + StackUtils.createBandTimeStamp(referenceProduct);
        for (String bandName : referenceBandNames) {
            if (!isStackBand(referenceProduct, referenceProduct.getBand(bandName))) {
                continue;
            }

            if(targetProduct.getBand(bandName + refSuffix) != null) {
                continue;
            }

            final Band targetBand = ProductUtils.copyBand(
                    bandName, referenceProduct, bandName + refSuffix, targetProduct, true);

            referenceProductBands.add(targetBand.getName());

            if(targetBand != null && Unit.IMAGINARY.equals(targetBand.getUnit())) {
                int idx = targetProduct.getBandIndex(targetBand.getName());
                ReaderUtils.createVirtualIntensityBand(targetProduct, targetProduct.getBandAt(idx - 1), targetBand, refSuffix);
            }
        }

        final Band referenceBand = referenceProduct.getBand(referenceBandNames[0]);
        final int referenceBandWidth = referenceBand.getRasterWidth();
        final int referenceBandHeight = referenceBand.getRasterHeight();

        final HashMap<Band, Band> targetBandToSecondaryBandMap = new HashMap<>(2);
        int k = 0;
        for(Product secondaryProduct : secondaryProducts) {
            k++;
            final String[] secondaryBandNames = secondaryProduct.getBandNames();
            final String secSuffix = StackUtils.SEC + k + StackUtils.createBandTimeStamp(secondaryProduct);
            for (String bandName : secondaryBandNames) {
                final Band srcBand = secondaryProduct.getBand(bandName);
                if (!isStackBand(secondaryProduct, srcBand)) {
                    continue;
                }

                if (targetProduct.getBand(bandName + secSuffix) != null) {
                    continue;
                }

                final Band targetBand = new Band(
                        bandName + secSuffix,
                        ProductData.TYPE_FLOAT32,
                        referenceBandWidth,
                        referenceBandHeight);

                targetBand.setUnit(srcBand.getUnit());
                targetBand.setDescription(srcBand.getDescription());
                targetProduct.addBand(targetBand);
                targetBandToSecondaryBandMap.put(targetBand, srcBand);
                secondaryBandToTargetBandMap.put(srcBand, targetBand);

                if(targetBand.getUnit().equals(Unit.IMAGINARY)) {
                    int idx = targetProduct.getBandIndex(targetBand.getName());
                    ReaderUtils.createVirtualIntensityBand(targetProduct, targetProduct.getBandAt(idx - 1), targetBand, secSuffix);
                }
            }

            copySecondaryMetadata(secondaryProduct);
        }

        StackUtils.saveReferenceProductBandNames(
                targetProduct, referenceProductBands.toArray(new String[0]));

        StackUtils.saveSecondaryProductNames(sourceProduct, targetProduct,
                referenceProduct, targetBandToSecondaryBandMap);

        // set non-elevation areas to no data value for the reference bands using the secondary bands
        setReferenceValidPixelExpression(targetProduct, maskOutAreaWithoutElevation);

        if (outputRangeAzimuthOffset) {
            final Band azOffsetBand = new Band(
                    "azOffset",
                    ProductData.TYPE_FLOAT32,
                    referenceBandWidth,
                    referenceBandHeight);

            azOffsetBand.setUnit("Index");
            targetProduct.addBand(azOffsetBand);

            final Band rgOffsetBand = new Band(
                    "rgOffset",
                    ProductData.TYPE_FLOAT32,
                    referenceBandWidth,
                    referenceBandHeight);

            rgOffsetBand.setUnit("Index");
            targetProduct.addBand(rgOffsetBand);
        }

        targetGeoCoding = targetProduct.getSceneGeoCoding();
    }

    public static void setReferenceValidPixelExpression(final Product targetProduct,
                                                     final boolean maskOutAreaWithoutElevation) {
        if(maskOutAreaWithoutElevation) {
            Band secBand = null;
            for(Band tgtBand : targetProduct.getBands()) {
                if(StackUtils.isSecondaryBand(tgtBand.getName(), targetProduct)) {
                    secBand = tgtBand;
                    break;
                }
            }

            if(secBand != null) {
                for (Band tgtBand : targetProduct.getBands()) {
                    if (StackUtils.isReferenceBand(tgtBand.getName(), targetProduct)) {
                        tgtBand.setValidPixelExpression(secBand.getName());
                    }
                }
            }
        }
    }

    private void copySecondaryMetadata(final Product secondaryProduct) {

        final MetadataElement targetSecondaryMetadataRoot = AbstractMetadata.getSecondaryMetadata(
                targetProduct.getMetadataRoot());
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
        final MetadataElement abstractedMetadata = AbstractMetadata.getAbstractedMetadata(targetProduct);
        if(abstractedMetadata != null) {
            abstractedMetadata.setAttributeInt("collocated_stack", 1);
        }

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);
        AbstractMetadata.setAttribute(absTgt, AbstractMetadata.coregistered_stack, 1);

        final MetadataElement inputElem = ProductInformation.getInputProducts(targetProduct);
        for(Product secondaryProduct : secondaryProducts) {
            final MetadataElement secInputElem = ProductInformation.getInputProducts(secondaryProduct);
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
            //System.out.println("tx0 = " + tx0 + ", ty0 = " + ty0 + ", tw = " + tw + ", th = " + th);

            if (!isElevationModelAvailable) {
                getElevationModel();
            }

            final ReferencePoints points = computeReferencePoints(tx0, ty0, tw, th);
            if (points.azimuth.size() == 0) {
                if (warnedOfEmptyTile.compareAndSet(false, true)) {
                    SystemUtils.LOG.warning(String.format("DEM-Assisted-Coregistration: DEM '%s' has no point in the " +
                            "tile at x=%d, y=%d; the secondaries stay empty there (reported once)", demName, tx0, ty0));
                }
                return;
            }

            for(Metadata secondaryMetadata : secMetadatas) {
                final PixelPos[][] secondaryPixPos = computeSecondaryPixPos(tx0, ty0, tw, th, points, secondaryMetadata);

                if (secondaryPixPos == null) {
                    continue;
                }

                if (outputRangeAzimuthOffset) {
                    outputRangeAzimuthOffsets(tx0, ty0, tw, th, targetTileMap, secondaryPixPos);
                }

                final int margin = selectedResampling.getKernelSize();
                final Rectangle sourceRectangle = getBoundingBox(secondaryMetadata, secondaryPixPos, margin);

                if (sourceRectangle == null) {
                    continue;
                }

                performInterpolation(tx0, ty0, tw, th, sourceRectangle, targetTileMap, secondaryPixPos, secondaryMetadata);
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
            } else {
                dem = DEMFactory.createElevationModel(demName, demResamplingMethod);
                demNoDataValue = dem.getDescriptor().getNoDataValue();
            }
        } catch (Exception e) {
            DemReadException.rethrow(e);
            // do not flag the DEM as available: the tiles would be computed without it
            throw new DemReadException("Unable to load elevation model '" +
                    (externalDEMFile != null ? externalDEMFile.getPath() : demName) + "': " + e.getMessage(), e);
        }
        isElevationModelAvailable = true;
    }

    /** DEM points in and around a tile: their place in the reference image and on the ground. */
    private static final class ReferencePoints {
        final DoubleList azimuth = new DoubleList();
        final DoubleList range = new DoubleList();
        final DoubleList lat = new DoubleList();
        final DoubleList lon = new DoubleList();
        final DoubleList x = new DoubleList();
        final DoubleList y = new DoubleList();
        final DoubleList z = new DoubleList();
    }

    /** The DEM points whose position in the reference image is in the tile or in the margin around it. */
    private ReferencePoints computeReferencePoints(final int x0, final int y0, final int w, final int h) throws Exception {
        final GeoidModel egm = DEMFactory.getGeoidModel(dem);   // EGM2008 for the Copernicus DEM
        final double[][] egmWorkspace = new double[4][4];   // reused for every sea pixel
        final Rectangle demRectangle = getDEMRectangle(x0, y0, w, h, egm);

        final double[] demStep = getDEMStep();
        final double demCell = Math.max(demStep[0], demStep[1]);   // near the poles tracks run east-west
        final double azMargin = Math.max(h * tileExtensionPercent / 100.0,
                MIN_MARGIN_DEM_CELLS * demCell / refMetadata.azimuthSpacing);
        final double rgMargin = Math.max(w * tileExtensionPercent / 100.0,
                MIN_MARGIN_DEM_CELLS * demCell / refMetadata.rangeSpacing);

        final ReferencePoints points = new ReferencePoints();
        final SARPosition refSARPosition = createSARPosition(refMetadata);
        final SARPosition.PositionData posData = new SARPosition.PositionData();
        final PixelPos pix = new PixelPos();
        double firstLon = Double.NaN;

        for (int l = 0; l < demRectangle.height; l++) {
            for (int p = 0; p < demRectangle.width; p++) {
                pix.setLocation(demRectangle.x + p, demRectangle.y + l);
                final GeoPos gp = dem.getGeoPos(pix);
                if (!gp.isValid()) {
                    continue;
                }
                final double alt = getHeight(gp, egm, egmWorkspace);

                GeoUtils.geo2xyzWGS84(gp.lat, gp.lon, alt, posData.earthPoint);
                if (!refSARPosition.getPosition(posData)) {
                    continue;
                }
                final double azimuth = posData.azimuthIndex;
                final double range = posData.rangeIndex;
                if (azimuth >= y0 - azMargin && azimuth <= y0 + h + azMargin
                        && range >= x0 - rgMargin && range <= x0 + w + rgMargin) {
                    if (Double.isNaN(firstLon)) {
                        firstLon = gp.lon;
                    }
                    points.azimuth.add(azimuth);
                    points.range.add(range);
                    points.lat.add(gp.lat);
                    points.lon.add(unwrap(gp.lon, firstLon));   // it is interpolated between the points
                    points.x.add(posData.earthPoint.x);
                    points.y.add(posData.earthPoint.y);
                    points.z.add(posData.earthPoint.z);
                }
            }
        }
        return points;
    }

    private PixelPos[][] computeSecondaryPixPos(final int x0, final int y0, final int w, final int h,
                                                final ReferencePoints points, final Metadata secMetadata) {

        try {
            final DoubleList refAz = new DoubleList();
            final DoubleList refRg = new DoubleList();
            final DoubleList secAz = new DoubleList();
            final DoubleList secRg = new DoubleList();
            final DoubleList lat = new DoubleList();
            final DoubleList lon = new DoubleList();

            final SARPosition secSARPosition = createSARPosition(secMetadata);
            final SARPosition.PositionData posData = new SARPosition.PositionData();
            for (int i = 0; i < points.azimuth.size(); i++) {
                posData.earthPoint.x = points.x.get(i);
                posData.earthPoint.y = points.y.get(i);
                posData.earthPoint.z = points.z.get(i);
                if (secSARPosition.getPosition(posData)) {
                    refAz.add(points.azimuth.get(i));
                    refRg.add(points.range.get(i));
                    secAz.add(posData.azimuthIndex);
                    secRg.add(posData.rangeIndex);
                    lat.add(points.lat.get(i));
                    lon.add(points.lon.get(i));
                }
            }

            if (refAz.size() == 0) {
                return null;
            }

            // Compute azimuth/range offsets for pixels in target tile using Delaunay interpolation
            final org.jlinda.core.Window tileWindow = new org.jlinda.core.Window(y0, y0 + h - 1, x0, x0 + w - 1);

            final double rgAzRatio = refMetadata.rangeSpacing / refMetadata.azimuthSpacing;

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
                    new TriangleInterpolator.ZData(secAz.toArray(), azArray),
                    new TriangleInterpolator.ZData(secRg.toArray(), rgArray),
                    new TriangleInterpolator.ZData(lat.toArray(), latArray),
                    new TriangleInterpolator.ZData(lon.toArray(), lonArray)
            };

            TriangleInterpolator.gridDataLinear(refAz.toArray(), refRg.toArray(), dataList,
                                                tileWindow, rgAzRatio, 1, 1, invalidIndex, 0);

            boolean allElementsAreNull = true;
            final PixelPos[][] secondaryPixelPos = new PixelPos[h][w];

            // Reuse one GeoPos across all w*h DEM lookups (otherwise this allocates a new
            // GeoPos per pixel on every coregistration tile).
            final GeoPos demGeoPos = new GeoPos();
            for(int yy = 0; yy < h; yy++) {
                for (int xx = 0; xx < w; xx++) {
                    if (rgArray[yy][xx] == invalidIndex || azArray[yy][xx] == invalidIndex ||
                            rgArray[yy][xx] < 0 || rgArray[yy][xx] >= secMetadata.sourceImageWidth ||
                            azArray[yy][xx] < 0 || azArray[yy][xx] >= secMetadata.sourceImageHeight) {
                        secondaryPixelPos[yy][xx] = null;
                    } else {
                        if (maskOutAreaWithoutElevation) {
                            demGeoPos.setLocation(latArray[yy][xx], lonArray[yy][xx]);
                            final double alt = dem.getElevation(demGeoPos);
                            // Replaced Double.equals (boxed) with primitive comparison + NaN guard;
                            // NaN-as-no-data was previously letting masked pixels through.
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

            if (allElementsAreNull) {
                return null;
            }

            return secondaryPixelPos;

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException("computeSecondaryPixPos", e);
        }

        return null;
    }

    static SARPosition createSARPosition(final Metadata metadata) {
        return new SARPosition(
                metadata.firstLineTime,
                metadata.lastLineTime,
                metadata.lineTimeInterval,
                metadata.wavelength,
                metadata.rangeSpacing,
                metadata.sourceImageWidth,
                metadata.srgrFlag,
                metadata.nearEdgeSlantRange,
                metadata.nearRangeOnLeft,
                metadata.orbit,
                metadata.srgrConvParams);
    }

    /** Height above the ellipsoid, the geoid where the DEM has no data. */
    private double getHeight(final GeoPos geoPos, final GeoidModel egm, final double[][] egmWorkspace) throws Exception {
        final double height = dem.getElevation(geoPos);
        // Double.compare: the no-data value may be NaN
        return Double.compare(height, demNoDataValue) == 0 ? egm.getEGM(geoPos.lat, geoPos.lon, egmWorkspace) : height;
    }

    /** Extent in metres of a DEM cell along latitude and longitude, at the centre of the reference image. */
    private double[] getDEMStep() throws Exception {
        final GeoPos centre = targetGeoCoding.getGeoPos(new PixelPos(
                refMetadata.sourceImageWidth / 2.0, refMetadata.sourceImageHeight / 2.0), null);
        final PixelPos index = dem.getIndex(centre);
        final GeoPos g0 = dem.getGeoPos(new PixelPos(index.x, index.y));
        final GeoPos gx = dem.getGeoPos(new PixelPos(index.x + 1, index.y));
        final GeoPos gy = dem.getGeoPos(new PixelPos(index.x, index.y + 1));
        final double metresPerDegree = Math.toRadians(Constants.semiMajorAxis);
        return new double[]{(Math.abs(gx.lat - g0.lat) + Math.abs(gy.lat - g0.lat)) * metresPerDegree,
                (Math.abs(unwrap(gx.lon, g0.lon) - g0.lon) + Math.abs(unwrap(gy.lon, g0.lon) - g0.lon))
                        * metresPerDegree * Math.cos(Math.toRadians(centre.lat))};
    }

    /** The longitude, plus or minus 360 degrees, that is closest to another. */
    private static double unwrap(final double lon, final double closeTo) {
        return lon + 360 * Math.rint((closeTo - lon) / 360);
    }

    /**
     * The part of the DEM that can hold the terrain seen in a tile. The terrain at height h that has the
     * range of a pixel lies h / tan(incidence angle) further from the sensor than the point at height 0, often
     * several tiles away. The tile is therefore placed at the lowest and the highest height of the
     * terrain: first of the whole scene, then of the rectangle this gives.
     */
    private Rectangle getDEMRectangle(final int x0, final int y0, final int w, final int h,
                                      final GeoidModel egm) throws Exception {
        final double[] sceneHeights = getSceneHeightRange(egm);
        final Rectangle rectangle = getDEMRectangle(dem, targetGeoCoding, refMetadata, x0, y0, w, h, sceneHeights,
                tileExtensionPercent);
        return getDEMRectangle(dem, targetGeoCoding, refMetadata, x0, y0, w, h, getHeightRange(rectangle, egm),
                tileExtensionPercent);
    }

    /**
     * The DEM indices covered by the outline of an image part at the given heights. The outline is followed in DEM
     * indices, not in latitude and longitude: a projected DEM may be rotated against these by any angle.
     *
     * @param extensionPercent added on each side, in percent of the part's own size
     */
    static Rectangle getDEMRectangle(final ElevationModel dem, final GeoCoding geoCoding, final Metadata metadata,
                                     final int x0, final int y0, final int w, final int h, final double[] heights,
                                     final double extensionPercent) throws Exception {
        // the product's own geocoding stays the least that is covered
        final Rectangle2D.Double own = new Rectangle2D.Double(0, 0, -1, -1);
        final Rectangle2D.Double all = new Rectangle2D.Double(0, 0, -1, -1);
        double firstLon = Double.NaN;
        for (int i = 0; i < 4 * OUTLINE_STEPS; i++) {
            final double t = (i % OUTLINE_STEPS) / (double) OUTLINE_STEPS;
            final int side = i / OUTLINE_STEPS;
            final double u = side == 0 ? t : side == 1 ? 1 : side == 2 ? 1 - t : 0;
            final double v = side == 0 ? 0 : side == 1 ? t : side == 2 ? 1 : 1 - t;
            final double x = x0 + u * w;
            final double y = y0 + v * h;
            final GeoPos start = geoCoding.getGeoPos(new PixelPos(x, y), null);
            if (!start.isValid()) {
                continue;
            }
            if (Double.isNaN(firstLon)) {
                firstLon = start.lon;
            }
            addIndex(dem, start, firstLon, own);
            for (double height : heights) {
                final GeoPos geoPos = geolocate(metadata, x, y, height, start);
                if (geoPos != null) {
                    addIndex(dem, geoPos, firstLon, all);
                }
            }
        }
        if (own.width < 0) {
            return new Rectangle();
        }
        if (all.width >= 0) {
            all.add(own);
        } else {
            all.setRect(own);
        }
        final double extraX = own.width * extensionPercent / 100.0 + MIN_MARGIN_DEM_CELLS;
        final double extraY = own.height * extensionPercent / 100.0 + MIN_MARGIN_DEM_CELLS;
        final int minX = (int) Math.floor(all.getMinX() - extraX);
        final int minY = (int) Math.floor(all.getMinY() - extraY);
        final int maxX = (int) Math.ceil(all.getMaxX() + extraX);
        final int maxY = (int) Math.ceil(all.getMaxY() + extraY);
        return new Rectangle(minX, minY, maxX - minX, maxY - minY);
    }

    private static void addIndex(final ElevationModel dem, final GeoPos geoPos, final double closeToLon,
                                 final Rectangle2D.Double box) throws Exception {
        final PixelPos index = dem.getIndex(new GeoPos(geoPos.lat, unwrap(geoPos.lon, closeToLon)));
        if (index == null || !Double.isFinite(index.x) || !Double.isFinite(index.y)) {
            return;
        }
        if (box.width < 0) {
            box.setRect(index.x, index.y, 0, 0);
        } else {
            box.add(index.x, index.y);
        }
    }

    /** The lowest and the highest terrain that can be in the reference image; computed once. */
    private synchronized double[] getSceneHeightRange(final GeoidModel egm) throws Exception {
        if (sceneHeightRange == null) {
            double[] range = {0, 0};
            // higher terrain beyond the footprint is imaged too: widen until no more is found
            for (int i = 0; i < 5; i++) {
                final double[] found = getHeightRange(getDEMRectangle(dem, targetGeoCoding, refMetadata, 0, 0,
                        refMetadata.sourceImageWidth, refMetadata.sourceImageHeight, range, 0), egm);
                if (found[0] >= range[0] && found[1] <= range[1]) {
                    break;
                }
                range = new double[]{Math.min(range[0], found[0]), Math.max(range[1], found[1])};
            }
            sceneHeightRange = range;
        }
        return sceneHeightRange;
    }

    /**
     * Lowest and highest terrain in a part of the DEM, from a grid of samples. Between the samples the terrain
     * may be higher or lower by half their distance, a slope of 45 degrees.
     */
    double[] getHeightRange(final Rectangle demRectangle, final GeoidModel egm) throws Exception {
        final int step = Math.max(1, Math.max(demRectangle.width, demRectangle.height) / HEIGHT_SAMPLES);
        final double[][] egmWorkspace = new double[4][4];
        final PixelPos pix = new PixelPos();
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        for (int y = demRectangle.y; y < demRectangle.y + demRectangle.height; y += step) {
            for (int x = demRectangle.x; x < demRectangle.x + demRectangle.width; x += step) {
                pix.setLocation(x, y);
                final GeoPos geoPos = dem.getGeoPos(pix);
                if (!geoPos.isValid()) {
                    continue;
                }
                final double height = getHeight(geoPos, egm, egmWorkspace);
                if (height < LOWEST_TERRAIN || height > HIGHEST_TERRAIN) {
                    continue;   // a void that the no-data value does not name
                }
                if (height < min) {
                    min = height;
                }
                if (height > max) {
                    max = height;
                }
            }
        }
        if (min > max) {
            return new double[]{0, 0};
        }
        final double[] demStep = getDEMStep();
        final double margin = step == 1 ? 0 : 0.5 * step * Math.max(demStep[0], demStep[1]);
        return new double[]{min - margin, max + margin};
    }

    /**
     * The point at a height above the ellipsoid that is seen at a pixel of an image: at the pixel's slant
     * range from the sensor, in the zero-Doppler plane of its line.
     *
     * @param start a point nearby, on the side the sensor looks to
     * @return null when there is none
     */
    static GeoPos geolocate(final Metadata metadata, final double x, final double y, final double height,
                                    final GeoPos start) {
        final double time = metadata.firstLineTime + y * metadata.lineTimeInterval;
        final double pixel = metadata.nearRangeOnLeft ? x : metadata.sourceImageWidth - 1 - x;
        double slantRange = metadata.nearEdgeSlantRange + pixel * metadata.rangeSpacing;
        if (metadata.srgrFlag) {
            final AbstractMetadata.SRGRCoefficientList[] lists = metadata.srgrConvParams;
            if (lists == null || lists.length == 0) {
                return null;
            }
            int idx = 0;
            while (idx + 1 < lists.length && time >= lists[idx + 1].timeMJD) {
                idx++;
            }
            slantRange = Maths.computePolynomialValue(
                    pixel * metadata.rangeSpacing + lists[idx].ground_range_origin, lists[idx].coefficients);
        }

        final OrbitStateVectors.PositionVelocity sensor = metadata.orbit.getPositionVelocity(time);
        final double speed = Math.sqrt(sensor.velocity.x * sensor.velocity.x
                + sensor.velocity.y * sensor.velocity.y + sensor.velocity.z * sensor.velocity.z);
        final double a = Constants.semiMajorAxis + height;
        final double b = Constants.semiMinorAxis + height;

        // Newton's method for range, Doppler and ellipsoid, all three in metres
        final PosVector p = new PosVector();
        GeoUtils.geo2xyzWGS84(start.lat, start.lon, height, p);
        for (int i = 0; i < 20; i++) {
            final double dx = p.x - sensor.position.x, dy = p.y - sensor.position.y, dz = p.z - sensor.position.z;
            final double r = Math.sqrt(dx * dx + dy * dy + dz * dz);
            final double e = Math.sqrt((p.x * p.x + p.y * p.y) / (a * a) + p.z * p.z / (b * b));
            final double[] f = {r - slantRange,
                    (dx * sensor.velocity.x + dy * sensor.velocity.y + dz * sensor.velocity.z) / speed,
                    a * (e - 1)};
            final double[] j0 = {dx / r, dy / r, dz / r};
            final double[] j1 = {sensor.velocity.x / speed, sensor.velocity.y / speed, sensor.velocity.z / speed};
            final double[] j2 = {p.x / (a * e), p.y / (a * e), a * p.z / (b * b * e)};

            // Cramer's rule through the cross products of the rows
            final double[] c12 = cross(j1, j2), c20 = cross(j2, j0), c01 = cross(j0, j1);
            final double det = j0[0] * c12[0] + j0[1] * c12[1] + j0[2] * c12[2];
            final double sx = (f[0] * c12[0] + f[1] * c20[0] + f[2] * c01[0]) / det;
            final double sy = (f[0] * c12[1] + f[1] * c20[1] + f[2] * c01[1]) / det;
            final double sz = (f[0] * c12[2] + f[1] * c20[2] + f[2] * c01[2]) / det;
            p.x -= sx;
            p.y -= sy;
            p.z -= sz;
            if (Math.abs(sx) + Math.abs(sy) + Math.abs(sz) < 0.01) {
                final GeoPos geoPos = new GeoPos();
                GeoUtils.xyz2geoWGS84(new double[]{p.x, p.y, p.z}, geoPos);
                return geoPos;
            }
        }
        return null;
    }

    private static double[] cross(final double[] u, final double[] v) {
        return new double[]{u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0]};
    }

    /**
     * Get the source rectangle in secondary image that contains all the given pixels.
     */
    private Rectangle getBoundingBox(final Metadata secMetadata,
            final PixelPos[][] secondaryPixPos, final int margin) {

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

        minX = Math.max(minX - margin, 0);
        maxX = Math.min(maxX + margin, secMetadata.sourceImageWidth - 1);
        minY = Math.max(minY - margin, 0);
        maxY = Math.min(maxY + margin, secMetadata.sourceImageHeight - 1);

        if (minX > maxX || minY > maxY) {
            return null;
        }

        return new Rectangle(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private void performInterpolation(final int x0, final int y0, final int w, final int h,
                                      final Rectangle sourceRectangle, final Map<Band, Tile> targetTileMap,
                                      final PixelPos[][] secondaryPixPos, final Metadata secMetadata) {

        try {
            final Product secondaryProduct = secMetadata.product;
            final Band[] secondaryBands = getStackBands(secondaryProduct);
            final int numSecBands = secondaryBands.length;

            Tile targetTile = null;
            final ProductData[] targetBuffers = new ProductData[numSecBands];
            final ResamplingRaster[] secResamplingRasters = new ResamplingRaster[numSecBands];

            int k = 0;
            for (Band secBand : secondaryBands) {
                final Band targetBand = secondaryBandToTargetBandMap.get(secBand);
                targetTile = targetTileMap.get(targetBand);
                targetBuffers[k] = targetTile.getDataBuffer();

                final Tile secTile = getSourceTile(secBand, sourceRectangle);
                final ProductData secBuffer = secTile.getDataBuffer();
                secResamplingRasters[k] = new ResamplingRaster(secTile, secBuffer);
                k++;
            }

            final TileIndex tgtIndex = new TileIndex(targetTile);

            final Resampling.Index resamplingIndex = selectedResampling.createIndex();

            for (int y = y0; y < y0 + h; y++) {
                tgtIndex.calculateStride(y);
                final int yy = y - y0;
                for (int x = x0; x < x0 + w; x++) {
                    final int tgtIdx = tgtIndex.getIndex(x);
                    final PixelPos secondaryPixelPos = secondaryPixPos[yy][x - x0];

                    if (secondaryPixelPos == null) {
                        continue;
                    }

                    selectedResampling.computeCornerBasedIndex(secondaryPixelPos.x, secondaryPixelPos.y,
                            secMetadata.sourceImageWidth, secMetadata.sourceImageHeight, resamplingIndex);

                    saveToTargetBand(resamplingIndex, secResamplingRasters, targetBuffers, tgtIdx);
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("performInterpolation", e);
        }
    }

    /**
     * The stack holds the measured bands. When a product offers its complex samples as amplitude and phase with
     * virtual i and q, the stack holds i and q instead: a phase cannot be resampled.
     */
    private static boolean isStackBand(final Product product, final Band band) {
        boolean virtualComplex = false;
        for (Band b : product.getBands()) {
            if (isComplex(b)) {
                virtualComplex = b instanceof VirtualBand;
                if (!virtualComplex) {
                    break;
                }
            }
        }
        return virtualComplex ? isComplex(band) : !(band instanceof VirtualBand);
    }

    private static boolean isComplex(final Band band) {
        return Unit.REAL.equals(band.getUnit()) || Unit.IMAGINARY.equals(band.getUnit());
    }

    private Band[] getStackBands(final Product product) {
        final java.util.List<Band> bandList = new ArrayList<>(product.getNumBands());
        for (Band band : product.getBands()) {
            if (isStackBand(product, band)) {
                bandList.add(band);
            }
        }
        return bandList.toArray(new Band[0]);
    }

    private void saveToTargetBand(final Resampling.Index resamplingIndex, final ResamplingRaster[] secResamplingRasters,
                                  final ProductData[] targetBuffers, final int tgtIdx) throws Exception {

        int i=0;
        for (ProductData targetBuffer : targetBuffers) {
            targetBuffer.setElemDoubleAt(tgtIdx, selectedResampling.resample(secResamplingRasters[i], resamplingIndex));
            ++i;
        }
    }

    private void outputRangeAzimuthOffsets(final int x0, final int y0, final int w, final int h,
                                           final Map<Band, Tile> targetTileMap, final PixelPos[][] secondaryPixPos) {

        try {
            final Band azOffsetBand = targetProduct.getBand("azOffset");
            final Band rgOffsetBand = targetProduct.getBand("rgOffset");

            if (azOffsetBand == null || rgOffsetBand == null) {
                return;
            }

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
                        tgtBufferAzOffset.setElemFloatAt(tgtIdx, (float)(secondaryPixPos[yy][xx].y));
                        tgtBufferRgOffset.setElemFloatAt(tgtIdx, (float)(secondaryPixPos[yy][xx].x));
                    }
                }
            }
        } catch (Throwable e) {
            OperatorUtils.catchOperatorException("outputRangeAzimuthOffsets", e);
        }
    }

    private static final class DoubleList {
        private double[] values = new double[1024];
        private int size = 0;

        void add(final double value) {
            if (size == values.length) {
                values = Arrays.copyOf(values, 2 * size);
            }
            values[size++] = value;
        }

        double get(final int i) {
            return values[i];
        }

        int size() {
            return size;
        }

        double[] toArray() {
            return Arrays.copyOf(values, size);
        }
    }

    private static class ResamplingRaster implements Resampling.Raster {

        private final Tile tile;
        private final ProductData dataBuffer;

        private ResamplingRaster(final Tile tile, final ProductData dataBuffer) {
            this.tile = tile;
            this.dataBuffer = dataBuffer;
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
                final TileIndex index = new TileIndex(tile);
                final int maxX = x.length;
                for (int i = 0; i < y.length; i++) {
                    index.calculateStride(y[i]);
                    for (int j = 0; j < maxX; j++) {
                        double v = dataBuffer.getElemDoubleAt(index.getIndex(x[j]));
                        samples[i][j] = v;
                    }
                }

            } catch (Exception e) {
                SystemUtils.LOG.severe(e.getMessage());
                allValid = false;
            }

            return allValid;
        }
    }

    static class Metadata {
        public Product product = null;
        public MetadataElement absRoot = null;
        public OrbitStateVectors orbit = null;
        public double firstLineTime = 0.0;
        public double lastLineTime = 0.0; // in days
        public double lineTimeInterval = 0.0;
        public double wavelength = 0.0;
        public double rangeSpacing = 0.0;
        public double azimuthSpacing = 0.0;
        public double nearEdgeSlantRange = 0.0; // in m
        public boolean srgrFlag = false;
        public boolean nearRangeOnLeft = false;
        public int sourceImageWidth = 0;
        public int sourceImageHeight = 0;
        public AbstractMetadata.SRGRCoefficientList[] srgrConvParams = null;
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
            super(DEMAssistedCoregistrationOp.class);
        }
    }
}
