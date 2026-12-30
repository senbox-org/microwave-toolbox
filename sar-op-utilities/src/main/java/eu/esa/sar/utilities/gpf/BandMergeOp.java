/*
 * Copyright (C) 2012 Brockmann Consult GmbH (info@brockmann-consult.de)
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
package eu.esa.sar.utilities.gpf;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.datamodel.group.BandGroup;
import org.esa.snap.core.dataop.barithm.BandArithmetic;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.jexp.ParseException;
import org.esa.snap.core.gpf.Operator;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.Tile;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.core.gpf.annotations.SourceProducts;
import org.esa.snap.core.gpf.annotations.TargetProduct;
import org.esa.snap.core.util.ProductUtils;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The merge operator allows copying raster data from other products to a specified product. The first product provided
 * is considered the 'master product', into which the raster data coming from the other products is copied. Existing
 * nodes are kept.
 * <p>
 * It is mandatory that the products share the same scene, that is, their width and height need to match with those of
 * the master product as well as their geographic position.
 *
 * @author Olaf Danne
 * @author Norman Fomferra
 * @author Marco Peters
 * @author Ralf Quast
 * @author Marco Zuehlke
 * @author Thomas Storm
 */
@OperatorMetadata(alias = "BandMerge",
        category = "Raster",
        description = "Allows copying raster data from any number of source products to a specified 'reference' product.",
        authors = "SNAP team",
        version = "1.0",
        copyright = "(c) 2012 by Brockmann Consult")
public class BandMergeOp extends Operator {

    @SourceProducts(description = "The products to be merged into the reference product.")
    private Product[] sourceProducts;

    @TargetProduct
    private Product targetProduct;

    @Parameter(description = "The bands to merge, of any of the products; all bands when none are given.",
            alias = "sourceBands", label = "Source Bands")
    private String[] sourceBandNames;

    @Parameter(defaultValue = "1.0E-5f",
            description = "Defines the maximum lat/lon error in degree between the products.")
    private float geographicError;

    @Override
    public void initialize() throws OperatorException {
        if (sourceProducts == null || sourceProducts.length == 0) {
            throw new OperatorException("BandMerge needs at least one source product");
        }
        final Product refProduct = sourceProducts[0];
        targetProduct = new Product(refProduct.getName(),
                refProduct.getProductType(),
                refProduct.getSceneRasterWidth(),
                refProduct.getSceneRasterHeight());

        ProductUtils.copyProductNodes(refProduct, targetProduct);
        validateSourceProducts();

        // "band" of any product, or "band::product" as the dialog lists them when there are several
        final Set<String> selected = sourceBandNames == null || sourceBandNames.length == 0 ? null
                : new HashSet<>(Arrays.asList(sourceBandNames));
        if (selected != null) {
            for (String entry : selected) {
                if (Arrays.stream(sourceProducts).noneMatch(p -> p.getBands().length > 0
                        && Arrays.stream(p.getBands()).anyMatch(band -> isSelected(entry, p, band)))) {
                    throw new OperatorException("None of the source products has a band '" + entry + "'");
                }
            }
        }

        for (Product prod : sourceProducts) {
            final boolean isRef = prod == refProduct;
            final Map<String, String> renamed = new LinkedHashMap<>();
            final List<Band[]> copied = new ArrayList<>(); // {source band, target band}
            final Set<Band> chosen = chosenBands(prod, selected);
            if (isRef && selected != null) {
                removeUnchosenFlagBands(prod, chosen);
            }
            for (Band band : prod.getBands()) {
                if (!chosen.contains(band)) {
                    continue;
                }
                if (isRef && targetProduct.containsBand(band.getName())) {
                    copied.add(new Band[]{band, targetProduct.getBand(band.getName())}); // a flag band, copied already
                    continue;
                }
                final String targetBandName = uniqueName(band.getName());
                if (!targetBandName.equals(band.getName())) {
                    renamed.put(band.getName(), targetBandName);
                }
                final Band targetBand = ProductUtils.copyBand(band.getName(), prod, targetBandName, targetProduct, true);
                if (!isRef && band.getSampleCoding() != null) {
                    // copyBand gave it the reference's coding of that name, if there is one
                    targetBand.setSampleCoding(ownCoding(band.getSampleCoding()));
                }
                copied.add(new Band[]{band, targetBand});
            }
            if (isRef) {
                ProductUtils.copyMasks(prod, targetProduct); // those on its bands, which were not there before
            } else {
                copyMasks(prod, renamed, chosen);
            }
            for (Band[] pair : copied) {
                if (pair[1].getValidPixelExpression() != null && !renamed.isEmpty()) {
                    pair[1].setValidPixelExpression(rename(pair[1].getValidPixelExpression(), renamed));
                }
                copyBandGeoCoding(prod, pair[0], pair[1]);
                for (String maskName : pair[0].getOverlayMaskGroup().getNodeNames()) {
                    final Mask mask = targetProduct.getMaskGroup().get(isRef ? maskName : renamed.getOrDefault(maskName, maskName));
                    if (mask != null && !pair[1].getOverlayMaskGroup().contains(mask.getName())) {
                        pair[1].getOverlayMaskGroup().add(mask);
                    }
                }
            }
            mergeAutoGrouping(prod);
        }
        if (selected != null && targetProduct.getNumBands() == 0) {
            throw new OperatorException("None of the selected bands was merged");
        }
    }

