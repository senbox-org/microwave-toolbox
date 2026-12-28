
package eu.esa.sar.io.strix.grd;

import com.bc.ceres.core.ProgressMonitor;
import eu.esa.sar.commons.io.ImageIOFile;
import org.esa.snap.engine_utilities.util.ZipUtils;
import eu.esa.sar.commons.io.SARProductReaderPlugIn;
import eu.esa.sar.commons.io.SARReader;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;

import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import java.awt.Rectangle;
import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;

/**
 * The product reader for Synspective StriX GRD products.
 */
public class StriXGRDProductReader extends SARReader {

    private StriXGRDProductDirectory dataDir;
    private final SARProductReaderPlugIn readerPlugIn;

    /**
     * Constructs a new abstract product reader.
     *
     * @param readerPlugIn the reader plug-in which created this reader, can be <code>null</code> for internal reader
     *                     implementations
     */
    public StriXGRDProductReader(final SARProductReaderPlugIn readerPlugIn) {
        super(readerPlugIn);
        this.readerPlugIn = readerPlugIn;
    }

    @Override
    public void close() throws IOException {
        if (dataDir != null) {
            dataDir.close();
            dataDir = null;
        }
        super.close();
    }

    /**
     * Provides an implementation of the <code>readProductNodes</code> interface method. Clients implementing this
     * method can be sure that the input object and eventually the subset information has already been set.
     * <p>
     * <p>This method is called as a last step in the <code>readProductNodes(input, subsetInfo)</code> method.
     *
     * @throws IOException if an I/O error occurs
     */
    @Override
    protected Product readProductNodesImpl() throws IOException {
        try {
            Object input = getInput();
            if (input instanceof InputStream) {
                throw new IOException("InputStream not supported");
            }

            final Path path = getPathFromInput(input);
            // a zip is handed to the product directory as it is (compressed product); findMetadataFile only
            // looks at folders and loose files and returned null for zips, which the plugin claims (review B7)
            File metadataFile = ZipUtils.isZip(path) ? path.toFile() : readerPlugIn.findMetadataFile(path);
            if (metadataFile == null) {
                throw new IOException("StriX GRD metadata file not found for " + path);
            }

            dataDir = new StriXGRDProductDirectory(metadataFile);
            dataDir.readProductDirectory();
            final Product product = dataDir.createProduct();

            addCommonSARMetadata(product);
            product.getGcpGroup();
            product.setFileLocation(metadataFile);
            product.setProductReader(this);

            return product;
        } catch (Throwable e) {
            handleReaderException(e);
        }
        return null;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    protected void readBandRasterDataImpl(int sourceOffsetX, int sourceOffsetY, int sourceWidth, int sourceHeight,
                                          int sourceStepX, int sourceStepY, Band destBand, int destOffsetX,
                                          int destOffsetY, int destWidth, int destHeight, ProductData destBuffer,
                                          ProgressMonitor pm) throws IOException {
        // only bands of zipped products come here: unzipped ones are copied from the GeoTIFF product and read
        // by its reader (review B7: this method was empty, so zipped products read as zeros)
        final ImageIOFile.BandInfo bandInfo = dataDir.getBandInfo(destBand);
        if (bandInfo == null || bandInfo.img == null) {
            throw new IOException("no image for band " + destBand.getName());
        }
        final ImageReader reader = bandInfo.img.getReader();
        final Raster data;
        synchronized (reader) {
            final ImageReadParam param = reader.getDefaultReadParam();
            // source region and steps in source coordinates: the result is destWidth x destHeight for any step
            param.setSourceRegion(new Rectangle(sourceOffsetX, sourceOffsetY, sourceWidth, sourceHeight));
            param.setSourceSubsampling(sourceStepX, sourceStepY, 0, 0);
            data = reader.read(bandInfo.imageID, param).getData();
        }
        if (data.getWidth() < destWidth || data.getHeight() < destHeight) {
            throw new IOException("short read of " + destBand.getName() + ": got " + data.getWidth() + 'x'
                    + data.getHeight() + ", expected " + destWidth + 'x' + destHeight);
        }
        final int[] samples = data.getSamples(data.getMinX(), data.getMinY(), destWidth, destHeight,
                bandInfo.bandSampleOffset, (int[]) null);
        for (int i = 0; i < samples.length; i++) {
            destBuffer.setElemIntAt(i, samples[i]);
        }
    }
}
