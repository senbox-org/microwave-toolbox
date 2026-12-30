# microwavetbx-rcp: adversarial review, round 1 (2026-12-30)

Scope: all of `microwavetbx-rcp` (about 7,200 lines):
- generic binary readers and dialogs;
- the Projects tool view;
- map tools and other layers;
- graphics, preferences, and module wiring.

Three reviewers ran in parallel, one per batch. I checked every blocker below against the source myself (file:line given). Paths are relative to `microwavetbx-rcp/src/main/java/eu/esa/microwave/`.

Earlier fixes checked:
- **47f316cc5** (ProjectFile reads graphs as UTF-8) holds and is reachable. No test covers it.
- **c1fadcc52** (north arrow due north) holds on the main path. It does not hold on the fallback path (see B9).

## 1. Verdict

| Unit | Ready | Top reason |
|---|---|---|
| GenericReader | no | Every band is read at band 1's offset; int×int offset overflow; no validation; 0×0 product headless |
| GenericComplexReader | no | INT32 i/q read at half the offset; offsets overflow past 2 GB; `close()` always throws NPE and leaks the stream |
| Generic reader plug-ins | yes | `UNABLE` for every file, so they hijack nothing (extension-list polish only) |
| ImportParameterizedProductAction | no | The Subset button auto-detects another reader; reading on the EDT; only IOException caught |
| GenericBinaryDialog / ComplexBinaryDialog | no | Big-endian default never saved; header bytes and file size not checked |
| GenericReaderAction / GenericComplexReaderAction | yes | Fully commented out: dead code to delete |
| AutoCloseOptionPane | no | Off-EDT `setTitle`; NPE on `getValue() == null`; no caller found |
| Project | no | One exception kills the static refresh timer for the session; Swing and session saves off the EDT; Remove deletes external products |
| ProjectSubFolder | no | Rename uses the old name; the `user` flag never round-trips |
| ProductSet / ProductSetDialog | no | New set overwrites an existing one; rename deletes before it saves; modeless dialog makes the OK branch dead |
| ProjectTree / ProjectsToolView | no | Tree model rebuilt off the EDT; expansion reset on every refresh |
| Project actions | no | Depend on the off-EDT notifications |
| NorthArrowComponent | no | Fallback draws from one point to "north of" another; NaN head becomes (0,0) |
| ScaleComponent | no | The 200 km point is labelled "500km" |
| LookDirectionComponent | no | Pass/pointing rule is wrong in radar geometry; adds Abstracted_Metadata to non-SAR products |
| Compass / LatLonGrid / Info / Logo | no | Compass is dead (icon missing → NPE); LatLonGrid is a stub; Logo throws an NPE per paint without its icon |
| MapToolsLayer & co. | no | Toggling an option does not repaint; listener leak; options not persisted (session save risk) |
| ScreenPixelConverter, ArrowOverlay, GraphicShape, Palette, SelectLayerInteractor | yes | Polish and dead code |
| Preferences | yes | Works; the file-cache setting needs a restart that the UI does not mention |
| Module wiring / benchmark / palettes | yes | Wiring checked; palettes installed by `SARSetup` |

## 2. Blockers (each checked against the source)

### Generic readers
1. **Multi-band BSQ reads band 1 everywhere.**
   - `GenericReader.readBandRasterDataImpl` (:158-164) passes `_startPosImageRecords + _imageHeaderLength` for every band, with no `bandIndex * W * H * elemSize` term.
   - The dialog accepts more than one band.
   - The help page admits the problem.
2. **Offset overflow.**
   - `GenericReader:190`: `final long sourcePosY = sourceY * sourceRasterWidth;` multiplies int × int before widening. It wraps once y·W > 2³¹ samples.
   - `imageRecordLength * y + xpos` in every static helper (:282 … :745) is also int × int. For float32 complex at W = 30,000 it wraps at y ≈ 8,900.
   - The complex reader (int16, float32) uses these helpers, so any SLC over 2 GB gets a negative seek or reads the wrong lines.
