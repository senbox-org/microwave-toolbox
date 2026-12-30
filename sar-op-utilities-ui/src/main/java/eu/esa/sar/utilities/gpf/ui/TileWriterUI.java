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

import com.bc.ceres.swing.TableLayout;
import org.esa.snap.core.gpf.ui.TargetProductSelector;
import org.esa.snap.core.util.SystemUtils;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.graphbuilder.gpf.ui.BaseOperatorUI;
import org.esa.snap.graphbuilder.gpf.ui.UIValidation;
import org.esa.snap.graphbuilder.rcp.utils.DialogUtils;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.actions.file.SaveProductAsAction;
import org.esa.snap.ui.AppContext;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ItemEvent;
import java.awt.event.ItemListener;
import java.io.File;
import java.util.Map;

/**
 * Writer OperatorUI
 */
public class TileWriterUI extends BaseOperatorUI {

    private final JLabel divisionByLabel = new JLabel("Division By:     ");
    private final JComboBox divisionBy = new JComboBox(new String[]{"Tiles", "Pixels"});

    private final JLabel numberOfTilesLabel = new JLabel("Number of Tiles:     ");
    private final JComboBox numberOfTiles = new JComboBox(
            new String[]{"2", "4", "9", "16", "36", "64", "100", "256"});

    private final JLabel pixelSizeXLabel = new JLabel("Pixel Width:     ");
    private final JLabel pixelSizeYLabel = new JLabel("Pixel Height:     ");
    private final JTextField pixelSizeX = new JTextField("");
    private final JTextField pixelSizeY = new JTextField("");
    private final JTextField overlap = new JTextField("");

    private final TargetProductSelector targetProductSelector = new TargetProductSelector();
    private static final String FILE_PARAMETER = "file";

    @Override
    public JComponent CreateOpTab(String operatorName, Map<String, Object> parameterMap, AppContext appContext) {

        initializeOperatorUI(operatorName, parameterMap);
        final JComponent panel = createPanel();
        initParameters();

        divisionBy.addItemListener(new ItemListener() {
            public void itemStateChanged(ItemEvent event) {
                updateDivisionBy();
            }
        });

        File saveDir = null;
        final Object value = paramMap.get(FILE_PARAMETER);
        if (value != null) {
            final File file = (File) value;
            saveDir = file.getParentFile();
        }

        if (saveDir == null) {
            final String homeDirPath = SystemUtils.getUserHomeDir().getPath();
            final String savePath = SnapApp.getDefault().getPreferences().get(SaveProductAsAction.PREFERENCES_KEY_LAST_PRODUCT_DIR, homeDirPath);
            saveDir = new File(savePath);
        }
        targetProductSelector.getModel().setProductDir(saveDir);

        return panel;
    }

    public JPanel createPanel() {
        final JPanel contentPane = new JPanel(new BorderLayout(2, 2));

        final JPanel optionsPane = new JPanel(new GridBagLayout());
        final GridBagConstraints gbc = DialogUtils.createGridBagConstraints();

        gbc.gridy++;
        gbc.gridx = 0;
        gbc.weightx = 1;
        DialogUtils.addComponent(optionsPane, gbc, divisionByLabel, divisionBy);
        gbc.gridy++;
        DialogUtils.addComponent(optionsPane, gbc, numberOfTilesLabel, numberOfTiles);
        gbc.gridy++;
        DialogUtils.addComponent(optionsPane, gbc, pixelSizeXLabel, pixelSizeX);
        gbc.gridy++;
        DialogUtils.addComponent(optionsPane, gbc, pixelSizeYLabel, pixelSizeY);
        gbc.gridy++;
        DialogUtils.addComponent(optionsPane, gbc, "Overlap (pixels):     ", overlap);

        contentPane.add(optionsPane, BorderLayout.CENTER);

        final JPanel subPanel1 = new JPanel(new BorderLayout(3, 3));
        subPanel1.add(targetProductSelector.getProductNameLabel(), BorderLayout.NORTH);
        subPanel1.add(targetProductSelector.getProductNameTextField(), BorderLayout.CENTER);

        // the pieces are always written, and never opened: no save or open check boxes
        final JPanel subPanel2 = new JPanel(new FlowLayout(FlowLayout.LEADING, 0, 0));
        subPanel2.add(new JLabel("Save as: "));
        subPanel2.add(targetProductSelector.getFormatNameComboBox());

        final JPanel subPanel3 = new JPanel(new BorderLayout(3, 3));
        subPanel3.add(targetProductSelector.getProductDirLabel(), BorderLayout.NORTH);
        subPanel3.add(targetProductSelector.getProductDirTextField(), BorderLayout.CENTER);
        subPanel3.add(targetProductSelector.getProductDirChooserButton(), BorderLayout.EAST);

        final TableLayout tableLayout = new TableLayout(1);
        tableLayout.setTableAnchor(TableLayout.Anchor.WEST);
        tableLayout.setTableFill(TableLayout.Fill.HORIZONTAL);
        tableLayout.setTableWeightX(1.0);

        tableLayout.setCellPadding(0, 0, new Insets(3, 3, 3, 3));
        tableLayout.setCellPadding(1, 0, new Insets(3, 3, 3, 3));
        tableLayout.setCellPadding(2, 0, new Insets(3, 3, 3, 3));
        tableLayout.setCellPadding(3, 0, new Insets(3, 3, 3, 3));
        tableLayout.setCellPadding(4, 0, new Insets(0, 24, 3, 3));
        tableLayout.setCellPadding(5, 0, new Insets(3, 3, 3, 3));

        final JPanel targetPanel = new JPanel(tableLayout);
        targetPanel.setBorder(BorderFactory.createTitledBorder("Target Tile Products"));
        targetPanel.add(subPanel1);
        targetPanel.add(subPanel2);
        targetPanel.add(subPanel3);
        contentPane.add(targetPanel, BorderLayout.SOUTH);

        updateDivisionBy();

        return contentPane;
    }

