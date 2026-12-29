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
import eu.esa.sar.insar.gpf.support.JAIFunctions;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.dataop.dem.ElevationModel;
import org.esa.snap.core.dataop.dem.ElevationModelDescriptor;
import org.esa.snap.core.dataop.dem.ElevationModelRegistry;
import org.esa.snap.core.dataop.resamp.Resampling;
import org.esa.snap.core.dataop.resamp.ResamplingFactory;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProduct;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.core.util.StringUtils;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.engine_utilities.eo.Constants;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.engine_utilities.gpf.ReaderUtils;
import org.esa.snap.engine_utilities.gpf.StackUtils;
import org.esa.snap.engine_utilities.util.ResourceUtils;
import org.jlinda.core.Orbit;
import org.jlinda.core.SLCImage;
import org.jlinda.core.coregistration.CPM;
import org.jlinda.core.coregistration.PolynomialModel;
import org.jlinda.core.coregistration.SimpleLUT;
import org.jlinda.core.coregistration.warp.WarpTablePlanner;
import org.jlinda.core.coregistration.warp.WarpTableMath;
import org.jlinda.core.coregistration.warp.WarpTile;
import org.jlinda.core.geom.DemReadException;
import org.jlinda.core.geom.DemReader;

import javax.media.jai.Interpolation;
import javax.media.jai.InterpolationTable;
import javax.media.jai.RenderedOp;
import javax.media.jai.WarpPolynomial;
import java.awt.*;
import java.awt.image.RenderedImage;
import java.io.File;
import java.util.*;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * Image co-registration is fundamental for Interferometry SAR (InSAR) imaging and its applications, such as
 * DEM map generation and analysis. To obtain a high quality InSAR image, the individual complex images need
 * to be co-registered to sub-pixel accuracy. The co-registration is accomplished through an alignment of a
 * reference image with a secondary image.
 * <p>
 * To achieve the alignment of reference and secondary images, the first step is to generate a set of uniformly
 * spaced ground control points (GCPs) in the reference image, along with the corresponding GCPs in the secondary
 * image. Details of the generation of the GCP pairs are given in GCPSelectionOperator. The next step is to
 * construct a warp distortion function from the computed GCP pairs and generate co-registered secondary image.
 * <p>
 * This operator computes the warp function from the reference-secondary GCP pairs for given polynomial order.
 * Basically coefficients of two polynomials are determined from the GCP pairs with each polynomial for
 * one coordinate of the image pixel. With the warp function determined, the co-registered image can be
 * obtained by mapping secondary image pixels to reference image pixels. In particular, for each pixel position in
 * the reference image, warp function produces its corresponding pixel position in the secondary image, and the
 * pixel value is computed through interpolation. The following interpolation methods are available:
 * <p>
 * 1. Nearest-neighbour interpolation
 * 2. Bilinear interpolation
 * 3. Bicubic interpolation
 * 4. Bicubic2 interpolation
 */

@OperatorMetadata(alias = "Warp",
        category = "Radar/Coregistration",
        authors = "Jun Lu, Luis Veci, Petar Marinkovic",
        version = "1.0",
        copyright = "Copyright (C) 2016 by Array Systems Computing Inc.",
        description = "Create Warp Function And Get Co-registrated Images")
public class WarpOp extends Operator {

