# microwavetbx-rcp: adversarial review, round 2 (2026-12-30)

Round 2 reviews the round-1 fixes (see `microwavetbx-rcp-2026-12-30.md` §7), which are still uncommitted. Three reviewers ran in parallel: the generic readers, the Projects tool view, and the map tools with the other layers. I checked every blocker and every major marked ✔ against the source myself. Paths are relative to `microwavetbx-rcp/src/main/java/eu/esa/microwave/`.

Most round-1 fixes hold and can be reached:
- BSQ offsets, offsets in long, the complex pair size, the step mapping, close/dispose, the headless error;
- timer, Remove semantics, rename, the user flag, product sets, the atomic save;
- the 500 km mark, near→far look direction, options as configuration Booleans, the palette.

The failures are listed below.

## 1. Verdict

| Unit | Ready | Top reason |
|---|---|---|
| GenericReader / GenericComplexReader | no | Ignores the ProductSubsetDef while the base class applies its offsets: subset reads return shifted data |
| GenericBinaryParameters | no | Accepts int64/uint64 (they fail per tile); complex `bands` enters the size check |
| GenericBinaryDialog | no | The "integer-only" fields accept "1,000" as 1 and wrap values over 2³¹ |
| Reader plug-ins, ImportParameterizedProductAction | yes | Help drift only |
| Project | no | Session restore changes the tree off the EDT; legacy or absolute paths in physical folders can delete outside the project |
| ProjectXml | no | Stored paths not confined; `save` recreates a deleted project folder |
| ProjectSubFolder | no | The physical flag is not stored, so a root user folder becomes a link folder after a reload |
| ProductSetDialog | no | A drop onto a set whose dialog is open is lost |
| ProjectFile, ProductSet, ProjectTree, ProjectsToolView, actions | yes | Minor issues |
| MapToolsLayer / MapToolsOptions | no | Option changes on the auto-created layer are not saved with the session |
| LookDirectionComponent / GraphicShape | no | `GraphicShape.drawArrow` sizes the head from the x extent: left and vertical arrows get a 5 px head |
| InfoComponent | no | Adds abstracted metadata to non-SAR products (no UI turns it on) |
| NorthArrow, Scale, Logo, ArrowOverlay, Palette, ScreenPixelConverter, SelectLayerInteractor, preferences | yes | Minor issues |

## 2. Blockers
1. ✔ **Subset reads are shifted.**
   - `GenericReader.readProductNodesImpl` never reads `getSubsetDef()` and always builds a full W×H product.
   - `AbstractProductReader.readBandRasterData` (snap-core :293-307) still adds the subset region and sub-sampling to every read.
   - Reached from the Read operator with `pixelRegion`/`geometryRegion` (Graph Builder, gpt) and from File > Open Product with the Generic filter plus the Advanced subset.
   - Fix: honour the subset, or refuse it with an IOException.
2. ✔ **The dialog parses partial integers.**
   - `GenericBinaryDialog.integerField` uses `NumberFormat` with `setParseIntegerOnly`, and `commitEdit` accepts a partial parse.
   - The reviewer's probe gave: "1.5"→1, "1,000"→1, "12abc"→12, "5000000000"→705032704 (after `intValue()`).
3. ✔ **Session restore changes the project off the EDT.**
   - `OpenSessionAction`'s worker runs `Session.restore`, which calls `productManager.addProduct` (Session.java:329) inside `doInBackground`.
   - `Project`'s listener (:243-245) then runs `addProductLink` → `refreshProjectTree`/`addFile` on that thread, while the timer and the tree read the same lists.
4. ✔ **Paths in physical folders are not confined.**
   - `ProjectXml.fromStoredPath` returns absolute paths unchanged and keeps `..`.
   - A project copied with Explorer whose XML has absolute paths (every project before today) lists the original's products in the copy's folders, and Remove deletes them.

## 3. Majors
- **Generic readers:**
  - ✔ `SAMPLE_TYPE`, `PRODUCT` and `PRODUCT_TYPE` are set before `AbstractMetadataIO.Load`, which overwrites them (GenericReader:208-215).
  - int64/uint64 pass `parseDataType`/`validate` and then throw in `setElem` for every tile.
- **Projects:**
  - ✔ `ProjectXml.save` calls `Files.createDirectories`, so a project folder deleted outside SNAP is recreated on the next tick or on Close.
  - `deleteFolder` checks only the open products shown in the tree, then deletes everything on disk.
  - ✔ Root-level user folders are physical but never scanned, and the physical flag is not in `toXML`.
  - Heavy scanning on the EDT every 5 s: non-product files are probed with `isValidProduct` on every tick, symlinks are followed, and `addProductLink` rescans on every product open.
  - Save Project As copies into the chosen folder itself (merging into a non-empty folder), not into a new sub-folder.
  - Import writes over an existing or open product without asking.
  - Rename of a physical folder does not check for open products.
  - ✔ `ProductSetDialog.open` only brings an open dialog to the front; the products `ProductSet.AddProducts` added to its copy are lost.