    /**
     * The bands of a product to merge: the selected ones and, so that their valid-pixel expressions and virtual
     * band expressions read this product's data and not the reference's of the same name, the bands those read,
     * through its masks too. All bands when none are selected.
     */
    private Set<Band> chosenBands(final Product prod, final Set<String> selected) {
        final Set<Band> chosen = new LinkedHashSet<>();
        for (Band band : prod.getBands()) {
            if (selected == null || selected.stream().anyMatch(entry -> isSelected(entry, prod, band))) {
                chosen.add(band);
            }
        }
        if (selected == null) {
            return chosen;
        }
        final Deque<RasterDataNode> pending = new ArrayDeque<>(chosen);
        final Set<RasterDataNode> seen = new HashSet<>(chosen);
        while (!pending.isEmpty()) {
            for (RasterDataNode ref : references(prod, pending.pop())) {
                if (seen.add(ref)) {
                    pending.add(ref);
                    if (ref instanceof Band && ref.getProduct() == prod && chosen.add((Band) ref)) {
                        getLogger().info("BandMerge: " + ref.getName() + " of " + prod.getName()
                                + " is merged too: a selected band reads it");
                    }
                }
            }
        }
        return chosen;
    }

    /** The rasters a band's or mask's expressions read in its product. */
    private static List<RasterDataNode> references(final Product prod, final RasterDataNode node) {
        final List<String> expressions = new ArrayList<>();
        expressions.add(node.getValidPixelExpression());
        if (node instanceof VirtualBand) {
            expressions.add(((VirtualBand) node).getExpression());
        } else if (node instanceof Mask && ((Mask) node).getImageType() == Mask.BandMathsType.INSTANCE) {
            expressions.add(Mask.BandMathsType.getExpression((Mask) node));
        }
        final List<RasterDataNode> refs = new ArrayList<>();
        for (String expression : expressions) {
            if (expression != null && !expression.trim().isEmpty()) {
                try {
                    refs.addAll(Arrays.asList(BandArithmetic.getRefRasters(expression, prod)));
                } catch (ParseException e) {
                    // an expression that does not parse reads nothing that could be merged
                }
            }
        }
        return refs;
    }

    /**
     * copyProductNodes copied the reference's flag bands, and their masks, whether selected or not: those not chosen
     * are taken out again.
     */
    private void removeUnchosenFlagBands(final Product ref, final Set<Band> chosen) {
        for (Band band : targetProduct.getBands().clone()) {
            final Band source = ref.getBand(band.getName());
            if (source == null || chosen.contains(source)) {
                continue;
            }
            for (Mask mask : targetProduct.getMaskGroup().toArray(new Mask[0])) {
                if (mask.getImageType() == Mask.BandMathsType.INSTANCE
                        && reads(Mask.BandMathsType.getExpression(mask), band.getName())) {
                    targetProduct.getMaskGroup().remove(mask);
                }
            }
            targetProduct.removeBand(band);
        }
    }

