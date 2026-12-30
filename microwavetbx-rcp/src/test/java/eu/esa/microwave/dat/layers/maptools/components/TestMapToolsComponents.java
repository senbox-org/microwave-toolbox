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
package eu.esa.microwave.dat.layers.maptools.components;

import eu.esa.microwave.dat.graphics.Palette;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.CrsGeoCoding;
import org.esa.snap.core.datamodel.MetadataElement;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.geotools.referencing.crs.DefaultGeographicCRS;
import org.junit.Test;

import java.awt.*;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The map tools drawn on a view: what they measure and where they point. */
public class TestMapToolsComponents {

    private static final int SIZE = 1000;

    /** North up, {@code degPerPixel} degrees a pixel, the top left corner at (lat0, lon0). */
    private static Product createMapProduct(final double degPerPixel, final double lat0, final double lon0)
            throws Exception {
        final Product product = new Product("p", "t", SIZE, SIZE);
        product.setSceneGeoCoding(new CrsGeoCoding(DefaultGeographicCRS.WGS84, SIZE, SIZE, lon0, lat0,
                degPerPixel, degPerPixel));
        product.addBand("b", ProductData.TYPE_FLOAT32);
        return product;
    }

    /** 200 km were measured and labelled 500km. */
    @Test
    public void theScaleMarksFiveHundredKilometres() throws Exception {
        final double degPerPixel = 0.05; // about 5.57 km a pixel at the equator
        // the bar is at the bottom left, 950 pixels down: on the equator (the east-west degree is shortest there)
        final Band band = createMapProduct(degPerPixel, 47.5, 10).getBand("b");
        final ScaleComponent scale = new ScaleComponent(band);
        assertEquals(500, scale.largestMarkKm());
        final int margin = (int) (SIZE * 0.05);
        final double kmPerPixel = 6378.137 * Math.toRadians(degPerPixel);
        assertEquals(margin + 500 / kmPerPixel, scale.pixelX500km(), 2.0);
    }

    @Test
    public void aFinerImageMarksLessDistance() throws Exception {
        final ScaleComponent scale = new ScaleComponent(createMapProduct(0.0005, 0.5, 10).getBand("b"));
        // 55 m a pixel: 55 km across, a third is 18 km
        assertEquals(10, scale.largestMarkKm());
    }

    @Test
    public void noGeoCodingNoScale() {
        final Product product = new Product("p", "t", 10, 10);
        assertEquals(0, new ScaleComponent(product.addBand("b", ProductData.TYPE_FLOAT32)).largestMarkKm());
    }

    private static Product createSarProduct(final boolean incidenceGrowsRight) {
        final Product product = new Product("p", "SLC", SIZE, SIZE);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final float near = 30;
        final float far = 45;
        final float[] angles = new float[4];
        angles[0] = angles[2] = incidenceGrowsRight ? near : far;
        angles[1] = angles[3] = incidenceGrowsRight ? far : near;
        product.addTiePointGrid(new TiePointGrid("incident_angle", 2, 2, 0, 0, SIZE - 1, SIZE - 1, angles));
        product.addBand("b", ProductData.TYPE_FLOAT32);
        return product;
    }

    /**
     * In radar geometry the look goes from near to far range. The pass and the antenna were used, as on a north-up
     * map: the arrows pointed to near range in half of the products.
     */
    @Test
    public void theLookGoesFromNearToFarRange() {
        for (boolean growsRight : new boolean[]{true, false}) {
            final Product product = createSarProduct(growsRight);
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            // descending and right looking: west on a map, which is not where far range is here
            absRoot.setAttributeString(AbstractMetadata.PASS, "DESCENDING");
            absRoot.setAttributeString(AbstractMetadata.antenna_pointing, "right");
            final LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
            assertTrue(look.isValid());
            assertEquals(3, look.getTails().size());
            for (int i = 0; i < 3; i++) {
                final int dx = look.getHeads().get(i).x - look.getTails().get(i).x;
                assertTrue("far range is " + (growsRight ? "right" : "left") + ": " + dx, growsRight ? dx > 0 : dx < 0);
            }
        }
    }

