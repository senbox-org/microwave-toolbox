/*
 * Copyright (C) 2026 by Array Systems Computing Inc. http://www.array.ca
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
package eu.esa.sar.fex.gpf;

import com.bc.ceres.core.NullProgressMonitor;
import com.bc.ceres.core.ProgressMonitor;
import eu.esa.snap.core.util.ProgressMonitorContext;
import org.esa.snap.core.gpf.OperatorException;
import org.esa.snap.core.util.ThreadExecutor;
import org.esa.snap.core.util.ThreadRunnable;

import javax.media.jai.JAI;
import java.awt.Rectangle;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;

/**
 * Runs a scene-wide pass tile by tile, so that an operator that needs a global result does not have to hold its
 * source bands in memory.
 */
public final class ScenePass {

    private static final int TILE_SIZE = 512;

    private ScenePass() {
    }

    /** The work done for one tile. Called concurrently for different tiles. */
    public interface TileTask {
        void process(int tileIndex, Rectangle rectangle);
    }

    /** The tiles of a scene, in a fixed order. */
    public static List<Rectangle> getTiles(final int width, final int height) {
        final List<Rectangle> tiles = new ArrayList<>();
        for (int y = 0; y < height; y += TILE_SIZE) {
            for (int x = 0; x < width; x += TILE_SIZE) {
                tiles.add(new Rectangle(x, y, Math.min(TILE_SIZE, width - x), Math.min(TILE_SIZE, height - y)));
            }
        }
        return tiles;
    }

    /** As {@link #run(int, ProgressMonitor, IntConsumer)}, for the tiles of a scene. */
    public static void run(final List<Rectangle> tiles, final ProgressMonitor pm, final TileTask task) throws Exception {
        run(tiles.size(), pm, i -> task.process(i, tiles.get(i)));
    }

    /**
     * Runs a task for the numbers 0 to {@code count - 1} in parallel and returns when all are done. After a failure
     * or when the user cancels, the remaining ones are skipped and the first failure is rethrown.
     *
     * @param pm a monitor that no other code has begun; it receives one unit of work per number
     */
    public static void run(final int count, final ProgressMonitor pm, final IntConsumer task) throws Exception {
        final int numThreads = Math.max(1, JAI.getDefaultInstance().getTileScheduler().getParallelism());
        final ThreadExecutor executor = new ThreadExecutor(numThreads);
        final AtomicBoolean stopped = new AtomicBoolean(false);
        // Readers begin and end tasks of their own on the monitor they find, which would spoil the progress here.
        final ProgressMonitor cancelOnly = new NullProgressMonitor() {
            @Override
            public boolean isCanceled() {
                return pm.isCanceled();
            }
        };
        pm.beginTask("", count);
        try {
            try {
                for (int i = 0; i < count; i++) {
                    final int number = i;
                    executor.execute(new ThreadRunnable() {
                        @Override
                        public void process() {
                            if (stopped.get()) {
                                return;
                            }
                            // the operators upstream find the monitor of their thread in this context
                            try (ProgressMonitorContext.Scope ignored = ProgressMonitorContext.use(cancelOnly)) {
                                ProgressMonitorContext.checkCanceled(pm);
                                task.accept(number);
                            } catch (Throwable t) {
                                stopped.set(true);
                                throw t;
                            }
                            synchronized (stopped) {
                                pm.worked(1);
                            }
                        }
                    });
                }
            } finally {
                try {
                    executor.complete();
                } catch (InterruptedException e) {
                    stopped.set(true);
                    throw e;
                }
            }
        } finally {
            pm.done();
        }
    }

    /** Allocates one byte per pixel, or fails with a clear message when the scene is too large for one array. */
    public static byte[] createStateArray(final int width, final int height) {
        checkSize(width, height);
        return new byte[width * height];
    }

    public static void checkSize(final int width, final int height) {
        if ((long) width * height > Integer.MAX_VALUE - 8) {
            throw new OperatorException("The scene (" + width + " x " + height + " pixels) is too large for region "
                    + "growing. Create a subset or multilook it first.");
        }
    }
}
