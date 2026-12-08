package eu.esa.sar.io.strix;

import com.bc.ceres.core.runtime.internal.IOHelper;
import eu.esa.sar.io.ceos.CEOSProductReaderPlugIn;
import org.esa.snap.core.dataio.DecodeQualification;
import org.esa.snap.core.dataio.ProductReader;
import org.esa.snap.engine_utilities.util.ZipUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;

public class StriXProductReaderPlugIn extends CEOSProductReaderPlugIn {
    public StriXProductReaderPlugIn() {
        constants = new StriXConstants();
    }

    /**
     * Creates an instance of the actual product reader class. This method should never return <code>null</code>.
     *
     * @return a new reader instance, never <code>null</code>
     */
    @Override
    public ProductReader createReaderInstance() {
        return new StriXProductReader(this);
    }

    @Override
    protected DecodeQualification checkProductQualification(final Path path) {
        final String name = path.getFileName().toString().toUpperCase();
        if(Files.isDirectory(path)) {
            Collection<Path> files = IOHelper.listFiles(path);
            if(files != null) {
                for (Path file : files) {
                    if (isVolumeFile(file.getFileName().toString())) {
                        return DecodeQualification.INTENDED;
                    }
                }
            }
        }
        if(name.contains("STRIX")) {
            for (String prefix : constants.getVolumeFilePrefix()) {
                if (name.startsWith(prefix)) {
                    final StriXProductReader reader = new StriXProductReader(this);
                    return reader.checkProductQualification(path);
                }
            }
        }
        if (name.endsWith(".ZIP") && (ZipUtils.findInZip(path, "vol-strix", ""))) {
            return DecodeQualification.INTENDED;
        }
        return DecodeQualification.UNABLE;
    }
}
