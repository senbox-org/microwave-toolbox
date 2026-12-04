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

import com.bc.ceres.core.runtime.internal.IOHelper;
import org.esa.snap.core.util.SystemUtils;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Created by IntelliJ IDEA.
 * User: lveci
 * Date: Jul 2, 2008
 * To change this template use File | Settings | File Templates.
 */
public class TestProject {

    private Project project = Project.instance();
    private final static Path projectFolder = SystemUtils.getApplicationDataDir().resolve("testProject");
    private final static Path projectFile = projectFolder.resolve("TestProjectFile.xml");

    @Before
    public void setUp() throws Exception {
        if (!Files.exists(projectFolder))
            Files.createDirectory(projectFolder);
    }

    @After
    public void tearDown() {
        IOHelper.deleteFileTree(projectFolder);
        project = null;
    }

    @Test
    public void testInitProject() {
        project.initProject(projectFile);

        final Collection<Path> files = IOHelper.listFiles(projectFolder);
        assertNotNull(files);
        assertEquals(4, files.size());

        boolean foundGraphs=false, foundImport=false, foundProcessed=false, foundProductSets=false;
        // order not the same on different OS
        for(Path file : files) {
            if(file.getFileName().toString().equals("Graphs"))
                foundGraphs = true;
            if(file.getFileName().toString().equals("Imported Products"))
                foundImport = true;
            if(file.getFileName().toString().equals("Processed Products"))
                foundProcessed = true;
            if(file.getFileName().toString().equals("ProductSets"))
                foundProductSets = true;
        }
        assertTrue(foundGraphs && foundImport && foundProcessed && foundProductSets);
    }


}
