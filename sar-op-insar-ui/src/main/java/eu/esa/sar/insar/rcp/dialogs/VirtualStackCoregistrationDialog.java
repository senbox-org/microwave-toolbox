/*
 * Copyright (C) 2016 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.insar.rcp.dialogs;

import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.gpf.CommonReaders;
import org.esa.snap.graphbuilder.rcp.dialogs.BatchGraphDialog;
import org.esa.snap.graphbuilder.rcp.dialogs.support.GraphExecuter;
import org.esa.snap.graphbuilder.rcp.dialogs.support.GraphNode;
import org.esa.snap.ui.AppContext;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Executes coregistration with multiple reference/secondary pair target products
 */
public class VirtualStackCoregistrationDialog extends BatchGraphDialog {

    public VirtualStackCoregistrationDialog(final AppContext theAppContext, final String title, final String helpID,
                                            final boolean closeOnDone) {
        super(theAppContext, title, helpID, closeOnDone);

        openProcessedProducts = true;

        loadGraph(getDefaultGraphFile());
    }

    private static File getDefaultGraphFile() {
        return new File(defaultGraphPath + File.separator + "internal" + File.separator + "coregistration",
                        "MultiOutputCoregister.xml");
    }

    @Override
    protected void cloneGraphs() throws Exception {
        final GraphExecuter graphEx = graphExecutorList.get(0);
        for (int graphIndex = 1; graphIndex < graphExecutorList.size(); ++graphIndex) {
            final GraphExecuter cloneGraphEx = graphExecutorList.get(graphIndex);
            cloneGraphEx.clearGraph();
        }
        graphExecutorList.clear();
        graphExecutorList.add(graphEx);

        final File[] fileList = productSetPanel.getFileList();
        for (int graphIndex = 1; graphIndex < fileList.length - 1; ++graphIndex) {

            final GraphExecuter cloneGraphEx = new GraphExecuter();
            loadGraph(cloneGraphEx, graphFile, false);
            graphExecutorList.add(cloneGraphEx);

            // copy UI parameter to clone
            final GraphNode[] cloneGraphNodes = cloneGraphEx.getGraphNodes();
            for (GraphNode cloneNode : cloneGraphNodes) {
                final GraphNode node = graphEx.getGraphNodeList().findGraphNode(cloneNode.getID());
                //               if (node != null)
                //                   cloneNode.setOperatorUI(node.getOperatorUI());
            }
        }
    }

    /**
     * The folder of the stacks: the target folder if one was set, otherwise the directory chosen in the Write tab
     * of the graph.
     */
    /**
     * The output format: the one chosen in the Write tab of the graph (all stacks use the same).
     */
    private String getTargetFormat() {
        final String panelFormat = productSetPanel.getTargetFormat();
        if (panelFormat != null) {
            return panelFormat;
        }
        if (!graphExecutorList.isEmpty()) {
            for (GraphNode n : graphExecutorList.get(0).getGraphNodes()) {
                if ("Write".equals(n.getOperatorName()) && n.getOperatorUI() != null) {
                    final Object format = n.getOperatorUIParameterMap().get("formatName");
                    if (format != null) {
                        return format.toString();
                    }
                }
            }
        }
        return null;
    }

    private File getTargetDirectory() {
        final File folder = getTargetFolder();
        if (folder != null) {
            return folder;
        }
        if (!graphExecutorList.isEmpty()) {
            for (GraphNode n : graphExecutorList.get(0).getGraphNodes()) {
                if ("Write".equals(n.getOperatorName()) && n.getOperatorUI() != null) {
                    final Object file = n.getOperatorUIParameterMap().get("file");
                    if (file instanceof File && ((File) file).getAbsoluteFile().getParentFile() != null) {
                        return ((File) file).getAbsoluteFile().getParentFile();
                    }
                }
            }
        }
        return new File(System.getProperty("user.home"));
    }

    /**
     * Graph i coregisters the secondary product i + 1 with the reference (first) product.
     */
    @Override
    protected String getInputName(final int graphIndex, final File[] fileList) {
        return graphIndex + 1 < fileList.length ? fileList[graphIndex + 1].getName() : super.getInputName(graphIndex, fileList);
    }

    private File[] getSecondaryFileList() {
        final File[] fileList = productSetPanel.getFileList();
        if (fileList == null || fileList.length == 0)
            return null;

        final File referenceFile = fileList[0];

        final List<File> secondaryList = new ArrayList<>(fileList.length);
        for (File f : fileList) {
            if (f != referenceFile) {
                secondaryList.add(f);
            }
        }
        return secondaryList.toArray(new File[0]);
    }

    @Override
    protected void assignParameters() {
        final File[] fileList = productSetPanel.getFileList();
        if (fileList == null || fileList.length == 0)
            return;

        final File referenceFile = fileList[0];
        final File[] secondaryList = getSecondaryFileList();
        if (secondaryList == null || secondaryList.length == 0) {
            throw new OperatorException("Select a reference product and at least one secondary product");
        }

        final File targetFolder = getTargetDirectory();
        int graphIndex = 0;
        for (File secondaryFile : secondaryList) {
            String name = null;
            Product secProduct = null;
            try {
                secProduct = CommonReaders.readProduct(secondaryFile);
                if (secProduct != null) {
                    name = secProduct.getName();
                }
            } catch (IOException e) {
                // named after the file below
            } finally {
                if (secProduct != null) {
                    secProduct.dispose();   // only the name is needed
                }
            }
            if (name == null) {
                name = FileUtils.getFilenameWithoutExtension(secondaryFile);
            }
            final File targetFile = new File(targetFolder, name);
            final String targetFormat = getTargetFormat();

            setIO(graphExecutorList.get(graphIndex),
                  referenceFile, targetFile, targetFormat);
            setSlaveIO(graphExecutorList.get(graphIndex),
                       "ProductSet-Reader", referenceFile, new File[]{secondaryFile});
            ++graphIndex;
        }
    }
}