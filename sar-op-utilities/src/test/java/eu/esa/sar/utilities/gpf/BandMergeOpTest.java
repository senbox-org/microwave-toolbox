
package eu.esa.sar.utilities.gpf;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.gpf.annotations.OperatorMetadata;
import org.junit.Test;

import static org.junit.Assert.*;


public class BandMergeOpTest {

    @Test
    public void testSpiCreatesOperator() {
        final BandMergeOp op = (BandMergeOp) new BandMergeOp.Spi().createOperator();
        assertNotNull(op);
    }

    @Test
    public void testOperatorMetadata() {
        final OperatorMetadata md = BandMergeOp.class.getAnnotation(OperatorMetadata.class);
        assertNotNull(md);
        assertEquals("BandMerge", md.alias());
    }

    @Test
    public void testMergeOp_includeAll() {
        final Product productA = new Product("dummy1", "bandMergeOpTest", 10, 10);
        final Product productB = new Product("dummy2", "bandMergeOpTest", 10, 10);

        productA.addBand("A", ProductData.TYPE_FLOAT32);
        productB.addBand("B", ProductData.TYPE_FLOAT32);

        final BandMergeOp mergeOp = new BandMergeOp();
        mergeOp.setSourceProduct("dummy1", productA);
        mergeOp.setSourceProduct("dummy2", productB);
        final Product mergedProduct = mergeOp.getTargetProduct();

        assertNotNull(mergedProduct);
        assertTrue(mergedProduct.containsBand("A"));
        assertTrue(mergedProduct.containsBand("B"));
        assertEquals("dummy1", mergedProduct.getName());
    }

    @Test
    public void testMergeOp_duplicateBandNames() {
        final Product productA = new Product("dummy1", "bandMergeOpTest", 10, 10);
        final Product productB = new Product("dummy2", "bandMergeOpTest", 10, 10);

        productA.addBand("A", ProductData.TYPE_FLOAT32);
        productA.addBand("Common", ProductData.TYPE_FLOAT32);
        productB.addBand("B", ProductData.TYPE_FLOAT32);
        productB.addBand("Common", ProductData.TYPE_FLOAT32);

        // add flag bands
        Band flagsA = productA.addBand("flags", ProductData.TYPE_INT8);
        FlagCoding flagCodingA = new FlagCoding("flags");
        productA.getFlagCodingGroup().add(flagCodingA);
        flagsA.setSampleCoding(flagCodingA);

        Band flagsB = productB.addBand("flags", ProductData.TYPE_INT8);
        FlagCoding flagCodingB = new FlagCoding("flags");
        productB.getFlagCodingGroup().add(flagCodingB);
        flagsB.setSampleCoding(flagCodingB);


        final BandMergeOp mergeOp = new BandMergeOp();
        mergeOp.setSourceProduct("dummy1", productA);
        mergeOp.setSourceProduct("dummy2", productB);
        final Product mergedProduct = mergeOp.getTargetProduct();

        assertNotNull(mergedProduct);
        assertTrue(mergedProduct.containsBand("A"));
        assertTrue(mergedProduct.containsBand("B"));
        assertEquals(6, mergedProduct.getNumBands());
        assertTrue(mergedProduct.containsBand("Common"));
        assertTrue(mergedProduct.containsBand("Common_2"));
        assertTrue(mergedProduct.containsBand("flags"));
        assertTrue(mergedProduct.containsBand("flags_2"));

        assertEquals("dummy1", mergedProduct.getName());
    }

    @Test
    public void testValidateSourceProducts_Failing() {
        final BandMergeOp mergeOp = new BandMergeOp();

        final Product productA = new Product("dummy1", "bandMergeOpTest", 10, 10);
        final Product productB = new Product("dummy2", "bandMergeOpTest", 11, 11);

        mergeOp.setSourceProduct("dummy1", productA);
        mergeOp.setSourceProduct("dummy2", productB);
        try {
            mergeOp.getTargetProduct();
            fail();
        } catch (OperatorException e) {
            final String expectedErrorMessage = "Product .* is not compatible to reference product";
            assertTrue("expected: '" + expectedErrorMessage + "', actual: '" + e.getMessage() + "'",
                       e.getMessage().replace(".", "").matches(expectedErrorMessage));
        }
    }

    private static Product merge(Product... products) {
        final BandMergeOp mergeOp = new BandMergeOp();
        for (int i = 0; i < products.length; i++) {
            mergeOp.setSourceProduct("source" + i, products[i]);
        }
        return mergeOp.getTargetProduct();
    }

