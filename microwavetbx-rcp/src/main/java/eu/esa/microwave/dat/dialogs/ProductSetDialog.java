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
package eu.esa.microwave.dat.dialogs;

import eu.esa.microwave.dat.toolviews.Projects.ProductSet;
import org.esa.snap.graphbuilder.rcp.dialogs.ProductSetPanel;
import org.esa.snap.graphbuilder.rcp.dialogs.support.FileTable;
import org.esa.snap.rcp.SnapApp;
import org.esa.snap.rcp.util.Dialogs;
import org.esa.snap.ui.ModalDialog;
import org.esa.snap.ui.ModelessDialog;

import javax.swing.*;
import java.awt.*;
import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/**
 * Edits a product set. The dialog is modeless: what follows a save is the callback given to {@link #open}. The
 * caller tested IsOK() just after show(), which returns at once, so that code never ran.
 */
public class ProductSetDialog extends ModelessDialog {

    /** The dialogs open, by file: one set in two dialogs was saved by the last OK. */
    private static final Map<File, ProductSetDialog> OPEN = new HashMap<>();

    private final FileTable productSetTable = new FileTable();
    private final JTextField nameField;
    private final ProductSet productSet;
    private final Runnable onSaved;
    private final File key;

    private boolean ok = false;

    private ProductSetDialog(final String title, final ProductSet prodSet, final Runnable onSaved) {
        super(SnapApp.getDefault().getMainFrame(), title, ModalDialog.ID_OK_CANCEL, null);
        productSet = prodSet;
        this.onSaved = onSaved;
        this.key = prodSet.getFile().getAbsoluteFile();

        productSetTable.setFiles(productSet.getFileList());

        final ProductSetPanel content = new ProductSetPanel(SnapApp.getDefault().getAppContext(), "", productSetTable, false, true);

        final JPanel topPanel = new JPanel(new BorderLayout(4, 4));
        final JLabel nameLabel = new JLabel("Name:");
        topPanel.add(nameLabel, BorderLayout.WEST);
        nameField = new JTextField(productSet.getName());
        topPanel.add(nameField, BorderLayout.CENTER);

        content.add(topPanel, BorderLayout.NORTH);

        setContent(content);
    }

    /** Shows the set, or brings its open dialog to the front; onSaved (may be null) runs after a save. */
    public static void open(final String title, final ProductSet prodSet, final Runnable onSaved) {
        final ProductSetDialog existing = OPEN.get(prodSet.getFile().getAbsoluteFile());
        if (existing != null && existing.getJDialog().isShowing()) {
            // the files of this copy (a drop added them) go into the open dialog: they were dropped
            existing.addFiles(prodSet.getFileList());
            existing.getJDialog().toFront();
            return;
        }
        final ProductSetDialog dlg = new ProductSetDialog(title, prodSet, onSaved);
        OPEN.put(dlg.key, dlg);
        dlg.show();
    }

    @Override
    protected void onOK() {
        try {
            productSet.setName(nameField.getText());
        } catch (IllegalArgumentException e) {
            Dialogs.showError(e.getMessage());
            return;
        }
        if (productSet.wouldOverwrite()) {
            final Dialogs.Answer answer = Dialogs.requestDecision("ProductSet", "A product set "
                    + productSet.getName() + " exists already. Replace it?", false, null);
            if (answer != Dialogs.Answer.YES) {
                return;
            }
        }
        try {
            productSet.setFileList(productSetTable.getFileList());
            productSet.Save();
            ok = true;
            hide();
            if (onSaved != null) {
                onSaved.run();
            }
        } catch (IOException e) {
            Dialogs.showError("Unable to save ProductSet " + e.getMessage());
        }
    }

    private void addFiles(final File[] files) {
        final java.util.LinkedHashSet<File> all = new java.util.LinkedHashSet<>(
                java.util.Arrays.asList(productSetTable.getFileList()));
        all.addAll(java.util.Arrays.asList(files));
        productSetTable.setFiles(all.toArray(new File[0]));
    }

    @Override
    public void hide() {
        OPEN.remove(key);
        super.hide();
        getJDialog().dispose(); // each set opened kept a hidden window
    }

    @Override
    public void close() {
        OPEN.remove(key);
        super.close();
    }

    public boolean IsOK() {
        return ok;
    }
}