    @Override
    public void initParameters() {
        assert (paramMap != null);

        final Object division = paramMap.get("divisionBy");
        divisionBy.setSelectedItem(division == null ? "Tiles" : division);

        String numTiles = (String) paramMap.get("numberOfTiles");
        if (numTiles == null || numTiles.isEmpty())
            numTiles = "4";
        numberOfTiles.setSelectedItem(numTiles);

        pixelSizeX.setText(text(paramMap.get("pixelSizeX"), "200"));
        pixelSizeY.setText(text(paramMap.get("pixelSizeY"), "200"));
        overlap.setText(text(paramMap.get("overlap"), "0"));

        String fileName = "target";
        final Object value = paramMap.get(FILE_PARAMETER);
        if (value != null) {
            // the name without the extension: the selector adds the format's, out.dim gave out.dim.dim
            fileName = FileUtils.getFilenameWithoutExtension((File) value);
        } else if (sourceProducts != null && sourceProducts.length > 0) {
            fileName = sourceProducts[0].getName();
        }
        targetProductSelector.getProductNameTextField().setText(fileName);
        targetProductSelector.getModel().setProductName(fileName);

        // the loaded format: updateParameters wrote the selector's default back over it
        final Object format = paramMap.get("formatName");
        if (format != null && !format.toString().isEmpty()) {
            targetProductSelector.getModel().setFormatName(format.toString());
        }
    }

    /** A loaded value, or the default where a graph has none: String.valueOf gave "null", which did not parse. */
    private static String text(final Object value, final String defaultValue) {
        return value == null ? defaultValue : String.valueOf(value);
    }

    /** The whole number in a field, or null when it is not one or below the minimum. */
    private static Integer number(final JTextField field, final int min) {
        try {
            final int value = Integer.parseInt(field.getText().trim());
            return value < min ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Override
    public UIValidation validateParameters() {
        if ("Pixels".equals(divisionBy.getSelectedItem())
                && (number(pixelSizeX, 1) == null || number(pixelSizeY, 1) == null)) {
            return new UIValidation(UIValidation.State.ERROR, "The pixel width and height must be whole numbers above 0");
        }
        if (number(overlap, 0) == null) {
            return new UIValidation(UIValidation.State.ERROR, "The overlap must be a whole number, 0 or more");
        }
        final String name = targetProductSelector.getModel().getProductName();
        if (name == null || name.trim().isEmpty()) {
            return new UIValidation(UIValidation.State.ERROR, "The target product needs a name");
        }

        final String productDir = targetProductSelector.getModel().getProductDir().getAbsolutePath();
        SnapApp.getDefault().getPreferences().put(SaveProductAsAction.PREFERENCES_KEY_LAST_PRODUCT_DIR, productDir);

        return new UIValidation(UIValidation.State.OK, "");
    }

    @Override
    public void updateParameters() {

        if (targetProductSelector.getModel().getProductName() != null) {
            paramMap.put("divisionBy", divisionBy.getSelectedItem());
            paramMap.put("numberOfTiles", numberOfTiles.getSelectedItem());
            // a field that does not hold a number keeps the value it had; validateParameters reports it
            final Integer x = number(pixelSizeX, 1), y = number(pixelSizeY, 1), o = number(overlap, 0);
            if (x != null) {
                paramMap.put("pixelSizeX", x);
            }
            if (y != null) {
                paramMap.put("pixelSizeY", y);
            }
            if (o != null) {
                paramMap.put("overlap", o);
            }

            paramMap.put("file", targetProductSelector.getModel().getProductFile());
            paramMap.put("formatName", targetProductSelector.getModel().getFormatName());
        }
    }

    private void updateDivisionBy() {

        final String item = (String) divisionBy.getSelectedItem();
        if ("Pixels".equals(item)) {
            numberOfTiles.setVisible(false);
            numberOfTilesLabel.setVisible(false);
            pixelSizeX.setVisible(true);
            pixelSizeY.setVisible(true);
            pixelSizeXLabel.setVisible(true);
            pixelSizeYLabel.setVisible(true);
        } else {
            numberOfTiles.setVisible(true);
            numberOfTilesLabel.setVisible(true);
            pixelSizeX.setVisible(false);
            pixelSizeY.setVisible(false);
            pixelSizeXLabel.setVisible(false);
            pixelSizeYLabel.setVisible(false);
        }
    }
}
