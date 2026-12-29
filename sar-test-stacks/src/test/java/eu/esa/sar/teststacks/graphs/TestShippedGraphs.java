/*
 * Copyright (C) 2026 by SkyWatch Space Applications Inc. http://www.skywatch.com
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
package eu.esa.sar.teststacks.graphs;

import com.bc.ceres.binding.PropertyContainer;
import com.bc.ceres.binding.PropertySetDescriptor;
import com.bc.ceres.binding.dom.DefaultDomConverter;
import com.bc.ceres.binding.dom.DomElement;
import com.bc.ceres.binding.dom.XppDomElement;
import org.esa.snap.core.gpf.GPF;
import org.esa.snap.core.gpf.OperatorSpi;
import org.esa.snap.core.gpf.OperatorSpiRegistry;
import org.esa.snap.core.gpf.annotations.ParameterDescriptorFactory;
import org.esa.snap.core.gpf.descriptor.OperatorDescriptor;
import org.esa.snap.core.gpf.descriptor.ParameterDescriptor;
import org.esa.snap.core.gpf.descriptor.PropertySetDescriptorFactory;
import org.esa.snap.core.gpf.graph.Graph;
import org.esa.snap.core.gpf.graph.GraphIO;
import org.esa.snap.core.gpf.graph.Node;
import org.esa.snap.engine_utilities.util.TestUtils;
import org.junit.Test;

import java.io.File;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * Every graph that the toolbox ships must be one GPF starts: known operators, and only parameters that these
 * declare, with values that they accept. The parameters go through the same converter that GPF uses.
 */
public class TestShippedGraphs {

    /** These use operators that no longer exist, so they cannot run. No menu and no wizard refers to them. */
    private static final Set<String> DEAD = Set.of("StitchTileGraph.xml", "UnwrapTileGraph.xml",
            "MultiInputStackAveragingGraph.xml", "UrbanDetectionArchiveWriter.xml", "unwrapped_phase_dem.xml");

    static {
        TestUtils.initTestEnvironment();
    }

    @Test
    public void testGpfAcceptsEveryNode() throws Exception {
        final Path repository = new File("..").getCanonicalFile().toPath();
        assumeTrue("not run from the source tree", Files.isDirectory(repository.resolve("sar-op-insar-ui")));
        final OperatorSpiRegistry registry = GPF.getDefaultInstance().getOperatorSpiRegistry();
        registry.loadOperatorSpis();

        int nodes = 0;
        final List<String> problems = new ArrayList<>();
        for (Path file : findGraphs(repository)) {
            if (DEAD.contains(file.getFileName().toString())) {
                continue;
            }
            final String name = repository.relativize(file).toString().replace(File.separatorChar, '/')
                    .replaceAll("src/main/resources/.*/graphs/", "");
            final Graph graph;
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                graph = GraphIO.read(reader);
            } catch (Exception e) {
                problems.add(name + ": " + e.getMessage());
                continue;
            }
            for (Node node : graph.getNodes()) {
                nodes++;
                final OperatorSpi spi = registry.getOperatorSpi(node.getOperatorName());
                if (spi == null) {
                    problems.add(name + ": no operator " + node.getOperatorName());
                } else if (node.getConfiguration() != null) {
                    for (DomElement parameter : node.getConfiguration().getChildren()) {
                        final String problem = check(spi.getOperatorDescriptor(), parameter);
                        if (problem != null) {
                            problems.add(name + ": " + node.getOperatorName() + ": " + problem);
                        }
                    }
                }
            }
        }
        assertTrue("only " + nodes + " nodes found", nodes > 500);
        assertEquals(problems.size() + " problems", "", String.join("\n", problems));
    }

    /** Converts one parameter alone, so that every bad one is reported. */
    private static String check(final OperatorDescriptor operator, final DomElement parameter) throws Exception {
        final String value = parameter.getValue();
        if (parameter.getAttribute("refid") != null || value != null && value.contains("${")) {
            return null;   // set when the graph runs
        }
        for (ParameterDescriptor declared : operator.getParameterDescriptors()) {
            if (declared.getRasterDataNodeClass() != null
                    && (parameter.getName().equals(declared.getAlias()) || parameter.getName().equals(declared.getName()))) {
                // the names are those of a product that is not there; only their form can be checked
                final boolean bad = parameter.getChildCount() > 0 || value != null && !value.isEmpty() && value.isBlank();
                return bad ? parameter.getName() + ": a blank name, or names in nested elements" : null;
            }
        }
        final PropertySetDescriptor descriptor = PropertySetDescriptorFactory.createForOperator(operator, new HashMap<>());
        final XppDomElement parameters = new XppDomElement("parameters");
        parameters.addChild(parameter);
        try {
            new DefaultDomConverter(operator.getOperatorClass(), new ParameterDescriptorFactory(), descriptor)
                    .convertDomToValue(parameters, PropertyContainer.createMapBacked(new HashMap<>(), descriptor));
            return null;
        } catch (Exception e) {
            return parameter.getName() + " = " + value + ": " + e.getMessage();
        }
    }

    /** Graph files under src/main/resources of a module, or of the modules one level down (rstb, jlinda). */
    private static List<Path> findGraphs(final Path repository) throws Exception {
        final List<Path> graphs = new ArrayList<>();
        for (Path module : directories(repository)) {
            collectGraphs(module, graphs);
            for (Path nested : directories(module)) {
                collectGraphs(nested, graphs);
            }
        }
        return graphs;
    }

    private static List<Path> directories(final Path parent) throws Exception {
        try (Stream<Path> children = Files.list(parent)) {
            return children.filter(Files::isDirectory).sorted().collect(Collectors.toList());
        }
    }

    private static void collectGraphs(final Path module, final List<Path> graphs) throws Exception {
        final Path resources = module.resolve("src/main/resources");
        if (Files.isDirectory(resources)) {
            try (Stream<Path> files = Files.walk(resources)) {
                files.filter(f -> f.toString().endsWith(".xml")
                        && f.toString().replace(File.separatorChar, '/').contains("/graphs/")).sorted().forEach(graphs::add);
            }
        }
    }
}
