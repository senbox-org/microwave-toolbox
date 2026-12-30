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
package eu.esa.sar.calibration.rcp;

import eu.esa.sar.calibration.gpf.CalibrationOp;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.VirtualBand;
import eu.esa.sar.calibration.gpf.support.BaseCalibrator;
import org.esa.snap.core.datamodel.ProductNode;
import org.esa.snap.engine_utilities.datamodel.Unit;
import org.esa.snap.rcp.actions.AbstractSnapAction;
import org.openide.awt.ActionID;
import org.openide.awt.ActionReference;
import org.openide.awt.ActionRegistration;
import org.openide.util.*;

import javax.swing.*;
import java.awt.event.ActionEvent;

/**
 * Sigma0toGamma0Action action.
 */
@ActionID(category = "Raster", id = "Sigma0toGamma0Action")
@ActionRegistration(displayName = "#CTL_Sigma0toGamma0ActionName")
@ActionReference(path = "Menu/Radar/Radiometric", position = 700)
@NbBundle.Messages({
        "CTL_Sigma0toGamma0ActionName=Convert Sigma0 to Gamma0",
        "CTL_Sigma0toGamma0ActionDescription=Creates a Gamma0 virtual band from a Sigma0 band"
})
public class Sigma0toGamma0Action extends AbstractSnapAction implements ContextAwareAction, LookupListener {

    private final Lookup lkp;

    public Sigma0toGamma0Action() {
        this(Utilities.actionsGlobalContext());
    }

    public Sigma0toGamma0Action(Lookup lkp) {
        this.lkp = lkp;
        Lookup.Result<ProductNode> lkpContext = lkp.lookupResult(ProductNode.class);
        lkpContext.addLookupListener(WeakListeners.create(LookupListener.class, this, lkpContext));
        setEnableState();

        putValue(NAME, Bundle.CTL_Sigma0toGamma0ActionName());
        putValue(SHORT_DESCRIPTION, Bundle.CTL_Sigma0toGamma0ActionDescription());
    }

    @Override
    public Action createContextAwareInstance(Lookup actionContext) {
        return new Sigma0toGamma0Action(actionContext);
    }

    @Override
    public void resultChanged(LookupEvent ev) {
        setEnableState();
    }

    @Override
    public void actionPerformed(ActionEvent event) {
        // the selected band only: every band of the product was converted, elevation and i/q as well
        final ProductNode productNode = lkp.lookup(ProductNode.class);
        if (productNode instanceof Band && isSigma0OnTheEllipsoidGrid((Band) productNode)) {
            if (CalibrationOp.createGammaVirtualBand((Band) productNode) == null) {
                // it did nothing, silently
                org.esa.snap.rcp.util.Dialogs.showInformation("Gamma0", "Gamma0 of " + productNode.getName()
                        + " exists already in the product", null);
            }
        }
    }

    public void setEnableState() {
        final ProductNode productNode = lkp.lookup(ProductNode.class);
        setEnabled(productNode instanceof Band && isSigma0OnTheEllipsoidGrid((Band) productNode));
    }

    /**
     * A real Sigma0 band, linear or dB, of a product with the incidence angle grid the expression reads. A
     * terrain-corrected product has none, and its Sigma0 is not on the ellipsoid's angle.
     */
    static boolean isSigma0OnTheEllipsoidGrid(final Band band) {
        final String unit = band.getUnit();
        return !(band instanceof VirtualBand)
                && (Unit.INTENSITY.equals(unit) || Unit.INTENSITY_DB.equals(unit))
                && BaseCalibrator.quantityOf(band.getName()) == BaseCalibrator.CalibratedQuantity.SIGMA0
                && band.getProduct() != null && band.getProduct().getTiePointGrid("incident_angle") != null;
    }
}
