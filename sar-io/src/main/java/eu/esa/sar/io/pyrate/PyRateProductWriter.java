package eu.esa.sar.io.pyrate;


import com.bc.ceres.core.ProgressMonitor;
import com.bc.ceres.core.runtime.internal.IOHelper;
import eu.esa.sar.io.pyrate.pyrateheader.PyRateHeaderWriter;
import org.esa.snap.core.dataio.ProductIO;
import org.esa.snap.core.dataio.ProductWriter;
import org.esa.snap.core.dataio.ProductWriterPlugIn;
import org.esa.snap.core.datamodel.Band;
import org.esa.snap.core.datamodel.Product;
import org.esa.snap.core.datamodel.ProductData;
import org.esa.snap.core.util.ProductUtils;
import org.esa.snap.dataio.geotiff.GeoTiffProductWriter;
import org.esa.snap.dataio.geotiff.GeoTiffProductWriterPlugIn;
import org.esa.snap.engine_utilities.datamodel.Unit;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.ParseException;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;

public class PyRateProductWriter extends GeoTiffProductWriter {

    private Path processingLocation;

    private HashMap<String, ProductWriter> bandProductWriterHashMap = new HashMap<>();


    private final String BANNED = "BANNED_DATE";


    /**
     * Construct a new instance of a product writer for the given GeoTIFF product writer plug-in.
     *
     * @param writerPlugIn the given GeoTIFF product writer plug-in, must not be <code>null</code>
     */
    public PyRateProductWriter(ProductWriterPlugIn writerPlugIn) {
        super(writerPlugIn);
    }