    private static Product withFlags(String name, String flag, int mask) {
        final Product product = new Product(name, "bandMergeOpTest", 10, 10);
        product.addBand("Common", ProductData.TYPE_FLOAT32);
        final FlagCoding coding = new FlagCoding("flags");
        coding.addFlag(flag, mask, flag);
        product.getFlagCodingGroup().add(coding);
        product.addBand("flags", ProductData.TYPE_INT8).setSampleCoding(coding);
        product.getBand("Common").setValidPixelExpression("flags." + flag + " && Common > 0");
        product.addMask("m", "Common > 1", "m", java.awt.Color.RED, 0.5);
        return product;
    }

    /**
     * A renamed band of another product reads that product's bands and flags: it used to get the reference's flag
     * coding of the same name, and its expressions and masks bound to the reference's bands.
     */
    @Test
    public void renamedBandsKeepTheirOwnFlagsExpressionsAndMasks() {
        final Product merged = merge(withFlags("a", "land", 1), withFlags("b", "cloud", 2));

        assertEquals("flags_2.cloud && Common_2 > 0", merged.getBand("Common_2").getValidPixelExpression());
        assertEquals("flags.land && Common > 0", merged.getBand("Common").getValidPixelExpression());
        final FlagCoding coding = merged.getBand("flags_2").getFlagCoding();
        assertNotNull(coding.getFlag("cloud"));
        assertNull(coding.getFlag("land"));
        assertNotNull(merged.getBand("flags").getFlagCoding().getFlag("land"));
        assertEquals("Common_2 > 1",
                org.esa.snap.core.datamodel.Mask.BandMathsType.getExpression(merged.getMaskGroup().get("m_2")));
        assertEquals("Common > 1",
                org.esa.snap.core.datamodel.Mask.BandMathsType.getExpression(merged.getMaskGroup().get("m")));
    }

    /** The same coding in both products is not copied a second time. */
    @Test
    public void anEqualCodingIsShared() {
        final Product merged = merge(withFlags("a", "land", 1), withFlags("b", "land", 1));
        assertSame(merged.getBand("flags").getFlagCoding(), merged.getBand("flags_2").getFlagCoding());
    }

    /** A band named like a tie-point grid of the reference used to fail addBand. */
    @Test
    public void aBandNamedLikeAGridIsRenamed() {
        final Product a = new Product("a", "t", 10, 10);
        a.addTiePointGrid(new TiePointGrid("latitude", 2, 2, 0, 0, 10, 10, new float[4]));
        final Product b = new Product("b", "t", 10, 10);
        b.addBand("latitude", ProductData.TYPE_FLOAT32);
        assertTrue(merge(a, b).containsBand("latitude_2"));
    }

    @Test
    public void onlyTheSelectedBandsAreMerged() {
        final Product a = new Product("a", "t", 10, 10);
        a.addBand("A", ProductData.TYPE_FLOAT32);
        a.addBand("Common", ProductData.TYPE_FLOAT32);
        final Product b = new Product("b", "t", 10, 10);
        b.addBand("B", ProductData.TYPE_FLOAT32);
        b.addBand("Common", ProductData.TYPE_FLOAT32);
        final BandMergeOp mergeOp = new BandMergeOp();
        mergeOp.setSourceProduct("a", a);
        mergeOp.setSourceProduct("b", b);
        mergeOp.setParameter("sourceBands", new String[]{"A", "Common::b"});
        final Product merged = mergeOp.getTargetProduct();
        assertArrayEquals(new String[]{"A", "Common"}, merged.getBandNames());
        assertSame(b.getBand("Common").getSourceImage(), merged.getBand("Common").getSourceImage());
    }

    private static Product mergeSelected(String[] selection, Product... products) {
        final BandMergeOp mergeOp = new BandMergeOp();
        for (int i = 0; i < products.length; i++) {
            mergeOp.setSourceProduct("source" + i, products[i]);
        }
        mergeOp.setParameter("sourceBands", selection);
        return mergeOp.getTargetProduct();
    }

    /**
     * With a selection, a band's valid-pixel expression reads its own product: the band it reads is merged too. It
     * read the reference's band of that name.
     */
    @Test
    public void aSelectedBandBringsTheBandsItReads() {
        final Product r = new Product("r", "t", 10, 10);
        r.addBand("q", ProductData.TYPE_FLOAT32);
        final Product p2 = new Product("p2", "t", 10, 10);
        p2.addBand("q", ProductData.TYPE_FLOAT32);
        p2.addBand("y", ProductData.TYPE_FLOAT32).setValidPixelExpression("q > 0");
        final Product merged = mergeSelected(new String[]{"q::r", "y::p2"}, r, p2);
        assertEquals("q_2 > 0", merged.getBand("y").getValidPixelExpression());
        assertSame(p2.getBand("q").getSourceImage(), merged.getBand("q_2").getSourceImage());
    }