- **Map tools:**
  - ✔ `MapToolsOptions.writeTo` skips keys without a property. The layer `ProductSceneView.addDefaultLayers` creates has only `raster`, so its options are not saved. The test `aConfigurationWithoutOptionsHasTheDefaults` asserts exactly that.
  - ✔ `GraphicShape.drawArrow`:35 `Math.max(5, (int) ((x2 - x) * 0.1))`: the round-1 ArrowOverlay bug, in the arrows LookDirection draws.

## 4. Minors (selected)
- **Generic readers:**
  - The "99999 x 99999" size warning when the XML has no size; the Load result is ignored.
  - `close()` is unsynchronized against `readRegion`.
  - The read volume grows with stepX.
  - `isDesktopRunning` builds a SnapApp outside NetBeans.
  - Cancel through Open Product shows an error.
  - Misspelled sidecar keys are ignored; `parseByteOrder` is a prefix match; one try block covers both preferences.
  - Help: "not used by File > Open Product" is wrong, and the defaults are not listed.
- **Projects:**
  - A link-loss race when the timer ticks inside `executeWithBlocking`.
  - Error dialogs stack on an unwritable project.
  - Deletes run synchronously on the EDT.
  - Save As leftovers (root label, session).
  - A new folder named like an existing file.
  - `checkName` accepts the Windows reserved names; the DTD is fetched.
  - A case-only rename is refused.
  - Product sets store absolute paths.
  - Product-set dialogs are never disposed.
  - Expansion is lost after Load over an open project.
  - `TestProject` writes into the real application data folder.
- **Map tools:**
  - Moving the layer counts as its removal.
  - The "shown" preference is not set by the wizard or by a restore.
  - A component constructor exception stops the view from opening.
  - The `components` list is changed during rendering.
  - The `INFO` option has no check box.
  - Old sessions with an `options` element fail to restore the layer.
  - The MapToolsLayerSource comment is wrong and its fallback has no null check.
  - The north arrow fallback is narrow and untested; the margin comes from the diagonal.
  - Scale: no `x > start` check; not rotation-aware.
  - Look direction: CrsGeoCoding is too narrow a test for map-projected; no SAR check; FINE logging.
  - The logo is scaled twice on HiDPI, and its Graphics2D is never disposed.
  - GraphicShape and InfoComponent do not restore colour and font.
  - SelectLayerInteractor is unused.

## 5. Testing gaps
- **Generic readers:** subset reads; dialog parsing; XML metadata load; int8 and float64 complex; band offset > 2 GB; rejected types; sidecar defaults and misspellings; preferences round trip; concurrent i/q and close during a read; the Intensity band.
- **Projects:**
  - `productAdded` off the EDT;
  - the confinement of stored paths;
  - `deleteFolder`/`removeFile`/rename refusing an open product, including one not in the tree;
  - the physical flag round trip;
  - Save As cases;
  - LoadProject error paths (needs `loadProducts` headless);
  - Close with the project folder deleted;
  - ProductSetDialog de-duplication and drop;
  - import overwrite;
  - `TestProject` in a temporary folder.
- **Map tools:**
  - options on a raster-only configuration;
  - a real session DOM round trip, old `options` included;
  - the north arrow fallback;
  - scale NaN and order;
  - the `incidence_near/far` fallback;
  - arrow head size in every direction;
  - a `renderLayer` smoke test on a BufferedImage.

## 6. Fixes (2026-12-30)

All 4 blockers and all majors are fixed, along with most minors. Nothing is committed.

**Generic readers**
- **Subsets (blocker 1).** A subset (region, sub-sampling, band subset or polygon) is read by a second reader of the full image, cut by `ProductSubsetBuilder`, which owns and disposes it.
  - snap-core itself refuses a pixel region together with sub-sampling (`PixelSubsetRegion.validateDefaultSize` against the sub-sampled size), for every reader. That combination stays unsupported.
- **Dialog (blocker 2).** Plain text fields, parsed whole with `parseWhole(label, text, min, max)`: no separators or fractions, range checked before the cast.
- **XML metadata.** `PRODUCT`, `PRODUCT_TYPE`, `SAMPLE_TYPE` and the size are set after the load. An unreadable XML is logged as a warning. 99999 is not reported as a size.
- **Parameters.**
  - Only int8 … float64 are accepted, in the sidecar and in `validate`.
  - An unknown (or wrongly cased) sidecar key is an error.
  - The byte order must be little or big (with or without `_endian`).
  - Complex data ignores `bands`.
  - Preferences read the type and the byte order separately.
