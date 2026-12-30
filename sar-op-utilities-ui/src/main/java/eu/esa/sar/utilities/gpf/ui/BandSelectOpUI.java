/*
 * Copyright (C) 2024 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.utilities.gpf.ui;

import eu.esa.sar.utilities.gpf.BandSelectOp;
import org.esa.snap.engine_utilities.gpf.OperatorUtils;
import org.esa.snap.graphbuilder.gpf.ui.BaseOperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.OperatorUIUtils;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.ui.AppContext;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * User interface for Band Select
 */
public class BandSelectOpUI extends BaseOperatorUI {

    private final JList<String> polList = new JList<>();
    private final JLabel polLabel = new JLabel("Polarisations:");
    private final JList<String> subImageList = new JList<>();
    private final JLabel subImageLabel = new JLabel("Imagette:");
    private final JList bandList = new JList();
    private final JTextField bandNamePattern = new JTextField();
    private final JList maskList = new JList();
    private final JLabel maskLabel = new JLabel("Source Masks:");
    private boolean listening;

    @Override
    public JComponent CreateOpTab(String operatorName, Map<String, Object> parameterMap, AppContext appContext) {

        initializeOperatorUI(operatorName, parameterMap);
        final JComponent panel = createPanel();
        initParameters();
        return new JScrollPane(panel);
    }

    @Override
    public void initParameters() {

        if (sourceProducts != null && sourceProducts.length > 0) {
            final String[] srcBandNames = sourceProducts[0].getBandNames();
            final String[] polarizations = getPolarizations(srcBandNames);

            boolean hasPols = polarizations.length > 0;
            polList.setVisible(hasPols);
            polLabel.setVisible(hasPols);

            OperatorUIUtils.initParamList(polList, polarizations,
                    (String[])paramMap.get("selectedPolarisations"));


            final String[] subImages = BandSelectOp.getSubImages(srcBandNames);

            boolean hasSubImages = subImages.length > 0;
            subImageList.setVisible(hasSubImages);
            subImageLabel.setEnabled(hasSubImages);

            OperatorUIUtils.initParamList(subImageList, subImages,
                    (String[])paramMap.get("selectedSubImages"));

            // initParameters runs again for each new source product: listen once
            if (!listening) {
                listening = true;
                polList.addListSelectionListener(e -> {
                    if (!e.getValueIsAdjusting()) {
                        onUpdateBandList();
                    }
                });
                subImageList.addListSelectionListener(e -> {
                    if (!e.getValueIsAdjusting()) {
                        onUpdateBandList();
                    }
                });
            }
        }

        // the bands of the selected polarisations and sub-images, as the lists' listeners give later
        OperatorUIUtils.initParamList(bandList, filteredBandNames(), (Object[])param(OperatorUIUtils.SOURCE_BAND_NAMES, "sourceBands"));

        bandNamePattern.setText((String)paramMap.get("bandNamePattern"));

        String[] maskNames = (sourceProducts != null && sourceProducts.length > 0) ? sourceProducts[0].getMaskGroup().getNodeNames() : new String[0];
        OperatorUIUtils.initParamList(maskList, maskNames, (String[])param("sourceMaskNames", "sourceMasks"));

        boolean hasMasks = maskNames.length > 0;
        maskList.setVisible(hasMasks);
        maskLabel.setEnabled(hasMasks);
    }

    private void onUpdateBandList() {
        final Object[] selected = bandList.getSelectedValuesList().toArray();
        OperatorUIUtils.initParamList(bandList, filteredBandNames(), selected);
    }

    private String[] filteredBandNames() {
        List<String> selectedPolarizations = polList.getSelectedValuesList();
        List<String> selectedSubImages = subImageList.getSelectedValuesList();
        List<String> bandNamesList = new ArrayList<>(Arrays.asList(getBandNames()));

        if (!selectedPolarizations.isEmpty()) {
            // as the operator selects: by the band name's polarisation, whatever its case
            bandNamesList.removeIf(name -> {
                final String pol = polarization(name);
                return pol == null || selectedPolarizations.stream().noneMatch(pol::equalsIgnoreCase);
            });
        }
        if (!selectedSubImages.isEmpty()) {
            bandNamesList.removeIf(name -> selectedSubImages.stream().noneMatch(name::contains));
        }

        return bandNamesList.toArray(new String[0]);
    }

    String[] getPolarizations(String[] bandNames) {
        final Set<String> pols = new TreeSet<>();
        for(String name : bandNames) {
            final String pol = polarization(name);
            if(pol != null)
                pols.add(pol.toUpperCase());
        }
        return pols.toArray(new String[0]);
    }

    /** The band's polarisation, null for none or for a band of two (Sigma0_VV_VH_ratio), as the operator takes it. */
    private static String polarization(final String bandName) {
        try {
            return OperatorUtils.getPolarizationFromBandName(bandName);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A value loaded from a graph is kept under the name it had there, the parameter's name or its alias. */
    private Object param(final String name, final String alias) {
        final Object value = paramMap.get(name);
        return value != null ? value : paramMap.get(alias);
    }

    @Override
    public UIValidation validateParameters() {
        final String pattern = bandNamePattern.getText();
        if (pattern != null && !pattern.isEmpty()) {
            try {
                java.util.regex.Pattern.compile(pattern);
            } catch (java.util.regex.PatternSyntaxException e) {
                return new UIValidation(UIValidation.State.ERROR, "Band name pattern is not a valid regular expression: "
                        + e.getDescription());
            }
        }
        return new UIValidation(UIValidation.State.OK, "");
    }

    @Override
    public void updateParameters() {

        // the lists show the loaded selection, so an empty one is the user's: it clears the parameter
        OperatorUIUtils.updateParamList(polList, paramMap, "selectedPolarisations", true);
        OperatorUIUtils.updateParamList(subImageList, paramMap, "selectedSubImages", true);
        OperatorUIUtils.updateParamList(bandList, paramMap, OperatorUIUtils.SOURCE_BAND_NAMES, true);
        OperatorUIUtils.updateParamList(maskList, paramMap, "sourceMaskNames", true);
        // the edited values replace any loaded under the aliases
        paramMap.remove("sourceBands");
        paramMap.remove("sourceMasks");

        paramMap.put("bandNamePattern", bandNamePattern.getText());
    }

    private JComponent createPanel() {

        final JPanel contentPane = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();

        DialogUtils.addComponent(contentPane, gbc, polLabel, polList);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, subImageLabel, new JScrollPane(subImageList));

        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, "Source Bands:", new JScrollPane(bandList));

        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, "Band Name Pattern:", bandNamePattern);

        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, maskLabel, new JScrollPane(maskList));

        DialogUtils.fillPanel(contentPane, gbc);

        return contentPane;
    }
}