    @Override
    protected void writeProductNodesImpl() throws IOException {

        processingLocation = ProductUtils.getProductPath(getOutput());

        // Set up PyRATE output directory in our processing directory.
        IOHelper.createDirectories(processingLocation.resolve("pyrateOutputs"));
        final Path geoTiffFolder = processingLocation.resolve("geoTiffs");
        final Path headerFileFolder = processingLocation.resolve("headers");
        IOHelper.createDirectories(geoTiffFolder);
        IOHelper.createDirectories(headerFileFolder);

        // Set up config builder object
        PyRateConfigurationFileBuilder configBuilder = new PyRateConfigurationFileBuilder();

        configBuilder.coherenceFileList = processingLocation.resolve("coherenceFiles.txt").getFileName().toString();
        configBuilder.interferogramFileList = processingLocation.resolve("ifgFiles.txt").getFileName().toString();
        configBuilder.outputDirectory = processingLocation.resolve("pyrateOutputs").getFileName().toString();

        String mainFileContents = configBuilder.createMainConfigFileContents();
        Files.write(processingLocation.resolve("input_parameters.conf"), mainFileContents.getBytes());

        PyRateHeaderWriter gammaHeaderWriter = new PyRateHeaderWriter(getSourceProduct());

        // Write the header files.
        try {
            gammaHeaderWriter.writeHeaderFiles(headerFileFolder, processingLocation.resolve(configBuilder.headerFileList));
        } catch (ParseException | IOException e) {
            throw new RuntimeException(e);
        }

        ArrayList<String> bannedDates = gammaHeaderWriter.getBannedDates();

        // Create empty GeoTIFF files for writing to in write raster data.
        for (Band b: getBandsToExport(getSourceProduct())){
            final Path outputGeoTiff;
            if(!b.getName().equals("elevation")){
                outputGeoTiff = geoTiffFolder.resolve(createPyRateFileName(b.getName(), b.getUnit(), bannedDates ) + ".tif" );
            }else{
                outputGeoTiff = processingLocation.resolve("DEM.tif");
            }
            bandProductWriterHashMap.put(b.getName(), new GeoTiffProductWriterPlugIn().createWriterInstance() );
            Product singleBandProduct = new Product(b.getName(), getSourceProduct().getProductType(), getSourceProduct().getSceneRasterWidth(), getSourceProduct().getSceneRasterHeight());
            ProductUtils.copyProductNodes(getSourceProduct(), singleBandProduct);
            ProductUtils.copyBand(b.getName(), getSourceProduct(), singleBandProduct, true);
            bandProductWriterHashMap.get(b.getName()).writeProductNodes(singleBandProduct, outputGeoTiff);
            ProductIO.writeProduct(singleBandProduct, outputGeoTiff, "GeoTIFF", false);
        }


        // Write coherence and phase bands out to individual GeoTIFFS
        String interferogramFileList = null;
        try {
            interferogramFileList = createBandFileList(getSourceProduct(), "GeoTIFF", Unit.PHASE, bannedDates);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        String coherenceFiles = null;
        try {
            coherenceFiles = createBandFileList(getSourceProduct(), "GeoTIFF", Unit.COHERENCE, bannedDates);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        // Write file containing list of interferogam and coherence bands.
        try {
            Files.write(processingLocation.resolve(configBuilder.coherenceFileList), coherenceFiles.getBytes());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
        try {
            Files.write(processingLocation.resolve(configBuilder.interferogramFileList), interferogramFileList.getBytes());
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

    }

    private String createPyRateFileName(String bandName, String unit, ArrayList<String> bannedDates){

        String [] name = bandName.split("_");
        int y = 0;
        String firstDate = "";
        String secondDate = "";
        for (String aname : name){
            if (aname.length() == 9){
                firstDate = aname;
                secondDate = name[y + 1];
                break;
            }
            y+= 1;
        }

        int firstDateNum = Integer.parseInt(bandNameDateToPyRateDate(firstDate, false));
        int secondDateNum = Integer.parseInt(bandNameDateToPyRateDate(secondDate, false));
        if(secondDateNum < firstDateNum ||
                bannedDates.contains(bandNameDateToPyRateDate(firstDate, false)) ||
                bannedDates.contains(bandNameDateToPyRateDate(secondDate, false))){
            return BANNED;
        }

        String pyRateDate = bandNameDateToPyRateDate(firstDate, false) + "-" + bandNameDateToPyRateDate(secondDate, false);
        String pyRateName = pyRateDate + "_" + unit;
        return pyRateName;



    }

    // Writing out tifs from this method causes issues when run from a graph.
    // All file writing operations accessing band data are removed and run during write raster band data method(s).
    // Generates a string containing a list of file names, delimited by newlines.
    private String createBandFileList(Product product, String format, String unit, ArrayList<String> bannedDates) throws IOException {
        String fileNames = "";
        int x = 0;
        for(Band b: product.getBands()){
            if(b.getUnit() != null && b.getUnit().contains(unit)){
                Product productSingleBand = new Product(product.getName(), product.getProductType(), product.getSceneRasterWidth(), product.getSceneRasterHeight());
                productSingleBand.setSceneGeoCoding(product.getSceneGeoCoding());

                String pyRateName = createPyRateFileName(b.getName(), b.getUnit(), bannedDates);
                if (pyRateName.equals(BANNED)){
                    continue;
                }
                String fileName = processingLocation.resolve("geoTiffs").resolve(pyRateName).toAbsolutePath().toString();
                productSingleBand.setName(pyRateName);

                if(format.equals("GeoTIFF")){
                    fileName += ".tif";
                }else{
                    PyRateHeaderWriter.adjustGammaHeader(productSingleBand, processingLocation.resolve("geoTiffs").resolve(productSingleBand.getName() + ".par"));
                    Files.delete(processingLocation.resolve(productSingleBand.getName() + ".rslc"));
                }
                fileNames += "\n" + Path.of(fileName).getParent().getFileName() + "/" + Path.of(fileName).getFileName();
                x++;
            }
        }
        // Cut off trailing newline character.
        return fileNames.substring(1);
    }

    private void writeElevationBand(Product product, String name, String format) throws IOException {
        Product productSingleBand = new Product(product.getName(), product.getProductType(), product.getSceneRasterWidth(), product.getSceneRasterHeight());
        productSingleBand.setSceneGeoCoding(product.getSceneGeoCoding());
        Band elevationBand = product.getBand("elevation");
        ProductUtils.copyBand("elevation", product, productSingleBand, true);
        String fileName = processingLocation.resolve(name).toAbsolutePath().toString();
        //ProductIO.writeProduct(productSingleBand, fileName, format);
        if(format.equals("Gamma")){
            // Default GAMMA format writing doesn't add everything we need. Add the additional needed files.
            //PyRateHeaderWriter.adjustGammaHeader(productSingleBand, processingLocation.resolve("DEM.par"));
            //Files.delete(processingLocation.resolve("elevation.rslc"));
        }
    }

    // Converts format of 14May2020 to 20200414. or 2020 04 14 depending on if forPARFile is set to true or not.
    public static String bandNameDateToPyRateDate(String bandNameDate, boolean forPARFile){
        DateTimeFormatter formatter = DateTimeFormatter.ofPattern("MMM").withLocale(Locale.ENGLISH);
        TemporalAccessor accessor = formatter.parse(toSentenceCase(bandNameDate.substring(2, 5)));
        int monthNumber = accessor.get(ChronoField.MONTH_OF_YEAR);
        String month = String.valueOf(monthNumber);
        if(monthNumber < 10){
            month = "0" + month;
        }
        // Formatted as YYYYMMDD if for band/product names, YYYY MM DD if for GAMMA PAR file contents.
        String delimiter = " ".substring(forPARFile ? 0: 1);
        return bandNameDate.substring(5) + delimiter +
                month + delimiter + bandNameDate.substring(0, 2);
    }
    public static String toSentenceCase(String word){
        String firstCharacter = word.substring(0, 1);
        String rest = word.substring(1);
        return firstCharacter.toUpperCase() + rest.toLowerCase();
    }

    // Writing occurs within writeProductNodesImpl(). Overriding with a blank method to ensure
    // duplicate band writing is avoided.
    @Override
    public void writeBandRasterData(Band sourceBand,
                             int sourceOffsetX, int sourceOffsetY,
                             int sourceWidth, int sourceHeight,
                             ProductData sourceBuffer,
                             ProgressMonitor pm) throws IOException{

    }

    private ArrayList<Band> getBandsToExport(Product sourceProduct){
        final ArrayList<Band> bandsToWrite = new ArrayList<>();

        // We only want to write out coherence, interferograms, and DEM. Any additional bands such as intensity
        // or imaginary i&q bands are not to be written.
        PyRateHeaderWriter headerWriter = new PyRateHeaderWriter(sourceProduct);

        for (Band b : sourceProduct.getBands()){
            if(b.getName().equals("elevation")){
                bandsToWrite.add(b);
            }
            else if((b.getUnit() != null && (b.getUnit().contains(Unit.COHERENCE) ||
                                             b.getUnit().contains(Unit.PHASE)) )){
                for(String bannedDate :  headerWriter.getBannedDates()){
                    if(createPyRateFileName(b.getName(), "", new ArrayList<>()).contains(bannedDate)){
                        break;
                    }
                }
                bandsToWrite.add(b);
            }
        }
        return bandsToWrite;
    }
}
