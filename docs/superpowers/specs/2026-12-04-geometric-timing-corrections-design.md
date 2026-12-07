# Geometric timing corrections: one model for every geocoder

Status: proposed (2026-12-04). Owner: microwave-toolbox. Validation: snap-validation CR cases.

## 1. Problem

A SAR geocoder maps a ground point to the image line and sample where its echo was recorded. In
a pure geometric model that is the zero-Doppler time and the geometric slant range. The recorded
echo differs from it by several timing terms:

| Term | Size (Sentinel-1 IW) | Acts on |
|---|---|---|
| Dry troposphere | 2.3 m zenith, ~2.8-3.1 m slant, 4-5 m ground range | range |
| Wet troposphere | 0.05-0.3 m zenith | range |
| Ionosphere (C-band) | 0.1-1 m slant | range |
| Bistatic residual | up to ~0.5 ms per sub-swath (~3.5 m) | azimuth |
| Solid Earth tide | up to ~0.3 m vertical, ~0.1 m horizontal | ground point |

SNAP models these per operator, with separate parameters, defaults and semantics:

| Operator | Bistatic residual | Dry troposphere | Solid Earth tide |
|---|---|---|---|
| Terrain-Correction, `getPosition` | yes | `applyAPDCorrection`, default off, moves the sampling position | no |
| Terrain-Correction, tile path (`SARPosition`) | yes | **no** | no |
| Terrain-Flattening | yes | `applyAPDCorrection`, default off | no |
| GSLC-Terrain-Correction | yes | `applyTroposphericCorrection`, default off, **output phase only: the sampling position is not moved** | `applySolidEarthTide` |
| SAR-Simulation, SARSim-Terrain-Correction, Geolocation-Grid geocoding, Update-Geo-Reference | yes | no | no |
| DEM-Assisted Coregistration (`SARPosition` without `setBistaticCorrection`), Back-Geocoding | **no** | no | no |
| S1 ETAD correction | resamples ETAD layers (troposphere, ionosphere, bistatic, SET, Doppler) into the pixels; flags `etad_geometry_applied`, `etad_azimuth_applied`, `etad_phase_applied` | | |

The model code is shared: `SARGeocoding.computeAtmosphericPathDelay`, `S1BistaticCorrection`,
`SolidEarthTide`. What is not shared is the decision of which terms apply and how they are applied.
Consequences:

- The geolocation error depends on the operator and its options. With defaults, every
  terrain-corrected Sentinel-1 product is off by the dry delay. snap-validation (2026-12-04,
  thresholds.md M22) measured +4.6 m (Rosamond) and +6.5 m (Surat) across-track. With
  `applyAPDCorrection` on, this drops to +1.7 m at both sites, and grd_tc passes the 3 m ALE
  budget.
- The same option name means different things. GSLC's tropospheric correction leaves the
  sampling position uncorrected, so a GSLC product keeps the dry-delay geolocation error even
  with it on.
- Adding a term means changing every geocoder. Each ETAD-style "already applied" flag must be
  checked in each of them.
- The Terrain-Correction tile path silently skips a term that its `getPosition` path applies.

## 2. Decision

**One shared timing-correction model, called by every geocoder at the one point where it
already applies the bistatic term. Plus an optional estimation operator that writes delay grids
into the product. It never resamples.**

Rejected alternatives:

- **An atmospheric-correction operator that resamples the image before geocoding.** The delay is
  a property of the geometry, not of the pixel values. Correcting it upstream means resampling
  the SLC in range, which smooths the data and alters the phase. It also needs one "applied" flag
  per term, checked by every downstream geocoder. ETAD already shows the cost (three flags,
  special cases in five geocoders). Calibration is radiometric and needs no timing correction at
  all.
- **Status quo: each operator calls the models its own way.** This is the inconsistency listed
  in §1.

## 3. Design

### 3.1 `TimingCorrections` (sar-commons)

An immutable object built once per operator in `initialize()` from the source product, like
`S1BistaticCorrection.createForGeocoding`:

```java
TimingCorrections tc = TimingCorrections.forGeocoding(sourceProduct, requested, operatorName);
// per ground point, after the zero-Doppler solve:
tc.apply(point);   // point: earthPoint (ECEF), sensorPos, lat, height, zeroDopplerTime, slantRange
// point.zeroDopplerTime += azimuth terms; point.slantRange += range terms; earthPoint += SET
```

- **Terms:** `BISTATIC` (Sentinel-1 residual, or full R/c when the product has no bulk
  correction, as `azimuthTimeOffsetDays` does now), `TROPO_DRY`, `TROPO_WET`, `IONO`,
  `SOLID_EARTH_TIDE`.
- **Order:** apply `SOLID_EARTH_TIDE` to the ground point, then the azimuth terms (with the slant
  range recomputed), then the range terms. This is the order `RangeDopplerGeocodingOp.getPosition`
  uses now.
- **Sources:** `TROPO_DRY` uses the standard-atmosphere Saastamoinen model, i.e. the current
  `computeAtmosphericPathDelay`. `TROPO_WET` and `IONO` come from delay grids when the product
  holds them (§3.3); without grids they are not applied, and a warning is logged once.
- **Reporting:** `describe()` returns the applied terms and their sources. Each geocoder writes
  this into its target's abstracted metadata (§3.2) and logs it once.