    @SourceProduct
    private Product sourceProduct;
    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "Confidence level for outlier detection procedure, lower value accepts more outliers",
            valueSet = {"0.001", "0.05", "0.1", "0.5", "1.0"},
            defaultValue = "0.05",
            label = "Significance Level for Outlier Removal")
    private float rmsThreshold = 0.05f;
    private float cpmWtestCriticalValue;

    @Parameter(description = "The order of WARP polynomial function", valueSet = {"1", "2", "3"}, defaultValue = "2",
            label = "Warp Polynomial Order")
    private int warpPolynomialOrder = 2;

    @Parameter(valueSet = {NEAREST_NEIGHBOR, BILINEAR, BICUBIC, BICUBIC2,
            SimpleLUT.TRI, SimpleLUT.CC4P, SimpleLUT.CC6P, SimpleLUT.TS6P, SimpleLUT.TS8P, SimpleLUT.TS16P}, defaultValue = SimpleLUT.CC6P, label = "Interpolation Method")
    private String interpolationMethod = SimpleLUT.CC6P;

    //@Parameter(description = "Optimize for Interferometry",
    //        defaultValue = "false", label = "InSAR Optimized")
    private boolean inSAROptimized = true;

    @Parameter(description = "Refine estimated offsets using a-priori DEM",
            defaultValue = "false", label = "Offset Refinement Based on DEM")
    private Boolean demRefinement = false;

    @Parameter(description = "The digital elevation model.",
            defaultValue = "Copernicus 30m Global DEM", label = "Digital Elevation Model")
    private String demName = "Copernicus 30m Global DEM";

    @Parameter(defaultValue = "false",
            description = "Exclude the reference (master) bands from the output; secondary band names are then written without the date suffix")
    private boolean excludeMaster = false;

    private Interpolation interp;
    private InterpolationTable interpTable;

    @Parameter(description = "Show the Residuals file in a text viewer", defaultValue = "false", label = "Show Residuals")
    private Boolean openResidualsFile = false;

    private Band masterBand;
    private boolean complexCoregistration;
    private volatile boolean warpDataAvailable;

    public static final String NEAREST_NEIGHBOR = "Nearest-neighbor interpolation";
    public static final String BILINEAR = "Bilinear interpolation";

    /** System property: {@code true} computes the look-up-table interpolations with JAI instead of plain Java. */
    public static final String USE_JAI_PROPERTY = WarpTablePlanner.USE_JAI_PROPERTY;
    public static final String BICUBIC = "Bicubic interpolation";
    public static final String BICUBIC2 = "Bicubic2 interpolation";

    private final Map<Band, Band> sourceRasterMap = new HashMap<>(10);
    private final Map<Band, Band> complexSrcMap = new HashMap<>(10);
    private final Map<Band, PolynomialModel> warpDataMap = new HashMap<>(10);
    /** The JAI warp image per source band; the plain-Java path uses only its bounds and tile grid. */
    private final Map<Band, RenderedOp> jaiWarpImages = new ConcurrentHashMap<>();
    private final AtomicLong javaWarpTiles = new AtomicLong();
    private boolean useJai;
    private final Map<Band, WarpMethod> warpMethodMap = new HashMap<>(10);

    private String processedSlaveBand;
    private String[] masterBandNames;

    // DEM refinement
    private static final int ORBIT_INTERP_DEGREE = 3;
    float demNoDataValue = 0;
    private ElevationModel dem;

    private int maxIterations = 20;

    // demodulation related attributes
    private static final String DEMOD_PHASE_PREFIX = "DemodPhase";
    private static final String ETAD_PHASE_CORRECTION_PREFIX = "etadPhaseCorrection";
    private static final String ETAD_HEIGHT_PREFIX = "etadHeight";
    private static final String ETAD_GRADIENT_PREFIX = "etadGradient";
    private Interpolation interpDemodPhase = Interpolation.getInstance(Interpolation.INTERP_BILINEAR);
    private final Map<Band, Band> demodPhaseMap = new HashMap<>(10);
    private final Map<Band, Band> etadBandMap = new HashMap<>(10);

    /**
     * Default constructor. The graph processing framework
     * requires that an operator has a default constructor.
     */
    public WarpOp() {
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
        useJai = !WarpTablePlanner.enabled();
        try {
            // clear any old residual file
            final File residualsFile = getResidualsFile(sourceProduct);
            if (residualsFile.exists()) {
                residualsFile.delete();
            }

            getMasterBands();

            if (complexCoregistration) {
                if (demRefinement == null)
                    demRefinement = false;

                if (rmsThreshold == 0.001f) {
                    cpmWtestCriticalValue = 3.2905267314919f;
                    inSAROptimized = true;
                } else if (rmsThreshold == 0.05f) {
                    cpmWtestCriticalValue = 1.95996398454005f;
                    inSAROptimized = true;
                } else if (rmsThreshold == 0.1f) {
                    cpmWtestCriticalValue = 1.64485362695147f;
                    inSAROptimized = true;
                } else {
                    cpmWtestCriticalValue = 1.0f;
                    inSAROptimized = false;
                }
            } else {
                inSAROptimized = false;
                demRefinement = false;
            }

            switch (interpolationMethod) {
                case NEAREST_NEIGHBOR:
                    interp = Interpolation.getInstance(Interpolation.INTERP_NEAREST);
                    break;
                case BILINEAR:
                    interp = Interpolation.getInstance(Interpolation.INTERP_BILINEAR);
                    break;
                case BICUBIC:
                    interp = Interpolation.getInstance(Interpolation.INTERP_BICUBIC);
                    break;
                case BICUBIC2:
                    interp = Interpolation.getInstance(Interpolation.INTERP_BICUBIC_2);
                    break;
                case SimpleLUT.CC4P:
                    constructInterpolationTable(SimpleLUT.CC4P);
                    break;
                case SimpleLUT.CC6P:
                    constructInterpolationTable(SimpleLUT.CC6P);
                    break;
                case SimpleLUT.TS6P:
                    constructInterpolationTable(SimpleLUT.TS6P);
                    break;
                case SimpleLUT.TS8P:
                    constructInterpolationTable(SimpleLUT.TS8P);
                    break;
                case SimpleLUT.TS16P:
                    constructInterpolationTable(SimpleLUT.TS16P);
                    break;
                default:
                    interp = Interpolation.getInstance(Interpolation.INTERP_BILINEAR);
                    break;
            }

            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(sourceProduct);
            if (absRoot != null) {
                processedSlaveBand = absRoot.getAttributeString("processed_slave");
            }

            createTargetProduct();

        } catch (Throwable e) {
            openResidualsFile = true;
            OperatorUtils.catchOperatorException(getId(), e);
        }
    }

    private void getMasterBands() {
        String refBandName = sourceProduct.getBandAt(0).getName();

        // find co-pol bands
        final String[] masterBandNames = StackUtils.getReferenceBandNames(sourceProduct);
        for (String bandName : masterBandNames) {
            final String refPol = OperatorUtils.getPolarizationFromBandName(bandName);
            if (refPol != null && (refPol.equals("hh") || refPol.equals("vv"))) {
                refBandName = bandName;
                break;
            }
        }
        masterBand = sourceProduct.getBand(refBandName);
        if (masterBand.getUnit() != null && masterBand.getUnit().equals(Unit.REAL)) {
            int refIdx = sourceProduct.getBandIndex(refBandName);
            if (sourceProduct.getNumBands() > refIdx + 1) {
                complexCoregistration = true;
            }
        }
    }

    private void addSlaveGCPs(final PolynomialModel warpData, final String bandName) {

        final GeoCoding targetGeoCoding = targetProduct.getSceneGeoCoding();
        final String newName = excludeMaster ? StackUtils.getBandNameWithoutDate(bandName) : bandName;
        final ProductNodeGroup<Placemark> targetGCPGroup = GCPManager.instance().getGcpGroup(targetProduct.getBand(newName));
        targetGCPGroup.removeAll();

        final List<Placemark> slaveGCPList = warpData.getSlaveGCPList();
        for (final Placemark sPin : slaveGCPList) {
            final Placemark tPin = Placemark.createPointPlacemark(GcpDescriptor.getInstance(),
                                                                  sPin.getName(),
                                                                  sPin.getLabel(),
                                                                  sPin.getDescription(),
                                                                  sPin.getPixelPos(),
                                                                  sPin.getGeoPos(),
                                                                  targetGeoCoding);

            targetGCPGroup.add(tPin);
        }
    }

    private String formatName(final Band srcBand) {
        String name = srcBand.getName();
        if (excludeMaster) {  // multi-output without master
            String newName = StackUtils.getBandNameWithoutDate(name);
            if (name.equals(processedSlaveBand)) {
                processedSlaveBand = newName;
            }
            return newName;
        }
        return name;
    }

    /**
     * Create target product.
     */
    private void createTargetProduct() {

        targetProduct = new Product(sourceProduct.getName(),
                                    sourceProduct.getProductType(),
                                    sourceProduct.getSceneRasterWidth(),
                                    sourceProduct.getSceneRasterHeight());

        masterBandNames = StackUtils.getReferenceBandNames(sourceProduct);

        final Band[] sourceBands = sourceProduct.getBands();
        for (int i = 0; i < sourceBands.length; i++) {
            final Band srcBand = sourceBands[i];
            final String srcBandName = srcBand.getName();

            Band targetBand;
            if (StringUtils.contains(masterBandNames, srcBandName)) {
                if (excludeMaster || targetProduct.getBand(srcBandName) != null) {
                    continue;
                }
                targetBand = ProductUtils.copyBand(srcBandName, sourceProduct, targetProduct, false);
                targetBand.setSourceImage(srcBand.getSourceImage());
            } else {
                final String targetBandName = formatName(srcBand);
                if (targetProduct.getBand(targetBandName) != null) {
                    continue;
                }
                targetBand = targetProduct.addBand(targetBandName, ProductData.TYPE_FLOAT32);
                ProductUtils.copyRasterDataNodeProperties(srcBand, targetBand);

                // find demodulation band for secondary corresponding to srcBand
                for (Band band : sourceBands) {
                    if (band.getName().equals(DEMOD_PHASE_PREFIX + StackUtils.getBandSuffix(srcBand.getName()))
                            && srcBand.getUnit().equals(Unit.REAL)) {
                        demodPhaseMap.put(band, srcBand);
                        break;
                    }
                }

                // find secondary etad band corresponding to srcBand
                if (srcBand.getUnit() != null && srcBand.getUnit().equals(Unit.REAL)) {
                    for (Band band : sourceBands) {
                        final String bandName = band.getName();
                        final String timeStamp = srcBand.getName().substring(srcBand.getName().lastIndexOf('_'));
                        if ((bandName.startsWith(ETAD_PHASE_CORRECTION_PREFIX) ||
                                bandName.startsWith(ETAD_HEIGHT_PREFIX) ||
                                bandName.startsWith(ETAD_GRADIENT_PREFIX))
                                && bandName.contains(timeStamp)) {
                            etadBandMap.put(band, srcBand);
                        }
                    }
                }
            }
            sourceRasterMap.put(targetBand, srcBand);

            // continue if band corresponds to demodulation band, as it's not complex valued.
            if (srcBandName.startsWith(DEMOD_PHASE_PREFIX)) {
                continue;
            }

            if (complexCoregistration && srcBand.getUnit().equals(Unit.REAL)) {
                final Band srcBandQ = sourceProduct.getBandAt(i + 1);
                Band targetBandQ;
                if (StringUtils.contains(masterBandNames, srcBandName)) {
                    if (targetProduct.getBand(srcBandQ.getName()) != null) {
                        continue;
                    }
                    targetBandQ = ProductUtils.copyBand(srcBandQ.getName(), sourceProduct, targetProduct, false);
                    targetBandQ.setSourceImage(srcBandQ.getSourceImage());
                } else {
                    final String targetBandName = formatName(srcBandQ);
                    if (targetProduct.getBand(targetBandName) != null) {
                        continue;
                    }
                    targetBandQ = targetProduct.addBand(targetBandName, ProductData.TYPE_FLOAT32);
                    ProductUtils.copyRasterDataNodeProperties(srcBandQ, targetBandQ);
                }
                sourceRasterMap.put(targetBandQ, srcBandQ);

                complexSrcMap.put(srcBandQ, srcBand);
                String suffix = "";
                if (excludeMaster) { // multi-output without master
                    String pol = OperatorUtils.getPolarizationFromBandName(srcBand.getName());
                    if (pol != null && !pol.isEmpty()) {
                        suffix = '_' + pol.toUpperCase();
                    }
                } else {
                    suffix = '_' + OperatorUtils.getSuffixFromBandName(srcBand.getName());
                }
                ReaderUtils.createVirtualIntensityBand(targetProduct, targetBand, targetBandQ, suffix);
                i++;
            }
        }

        // co-registered image should have the same geo-coding as the reference image
        ProductUtils.copyProductNodes(sourceProduct, targetProduct);
        updateTargetProductMetadata();
    }

    /**
     * Update metadata in the target product.
     */
    private void updateTargetProductMetadata() {

        final MetadataElement absTgt = AbstractMetadata.getAbstractedMetadata(targetProduct);

        if (excludeMaster) {
            final String[] slaveNames = StackUtils.getSecondaryProductNames(sourceProduct);
            absTgt.setAttributeString(AbstractMetadata.PRODUCT, slaveNames[0]);

            final ProductData.UTC[] times = StackUtils.getProductTimes(sourceProduct);
            targetProduct.setStartTime(times[1]);

            // Use the slave's own line_time_interval, not the target metadata's, which
            // carries the master's PRI after coregistration onto the master grid.
            final MetadataElement secondaryRoot = StackUtils.findSecondaryMetadataRoot(sourceProduct);
            double lineTimeInterval = absTgt.getAttributeDouble(AbstractMetadata.line_time_interval);
            if (secondaryRoot != null) {
                final MetadataElement slaveAbs = secondaryRoot.getElement(slaveNames[0]);
                if (slaveAbs != null && slaveAbs.containsAttribute(AbstractMetadata.line_time_interval)) {
                    lineTimeInterval = slaveAbs.getAttributeDouble(AbstractMetadata.line_time_interval);
                }
            }
            int height = sourceProduct.getSceneRasterHeight();
            ProductData.UTC endTime = new ProductData.UTC(times[1].getMJD() + (lineTimeInterval * height) / Constants.secondsInDay);
            targetProduct.setEndTime(endTime);

        } else {
            // only if it's a full coregistered stack including reference band
            AbstractMetadata.setAttribute(absTgt, AbstractMetadata.coregistered_stack, 1);
        }
    }

    /**
     * Called by the framework in order to compute a tile for the given target band.
     * <p>The default implementation throws a runtime exception with the message "not implemented".</p>
     *
     * @param targetBand The target band.
     * @param targetTile The current tile associated with the target band to be computed.
     * @param pm         A progress monitor which should be used to determine computation cancelation requests.
     * @throws OperatorException If an error occurs during computation of the target raster.
     */
    @Override
    public void computeTile(Band targetBand, Tile targetTile, ProgressMonitor pm) throws OperatorException {
        final Rectangle targetRectangle = targetTile.getRectangle();
        final int x0 = targetRectangle.x;
        final int y0 = targetRectangle.y;
        final int w = targetRectangle.width;
        final int h = targetRectangle.height;
        //System.out.println("WARPOperator: x0 = " + x0 + ", y0 = " + y0 + ", w = " + w + ", h = " + h);

        try {
            if (!warpDataAvailable) {
                if (demRefinement) {
                    createDEM();
                }

                getWarpData(targetRectangle);
            }

            final Band srcBand = sourceRasterMap.get(targetBand);
            if (srcBand == null)
                return;

            Band realSrcBand;
            if (srcBand.getName().startsWith(DEMOD_PHASE_PREFIX)) {
                realSrcBand = demodPhaseMap.get(srcBand);
            } else if (srcBand.getName().startsWith(ETAD_PHASE_CORRECTION_PREFIX) ||
                    srcBand.getName().startsWith(ETAD_HEIGHT_PREFIX) ||
                    srcBand.getName().startsWith(ETAD_GRADIENT_PREFIX)) {
                realSrcBand = etadBandMap.get(srcBand);
            } else {
                // get real part, assuming srcBand is imaginary
                realSrcBand = complexSrcMap.get(srcBand);
                // if srcBand was the real part (and hence not found in map)
                if (realSrcBand == null)
                    realSrcBand = srcBand;
            }

            if (pm.isCanceled())
                return;

            final PolynomialModel warpData = warpDataMap.get(realSrcBand);
            if (!warpData.isValid()) {
                // announceGCPWarning() has already failed the run; never write a valid-looking zero image
                throw new OperatorException("Warp: no valid warp model for " + realSrcBand.getName());
            }

            final WarpPolynomial jaiWarp = warpData.getJAIWarp();
            if (isJavaEligible(srcBand, jaiWarp)) {
                computeWithJava(srcBand, jaiWarp, targetRectangle, targetTile);
            } else {
                // get warped image (demodulation bands can be interpolated linearly)
                RenderedOp warpedImage = createWarp(srcBand, targetRectangle, warpData);

                // copy warped image data to target
                final float[] dataArray = warpedImage.getData(targetRectangle).getSamples(x0, y0, w, h, 0, (float[]) null);

                targetTile.setRawSamples(ProductData.createInstance(dataArray));
            }

        } catch (Throwable e) {
            DemReadException.rethrow(e);
            OperatorUtils.catchOperatorException(getId(), e);
        } finally {
            pm.done();
        }
    }

    /**
     * The plain-Java path covers the look-up-table interpolations of bands that have a warp. Demodulation-phase
     * bands (always bilinear) and sources whose float cast differs from JAI's stay on JAI, as does everything
     * when {@value #USE_JAI_PROPERTY} is set.
     */
    private boolean isJavaEligible(final Band srcBand, final WarpPolynomial jaiWarp) {
        return !useJai && interpTable != null && jaiWarp != null
                && !srcBand.getName().startsWith(DEMOD_PHASE_PREFIX)
                && WarpTablePlanner.castsLikeJai(srcBand.getDataType());
    }

    /** The JAI warp with the look-up table, computed in plain Java: bit-identical, without JAI's overhead. */
    private void computeWithJava(final Band srcBand, final WarpPolynomial jaiWarp, final Rectangle targetRectangle,
                                 final Tile targetTile) {
        final RenderedImage srcImage = srcBand.getSourceImage();
        final RenderedOp jaiWarpImage = jaiWarpImages.computeIfAbsent(
                srcBand, b -> JAIFunctions.createWarpImage(jaiWarp, srcImage, null, interpTable));
        final Rectangle sourceBounds = new Rectangle(srcImage.getMinX(), srcImage.getMinY(),
                                                     srcImage.getWidth(), srcImage.getHeight());
        final WarpTile tile = WarpTablePlanner.plan(jaiWarp, jaiWarpImage, sourceBounds, interpTable,
                targetRectangle, box -> WarpTablePlanner.castToFloat(getSourceTile(srcBand, box).getRawSamples(),
                                                                     box.width * box.height));
        WarpTableMath.run(tile);
        targetTile.setRawSamples(ProductData.createInstance(tile.output()));
        javaWarpTiles.incrementAndGet();
    }

    /** Number of tiles computed by the plain-Java path so far. */
    public long javaWarpTiles() {
        return javaWarpTiles.get();
    }

    @Override
    public void dispose() {
        jaiWarpImages.clear();
        super.dispose();
    }

    private synchronized RenderedOp createWarp(final Band srcBand, final Rectangle targetRectangle,
                                               final PolynomialModel warpData) {
        // create source image
        final Tile sourceRaster = getSourceTile(srcBand, targetRectangle);
        final RenderedImage srcImage = sourceRaster.getRasterDataNode().getSourceImage();

        if (srcBand.getName().startsWith(DEMOD_PHASE_PREFIX)) {
            return JAIFunctions.createWarpImage(warpData.getJAIWarp(), srcImage,
                    interpDemodPhase, null);
        } else {
            return JAIFunctions.createWarpImage(warpData.getJAIWarp(), srcImage,
                    interp, interpTable);
        }
    }

    private synchronized void createDEM() {

        final Resampling resampling = ResamplingFactory.createResampling(ResamplingFactory.BILINEAR_INTERPOLATION_NAME);

        if (dem != null) return;

        final ElevationModelRegistry elevationModelRegistry = ElevationModelRegistry.getInstance();
        final ElevationModelDescriptor demDescriptor = elevationModelRegistry.getDescriptor(demName);

        if (demDescriptor == null) {
            throw new OperatorException("The DEM '" + demName + "' is not supported.");
        }

        dem = demDescriptor.createDem(resampling);
        if (dem == null) {
            throw new OperatorException("The DEM '" + demName + "' has not been installed.");
        }
        demNoDataValue = demDescriptor.getNoDataValue();
    }

    private ProductNodeGroup<Placemark> getGCPGroup(final Band srcBand) {
        ProductNodeGroup<Placemark> secondaryGCPGroup = GCPManager.instance().getGcpGroup(srcBand);
        // too few for a degree-1 fit that can be checked (more GCPs than its 3 coefficients)
        if (secondaryGCPGroup.getNodeCount() <= numCoefficients(1)) {
            // find others for same secondary product
            final String secProductName = StackUtils.getSecondaryProductName(sourceProduct, srcBand, null);
            for (Band band : sourceProduct.getBands()) {
                if (band != srcBand && !StringUtils.contains(masterBandNames, band.getName())) {
                    final String productName = StackUtils.getSecondaryProductName(sourceProduct, band, null);
                    if (secProductName != null && secProductName.equals(productName)) {
                        secondaryGCPGroup = GCPManager.instance().getGcpGroup(band);
                        if (secondaryGCPGroup.getNodeCount() > numCoefficients(1))
                            break;
                    }
                }
            }
        }
        return secondaryGCPGroup;
    }

    static final String WARP_METHOD_CPM = "CPM";
    static final String WARP_METHOD_POLYNOMIAL = "Polynomial";
    static final String WARP_METHOD_NONE = "None";

    /**
     * How a Secondary band was warped: the estimation method, the polynomial degree (0 for none) and whether the
     * DEM refinement was applied (only the CPM applies it).
     */
    static final class WarpMethod {
        final String name;
        final int degree;
        final boolean demRefined;

        WarpMethod(final String name, final int degree, final boolean demRefined) {
            this.name = name;
            this.degree = degree;
            this.demRefined = demRefined;
        }
    }

    // The RMS rule reads the threshold parameter as a cut in pixels. GCPs are often good to a few tenths of a pixel
    // only, and a cut below this removes good ones until no over-determined fit is left (0.05 px gave no warp for
    // most detected pairs with 20 GCPs). On a complex stack the parameter is a w-test significance level (0.001 to
    // 0.1) that means nothing in pixels, so the cut is never lower; on others this is the second try.
    static final float MIN_FALLBACK_RMS_PIXELS = 0.5f;

    private static final class PlainWarp {
        final WarpData model;
        final WarpMethod method;
        final boolean residualsWritten;

        PlainWarp(final WarpData model, final WarpMethod method, final boolean residualsWritten) {
            this.model = model;
            this.method = method;
            this.residualsWritten = residualsWritten;
        }
    }

    static int numCoefficients(final int degree) {
        return (degree + 1) * (degree + 2) / 2;
    }

    /**
     * The RMS rule and the CPM drop GCPs until the rest agree. From false matches they often end with a few more
     * than the polynomial has coefficients, whatever these say. A fit that dropped at least a third of its GCPs
     * needs twice as many GCPs as coefficients to count.
     */
    static boolean isChanceFit(final int numGcps, final int numKept, final int degree) {
        return 3 * numKept <= 2 * numGcps && numKept < 2 * numCoefficients(degree);
    }

    /**
     * Plain polynomial fit of a Secondary's GCPs with the RMS rule. The degree is lowered until the GCPs
     * over-determine it (more GCPs than coefficients): an exactly determined fit passes through every GCP, so its
     * zero residuals would mark a possibly wrong warp as perfect. Without enough GCPs even for degree 1 the band
     * has no valid warp.
     */
    private PlainWarp fitPlainWarp(final Band srcBand, final ProductNodeGroup<Placemark> slaveGCPGroup,
                                   final ProductNodeGroup<Placemark> masterGCPGroup, final boolean appendResiduals) {
        final int nodeCount = slaveGCPGroup.getNodeCount();
        final float largest = Math.max(rmsThreshold, MIN_FALLBACK_RMS_PIXELS);
        final float[] thresholds = inSAROptimized || largest == rmsThreshold ?
                new float[]{largest} : new float[]{rmsThreshold, largest};
        boolean written = false;
        boolean chance = false;
        for (int degree = warpPolynomialOrder; degree >= 1; degree--) {
            if (nodeCount <= numCoefficients(degree)) {
                continue;
            }
            for (float threshold : thresholds) {
                final WarpData warpData = new WarpData(slaveGCPGroup);
                warpData.computeWARPPolynomialFromGCPs(sourceProduct, srcBand, degree, masterGCPGroup,
                        maxIterations, threshold, appendResiduals || written);
                written = true;
                // The RMS rule removes GCPs as it goes: the final fit must still have more GCPs than coefficients,
                // or it passes through all of them and its zero residuals hide a wrong warp.
                if (warpData.isValid() && isChanceFit(nodeCount, warpData.getNumValidGCPs(), degree)) {
                    chance = true;
                    warnChanceFit(srcBand, nodeCount, warpData.getNumValidGCPs(), degree);
                } else if (warpData.isValid() && warpData.getNumValidGCPs() > numCoefficients(degree)) {
                    if (degree < warpPolynomialOrder) {
                        SystemUtils.LOG.warning("WarpOp: " + srcBand.getName() + " warped with a degree " + degree +
                                " polynomial: too few matching GCPs for degree " + warpPolynomialOrder);
                    }
                    if (threshold != rmsThreshold && !inSAROptimized) {
                        SystemUtils.LOG.warning("WarpOp: too few GCPs of " + srcBand.getName() + " agree within " +
                                rmsThreshold + " pixels; warped with those within " + threshold);
                    }
                    return new PlainWarp(warpData, new WarpMethod(WARP_METHOD_POLYNOMIAL, degree, false), true);
                }
            }
        }
        SystemUtils.LOG.warning("WarpOp: the " + nodeCount + " GCPs of " + srcBand.getName() + (chance ?
                " do not agree on a warp" : " are too few for a warp"));
        final WarpData none = new WarpData(slaveGCPGroup);
        none.setInValid();
        return new PlainWarp(none, new WarpMethod(WARP_METHOD_NONE, 0, false), written);
    }

    private static void warnChanceFit(final Band srcBand, final int numGcps, final int numKept, final int degree) {
        SystemUtils.LOG.warning("WarpOp: only " + numKept + " of " + numGcps + " GCPs of " + srcBand.getName() +
                " agree on a degree " + degree + " polynomial, as many as false matches do by chance; not using it");
    }

    private void setUpCPMDemRefinement(final CPM cpm, final Band srcBand,
                                       final ProductNodeGroup<Placemark> slaveGCPGroup,
                                       final ProductNodeGroup<Placemark> masterGCPGroup,
                                       final SLCImage masterMeta, final Orbit masterOrbit) throws Exception {
        // get height for corresponding points
        final int nodeCount = slaveGCPGroup.getNodeCount();
        final double[] heightArray = new double[nodeCount];
        for (int j = 0; j < nodeCount; j++) {
            final Placemark sPin = slaveGCPGroup.get(j);
            final Placemark mPin = masterGCPGroup.get(sPin.getName());
            final PixelPos mGCPPos = mPin.getPixelPos();

            double[] phiLamPoint = masterOrbit.lph2ell(mGCPPos.y, mGCPPos.x, 0, masterMeta);
            PixelPos demIndexPoint = dem.getIndex(new GeoPos((phiLamPoint[0] * org.jlinda.core.Constants.RTOD), (phiLamPoint[1] * org.jlinda.core.Constants.RTOD)));

            double height = DemReader.getSample(dem, demIndexPoint.x, demIndexPoint.y);

            if (Double.isNaN(height)) {
                height = demNoDataValue;
            }

            heightArray[j] = height;
        }

        // Find the secondary metadata element that owns this slave band,
        // rather than always taking element 0. With more than one slave,
        // element 0 is the wrong orbit/geometry for slaves >= 1.
        final MetadataElement slaveRoot = findSecondaryRootForBand(srcBand);
        if (slaveRoot == null) {
            throw new OperatorException("Could not find secondary metadata for band " + srcBand.getName());
        }
        final SLCImage slaveMeta = new SLCImage(slaveRoot, targetProduct);
        final Orbit slaveOrbit = new Orbit(slaveRoot, ORBIT_INTERP_DEGREE);
        cpm.setDemNoDataValue(demNoDataValue);
        cpm.setUpDEMRefinement(masterMeta, masterOrbit, slaveMeta, slaveOrbit, heightArray);
        cpm.setUpDemOffset();
    }

    private synchronized void getWarpData(final Rectangle targetRectangle) throws Exception {

        if (warpDataAvailable) {
            return;
        }

        // find first real secondary band
        final Band targetBand = targetProduct.getBand(processedSlaveBand);
        // force getSourceTile to computeTiles on GCPSelection
        final Tile sourceRaster = getSourceTile(sourceRasterMap.get(targetBand), targetRectangle);

        final ProductNodeGroup<Placemark> masterGCPGroup = GCPManager.instance().getGcpGroup(masterBand);
        final org.jlinda.core.Window masterWindow = new org.jlinda.core.Window(0, sourceProduct.getSceneRasterHeight(), 0, sourceProduct.getSceneRasterWidth());

        // setup reference metadata
        SLCImage masterMeta = null;
        Orbit masterOrbit = null;
        if (demRefinement) {
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(targetProduct);
            masterMeta = new SLCImage(absRoot, targetProduct);
            masterOrbit = new Orbit(absRoot, ORBIT_INTERP_DEGREE);
        }

        // for all secondary bands or band pairs compute a warp
        final Band[] sourceBands = sourceProduct.getBands();

        boolean residualsWritten = false;
        for (int i = 0; i < sourceBands.length; i++) {

            final Band srcBand = sourceProduct.getBandAt(i);
            if (StringUtils.contains(masterBandNames, srcBand.getName()))
                continue;

            if (complexCoregistration && !srcBand.getUnit().equals(Unit.REAL))
                continue;

            final ProductNodeGroup<Placemark> slaveGCPGroup = getGCPGroup(srcBand);

            if (inSAROptimized) {
                try {
                    final CPM cpm = new CPM(warpPolynomialOrder, maxIterations, cpmWtestCriticalValue,
                            masterWindow, masterGCPGroup, slaveGCPGroup);
                    if (cpm.isValid()) {
                        if (demRefinement) {
                            setUpCPMDemRefinement(cpm, srcBand, slaveGCPGroup, masterGCPGroup, masterMeta, masterOrbit);
                        }
                        cpm.computeCPM();
                        cpm.computeEstimationStats();
                        cpm.wrapJaiWarpPolynomial();
                        if (!isChanceFit(slaveGCPGroup.getNodeCount(), cpm.getNumObservations(), warpPolynomialOrder)) {
                            warpDataMap.put(srcBand, cpm);
                            warpMethodMap.put(srcBand, new WarpMethod(WARP_METHOD_CPM, warpPolynomialOrder, demRefinement));
                            continue;
                        }
                        warnChanceFit(srcBand, slaveGCPGroup.getNodeCount(), cpm.getNumObservations(), warpPolynomialOrder);
                    } else {
                        SystemUtils.LOG.warning("WarpOp: " + slaveGCPGroup.getNodeCount() + " GCPs leave no redundancy " +
                                "for the CPM of " + srcBand.getName() + "; using a plain polynomial fit for this band");
                    }
                } catch (Exception e) {
                    DemReadException.rethrow(e);
                    // only this Secondary falls back: the others keep their CPM
                    SystemUtils.LOG.warning("WarpOp: the CPM of " + srcBand.getName() + " failed (" +
                            e.getMessage() + "); using a plain polynomial fit for this band" +
                            (demRefinement ? ", without DEM refinement" : ""));
                    SystemUtils.LOG.log(Level.FINE, "WarpOp: CPM failure of " + srcBand.getName(), e);
                }
            }

            final PlainWarp plainWarp = fitPlainWarp(srcBand, slaveGCPGroup, masterGCPGroup, residualsWritten);
            residualsWritten |= plainWarp.residualsWritten;
            warpDataMap.put(srcBand, plainWarp.model);
            warpMethodMap.put(srcBand, plainWarp.method);
        }

        for(Band band : warpDataMap.keySet()) {
            addSlaveGCPs(warpDataMap.get(band), band.getName());
        }

        announceGCPWarning();

        GCPManager.instance().removeAllGcpGroups();

        if (openResidualsFile) {
            final File residualsFile = getResidualsFile(sourceProduct);
            if (Desktop.isDesktopSupported() && residualsFile.exists()) {
                try {
                    Desktop.getDesktop().open(residualsFile);
                } catch (Exception e) {
                    SystemUtils.LOG.warning("Error opening residuals file " + e.getMessage());
                    // do nothing
                }
            }
        }

        // update metadata
        writeWarpDataToMetadata();

        warpDataAvailable = true;
    }

    private MetadataElement findSecondaryRootForBand(final Band band) {
        final MetadataElement secondaryRoot = StackUtils.findSecondaryMetadataRoot(targetProduct);
        if (secondaryRoot == null) {
            return null;
        }
        final String[] secProductNames = StackUtils.getSecondaryProductNames(targetProduct);
        for (String secProductName : secProductNames) {
            if (StackUtils.isSecondaryBand(band.getName(), targetProduct, secProductName)) {
                return secondaryRoot.getElement(secProductName);
            }
        }
        // Fallback to first secondary if direct match fails (single-slave stacks)
        return secondaryRoot.getElementAt(0);
    }

    private void writeWarpDataToMetadata() {
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(targetProduct);
        final Set<Band> bandSet = warpDataMap.keySet();

        for (Band band : bandSet) {
            final MetadataElement bandElem = AbstractMetadata.getBandAbsMetadata(absRoot, band.getName(), true);

            MetadataElement warpDataElem = bandElem.getElement("WarpData");
            if (warpDataElem == null) {
                warpDataElem = new MetadataElement("WarpData");
                bandElem.addElement(warpDataElem);
            } else {
                // empty out element, including the GCPs of an earlier warp
                final MetadataAttribute[] attribList = warpDataElem.getAttributes();
                for (MetadataAttribute attrib : attribList) {
                    warpDataElem.removeAttribute(attrib);
                }
                for (MetadataElement elem : warpDataElem.getElements()) {
                    warpDataElem.removeElement(elem);
                }
            }

            final PolynomialModel warpData = warpDataMap.get(band);
            if (warpData.getNumObservations() > 0) {
                for (int i = 0; i < warpData.getNumObservations(); i++) {
                    final MetadataElement gcpElem = new MetadataElement("GCP" + i);
                    warpDataElem.addElement(gcpElem);

                    gcpElem.setAttributeDouble("ref_x", warpData.getXMasterCoord(i));
                    gcpElem.setAttributeDouble("ref_y", warpData.getYMasterCoord(i));

                    gcpElem.setAttributeDouble("sec_x", warpData.getXSlaveCoord(i));
                    gcpElem.setAttributeDouble("sec_y", warpData.getYSlaveCoord(i));

                    if (warpData.isValid()) {
                        gcpElem.setAttributeDouble("rms", warpData.getRMS(i));
                    }
                }
            }

            // 0 when the band could not be warped (too few GCPs); the run then fails in announceGCPWarning()
            warpDataElem.setAttributeInt("warpValid", warpData.isValid() ? 1 : 0);
            final WarpMethod method = warpMethodMap.get(band);
            if (method != null) {
                warpDataElem.setAttributeString("warpMethod", method.name);
                warpDataElem.setAttributeInt("warpDegree", method.degree);
                warpDataElem.setAttributeInt("demRefined", method.demRefined ? 1 : 0);
            }
            warpDataElem.setAttributeDouble("rmsStd", warpData.getRMSStd());
            warpDataElem.setAttributeDouble("rmsMean", warpData.getRMSMean());
            warpDataElem.setAttributeDouble("rowResidualStd", warpData.getRowResidualStd());
            warpDataElem.setAttributeDouble("rowResidualMean", warpData.getRowResidualMean());
            warpDataElem.setAttributeDouble("colResidualStd", warpData.getColResidualStd());
            warpDataElem.setAttributeDouble("colResidualMean", warpData.getColResidualMean());
        }
    }

    private void constructInterpolationTable(String interpolationMethod) {

        // construct interpolation LUT
        SimpleLUT lut = new SimpleLUT(interpolationMethod);
        lut.constructLUT();

        int kernelLength = lut.getKernelLength();

        // get LUT and cast it to float for JAI
        double[] lutArrayDoubles = lut.getKernelAsArray();
        float lutArrayFloats[] = new float[lutArrayDoubles.length];
        int i = 0;
        for (double lutElement : lutArrayDoubles) {
            lutArrayFloats[i++] = (float) lutElement;
        }

        // construct interpolation table for JAI resampling
        final int subsampleBits = 7;
        final int precisionBits = 32;
        int padding = kernelLength / 2 - 1;

        interpTable = new InterpolationTable(padding, kernelLength, subsampleBits, precisionBits, lutArrayFloats);
    }

    public static File getResidualsFile(final Product sourceProduct) {
        final String fileName = sourceProduct.getName() + "_residual.txt";
        return new File(ResourceUtils.getReportFolder(), fileName);
    }

    /**
     * A Secondary band without a valid warp model cannot be resampled; it used to be written as zeros in a product
     * flagged as coregistered. Fail instead, naming the bands and the usual remedies.
     */
    private void announceGCPWarning() {
        final StringBuilder msg = new StringBuilder();
        for (Band srcBand : sourceProduct.getBands()) {
            final PolynomialModel warpData = warpDataMap.get(srcBand);
            if (warpData != null && !warpData.isValid()) {
                msg.append(srcBand.getName()).append(" (").append(getGCPGroup(srcBand).getNodeCount())
                        .append(" GCPs)\n");
                openResidualsFile = true;
            }
        }
        if (msg.length() > 0) {
            throw new OperatorException("Warp: not enough valid GCPs to compute a warp model for\n" + msg +
                    "Cross-Correlation found too few matching GCPs, or too few of them agree: they are false matches, " +
                    "or the images are further apart than the search window. " +
                    "For temporally decorrelated SLC pairs, lower the Cross-Correlation coherence threshold or " +
                    "switch off 'Apply Fine Registration' to coregister on amplitude only; otherwise increase " +
                    "the number of GCPs or the registration window size.");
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
            super(WarpOp.class);
        }
    }

}
