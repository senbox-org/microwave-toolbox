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
package eu.esa.sar.utilities.gpf.ui;

import eu.esa.sar.utilities.gpf.OversamplingOp;
import eu.esa.sar.utilities.gpf.UndersamplingOp;
import org.esa.snap.graphbuilder.gpf.ui.BaseOperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.OperatorUIUtils;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.ui.AppContext;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.util.Map;

/**
 * Operator UI for Oversampling
 */
public class OversamplingOpUI extends BaseOperatorUI {

    private final JList<String> bandList = new JList();

    private final JComboBox<String> outputImageBy = new JComboBox(new String[]{UndersamplingOp.IMAGE_SIZE,
            UndersamplingOp.RATIO,
            UndersamplingOp.PIXEL_SPACING});

    private final JTextField targetImageHeight = new JTextField("");
    private final JTextField targetImageWidth = new JTextField("");
    private final JTextField widthRatio = new JTextField("");
    private final JTextField heightRatio = new JTextField("");
    private final JTextField rangeSpacing = new JTextField("");
    private final JTextField azimuthSpacing = new JTextField("");

    private final JLabel targetImageHeightLabel = new JLabel("Rows:");
    private final JLabel targetImageWidthLabel = new JLabel("Columns:");
    private final JLabel widthRatioLabel = new JLabel("Width Ratio:");
    private final JLabel heightRatioLabel = new JLabel("Height Ratio:");
    private final JLabel rangeSpacingLabel = new JLabel("Range Spacing (m):");
    private final JLabel azimuthSpacingLabel = new JLabel("Azimuth Spacing (m):");
    private final JLabel outputImageByLabel = new JLabel("Output Image By:     ");

    private final JCheckBox usePRFTileSizeCheckBox = new JCheckBox("Use PRF Tile Size");
    private Boolean usePRFTileSize = false;