    /** A mask of another product that reads bands not merged is left out: it did not parse, or read the reference. */
    @Test
    public void aMaskOfBandsNotMergedIsLeftOut() {
        final Product r = new Product("r", "t", 10, 10);
        r.addBand("Sigma0", ProductData.TYPE_FLOAT32);
        final Product p2 = withFlags("p2", "LAND", 1);
        p2.addBand("x", ProductData.TYPE_FLOAT32);
        p2.addMask("LAND_mask", "flags.LAND", "", java.awt.Color.RED, 0.5);
        p2.addMask("pos", "Common > 0", "", java.awt.Color.RED, 0.5);
        p2.addMask("xpos", "x > 0", "", java.awt.Color.RED, 0.5);
        final Product merged = mergeSelected(new String[]{"Sigma0::r", "x::p2"}, r, p2);
        assertNull(merged.getMaskGroup().get("LAND_mask"));
        assertNull(merged.getMaskGroup().get("pos"));
        assertNotNull(merged.getMaskGroup().get("xpos"));
        for (Mask mask : merged.getMaskGroup().toArray(new Mask[0])) {
            assertTrue(mask.getName(), merged.isCompatibleBandArithmeticExpression(Mask.BandMathsType.getExpression(mask)));
        }
    }

    /** copyProductNodes copied the reference's flag bands, selected or not. */
    @Test
    public void anUnselectedFlagBandOfTheReferenceIsLeftOut() {
        final Product merged = mergeSelected(new String[]{"x::b"}, withFlags("a", "land", 1), xProduct("b"));
        assertArrayEquals(new String[]{"x"}, merged.getBandNames());
    }

    private static Product xProduct(String name) {
        final Product product = new Product(name, "t", 10, 10);
        product.addBand("x", ProductData.TYPE_FLOAT32);
        return product;
    }

    /** Products whose codings match each other but not the reference's share one renamed coding. */
    @Test
    public void equalCodingsOfOtherProductsAreShared() {
        final Product merged = merge(withFlags("a", "land", 1), withFlags("b", "cloud", 2), withFlags("c", "cloud", 2));
        assertSame(merged.getBand("flags_2").getFlagCoding(), merged.getBand("flags_3").getFlagCoding());
        assertEquals(2, merged.getFlagCodingGroup().getNodeCount());
    }

    @Test
    public void renamesMatchTheLongestName() {
        final java.util.Map<String, String> renamed = new java.util.LinkedHashMap<>();
        renamed.put("a", "a_2");
        renamed.put("a-b", "a-b_2");
        assertEquals("'a-b_2' + a_2 + a$x", BandMergeOp.rename("'a-b' + a + a$x", renamed));
    }

    @Test
    public void anUnknownSelectedBandIsAnError() {
        final BandMergeOp mergeOp = new BandMergeOp();
        mergeOp.setSourceProduct("a", new Product("a", "t", 10, 10));
        mergeOp.setParameter("sourceBands", new String[]{"nope"});
        try {
            mergeOp.getTargetProduct();
            fail();
        } catch (OperatorException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("nope"));
        }
    }

    /** copyProductNodes ran before the bands were there, so a band on a grid of its own lost its geocoding. */
    @Test
    public void aBandOnItsOwnGridKeepsItsGeoCoding() throws Exception {
        final Product a = new Product("a", "t", 40, 20);
        a.addBand("A", ProductData.TYPE_FLOAT32);
        a.setSceneGeoCoding(new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                40, 20, 500000, 4000000, 5, 5, 0.5, 0.5));
        final Band small = new Band("A_S", ProductData.TYPE_FLOAT32, 10, 20);
        a.addBand(small);
        final GeoCoding own = new CrsGeoCoding(org.geotools.referencing.CRS.decode("EPSG:32611", true),
                10, 20, 510000, 3990000, 20, 5, 0.5, 0.5);
        small.setGeoCoding(own);
        final Product merged = merge(a);
        final PixelPos p = new PixelPos(9.5, 10.5);
        assertEquals(own.getGeoPos(p, null).lon, merged.getBand("A_S").getGeoCoding().getGeoPos(p, null).lon, 1e-9);
    }

    @Test
    public void autoGroupingsAreMergedOnce() {
        final Product a = new Product("a", "t", 10, 10);
        a.setAutoGrouping("Sigma0");
        final Product b = new Product("b", "t", 10, 10);
        b.setAutoGrouping("Sigma0:Gamma0");
        final Product c = new Product("c", "t", 10, 10);
        c.setAutoGrouping("Gamma0:Beta0");
        assertEquals(3, merge(a, b, c).getAutoGrouping().size());
    }
}
