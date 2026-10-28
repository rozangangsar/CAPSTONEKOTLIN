# Smart Insole Android

## Direction

Bright blue product UI matched to CAPSTONE-Komputer localhost. A researcher uses
the phone beside a walking participant in a bright lab. Short Indonesian labels;
the sensor map and timeline are the main content, not diagnostics or marketing copy.

## Sources

- CAPSTONE-Komputer/DESIGN.md and its inspected Awwwards UI Design references:
  Nova Dental for deliberate sans/serif hierarchy; Smithsonian for content hierarchy.
- mbugm-website: Plus Jakarta Sans for body/controls and Fraunces for page titles.
- SensorLayout.kt remains the authority for the eight physical/electrical channels.

## Palette and shape

Blue #2465E8, ink #173451, paper #EDF4FE, surface #FBFDFF, muted #61738A,
teal #117B75. Fixed shared 0..1200 response-count heat scale, not physical force.
Native Material controls with 8..18dp shapes, 48dp interactive target minimum.
Fonts are bundled TTF from the official Google Fonts repo with OFL licenses.
Only headings use Fraunces; real measurements and controls use Jakarta.

## Screens

Sensor: paired footprints, shared legend, channel selector, two-foot time series,
pause control and collapsible numeric/IMU/connection details.
Calibration: exactly two actions (pressure response tare / stationary gyro bias),
progress and contextual feedback. No redundant check/reset buttons.
Record: subject, activity, optional notes, timer, start/stop-and-analyze and ZIP.
Results: post-record CNN summary, probability timeline, numeric window detail,
session history with reanalysis/export. No invented clinical metrics.

## Data integrity and accessibility

Raw BLE values never change. Missing channels are absent, not measured zero.
Calibration and inference provenance are explicit in metadata. The legacy CNN
still uses its original input and normalization, excluding new host filtering.
Connection labels accompany colors; channel controls expose selected state;
heatmaps/charts have accessible descriptions plus numeric alternatives.
Short instructions stay visible; technical caveats use progressive disclosure.

## Brand mark

The header uses ic_insole_brand.xml, derived from the original launcher insole/S/plus artwork without launcher padding. Full-color indigo/teal artwork remains untinted. The launcher itself is unchanged. The matching laptop sidebar uses its white cutout variant.
