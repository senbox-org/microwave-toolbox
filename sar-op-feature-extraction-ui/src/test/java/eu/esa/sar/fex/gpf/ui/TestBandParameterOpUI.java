/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf.ui;

import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.OperatorSpiRegistry;
import org.esa.snap.graphbuilder.gpf.ui.OperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.junit.BeforeClass;
import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Container;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class TestBandParameterOpUI {

    private static final class ExposedUI extends BandParameterOpUI {
        void listen(final Map<String, Object> shown) {
            propertySet.addPropertyChangeListener(event -> shown.put(event.getPropertyName(), event.getNewValue()));
        }

        String[] getOffered(final String parameter) {
            final Object[] items = propertySet.getProperty(parameter).getDescriptor().getValueSet().getItems();
            return Arrays.copyOf(items, items.length, String[].class);
        }
    }

    @BeforeClass
    public static void loadOperators() {
        GPF.getDefaultInstance().getOperatorSpiRegistry().loadOperatorSpis();
    }

    private static Product createProduct(final String... bandNames) {
        final Product product = new Product("p", "GRD", 4, 4);
        for (String name : bandNames) {
            product.addBand(name, ProductData.TYPE_FLOAT32);
        }
        return product;
    }

    private static ExposedUI createUI(final String operator, final Map<String, Object> parameters,
                                      final Product product) {
        final ExposedUI ui = new ExposedUI();
        ui.CreateOpTab(operator, parameters, null); // SingleOperatorDialog and the Graph Builder call it in this order
        ui.setSourceProducts(new Product[]{product});
        return ui;
    }

    @Test
    public void testOffersBandsOfTheProduct() {
        final Map<String, Object> parameters = new HashMap<>();
        final ExposedUI ui = createUI("Burned-Area-Mapping", parameters, createProduct("pre_VH", "post_VH"));
        assertArrayEquals(new String[]{"pre_VH", "post_VH"}, ui.getOffered("preCrossPolBandNames"));
        assertArrayEquals(new String[]{"", "pre_VH", "post_VH"}, ui.getOffered("hotspotMaskBandName"));
        assertEquals("required bands", UIValidation.State.ERROR, ui.validateParameters().getState());
        parameters.put("preCrossPolBandNames", new String[]{"pre_VH"});
        parameters.put("postCrossPolBandNames", new String[]{"post_VH"});
        assertEquals(UIValidation.State.OK, ui.validateParameters().getState());
    }

    @Test
    public void testKeepsRequestedBands() {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("preCrossPolBandNames", new String[]{"pre_VH"});
        parameters.put("hotspotMaskBandName", "fires");
        final ExposedUI ui = createUI("Burned-Area-Mapping", parameters, createProduct("pre_VH", "post_VH", "fires"));

        assertArrayEquals(new String[]{"pre_VH"}, (String[]) parameters.get("preCrossPolBandNames"));
        assertEquals("fires", parameters.get("hotspotMaskBandName"));

        // another product without these bands: the request is kept and reported
        ui.setSourceProducts(new Product[]{createProduct("other")});
        assertEquals("fires", parameters.get("hotspotMaskBandName"));
        assertEquals(UIValidation.State.ERROR, ui.validateParameters().getState());
    }

    /** The Graph Builder removes the source products while the graph has an error. */
    @Test
    public void testKeepsBandsWithoutProducts() {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("hotspotMaskBandName", "fires");
        final ExposedUI ui = createUI("Burned-Area-Mapping", parameters, createProduct("pre_VH", "fires"));
        ui.setSourceProducts(null);
        assertArrayEquals(new String[]{"pre_VH", "fires"}, ui.getOffered("preCrossPolBandNames"));
        assertEquals("fires", parameters.get("hotspotMaskBandName"));
    }

    /** "Load parameters" fills the map and calls initParameters(): the components must be told about new values. */
    @Test
    public void testLoadedParametersAreShown() {
        final Map<String, Object> parameters = new HashMap<>();
        final ExposedUI ui = createUI("Burned-Area-Mapping", parameters, createProduct("a", "b"));
        final Map<String, Object> shown = new HashMap<>();
        ui.listen(shown);
        parameters.put("kSigmaSeed", 7.0);
        parameters.put("hotspotMaskBandName", "b");
        ui.initParameters();
        assertEquals(7.0, shown.get("kSigmaSeed"));
        assertEquals("b", shown.get("hotspotMaskBandName"));
        assertEquals(7.0, parameters.get("kSigmaSeed"));
    }

    /** A loaded file without a parameter that was set before: the dialog must not show the old value. */
    @Test
    public void testLoadedParametersClearOldValues() throws Exception {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("coastalMaskBandName", "sea");
        parameters.put("deepWaterRegionBandName", "deep");
        parameters.put("wavePeriodCheck", 16.0);
        final ExposedUI ui = new ExposedUI();
        final JComponent panel = ui.CreateOpTab("SAR-Bathymetry", parameters, null);
        ui.setSourceProducts(new Product[]{createProduct("Sigma0_VV", "sea", "deep")});
        assertTrue(getShown(panel).containsAll(List.of("16.0", "sea", "deep")));

        parameters.remove("wavePeriodCheck");
        parameters.remove("coastalMaskBandName");
        ui.initParameters();
        final List<String> shown = getShown(panel);
        assertFalse(shown.contains("16.0"));
        assertFalse(shown.contains("sea"));
        assertTrue(shown.contains("deep"));
        assertFalse(parameters.containsKey("wavePeriodCheck"));
        assertFalse(parameters.containsKey("coastalMaskBandName"));
        assertEquals("deep", parameters.get("deepWaterRegionBandName"));
    }

    /** The content of all text fields and combo boxes. */
    private static List<String> getShown(final Container container) throws Exception {
        SwingUtilities.invokeAndWait(() -> { }); // text fields change later, on the event thread
        final List<String> shown = new ArrayList<>();
        for (Component component : container.getComponents()) {
            if (component instanceof JTextField) {
                shown.add(((JTextField) component).getText());
            } else if (component instanceof JComboBox) {
                shown.add(String.valueOf(((JComboBox<?>) component).getSelectedItem()));
            } else if (component instanceof Container) {
                shown.addAll(getShown((Container) component));
            }
        }
        return shown;
    }

    @Test
    public void testBathymetryNeedsBothMasks() {
        final Map<String, Object> parameters = new HashMap<>();
        parameters.put("coastalMaskBandName", "sea");
        final ExposedUI ui = createUI("SAR-Bathymetry", parameters, createProduct("Sigma0_VV", "sea", "deep"));
        assertEquals(UIValidation.State.ERROR, ui.validateParameters().getState());
        parameters.remove("coastalMaskBandName");
        parameters.put("deepWaterRegionBandName", "deep");
        assertEquals(UIValidation.State.ERROR, ui.validateParameters().getState());
        parameters.put("coastalMaskBandName", "sea");
        assertEquals(UIValidation.State.OK, ui.validateParameters().getState());
    }

    @Test
    public void testOffersTiePointGridForIncidenceAngle() {
        final Product product = createProduct("Sigma0_HH", "Sigma0_HV");
        product.addTiePointGrid(new org.esa.snap.core.datamodel.TiePointGrid(
                "incident_angle", 2, 2, 0, 0, 4, 4, new float[4]));
        final ExposedUI ui = createUI("Sea-Ice-Classification", new HashMap<>(), product);
        assertTrue(Arrays.asList(ui.getOffered("incidenceAngleBandName")).contains("incident_angle"));
        assertFalse(Arrays.asList(ui.getOffered("coPolBandName")).contains("incident_angle"));
    }

    /** Every operator that uses this dialog in layer.xml exists. */
    @Test
    public void testLayerEntries() throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        final OperatorSpiRegistry registry = GPF.getDefaultInstance().getOperatorSpiRegistry();
        int count = 0;
        try (InputStream stream = getClass().getResourceAsStream("/eu/esa/sar/fex/layer.xml")) {
            final NodeList files = factory.newDocumentBuilder().parse(stream).getElementsByTagName("file");
            for (int i = 0; i < files.getLength(); i++) {
                final Map<String, String> attributes = new HashMap<>();
                final NodeList nodes = ((Element) files.item(i)).getElementsByTagName("attr");
                for (int j = 0; j < nodes.getLength(); j++) {
                    final Element attribute = (Element) nodes.item(j);
                    attributes.put(attribute.getAttribute("name"), attribute.getAttribute("stringvalue"));
                }
                if (BandParameterOpUI.class.getName().equals(attributes.get("operatorUIClass"))) {
                    final OperatorSpi spi = registry.getOperatorSpi(attributes.get("operatorName"));
                    assertNotNull(attributes.get("operatorName"), spi);
                    final OperatorUI ui = createUI(attributes.get("operatorName"), new HashMap<>(), createProduct("b"));
                    assertFalse(ui.getErrorMessage(), ui.hasError());
                    count++;
                }
            }
        }
        assertEquals(6, count);
    }
}
