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

import org.apache.commons.io.FileUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;

import static org.junit.Assert.*;

/**
 * Created by IntelliJ IDEA.
 * User: lveci
 * Date: Jul 2, 2008
 * To change this template use File | Settings | File Templates.
 */
public class TestProject {

    private Project project = Project.instance();
    // a temporary folder: the user's application data folder was written to, and its testProject deleted
    private File projectFolder;
    private File projectFile;

    @Before
    public void setUp() throws Exception {
        projectFolder = java.nio.file.Files.createTempDirectory("testProject").toFile();
        projectFile = new File(projectFolder, "TestProjectFile.xml");
    }

    @After
    public void tearDown() throws Exception {
        project.CloseProject(); // the refresh timer was left running, and the project open
        FileUtils.deleteDirectory(projectFolder);
        project = null;
    }

    @Test
    public void testInitProject() {
        project.initProject(projectFile);

        final File[] files = projectFolder.listFiles();
        assertNotNull(files);
        assertEquals(files.length, 4);

        boolean foundGraphs=false, foundImport=false, foundProcessed=false, foundProductSets=false;
        // order not the same on different OS
        for(File file : files) {
            if(file.getName().equals("Graphs"))
                foundGraphs = true;
            if(file.getName().equals("Imported Products"))
                foundImport = true;
            if(file.getName().equals("Processed Products"))
                foundProcessed = true;
            if(file.getName().equals("ProductSets"))
                foundProductSets = true;
        }
        assertTrue(foundGraphs && foundImport && foundProcessed && foundProductSets);
        assertTrue(project.isUpdateTimerRunning());
    }

    /** The refresh timer is stopped with the project; a timer that had died made New and Load Project fail. */
    @Test
    public void testCloseStopsTheTimerAndAProjectCanBeOpenedAgain() {
        project.initProject(projectFile);
        project.CloseProject();
        assertFalse(project.isUpdateTimerRunning());
        assertFalse(project.IsProjectOpen());
        assertTrue("the tree was saved on close", projectFile.exists());
        project.initProject(projectFile);
        assertTrue(project.isUpdateTimerRunning());
    }


}
