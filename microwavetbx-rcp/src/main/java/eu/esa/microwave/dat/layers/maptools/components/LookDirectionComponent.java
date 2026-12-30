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
package eu.esa.microwave.dat.layers.maptools.components;

import eu.esa.microwave.dat.graphics.GraphicShape;
import eu.esa.microwave.dat.layers.ScreenPixelConverter;
import org.esa.snap.core.datamodel.*;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;

import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * map tools look direction component: arrows from near range to far range.
 */
public class LookDirectionComponent implements MapToolsComponent {
    private boolean valid = true;
    private final List<Point> tails = new ArrayList<>();
    private final List<Point> heads = new ArrayList<>();
    private final static BasicStroke thickStroke = new BasicStroke(4);
    private final static BasicStroke thinStroke = new BasicStroke(2);

    public LookDirectionComponent(final RasterDataNode raster) {
        try {
            final int arrowLength = Math.max(1, (int) (raster.getRasterWidth() * 0.05));
            final Product product = raster.getProduct();
            // getAbstractedMetadata adds an empty element to a product without one (an optical product)
            if (product == null || !AbstractMetadata.hasAbstractedMetadata(product)) {
                valid = false;
                return;
            }
            final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
            final MetadataElement lookDirectionListElem = absRoot.getElement("Look_Direction_List");
            final GeoCoding geoCoding = raster.getGeoCoding();
            if (lookDirectionListElem != null && geoCoding != null && geoCoding.canGetPixelPos()) {
                for (MetadataElement dirElem : lookDirectionListElem.getElements()) {
                    final PixelPos tailPix = geoCoding.getPixelPos(new GeoPos(
                            dirElem.getAttributeDouble("tail_lat"), dirElem.getAttributeDouble("tail_lon")), null);
                    final PixelPos headPix = geoCoding.getPixelPos(new GeoPos(
                            dirElem.getAttributeDouble("head_lat"), dirElem.getAttributeDouble("head_lon")), null);
                    addArrow(tailPix, headPix, arrowLength);
                }
            }
            if (!tails.isEmpty()) {
                valid = true; // from the list (an unusable list falls back to the edge arrows)
            } else if (isMapProjected(geoCoding, absRoot)) {
                // a map-projected image, north up: the side looked at follows from the pass and the antenna
                final String pass = absRoot.getAttributeString(AbstractMetadata.PASS, "");
                final String antennaPointing = absRoot.getAttributeString(AbstractMetadata.antenna_pointing, "right");
                final boolean right = !"left".equalsIgnoreCase(antennaPointing);
                final boolean looksWest = "DESCENDING".equalsIgnoreCase(pass) == right;
                if (!"DESCENDING".equalsIgnoreCase(pass) && !"ASCENDING".equalsIgnoreCase(pass)) {
                    valid = false;
                    return;
                }
                addEdgeArrows(raster, looksWest, arrowLength);
            } else {
                // radar geometry: the look goes from near to far range, across the image. The pass and the
                // antenna were used here too, which made it point to near range in half of the products.
                addEdgeArrows(raster, !isNearRangeOnLeft(product), arrowLength);
            }
            valid = !tails.isEmpty();
        } catch (Exception e) {
            SystemUtils.LOG.log(Level.WARNING, "No look direction for " + raster.getName(), e);
            valid = false;
        }
    }

    /**
     * North up: a map geocoding, or a product terrain corrected (TSX EEC, CSK GEC have tie-point geocodings), whose
     * pass and antenna say the side.
     */
    static boolean isMapProjected(final GeoCoding geoCoding, final MetadataElement absRoot) {
        return geoCoding instanceof CrsGeoCoding
                || absRoot.getAttributeInt(AbstractMetadata.is_terrain_corrected, 0) == 1;
    }

    /** Near range is on the left when the incidence angle grows to the right (or when it is not known). */
    static boolean isNearRangeOnLeft(final Product product) {
        final TiePointGrid incidence = product.getTiePointGrid("incident_angle");
        if (incidence != null) {
            return incidence.getPixelDouble(0, 0) <= incidence.getPixelDouble(product.getSceneRasterWidth() - 1, 0);
        }
        final MetadataElement absRoot = AbstractMetadata.getAbstractedMetadata(product);
        final double near = absRoot.getAttributeDouble(AbstractMetadata.incidence_near, 0);
        final double far = absRoot.getAttributeDouble(AbstractMetadata.incidence_far, 0);
        return near <= 0 || far <= 0 || near <= far;
    }

    private void addEdgeArrows(final RasterDataNode raster, final boolean pointsLeft, final int arrowLength) {
        final int x = pointsLeft ? raster.getRasterWidth() : 0;
        final int length = pointsLeft ? -arrowLength : arrowLength;
        for (int y : new int[]{0, raster.getRasterHeight() / 2, raster.getRasterHeight()}) {
            tails.add(new Point(x, y));
            heads.add(new Point(x + length, y));
        }
    }

    /** An arrow of the given length from the tail towards the head; a vertical one gave a NaN slope. */
    private void addArrow(final PixelPos tailPix, final PixelPos headPix, final int arrowLength) {
        if (tailPix == null || headPix == null || !tailPix.isValid() || !headPix.isValid()) {
            return;
        }
        final double dx = headPix.getX() - tailPix.getX();
        final double dy = headPix.getY() - tailPix.getY();
        final double len = Math.hypot(dx, dy);
        if (!(len > 0)) {
            return;
        }
        final Point tail = new Point((int) tailPix.getX(), (int) tailPix.getY());
        tails.add(tail);
        heads.add(new Point(tail.x + (int) Math.round(dx / len * arrowLength),
                tail.y + (int) Math.round(dy / len * arrowLength)));
    }

    boolean isValid() {
        return valid;
    }

    List<Point> getTails() {
        return tails;
    }

    List<Point> getHeads() {
        return heads;
    }

    public void render(final Graphics2D g, final ScreenPixelConverter screenPixel) {
        if (!valid) return;
        final Color oldColor = g.getColor();
        final Stroke oldStroke = g.getStroke();

        for (int i = 0; i < tails.size(); ++i) {

            g.setColor(Color.BLACK);
            g.setStroke(thickStroke);
            GraphicShape.drawArrow(g, screenPixel,
                    (int) tails.get(i).getX(), (int) tails.get(i).getY(),
                    (int) heads.get(i).getX(), (int) heads.get(i).getY(), 4);
            g.setColor(Color.CYAN);
            g.setStroke(thinStroke);
            GraphicShape.drawArrow(g, screenPixel,
                    (int) tails.get(i).getX(), (int) tails.get(i).getY(),
                    (int) heads.get(i).getX(), (int) heads.get(i).getY(), 4);
        }
        g.setColor(oldColor);
        g.setStroke(oldStroke);
    }
}