    private static boolean reads(final String expression, final String name) {
        return expression != null && Pattern.compile("(?<![\\w.$])" + Pattern.quote(name) + "(?![\\w$])")
                .matcher(expression).find();
    }

    private static boolean isSelected(final String entry, final Product product, final Band band) {
        final int at = entry.lastIndexOf("::");
        return at < 0 ? entry.equals(band.getName())
                : entry.substring(0, at).equals(band.getName()) && entry.substring(at + 2).equals(product.getName());
    }

    /** A name no raster of the target has: band, tie-point grid or mask. */
    private String uniqueName(final String name) {
        if (!targetProduct.containsRasterDataNode(name)) {
            return name;
        }
        int cnt = 2;
        while (targetProduct.containsRasterDataNode(name + "_" + cnt)) {
            ++cnt;
        }
        return name + "_" + cnt;
    }

    /**
     * The coding of a band of another product: an equal one of the target, of its name or renamed from it, or a
     * copy under a new name when the target has another of its name.
     */
    private SampleCoding ownCoding(final SampleCoding source) {
        final boolean isFlags = source instanceof FlagCoding;
        final ProductNodeGroup<? extends SampleCoding> group = isFlags
                ? targetProduct.getFlagCodingGroup() : targetProduct.getIndexCodingGroup();
        for (int k = 0; k < group.getNodeCount(); k++) {
            final SampleCoding existing = group.get(k);
            if ((existing.getName().equals(source.getName()) || existing.getName().matches(
                    Pattern.quote(source.getName()) + "_\\d+")) && sameCoding(existing, source)) {
                return existing;
            }
        }
        String name = source.getName();
        for (int cnt = 2; group.contains(name); ++cnt) {
            name = source.getName() + "_" + cnt;
        }
        final SampleCoding coding = isFlags ? new FlagCoding(name) : new IndexCoding(name);
        coding.setDescription(source.getDescription());
        for (MetadataAttribute attribute : source.getAttributes()) {
            coding.addAttribute(attribute.createDeepClone());
        }
        if (isFlags) {
            targetProduct.getFlagCodingGroup().add((FlagCoding) coding);
        } else {
            targetProduct.getIndexCodingGroup().add((IndexCoding) coding);
        }
        return coding;
    }

    private static boolean sameCoding(final SampleCoding a, final SampleCoding b) {
        if (a.getClass() != b.getClass() || a.getNumAttributes() != b.getNumAttributes()) {
            return false;
        }
        for (MetadataAttribute attribute : a.getAttributes()) {
            final MetadataAttribute other = b.getAttribute(attribute.getName());
            if (other == null || !attribute.getData().getElemString().equals(other.getData().getElemString())) {
                return false;
            }
        }
        return true;
    }

    /**
     * The masks of another product, renamed when the target has a raster of that name, reading the bands under the
     * names they were merged with; copyMasks skipped a mask of an existing name, and bound the expression of the
     * others to the reference product's bands.
     */
    private void copyMasks(final Product prod, final Map<String, String> renamed, final Set<Band> chosen) {
        final List<Mask> pending = new ArrayList<>();
        for (Mask mask : prod.getMaskGroup().toArray(new Mask[0])) {
            if (mask.getImageType() == Mask.BandMathsType.INSTANCE) {
                if (!readsOnlyMerged(prod, mask, chosen, new HashSet<>())) {
                    // it would read bands that were not merged, or the reference's of those names
                    getLogger().info("BandMerge: mask " + mask.getName() + " of " + prod.getName()
                            + " is not merged: it reads bands that are not");
                    continue;
                }
                final String name = uniqueName(mask.getName());
                if (!name.equals(mask.getName())) {
                    renamed.put(mask.getName(), name);
                }
                pending.add(mask);
            } else if (!targetProduct.containsRasterDataNode(mask.getName())
                    && mask.getImageType().canTransferMask(mask, targetProduct)) {
                mask.getImageType().transferMask(mask, targetProduct);
            }
        }
        for (Mask mask : pending) {
            final String name = renamed.getOrDefault(mask.getName(), mask.getName());
            targetProduct.addMask(Mask.BandMathsType.create(name, mask.getDescription(),
                    targetProduct.getSceneRasterWidth(), targetProduct.getSceneRasterHeight(),
                    rename(Mask.BandMathsType.getExpression(mask), renamed), mask.getImageColor(),
                    mask.getImageTransparency()));
        }
    }

