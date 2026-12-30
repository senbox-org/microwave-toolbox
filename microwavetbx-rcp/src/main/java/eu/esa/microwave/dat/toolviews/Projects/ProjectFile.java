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
package eu.esa.microwave.dat.toolviews.Projects;

import com.thoughtworks.xstream.io.xml.xppdom.XppDom;
import org.esa.snap.core.gpf.graph.Graph;
import org.esa.snap.graphbuilder.rcp.dialogs.support.GPFProcessor;
import org.esa.snap.core.util.SystemUtils;

import java.io.File;

/**
 * Defines a File in a Project
 * User: lveci
 * Date: Aug 28, 2008
 */
public class ProjectFile {
    private File file;
    private final String displayName;
    private String tooltipText;
    private ProjectSubFolder.FolderType folderType;

    ProjectFile(File f, String name) {
        file = f;
        displayName = name == null || name.trim().isEmpty() ? f.getName() : name.trim();
        tooltipText = displayName;
    }

    /**
     * Sets the type; for a graph, reads its description for the tooltip. A graph that cannot be read showed an
     * error dialog, from the refresh timer's thread, at every scan that added it, and twice per scan.
     */
    void setFolderType(ProjectSubFolder.FolderType folder) {
        if (folderType == folder) {
            return;
        }
        folderType = folder;
        if (folderType == ProjectSubFolder.FolderType.GRAPH) {
            // graphs are written in UTF-8 by the Graph Builder
            try (java.io.Reader reader = new java.io.InputStreamReader(new java.io.FileInputStream(file),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                Graph graph = GPFProcessor.readGraph(reader, null);
                if (graph != null) {
                    XppDom presXML = graph.getApplicationData("Presentation");
                    if (presXML != null) {
                        XppDom descXML = presXML.getChild("Description");
                        if (descXML != null && descXML.getValue() != null) {
                            tooltipText = descXML.getValue();
                        }
                    }
                }
            } catch (Exception e) {
                tooltipText = displayName + " (not a readable graph: " + e.getMessage() + ")";
                SystemUtils.LOG.warning("Unable to read graph " + file + ": " + e.getMessage());
            }
        }
    }

    public ProjectSubFolder.FolderType getFolderType() {
        return folderType;
    }

    public File getFile() {
        return file;
    }

    /** The file moved with its folder (a folder renamed). */
    void moveTo(final File newFile) {
        file = newFile;
    }

    /** A link whose file is gone: it is kept, shown as missing, rather than dropped and erased by the next save. */
    public boolean isMissing() {
        return !file.exists();
    }

    public String getDisplayName() {
        return displayName;
    }

    public String getToolTipText() {
        return isMissing() ? "Missing: " + file : tooltipText;
    }

    void setToolTipText(String text) {
        tooltipText = text;
    }
}