    public JComponent CreateOpTab(String operatorName, Map<String, Object> parameterMap, AppContext appContext) {

        initializeOperatorUI(operatorName, parameterMap);
        final JComponent panel = createPanel();
        initParameters();

        outputImageBy.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                updateOutputImageBy(true);
            }
        });

        usePRFTileSizeCheckBox.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent e) {
                usePRFTileSize = (e.getStateChange() == ItemEvent.SELECTED);
            }
        });

        return panel;
    }

    public void initParameters() {

        Object bands = paramMap.get(OperatorUIUtils.SOURCE_BAND_NAMES);
        OperatorUIUtils.initParamList(bandList, getBandNames(),
                (Object[]) (bands != null ? bands : paramMap.get("sourceBands")));

        outputImageBy.setSelectedItem(value("outputImageBy", UndersamplingOp.RATIO));
        targetImageHeight.setText(value("targetImageHeight", "1000"));
        targetImageWidth.setText(value("targetImageWidth", "1000"));
        widthRatio.setText(value("widthRatio", "2.0"));
        heightRatio.setText(value("heightRatio", "2.0"));
        rangeSpacing.setText(value("rangeSpacing", "12.5"));
        azimuthSpacing.setText(value("azimuthSpacing", "12.5"));

        usePRFTileSize = Boolean.TRUE.equals(paramMap.get("usePRFTileSize"));
        usePRFTileSizeCheckBox.setSelected(usePRFTileSize);

        updateOutputImageBy(true);
    }

    /** A loaded value, or the default where a graph has none: String.valueOf gave "null", which did not parse. */
    private String value(final String name, final String defaultValue) {
        final Object value = paramMap.get(name);
        return value == null ? defaultValue : String.valueOf(value);
    }

    private static Integer integer(final JTextField field) {
        try {
            return Integer.parseInt(field.getText().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** A number in the user's or the C locale ("2,5" or "2.5"), null when it is none. */
    private static Float decimal(final JTextField field) {
        try {
            final float value = Float.parseFloat(field.getText().trim().replace(',', '.'));
            return Float.isFinite(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public UIValidation validateParameters() {
        final Object by = outputImageBy.getSelectedItem();
        if (UndersamplingOp.IMAGE_SIZE.equals(by)) {
            final Integer rows = integer(targetImageHeight), cols = integer(targetImageWidth);
            if (rows == null || cols == null || rows < 1 || cols < 1) {
                return new UIValidation(UIValidation.State.ERROR, "The rows and columns must be whole numbers above 0");
            }
        } else if (UndersamplingOp.RATIO.equals(by)) {
            final Float w = decimal(widthRatio), h = decimal(heightRatio);
            if (w == null || h == null || w < 1 || h < 1 || w > OversamplingOp.MAX_RATIO || h > OversamplingOp.MAX_RATIO) {
                return new UIValidation(UIValidation.State.ERROR,
                        "The ratios must be within [1, " + OversamplingOp.MAX_RATIO + "]");
            }
        } else {
            final Float r = decimal(rangeSpacing), a = decimal(azimuthSpacing);
            if (r == null || a == null || r <= 0 || a <= 0) {
                return new UIValidation(UIValidation.State.ERROR, "The spacings must be numbers above 0");
            }
        }
        return new UIValidation(UIValidation.State.OK, "");
    }

    private void put(final String name, final Object value) {
        if (value != null) { // a field that is not a number keeps its value; validateParameters reports it
            paramMap.put(name, value);
        }
    }

    public void updateParameters() {

        OperatorUIUtils.updateParamList(bandList, paramMap, OperatorUIUtils.SOURCE_BAND_NAMES, true);
        paramMap.remove("sourceBands");

        paramMap.put("outputImageBy", outputImageBy.getSelectedItem());
        put("targetImageHeight", integer(targetImageHeight));
        put("targetImageWidth", integer(targetImageWidth));
        put("widthRatio", decimal(widthRatio));
        put("heightRatio", decimal(heightRatio));
        put("rangeSpacing", decimal(rangeSpacing));
        put("azimuthSpacing", decimal(azimuthSpacing));
        paramMap.put("usePRFTileSize", usePRFTileSize);
    }

    private JComponent createPanel() {

        final JPanel contentPane = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();

        DialogUtils.addComponent(contentPane, gbc, "Source Bands:", new JScrollPane(bandList));

        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, outputImageByLabel, outputImageBy);

        int savedY = ++gbc.gridy;
        DialogUtils.addComponent(contentPane, gbc, targetImageHeightLabel, targetImageHeight);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, targetImageWidthLabel, targetImageWidth);

        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, widthRatioLabel, widthRatio);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, heightRatioLabel, heightRatio);

        gbc.gridy = savedY;
        DialogUtils.addComponent(contentPane, gbc, rangeSpacingLabel, rangeSpacing);
        gbc.gridy++;
        DialogUtils.addComponent(contentPane, gbc, azimuthSpacingLabel, azimuthSpacing);

        gbc.gridy++;
        contentPane.add(usePRFTileSizeCheckBox, gbc);
        DialogUtils.fillPanel(contentPane, gbc);

        return contentPane;
    }

    private void enableRowColumn(final boolean flag) {
        DialogUtils.enableComponents(targetImageWidthLabel, targetImageWidth, flag);
        DialogUtils.enableComponents(targetImageHeightLabel, targetImageHeight, flag);
    }

    private void enableRatio(final boolean flag) {
        DialogUtils.enableComponents(widthRatioLabel, widthRatio, flag);
        DialogUtils.enableComponents(heightRatioLabel, heightRatio, flag);
    }

    private void enablePixelSpacing(final boolean flag) {
        DialogUtils.enableComponents(rangeSpacingLabel, rangeSpacing, flag);
        DialogUtils.enableComponents(azimuthSpacingLabel, azimuthSpacing, flag);
    }

    private void updateOutputImageBy(final boolean show) {
        if (show) {
            outputImageBy.setVisible(true);
            outputImageByLabel.setVisible(true);

            final String item = (String) outputImageBy.getSelectedItem();
            switch (item == null ? UndersamplingOp.RATIO : item) {
                case UndersamplingOp.IMAGE_SIZE:
                    enableRowColumn(true);
                    enableRatio(false);
                    enablePixelSpacing(false);
                    break;
                case UndersamplingOp.RATIO:
                    enableRowColumn(false);
                    enableRatio(true);
                    enablePixelSpacing(false);
                    break;
                default:
                    enableRowColumn(false);
                    enableRatio(false);
                    enablePixelSpacing(true);
                    break;
            }
        } else {
            outputImageBy.setVisible(false);
            outputImageByLabel.setVisible(false);
            enableRowColumn(false);
            enableRatio(false);
            enablePixelSpacing(false);
        }
    }
}
