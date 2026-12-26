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
package eu.esa.sar.orbits.gpf.ui.orbits;

import com.bc.ceres.annotation.STTM;
import eu.esa.sar.orbits.gpf.ApplyOrbitFileOp;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.annotations.Parameter;
import org.esa.snap.engine_utilities.datamodel.AbstractMetadata;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import javax.swing.SwingUtilities;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** The dialog must only offer orbit types that the operator accepts. */
public class TestApplyOrbitFileOpUI {

    private static List<String> acceptedByOperator() throws Exception {
        return Arrays.asList(ApplyOrbitFileOp.class.getDeclaredField("orbitType").getAnnotation(Parameter.class).valueSet());
    }

    private static Object selectedFor(final String mission, final String orbitTypeInGraph) throws Exception {
        final Product product = TestUtils.createProduct("SCS", 10, 10);
        AbstractMetadata.getAbstractedMetadata(product).setAttributeString(AbstractMetadata.MISSION, mission);
        final Map<String, Object> params = new HashMap<>();
        params.put("orbitType", orbitTypeInGraph);
        params.put("polyDegree", 3);
        params.put("continueOnFail", false);
        SwingUtilities.invokeAndWait(() -> {
            final ApplyOrbitFileOpUI ui = new ApplyOrbitFileOpUI();
            ui.setSourceProducts(new Product[]{product});
            ui.CreateOpTab("Apply-Orbit-File", params, null);
            ui.updateParameters();
        });
        return params.get("orbitType");
    }

    @Test
    @STTM("SNAP-4410")
    public void testEveryOfferedOrbitTypeIsAcceptedByTheOperator() throws Exception {
        final List<String> accepted = acceptedByOperator();
        for (String type : ApplyOrbitFileOpUI.ORBIT_TYPES) {
            assertTrue("'" + type + "' is not in " + accepted, accepted.contains(type));
        }
    }

    @Test
    @STTM("SNAP-4410")
    public void testBiomassSelection() throws Exception {
        final String expected = "Biomass Precise (MAAP) (Auto Download)";
        assertEquals(expected, selectedFor("BIOMASS", "Sentinel Precise (Auto Download)"));     // operator default
        assertEquals(expected, selectedFor("BIOMASS", expected));
        // saved by an older dialog, never accepted by the operator
        assertEquals(expected, selectedFor("BIOMASS", "Biomass Precise (MAAP) (BIOMASS) (Auto Download)"));
    }

    @Test
    @STTM("SNAP-4410")
    public void testDialogValueIsValidForEveryMission() throws Exception {
        for (String mission : new String[]{"ENVISAT", "ERS1", "ERS2", "SENTINEL-1A", "BIOMASS"}) {
            final Object selected = selectedFor(mission, "Sentinel Precise (Auto Download)");
            assertTrue(mission + ": " + selected, acceptedByOperator().contains(selected));
        }
    }
}
