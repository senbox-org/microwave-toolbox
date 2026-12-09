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
import org.esa.snap.core.util.io.FileUtils;
import org.esa.snap.engine_utilities.gpf.CommonReaders;
import org.esa.snap.graphbuilder.rcp.dialogs.BatchGraphDialog;
import org.esa.snap.graphbuilder.rcp.dialogs.support.GraphExecuter;
import org.esa.snap.graphbuilder.rcp.dialogs.support.GraphNode;
import org.esa.snap.ui.AppContext;

import java.nio.file.Path;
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

    private static Path getDefaultGraphFile() {
        return defaultGraphPath.resolve("internal").resolve("coregistration").resolve("MultiOutputCoregister.xml");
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

        final Path[] fileList = productSetPanel.getFileList();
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

    private Path[] getSecondaryFileList() {
        final Path[] fileList = productSetPanel.getFileList();
        if (fileList == null || fileList.length == 0)
            return null;

        final Path referenceFile = fileList[0];

        final List<Path> secondaryList = new ArrayList<>(fileList.length);
        for (Path f : fileList) {
            if (f != referenceFile) {
                secondaryList.add(f);
            }
        }
        return secondaryList.toArray(new Path[0]);
    }

    @Override
    protected void assignParameters() {
        final Path[] fileList = productSetPanel.getFileList();
        if (fileList == null || fileList.length == 0)
            return;

        final Path referenceFile = fileList[0];
        final Path[] secondaryList = getSecondaryFileList();

        int graphIndex = 0;
        for (Path secondaryFile : secondaryList) {
            String name;
            try {
                final Product secProduct = CommonReaders.readProduct(secondaryFile);
                name = secProduct.getName();
            } catch (IOException e) {
                name = FileUtils.getFilenameWithoutExtension(secondaryFile);
            }
            final Path targetFile = productSetPanel.getTargetFolder().resolve(name);
            final String targetFormat = productSetPanel.getTargetFormat();

            setIO(graphExecutorList.get(graphIndex),
                  referenceFile, targetFile, targetFormat);
            setSlaveIO(graphExecutorList.get(graphIndex),
                       "ProductSet-Reader", referenceFile, new Path[]{secondaryFile});
            ++graphIndex;
        }
    }
}