- **Reader.** `close()` takes the reader's lock. `isDesktopRunning` looks SnapApp up instead of making one, and catches LinkageError.
- **Help.** The File > Open Product filter, subsets, the sidecar defaults and the key rules.

**Projects**
- **Session restore (blocker 3).** The product manager listener runs its work with `invokeLater`.
- **Confined paths (blocker 4).**
  - `ProjectXml.confine` keeps a file of a physical folder only if it lies below that folder. A legacy absolute path into the same layout elsewhere (the original of a copy) is moved to the same place in this project; anything else is skipped with a warning.
  - `fromStoredPath` normalises `..`.
- **Folders.**
  - The physical flag is stored (`physical="true"`) and read before the files.
  - Every physical root folder is scanned, the user's own included.
  - A new folder may not take the name of an existing file.
- **Missing project folder.** `ProjectXml.save` no longer creates folders. A missing project folder closes the project with a message.
- **Open products.** Remove Folder and Rename refuse when any open product lies below the folder on disk.
- **Scan.**
  - Files found not to be products are remembered with their modification time, so they are not probed every 5 s.
  - Symbolic links and junctions are not followed.
  - `addProductLink` scans only for a product inside the project.
- **Save Project As** copies into a new folder named after the project, which must not exist or be empty. A failed copy is removed.
- **Import** refuses to write over an existing DIMAP (Import and Import Subset).
- **Load Project.** The timer is stopped while the products are checked. The worker's result is read. The file is saved after the load.
- **ProductSetDialog.** A drop onto a set whose dialog is open goes into that dialog. Hidden dialogs are disposed. The public constructor that bypassed the registry is removed.
- **Product sets** store paths relative to the project (the folder above the set's folder).
- **Tree.** The expansion state is reset for another project.
- **Names and XML.** `checkName` refuses Windows reserved names. External DTDs are not loaded.
- **Help.** ProjectView.html covers confinement, Save As into a new folder, the closed project and the import rule.

**Map tools**
- **Options.** `MapToolsOptions.writeTo` adds the missing Boolean properties, so the options of a view's own layer are saved with the session.
- **GraphicShape.** The arrow head is a tenth of the length (`headSize`), not of the x extent.
- **MapToolsLayer.**
  - The components are an immutable list, replaced whole.
  - A component whose constructor throws is left out and logged; the view still opens.
  - A removal counts only when the layer is still out after the event (Move Up/Down add it back).
- **MapToolsLayerSource** has a null guard, and calls `setVisible(true)` after adding the layer.
- **LookDirection.**
  - North up for CrsGeoCoding, or for terrain-corrected products.
  - An unusable list falls back to the edge arrows.
  - Failures are logged as warnings.
- **InfoComponent** returns no info without abstracted metadata, and restores the font and colour. Its check box is shown.
- **Scale.** Marks must lie right of the start.
- **NorthArrow** takes its margin from the shorter side.
- **Logo.** The Graphics2D is disposed.

**Tests:** 55 in microwavetbx-rcp, all passing; 14 are new this round.
- **TestGenericReader:**
  - a region with a band subset, and sub-sampling;
  - the XML keeping the sample type;
  - int64, misspelled-key and byte-order refusals;
  - complex `bands` ignored;
  - the preferences round trip;
  - dialog numbers;
  - int8, and float64 complex.
- **TestProjectFiles:** confinement and legacy re-basing; the physical flag round trip; a save into a missing folder failing; Windows reserved names.
- **TestProject:** now uses a temporary folder.
- **TestMapToolsLayer:** options written into a raster-only configuration; Move keeps the listener.
- **TestMapToolsComponents:** terrain-corrected look direction; the list fallback; info without metadata.
- **TestGraphicShape:** head size in every direction.

`check_javahelp` reports 0 errors; `gen_params --check` reports 0 problems.

**Still open**
- **Generic reader:** region plus sub-sampling (snap-core). Cancel in the dialog shows "Import cancelled" as an error when it comes through Open Product.
- **Projects:**
  - The scan is cheaper but still runs on the EDT. A WatchService or a background scan would remove it.
  - Deletes run on the EDT.
  - Save As in the same folder keeps the old root label until the next refresh.
  - The `ProductSet` constructor's `checkName` can throw for odd file names on Linux.
  - No test drives the off-EDT listener, Save As or LoadProject end to end (they need SnapApp and dialogs).
- **Map tools:**
  - Sessions written before today with an `options` element.
  - The scale on a rotated view.
  - The logo on HiDPI.
  - Colours left changed by GraphicShape's other helpers.
  - The north arrow fallback is still untested.
  - SelectLayerInteractor is unused.