3. **INT32 complex offset.** `readBandRasterDataIntSLC` (:222-240) seeks to `bandOffset + elemSize*(sourcePosY + x)` with `elemSize` = 4 (the destination's element size). An i/q pair is 8 bytes, so line y reads line y/2 at the wrong phase.
4. **Complex `close()` NPE and leak.**
   - `GenericComplexReader` redeclares `imageInputStream` and `binaryReader` (:51-54), which shadows the parent's fields.
   - Its `close()` (:139-141) calls only `super.close()`, which runs `binaryReader.close()` (GenericReader:132) on the parent's null field.
   - Result: an NPE on every dispose, the complex file left locked (Windows), and `Product.dispose` aborted partway through.

### Projects
5. **The refresh timer dies for the session.**
   - There is one static `java.util.Timer` (`Project:75`). Its `TimerTask.run` (:291-298) has no try/catch.
   - Any exception in it kills the timer thread for good: an NPE racing `CloseProject` (`projectSubFolders = null`, :608), or a ConcurrentModificationException on the unsynchronised lists the EDT also changes.
   - After that, `timer.scheduleAtFixedRate` (:300) throws IllegalStateException, so New Project and Load Project fail until SNAP is restarted.
6. **Swing work off the EDT.** The timer thread calls `notifyEvent`, which:
   - rebuilds the JTree model (`ProjectsToolView.update`);
   - enables actions;
   - runs `saveSession`, which can show dialogs;
   - shows `Dialogs.showError` (from ProjectFile).
7. **Remove deletes the user's data outside the project.**
   - "External Product Links" has type PRODUCT (:242-244).
   - So `removeFile` (:582-598) calls `file.delete()` / `ResourceUtils.deleteFile(dataDir)` on the original product, which may be open.
   - For multi-file formats other than DIMAP (SAFE, ENVI), only the header file is deleted, which corrupts the product.
   - Every `delete()` return value is ignored.
8. **Rename Folder.**
   - `ProjectSubFolder.renameTo` (:131-140) builds the new path from `folderName` (the old name), so the folder is never renamed on disk.
   - `path` is final, so even a working rename would leave the folder and its children pointing at the old path.
   - Separately, `fromXML` (:215-216) tests the `name` attribute for "true" and sets `createdByUser` on the parent, so the user flag is lost on load.
9. **Product sets are overwritten or lost.**
   - The default name is `"ProductSet" + (size + 1)` (`Project:385`). After a set is deleted, this can name an existing set, which OK overwrites with no warning. Renaming to an existing name does the same.
   - `ProductSet.setName` (:74-83) deletes the old file before the new one is saved, so a failed save loses the set.
   - `ProductSetDialog` is a `ModelessDialog`, so `IsOK()` straight after `show()` (`Project:389`) is always false. The add/save/refresh branch is dead, and one set can be open in several dialogs at once.

### Map tools
10. **North arrow fallback** (`NorthArrowComponent:58-65, 83-86`).
    - When `point2` is NaN, the code moves `point1` but keeps the old `point1Geo`.
    - The head is then "north of" the old point while the tail is the new point: the arrow joins two unrelated points.
    - This branch is reached with pixel or component geocodings. TiePointGeoCoding extrapolates, so the test never reaches the branch.
11. **Scale bar label.** `ScaleComponent:77-78` computes the 200,000 m point into `pix500K`, and :131 labels it "500km".
12. **Look direction in radar geometry** (`LookDirectionComponent:67-78`).
    - Without `Look_Direction_List`, which only terrain correction writes, the side comes from `pass` × `antenna_pointing`. That rule is right only for north-up map geometry.
    - In radar geometry, the arrow must point from near range to far range. For example, an S1 descending GRD has near range at x = 0, and the code draws the arrows leftward from the right edge.
    - The robust test is `SARGeocoding.isNearRangeOnLeft` (incidence angle at the first vs the last pixel), as RangeDoppler uses.
    - Also: an empty `antenna_pointing` is treated as left; a null `pass` or `antenna_pointing` throws inside the swallowing `catch (Exception)`; and `getAbstractedMetadata` *adds* a header to optical products.

## 3. Majors

### Generic readers
- **No headless path.** Without SnapApp, `W`, `H` and the type stay 0/INT16, so you get a 0×0 product with no error (GPT, the Read operator). In Desktop, a Read node pops a modal dialog from a GPF thread.
- **No validation.** There is no check that header + W·H·elem·bands ≤ file length. A negative header is accepted. A number field truncates "1.5". The dialog rejects ≤ 0 without saying why.
- **Byte order.** It defaults to BIG ENDIAN, and neither the byte order nor the data type is saved. The settings live in `System` properties (session-only), and `Integer.parseInt` on them can throw. ComplexBinaryDialog saves nothing.
- **Foreign metadata.** `loadExternalMetadata` (:148) loads any `metadata.xml` in the same folder, which can override W/H and add tie-point grids from another product.
- **Complex metadata.** SAMPLE_TYPE is never set to COMPLEX. The `default:` data-type branch leaves zeros instead of throwing.
- **Subsampling.** In the SLC helpers, `currentLineIndex = (y - oy) * destWidth` is wrong for `sourceStepY > 1`. The UShort/UByte helpers use ×4 and ×2 byte strides instead of ×2 and ×1.
- **ImportParameterizedProductAction.**
  - Subset is enabled with no format filter, so `ProductIO.readProduct(file, null)` picks any reader.
  - The read runs on the EDT, and only IOException is caught.
  - Cancelling shows the error dialog "Import Canceled".

### Projects
- **Session saves and prompts.** Every product open and every changed refresh runs `SAVE_PROJECT`, which also runs a session save. That can prompt again and again for unsaved virtual or subset products.
- **Remove Folder and Clear** change only the in-memory tree. For physical folders the 5 s scan re-adds everything.
- **Save Project As** moves only `projectFile`/`projectFolder`. Every sub-folder `path` still points at the old project, so the copy references, scans and (on Remove) deletes the old project's files.
- **Links dropped.** Absolute paths; links whose file is missing are dropped on load, and the next auto-save erases them for good.
- **Malformed XML.** It gives an NPE (`Project:682-683`, `ProjectSubFolder:214,223`) after `initProject` has already replaced the open project.
- **Save in place.** `XMLSupport.SaveXML` writes in place with no temp file and rename, while saves fire constantly. It also uses `FileWriter`, the platform charset (latent on JDK 21). `LoadXML` replaces only spaces in the URI, so paths with `#` or `%` probably fail.
- **Product leaks.** Products read for import or subset are never disposed. The SwingWorker `done()` never calls `get()`, so write errors vanish. `ImportFileList` refreshes and saves before the import has finished.
- **Possible NPE.** `addProductLink:324` dereferences `getProductReader().getReaderPlugIn()`, which is null for in-memory products that have a file location.
- **Tree.** The tree is rebuilt and fully expanded on every change, which loses the user's expansion state.
- **Help.** `ProjectView.html` has a broken first sentence. It says nothing about Remove deleting files from disk, and it describes Rename and Remove Folder as working.

### Map tools
- **NaN head.** The north arrow head is never checked for NaN, so it is cast to (0,0).
  - With anisotropic spacing the head can leave the image: the length is measured along x, while north runs along y.
  - With TiePointGeoCoding and no approximations, `getPixelPos` returns null, which gives an NPE at :55.
- **Scale and look-direction maths.** The scale bar's NaN comparisons are false, so the bar silently vanishes. In LookDirection, the slope divides by `headX - tailX` (a vertical direction gives Inf), and the arrow length is set in x only.
- **MapToolsLayer.**
  - `regenerate()` fires no layer-data-changed event, so toggles do not show.
  - `setVisible(true)` adds a parent listener on every call, and `getParent()` may be null.
  - Removing *any* sibling layer sets the global "shown" preference to false.
- **Options persistence.** The options are a `MapToolsOptions` of JCheckBoxes plus a back-reference to the layer. Session DOM conversion probably fails (swallowed) or recurses (not run). On restore, and for auto-created layers, the options are null and the defaults apply.
- **Geocoding gate.** `renderLayer` checks the scene geocoding, while the components use the raster's: wrong for multi-size products, and it hides the logo, which needs no geocoding.
- **Dead or broken components.**
  - CompassComponent: unreferenced; `compass_rose.png` missing (NPE); wrong `asin` quadrant; rotates about the corner.
  - LatLonGridComponent: a stub.
  - LogoComponent: NPE on every paint without its icon; scales with `getScaleX()`, i.e. s·cosθ under view rotation.
- **Preferences.** `s1tbx.readers.useFileCache` is read into a `static final` (`ImageIOFile:59`), so it applies only after a restart.

## 4. Testing gaps
No test in the repo references the generic readers, ProductSet, ScaleComponent, LookDirectionComponent, MapToolsLayer or the dialogs.
- **Generic readers:** each dtype × byte order × header skip; multi-band offsets; complex int16/int32/float32 de-interleave (int32 fails today); offsets > 2³¹ (a fake stream); subsampled and region reads; `close()` releasing the file; headless behaviour; validation.
- **Projects:**
  - save→load round trip, with non-ASCII, space, `#` and `%` in paths;
  - the ProductSet round trip, overwrite and rename;
  - `removeFile`, `deleteFolder`, `clearFolder`, `renameTo` and `SaveProjectAs`;
  - the `user` flag;
  - the graph UTF-8 tooltip.

  `TestProjectSubFolders.testXML` uses files that do not exist, so it asserts no file content. `TestProject` starts the static timer and never stops it.
- **Map tools:** the scale bar distances and labels; look direction for asc/desc × left/right and near-range side; the north arrow's fallback branch, non-TPG geocoding, NaN head, anisotropic spacing and descending scene; MapToolsLayer repaint and session round trip.

## 5. Performance and memory
- **Projects scan.** Every 5 s it lists all physical folders recursively (unpacked `.SAFE` trees included). Each file goes through `containsFile`, a recursive linear search, so a scan is about O(N²). Each change rewrites the XML, saves the session and rebuilds and expands the tree. "External Product Links" grows with every product ever opened.
- **GenericReader with `sourceStepX > 1`.** It does one seek plus a 1-sample read per pixel, under a lock.
- **GenericComplexReader.** It reads each i/q line twice, once for i and once for q.
- **Map tools.** Each paint allocates a converter and arrays. Every option toggle rebuilds all components, and nothing invalidates them if the geocoding changes.

## 6. Minor (selected)
- **Dead code:** GenericReaderAction and GenericComplexReaderAction (fully commented out); `checkProductQualification`; `getGcpGroup()` no-op; `showMapOverview` no-op; SelectLayerInteractor unused.
- **Plug-ins:** they advertise `bil`/`bip` (only BSQ is read) and `img`/`dat`/`bin` (they clash with ENVI). The help text says a file filter is suggested, but none is installed.
- **AutoCloseOptionPane:** off-EDT title updates; a non-daemon thread that keeps sleeping 120 s; `equals("uninitializedValue")` instead of `JOptionPane.UNINITIALIZED_VALUE`.
- **Paths:** folder and product-set names are not checked, so `..\x` writes outside the project. `mkdir()` results are ignored.
- **ProjectTree:** `createTransferable` throws an NPE with nothing selected. A drop keeps a trailing `\r` on Windows.
- **Arrows:** `ArrowOverlay.getHead()`/`getTail()` are swapped. The arrow-head size depends on the sign of the direction (not rotation-invariant).
- **Palette:** `Palette.lookupColor` throws on a one-colour palette, and `STANDARD_MAPS` is a public mutable array.
- **Graph tooltips:** each graph is parsed twice per scan, so a bad graph shows two error dialogs, raised from the timer thread.

## 7. Fixes (2026-12-30)

Everything in sections 2 to 6 is fixed, except what is listed under "Still open". Nothing is committed.

### Generic readers (blockers 1-4)
- **`GenericBinaryParameters` (new)** holds width, height, bands, data type, header bytes and byte order.
  - `validate` checks positive sizes, a non-negative header, the complex types (int16/int32/float32/float64) and that the file is long enough.
  - Parameters come from a `<file>.properties` sidecar (keys `width`, `height`, `bands`, `dataType`, `headerBytes`, `byteOrder`) or from the dialog. The last values are saved in the preferences, byte order and type included. The default is little endian.
- **`GenericReader` rewritten.**
  - Offsets are long: `header + band·W·H·pixel + (y·W + x0)·pixel` (blockers 1-2).
  - One read per line span; a stepped read takes every step-th sample from the span.
  - Every type and byte order is handled through one `setElem`; uint32 uses `setElemUIntAt`.
  - Headless (GPT, the Read operator, tests) without a sidecar: an IOException naming the `.properties` file, not a 0×0 product. The dialog is shown only when the Desktop main frame is showing, on the EDT.
  - Only `<file>.xml` is loaded as metadata, with a warning when its size differs. Any `metadata.xml` in the folder used to be loaded.
  - SAMPLE_TYPE is set to COMPLEX or DETECTED.
- **`GenericComplexReader`** extends it: an i/q pair is 2 × the type (blocker 3; int32 read at half the offset). No shadowed fields (blocker 4): `close()` closes the stream. The i/q region is read once for both bands.
- **Dialogs.** `GenericBinaryDialog` holds both cases, with integer fields and a validation message against the file. `ComplexBinaryDialog` is gone.
- **`ImportParameterizedProductAction`.** Subset is off (it picked another reader); the plug-in's file filter is used; an already-open product is reported. The parameters are asked on the EDT; the read runs in a SwingWorker whose `done()` reports every failure. Cancel is no longer an error.
- **Deleted:** GenericReaderAction, GenericComplexReaderAction (commented out) and AutoCloseOptionPane (no caller).
- **Plug-ins:** extensions bin, bsq, img, ras, dat (no bil/bip: only BSQ is read).
- **Help:** ImportGenericBinary.html and ImportComplexGenericBinary.html (in sar-io) describe the sidecar, the defaults and multi-band BSQ.

### Projects (blockers 5-9)
- **Threading.**
  - The refresh is a `javax.swing.Timer` on the EDT, with a try/catch around each run; it is stopped on Close.
  - `notifyEvent` runs on the EDT; `ProjectsToolView.update` does too.
  - `loadProducts` tests the files in the background and adds them on the EDT (blockers 5-6).
- **Saving.**
  - Automatic saves write only the project file: UTF-8, through a temporary file and an atomic move (`ProjectXml`).
  - Paths inside the project are stored relative to it; links stay absolute.
  - The session is saved only by Save Project, so there are no repeated prompts.
  - `ProjectXml.load` reads from a file (paths with `#` and `%` work), without entity expansion.
- **Remove** (blocker 7).
  - In External Product Links it removes the link only.
  - In the project's own folders it deletes from disk: DIMAP with its `.data`, a product folder whole. An open product is refused, and a failed delete is reported and kept in the tree.
  - The confirmation text says which of the two it does.
- **Folders** (blocker 8).
  - Remove Folder on a physical folder deletes it on disk after a confirmation, and refuses when a product inside is open.
  - `ProjectSubFolder.renameTo` renames with the new name, refuses a collision, and moves the paths of the folder, its sub-folders and its files.
  - The `user` flag is read from the right attribute, onto the folder itself.
  - Names are checked (`ProjectXml.checkName`: no `..`, separators or reserved characters).
- **Product sets** (blocker 9).
  - `ProductSet.createNew` picks a free name.
  - `setName` no longer deletes; Save writes first and then removes the old file; OK asks before overwriting another set.
  - `ProductSetDialog.open(title, set, onSaved)` brings an open dialog of the same set to the front. The callback adds the set and refreshes (the dead IsOK branch).
  - An unreadable set is an error, not an empty set that OK would write over it.
- **Save Project As.**
  - In the same folder it writes a new project file.
  - In another folder it asks, copies the project folder (not its project and session files), writes the project file there and opens the copy.
  - A target inside the project is refused.
- **Load Project.** A parse error or a non-project root is reported before the open project is replaced. Malformed entries are skipped. Links whose product is missing are kept and shown as "(missing)".
- **Scan.**
  - `.SAFE`, `.SEN3` and `.ZARR` folders are one product.
  - `containsOwnFile` is a hash lookup.
  - Each graph is read once per scan; a bad graph shows in its tooltip instead of a dialog from the timer thread.
  - Files deleted outside the project are pruned and saved.
- **Imports.**
  - `ProductIO.writeProduct` runs in a background worker, and every product read is disposed.
  - Errors are collected and reported once in `done()`; the tree is refreshed when the import ends.
  - A null reader or plug-in is guarded. `ImportFileList` stops when New Project is cancelled.
- **Tree.**
  - The expansion state is kept (everything is expanded the first time only).
  - `createTransferable` has a null guard.
  - A drop splits on `\r?\n`, opens one dialog for all its files, and returns false when nothing was imported.
- **New Project** uses a save dialog and checks for an existing project before it makes the folder.
- **Help:** ProjectView.html. The first sentence is fixed, and it explains Remove, Remove Folder, relative paths, Save As and the session.

### Map tools (blockers 10-12)
- **NorthArrowComponent.**
  - The fallback takes the tail's geo position again (blocker 10).
  - A null or NaN head, tail or centre gives no arrow instead of an arrow to (0,0).
  - The length is measured from the tail.
- **ScaleComponent.**
  - The 500 km mark is at 500 km (blocker 11).
  - A corner off the geocoding gives no scale.
  - The marks are shown only in order, and only when valid.
  - Colour and stroke are restored after drawing.
- **LookDirectionComponent** (blocker 12).
  - In radar geometry the arrows go from near to far range, from the incident_angle grid (or incidence_near/far).
  - Pass × antenna is used only for map-projected (CrsGeoCoding) images.
  - A product without abstracted metadata has no arrows and is left unchanged.
  - A vertical direction works (unit vector); failures are logged.
- **MapToolsLayer.**
  - The options are plain Boolean properties of the layer configuration, so they are saved with a session. A configuration without them gets the defaults.
  - A change writes the configuration and fires `fireLayerDataChanged`.
  - One parent listener, which reacts only to the layer's own removal.
  - The layer needs a raster; `renderLayer` no longer gates on the scene geocoding (the logo needs none).
- **MapToolsLayerSource** uses the wizard's view.
- **LogoComponent:** no NPE without an icon; the scale is the length of the transformed x axis.
- **ArrowOverlay:** head and tail are no longer swapped; the head size comes from the length; colour and stroke are restored.
- **Deleted:** CompassComponent and LatLonGridComponent, along with the lat/lon grid and map overview options.
- **Palette:** a one-colour palette works, NaN maps to the start colour, and the colours are copied. `getStandardMaps()` returns a copy.
- **SelectLayerInteractor:** a null view is guarded.
- **Preferences:** the file-cache check box says it applies after a restart.

### Tests (41 in microwavetbx-rcp, 35 new; all pass)
- **TestGenericReader (10):**
  - multi-band offsets; every type × byte order; uint32;
  - complex int16, int32 and float32; stepped reads;
  - validation; `close()` releasing the file;
  - the headless `.properties` path, and its type check;
  - offsets past 2 GB (a 2.4 GB sparse file).
- **TestProjectFiles (13):**
  - rename moves the folder and its files; a rename collision is refused; path-like names are refused;
  - folders round-trip with the user flag and relative paths, and a moved project resolves; a missing link is kept;
  - malformed entries are skipped;
  - UTF-8, `#`, `%` and non-ASCII paths, with no temporary file left; an invalid project file is an error;
  - a new product set gets a free name; rename deletes the old set only once saved; an unreadable set is an error;
  - deleting DIMAP with `.data`, and without it;
  - only physical folders delete from disk;
  - Save As copies the folder without the project and session files.
- **TestProject (+1):** Close stops the timer, and a project opens again. tearDown closes the project (the timer leaked).
- **TestMapToolsComponents (8):**
  - the 500 km mark, finer images, no geocoding;
  - near → far range for both incidence directions;
  - map pass × antenna; no metadata is added to a non-SAR product;
  - a vertical look direction;
  - the one-colour palette, and that its colours are copied.
- **TestMapToolsLayer (3):** the options are configuration Booleans; a change updates the configuration, adds the component and fires the event; defaults without the options; one listener per parent, removed with the layer.

`check_javahelp`: 0 errors. `gen_params --check`: 0 problems.

### Still open
- **North arrow fallback branch:** untested. No geocoding in the tests returns NaN for the corner meridian, so a stub GeoCoding would be needed.
- **No Swing tests.** These are checked by reading only:
  - the dialogs (GenericBinaryDialog, ProductSetDialog);
  - ProjectTree drops and expansion;
  - Save Project As end to end.
- **Projects scan:** still a full recursive listing every 5 s. A WatchService would avoid it.
- **External Product Links** still grow with every product opened.
- **Map tools allocations:** each paint still allocates a converter and arrays, and each option toggle rebuilds every component.
- **SelectLayerInteractor:** kept, though nothing in this module uses it.
