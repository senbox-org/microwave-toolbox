package org.jlinda.core.io;


import com.bc.ceres.core.runtime.internal.IOHelper;
import org.jlinda.core.Window;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

abstract class FlatBinary implements DataReadersWriters {

    Path file;
    String format;
    long size;
    public Window dataWindow;
    ByteOrder byteOrder = ByteOrder.BIG_ENDIAN;

    DataInputStream inStream;
    DataOutputStream outStream;

    public abstract void readFromStream() throws FileNotFoundException;
    public abstract void writeToStream() throws FileNotFoundException;

    //// Setters for Streams ///
    public void setInStream() throws IOException {
        inStream = new DataInputStream(new BufferedInputStream(Files.newInputStream(file.toAbsolutePath())));
    }

    public void setOutStream() throws IOException {
        outStream = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file.toAbsolutePath())));
    }

    //// Creating Files ////
    public void create() {
        try {
            IOHelper.createFile(file);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void create(Path genericFile) {
        try {
            IOHelper.createFile(genericFile);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void create(String genericFileName) {
        this.create(Path.of(genericFileName));
    }

    //// Checkers ////
    public boolean checkExists() {
        return Files.exists(file);
    }

    public boolean checkCanRead() throws FileNotFoundException {
        return Files.isReadable(file);
    }

    public boolean checkCanWrite() throws FileNotFoundException {
        return Files.isWritable(file);
    }


    //// Geters and Setters ////

    public void setFile(Path file) {
        this.file = file;
    }

    public void setFileName(String genericFileName) {
        this.file = Path.of(genericFileName);
    }

    public void setFormat(String format) {
        this.format = format;
    }

    public void setSize(long size) {
        this.size = size;
    }

    public void setDataWindow(Window dataWindow) {
        this.dataWindow = dataWindow;
    }

    public Path getFile() {
        return file;
    }

    public String getFormat() {
        return format;
    }

    public long getSize() {
        return size;
    }

    public Window getDataWindow() {
        return dataWindow;
    }

    public ByteOrder getByteOrder() {
        return byteOrder;
    }

    public void setByteOrder(ByteOrder byteOrder) {
        this.byteOrder = byteOrder;
    }

    //// Overrides ////
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        FlatBinaryDouble that = (FlatBinaryDouble) o;

        if (size != that.size) return false;
        if (dataWindow != null ? !dataWindow.equals(that.dataWindow) : that.dataWindow != null) return false;
        if (file != null ? !file.equals(that.file) : that.file != null) return false;
        if (format != null ? !format.equals(that.format) : that.format != null) return false;

        return true;
    }

    @Override
    public int hashCode() {
        int result = file != null ? file.hashCode() : 0;
        result = 31 * result + (format != null ? format.hashCode() : 0);
        result = 31 * result + (int) (size ^ (size >>> 32));
        result = 31 * result + (dataWindow != null ? dataWindow.hashCode() : 0);
        return result;
    }


    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder();
        sb.append("FlatBinary");
        sb.append("{file=").append(file.toAbsolutePath());
        sb.append(", format='").append(format).append('\'');
        sb.append(", size=").append(size);
        sb.append(", dataWindow=").append(dataWindow);
        sb.append('}');
        return sb.toString();
    }

}
