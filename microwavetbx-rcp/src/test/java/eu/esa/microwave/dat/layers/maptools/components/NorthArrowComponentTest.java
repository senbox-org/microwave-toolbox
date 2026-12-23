package eu.esa.microwave.dat.layers.maptools.components;

import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.PixelPos;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.datamodel.TiePointGeoCoding;
import org.esa.snap.core.datamodel.TiePointGrid;
import org.junit.Test;

import static org.junit.Assert.*;

/**
 * The north arrow must point to geographic north in the image, also when north is not "up".
 */
public class NorthArrowComponentTest {

    private static final int SIZE = 1000;

    /**
     * An image whose north direction is rotated clockwise by {@code rotationDeg} from image "up": north in pixel
     * coordinates is (sin r, -cos r), east is (cos r, sin r). About 10 m per pixel at 10N.
     */
    private static Band createRotatedBand(final double rotationDeg) {
        final Product product = new Product("p", "t", SIZE, SIZE);
        final double r = Math.toRadians(rotationDeg);
        final double lat0 = 10.0;
        final double lon0 = 20.0;
        final double degPerPixelLat = 10.0 / 111_320.0;
        final double degPerPixelLon = degPerPixelLat / Math.cos(Math.toRadians(lat0));
        final int grid = 11;
        final double step = (SIZE - 1) / (double) (grid - 1);
        final float[] lats = new float[grid * grid];
        final float[] lons = new float[grid * grid];
        for (int j = 0; j < grid; j++) {
            for (int i = 0; i < grid; i++) {
                final double x = 0.5 + i * step;
                final double y = 0.5 + j * step;
                lats[j * grid + i] = (float) (lat0 + (x * Math.sin(r) - y * Math.cos(r)) * degPerPixelLat);
                lons[j * grid + i] = (float) (lon0 + (x * Math.cos(r) + y * Math.sin(r)) * degPerPixelLon);
            }
        }
        final TiePointGrid latGrid = new TiePointGrid("latitude", grid, grid, 0.5, 0.5, step, step, lats);
        final TiePointGrid lonGrid = new TiePointGrid("longitude", grid, grid, 0.5, 0.5, step, step, lons);
        product.addTiePointGrid(latGrid);
        product.addTiePointGrid(lonGrid);
        product.setSceneGeoCoding(new TiePointGeoCoding(latGrid, lonGrid));
        return product.addBand("b", ProductData.TYPE_FLOAT32);
    }

    private static double arrowDirectionErrorDeg(final double rotationDeg) {
        final NorthArrowComponent component = new NorthArrowComponent(createRotatedBand(rotationDeg));
        final PixelPos tail = component.getTail();
        final PixelPos head = component.getHead();
        assertNotNull(tail);
        assertNotNull(head);
        final double dx = head.x - tail.x;
        final double dy = head.y - tail.y;
        assertTrue("the arrow must have a length", Math.hypot(dx, dy) > 10);
        final double r = Math.toRadians(rotationDeg);
        // angle between the arrow and the north direction (sin r, -cos r)
        final double cross = dx * -Math.cos(r) - dy * Math.sin(r);
        final double dot = dx * Math.sin(r) + dy * -Math.cos(r);
        return Math.toDegrees(Math.abs(Math.atan2(cross, dot)));
    }

    @Test
    public void testArrowPointsNorthOnARotatedImage() {
        // the image-space angle in radians (~0.5) used to be passed as a heading in degrees: ~0.5 degrees off
        assertEquals(0.0, arrowDirectionErrorDeg(30), 0.05);
        assertEquals(0.0, arrowDirectionErrorDeg(-60), 0.05);
    }

    @Test
    public void testArrowPointsNorthWhenNorthIsUp() {
        assertEquals(0.0, arrowDirectionErrorDeg(0), 0.05);
    }

    @Test
    public void testNoGeoCodingNoArrow() {
        final Product product = new Product("p", "t", 10, 10);
        final Band band = product.addBand("b", ProductData.TYPE_FLOAT32);
        final NorthArrowComponent component = new NorthArrowComponent(band);
        assertNull(component.getTail());
    }
}