    /** Whether a mask reads, through other masks too, only bands of its product that are merged, and grids. */
    private static boolean readsOnlyMerged(final Product prod, final Mask mask, final Set<Band> chosen,
                                           final Set<Mask> visiting) {
        if (!visiting.add(mask)) {
            return true;
        }
        final RasterDataNode[] refs;
        try {
            refs = BandArithmetic.getRefRasters(Mask.BandMathsType.getExpression(mask), prod);
        } catch (ParseException e) {
            return false;
        }
        for (RasterDataNode ref : refs) {
            if (ref instanceof Band && !chosen.contains(ref)) {
                return false;
            }
            if (ref instanceof Mask && ((Mask) ref).getImageType() == Mask.BandMathsType.INSTANCE
                    && !readsOnlyMerged(prod, (Mask) ref, chosen, visiting)) {
                return false;
            }
        }
        return true;
    }

    /** Renames the rasters an expression reads, all at once: a renamed to a_2 is not renamed again to a_2_2. */
    static String rename(final String expression, final Map<String, String> renamed) {
        if (expression == null || renamed.isEmpty()) {
            return expression;
        }
        // the longest names first, so that 'a-b' is not read as a; $ is part of a name, as in a$x
        final List<String> byLength = new ArrayList<>(renamed.keySet());
        byLength.sort(Comparator.comparingInt(String::length).reversed());
        final StringBuilder names = new StringBuilder();
        for (String name : byLength) {
            names.append(names.length() == 0 ? "" : "|").append(Pattern.quote(name));
        }
        final Matcher m = Pattern.compile("(?<![\\w.$])(" + names + ")(?![\\w$])").matcher(expression);
        final StringBuilder out = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(out, Matcher.quoteReplacement(renamed.get(m.group(1))));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** copyProductNodes ran before the band was there: a band on a grid of its own keeps its geocoding. */
    private void copyBandGeoCoding(final Product prod, final Band source, final Band target) {
        final GeoCoding geoCoding = source.getGeoCoding();
        if (geoCoding == null || geoCoding == prod.getSceneGeoCoding()) {
            return;
        }
        try {
            ProductUtils.copyGeoCoding(source, target);
        } catch (RuntimeException e) {
            // with the scene's geocoding the band would be put in the wrong place
            throw new OperatorException("The geocoding of band " + source.getName() + " of " + prod.getName()
                    + " could not be copied: " + e.getMessage(), e);
        }
    }

    private void mergeAutoGrouping(Product srcProduct) {
        final BandGroup srcAutoGrouping = srcProduct.getAutoGrouping();
        if (srcAutoGrouping != null && !srcAutoGrouping.isEmpty()) {
            final BandGroup targetAutoGrouping = targetProduct.getAutoGrouping();
            if (targetAutoGrouping == null) {
                targetProduct.setAutoGrouping(srcAutoGrouping);
            } else {
                final StringBuilder merged = new StringBuilder(targetAutoGrouping.toString());
                for (String[] grouping : srcAutoGrouping) {
                    if (targetAutoGrouping.stream().noneMatch(path -> Arrays.equals(path, grouping))) {
                        merged.append(':').append(String.join("/", grouping));
                    }
                }
                targetProduct.setAutoGrouping(merged.toString());
            }
        }
    }

    private void validateSourceProducts() {
        for (Product sourceProduct : getSourceProducts()) {
            if (!targetProduct.isCompatibleProduct(sourceProduct, geographicError)) {
                throw new OperatorException(String.format("Product [%s] is not compatible to reference product.",
                        getSourceProductId(sourceProduct)));
            }
        }
    }

    @Override
    public void computeTile(Band band, Tile targetTile, ProgressMonitor pm) throws OperatorException {
        throw new OperatorException("BandMerge passes its source images through; band " + band.getName()
                + " has none");
    }

    public static class Spi extends OperatorSpi {

        public Spi() {
            super(BandMergeOp.class);
        }
    }
}