    /** A north-up map looks west when descending and right looking. */
    @Test
    public void aMapLooksBySideOfThePass() throws Exception {
        final Product product = createMapProduct(0.001, 1, 10);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeString(AbstractMetadata.PASS, "DESCENDING");
        absRoot.setAttributeString(AbstractMetadata.antenna_pointing, "right");
        LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
        assertTrue(look.getHeads().get(0).x < look.getTails().get(0).x);
        absRoot.setAttributeString(AbstractMetadata.PASS, "ASCENDING");
        look = new LookDirectionComponent(product.getBand("b"));
        assertTrue(look.getHeads().get(0).x > look.getTails().get(0).x);
    }

    /** An optical product got an empty abstracted metadata element. */
    @Test
    public void aProductWithoutSarMetadataHasNoLookDirectionAndKeepsItsMetadata() throws Exception {
        final Product product = createMapProduct(0.001, 1, 10);
        final LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
        assertFalse(look.isValid());
        assertNull(product.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT));
    }

    /** A vertical look direction gave an infinite slope and a NaN head. */
    @Test
    public void aVerticalLookDirectionHasAHead() throws Exception {
        final Product product = createMapProduct(0.001, 1, 10);
        AbstractMetadata.addAbstractedMetadataHeader(product.getMetadataRoot());
        final MetadataElement list = new MetadataElement("Look_Direction_List");
        final MetadataElement dir = new MetadataElement("look_direction");
        dir.setAttributeDouble("tail_lat", 0.5);
        dir.setAttributeDouble("tail_lon", 10.5);
        dir.setAttributeDouble("head_lat", 0.9); // due north
        dir.setAttributeDouble("head_lon", 10.5);
        list.addElement(dir);
        AbstractMetadata.getAbstractedMetadata(product).addElement(list);
        final LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
        assertTrue(look.isValid());
        final Point tail = look.getTails().get(0);
        final Point head = look.getHeads().get(0);
        assertEquals(tail.x, head.x);
        assertEquals(tail.y - (int) (SIZE * 0.05), head.y, 1); // the tail is rounded to its pixel
    }

    /** Looking up a colour of a one-colour palette was out of bounds. */
    @Test
    public void aPaletteOfOneColourHasThatColour() {
        final Palette one = new Palette("one", new Color[]{Color.RED});
        assertEquals(Color.RED, one.lookupColor(0.5f));
        assertEquals(Color.RED, one.lookupColor(Float.NaN));
        final Palette two = new Palette("two", new Color[]{Color.BLACK, Color.WHITE});
        assertEquals(new Color(127, 127, 127), two.lookupColor(0.5f));
        two.getColors()[0] = Color.GREEN; // a copy: the palette keeps its colours
        assertEquals(Color.BLACK, two.lookupColor(0f));
    }

    /** A terrain-corrected product with a tie-point geocoding (TSX EEC, CSK GEC) is north up too. */
    @Test
    public void aTerrainCorrectedProductLooksBySideOfThePass() {
        final Product product = createSarProduct(true); // incidence grows right: radar geometry would say right
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        absRoot.setAttributeInt(AbstractMetadata.is_terrain_corrected, 1);
        absRoot.setAttributeString(AbstractMetadata.PASS, "DESCENDING");
        absRoot.setAttributeString(AbstractMetadata.antenna_pointing, "right");
        final LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
        assertTrue(look.getHeads().get(0).x < look.getTails().get(0).x); // west
    }

    /** A list whose arrows are all off the image gave no arrows at all. */
    @Test
    public void anUnusableLookDirectionListFallsBackToTheEdges() {
        final Product product = createSarProduct(true);
        final MetadataElement list = new MetadataElement("Look_Direction_List");
        final MetadataElement dir = new MetadataElement("look_direction");
        dir.setAttributeDouble("tail_lat", 1);
        dir.setAttributeDouble("tail_lon", 1);
        dir.setAttributeDouble("head_lat", 1);
        dir.setAttributeDouble("head_lon", 1);
        list.addElement(dir);
        AbstractMetadata.getAbstractedMetadata(product).addElement(list);
        final LookDirectionComponent look = new LookDirectionComponent(product.getBand("b"));
        assertTrue(look.isValid());
        assertEquals(3, look.getTails().size());
    }

    /** The info component added an abstracted metadata element to a product without one. */
    @Test
    public void theInfoLeavesAProductWithoutSarMetadataAlone() throws Exception {
        final Product product = createMapProduct(0.001, 1, 10);
        assertFalse(new InfoComponent(product.getBand("b")).isShown());
        assertNull(product.getMetadataRoot().getElement(AbstractMetadata.ABSTRACT_METADATA_ROOT));
    }
}