### 3.2 Metadata: what is in the pixels

A new abstracted-metadata element `Timing_Corrections` records, per term, `applied_to_pixels`
(the image was resampled with it, e.g. by ETAD) and `applied_in_geocoding` (a geocoder used it).
`forGeocoding` skips every term with `applied_to_pixels = 1`. So no geocoder checks ETAD flags
itself:

- **ETAD:** `S1ETADCorrectionOp` writes `applied_to_pixels` for the layers it resampled. The
  existing `etad_*_applied` attributes stay for compatibility, and `forGeocoding` also reads
  them on older products.
- **TOPSAR-Split, Deburst, Merge** keep the element, as they now keep `Bistatic_Correction`.

### 3.3 Optional estimation operator (later phase)

An `Atmospheric-Delay-Estimation` operator. Input: the product, plus weather data (ERA5 or GACOS
for the wet troposphere) and/or a GNSS ionosphere map (IONEX). Output: the same product with
`tropo_wet_delay` and `iono_delay` tie-point grids (one-way slant metres, over azimuth time and
slant range). Pixels are not changed. `TimingCorrections` interpolates the grids when it finds
them.

The existing interferogram-phase operators (`EmpiricalTropoCorrection`,
`IonosphericCorrection`) stay as they are. They correct the differential phase screen of an
interferogram, which is a different quantity from the absolute timing delay. Later they can read
the same grids.

### 3.4 Geocoder changes

Each geocoder replaces its bistatic, troposphere and solid-Earth-tide code with one
`tc.apply(point)`:

- **`RangeDopplerGeocodingOp.getPosition`** and **`SARPosition.getPosition`**: the same object,
  passed in by `setTimingCorrections`, so both Terrain-Correction paths agree.
- **`TerrainFlatteningOp`**, **`SARSimulationOp`**, **`SARSimTerrainCorrectionOp`**,
  **`GeolocationGridGeocodingOp`**, **`UpdateGeoRefOp`**: the same call.
- **`GSLCGeocodingOp`**: the range terms move the sampling position as well as the modelled phase
  (behaviour change). A phase-only option, if still wanted, becomes an explicit
  `timingCorrectionsMode = geolocation | phase_only`.
- **`DEMAssistedCoregistrationOp`** and **`BackGeocodingOp`**: both dates get the same object
  type. Absolute terms that are equal on both dates cancel. The per-sub-swath bistatic constants
  differ between datatakes only when their PRF or rank differs, so applying the model to both
  dates is correct and costs nothing.

**User parameter.** It replaces `applyAPDCorrection` and `applyTroposphericCorrection`; the old
names stay as aliases for one release, mapping to the new list:

```
@Parameter timingCorrections: "Default" | "None" | comma list of BISTATIC,TROPO_DRY,TROPO_WET,IONO,SOLID_EARTH_TIDE
```

### 3.5 Defaults

- **Phase 1** keeps today's behaviour: Default = BISTATIC, plus whatever the old parameters
  selected.
- **Phase 2**, after snap-validation confirms it: Default = BISTATIC + TROPO_DRY for products
  with a bulk bistatic flag (Sentinel-1), and TROPO_DRY for the other missions, subject to a check
  per mission of whether its processor already corrects the troposphere (TerraSAR-X annotates
  it; check before enabling).
  - This is a product change: terrain-corrected outputs move by 4-6 m in range. Release notes
    must say so.

## 4. Validation (snap-validation)

| Phase | Evidence required |
|---|---|
| 1 refactor | CR cases unchanged to 1e-6 m with equal settings (grd_tc with APD, calibration, gslc_cr_etad); tops_insar / gslc metrics unchanged; Java unit tests on both TC paths (getPosition vs SARPosition give the same indices for the same corrections) |
| 1 GSLC semantics | gslc_cr_etad and a new GSLC CR case without ETAD: across-track bias drops by the dry delay |
| 1 calibration | calibration_rosamond_slc / surat_slc projection graphs get TROPO_DRY: SLC range 3.40 / 3.75 m to ~0.5 / ~1.0 m |
| 2 defaults | all CR cases with default parameters equal the explicit-TROPO_DRY runs; release note |
| 3 grids | Surat across-track residual (+1.7 m) drops with ERA5 wet delay + IONEX |

## 5. Phases

1. `TimingCorrections` + metadata element; all geocoders migrated; Terrain-Correction tile path
   fixed; GSLC range terms move the sampling position; old parameters as aliases. No default
   change.
2. TROPO_DRY on by default for Sentinel-1 (and missions confirmed in §3.5).
3. `Atmospheric-Delay-Estimation` operator (ERA5/GACOS, IONEX), and the interferogram-phase
   operators reading its grids.

## 6. Open questions

- Which non-Sentinel-1 processors already correct the troposphere (TerraSAR-X/TanDEM-X, ICEYE,
  Capella, Umbra, NISAR, BIOMASS)? A wrong default double-corrects.
- Should GSLC's phase-only mode survive? It exists for InSAR stacks where only the differential
  phase matters; with both dates corrected the same way it may be unnecessary.
- ETAD products without `etad_*_applied` (written by SNAP versions before 2026-11): treat as "not
  applied", as now?
- Wet delay without weather data: apply a climatological wet term (~0.1 m) or nothing? Proposed:
  nothing, with the residual documented.
