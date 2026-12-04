package org.jlinda.core.io;

import com.bc.ceres.core.runtime.internal.IOHelper;
import org.jlinda.core.Window;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.BeforeClass;
import org.junit.Ignore;
import org.junit.Test;

import java.nio.ByteOrder;
import java.nio.file.Path;

@Ignore
public class FlatBinaryDoubleTest {

    private static FlatBinaryDouble flatBinaryDoubleRead;
    private static FlatBinaryDouble flatBinaryDoubleWrite;
    private static Window testDataWindow;

    private static double[][] testData;

    private static FlatBinaryDouble flatBinaryDoubleLittleRead;
    private static FlatBinaryDouble flatBinaryDoubleLittleWrite;

    @BeforeClass
    public static void setupTestData() throws Exception {

        testDataWindow = new Window(0, 123, 0, 321);
        int lines = (int) testDataWindow.lines();
        int pixels = (int) testDataWindow.pixels();
        testData = new double[lines][pixels];

        for (int i = 0; i < lines; i++) {
            for (int j = 0; j < pixels; j++) {
                testData[i][j] = Math.random() * 100;
            }
        }

        flatBinaryDoubleRead = new FlatBinaryDouble();
        flatBinaryDoubleWrite = new FlatBinaryDouble();

        final Path tempDir = IOHelper.createATempDir();

        flatBinaryDoubleRead.setFile(tempDir.resolve("test/test.in"));
        flatBinaryDoubleWrite.setFile(tempDir.resolve("test/test.out"));

        flatBinaryDoubleLittleRead = new FlatBinaryDouble();
        flatBinaryDoubleLittleRead.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        flatBinaryDoubleLittleWrite = new FlatBinaryDouble();
        flatBinaryDoubleLittleWrite.setByteOrder(ByteOrder.LITTLE_ENDIAN);

        flatBinaryDoubleLittleRead.setFile(tempDir.resolve("test/test.in.swapped"));
        flatBinaryDoubleLittleWrite.setFile(tempDir.resolve("test/test.out.swapped"));

    }

    @AfterClass
    public static void cleanTestData() {

//        if (!Files.exists(testFile))
//            throw new IllegalArgumentException("Delete: no such file or directory: " + testFile.getFileName());
//
//        boolean success = Files.delete(testFile);
//
//        if (!success)
//            throw new IllegalArgumentException("Delete: deletion of file" + testFile.getFileName() + " failed");
//
//        System.gc();

    }

    @Test
    public void testCreateAndCheck() throws Exception {
        flatBinaryDoubleWrite.create();
        Assert.assertEquals("File creating: ", true, flatBinaryDoubleWrite.checkExists());
    }

    @Test
    public void testWritingReadingData() throws Exception {

        flatBinaryDoubleWrite.setOutStream();
        flatBinaryDoubleWrite.setDataWindow(new Window(testDataWindow));
        flatBinaryDoubleWrite.setData(testData);
        flatBinaryDoubleWrite.writeToStream();

        flatBinaryDoubleRead.setFile(flatBinaryDoubleWrite.file);
        flatBinaryDoubleRead.setDataWindow(new Window(testDataWindow));
        flatBinaryDoubleRead.setInStream();
        flatBinaryDoubleRead.readFromStream();

        double[][] testData_ACTUAL = flatBinaryDoubleRead.getData();

        Assert.assertArrayEquals(testData, testData_ACTUAL);

    }

    @Ignore
    @Test
    public void testWritingReadingLittleEndianData() throws Exception {

        flatBinaryDoubleLittleWrite.setOutStream();
        flatBinaryDoubleLittleWrite.setDataWindow(new Window(testDataWindow));
        flatBinaryDoubleLittleWrite.setData(testData);
        flatBinaryDoubleLittleWrite.writeToStream();

        flatBinaryDoubleLittleRead.setFile(flatBinaryDoubleLittleWrite.file);
        flatBinaryDoubleLittleRead.setDataWindow(new Window(testDataWindow));
        flatBinaryDoubleLittleRead.setInStream();
        flatBinaryDoubleLittleRead.readFromStream();

        double[][] testData_ACTUAL = flatBinaryDoubleLittleRead.getData();
        Assert.assertArrayEquals(testData, testData_ACTUAL);

    }

/*
    @Ignore
    @Test
    public void testCanRead() throws Exception {
    }

    @Ignore
    @Test
    public void testCanWrite() throws Exception {
    }
*/
}
