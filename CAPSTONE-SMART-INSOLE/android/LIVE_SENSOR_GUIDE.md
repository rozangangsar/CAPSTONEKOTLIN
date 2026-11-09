# Live capacitive sensor display

## Current contract update

Common timeline30Hz, ML public input60x28/stride15. Old test network keeps its
200x28 tensor through an explicit60->200 adapter, before original normalization;
it has NOT been retrained for capacitive sensors. See asset metadata fields
networkInputLength/trainingSamplingRate/inputAdapter and shared operating guide
C:/esp/smart_insole_rtos/DATA_COLLECTION_30HZ.md. Per-side packet counts are saved
at stop. Single-foot recordings are valid engineering trials; bilateral ML waits.
The old100Hz timeline description below is historical.

Home now shows per-foot live packets even while bilateral sync is LOST or only
one foot is connected. Missing/stale (>750ms) packets hide current numeric values
and clear the plotted live trace. Display publishes at10Hz; source rate remains
firmware-defined (currently30Hz). There is no simulated live data.

Select Left/Right insole, then a sensor row to view its last5s trend. Buffers are
bounded to180 points/foot and5s. Heatmap positions follow SensorLayout.kt; left
uses the unmirrored reference for LEFT and mirrors it for RIGHT, corrected after
operator verification of the displayed outlines. Sensor marker positions follow
the same visual transform; packet order, channel identities and values are unchanged.
Heat intensity uses the current per-foot peak with floor120 sensor units, with
numeric scale described on screen; values are relative ESP baseline-adjusted
counts, not kPa, calibrated force or FDC raw28-bit counts. The BLE V1 payload
does not transmit raw FDC or amplitude flags. Display cannot certify quality
that the device does not send.

Wire index order is unchanged:
0=A0 heel;1=A1 midfoot centre;2=A2 distal lateral forefoot;
3=A3 midfoot near heel;4=B0 medial forefoot base;5=B1 distal medial forefoot;
6=B2 lateral forefoot base;7=B3 midfoot near forefoot.
Contact FSM now uses heel0, midfoot1/3/7, forefoot2/4/5/6. No separate toe region
is assumed for8-channel packets. Four-channel legacy behavior is preserved.

Current8-channel firmware's BMI160 wire order gyroXYZ/accelXYZ is converted to
canonical accelXYZ/gyroXYZ in BLE decoding. This matches actual firmware read
registers0x0C..17, although the old protocol prose claimed accel-first. Legacy
four-channel behavior is preserved; future protocols should version this.

Record accepts one live foot. Stop and save closes:
- received_packets.csv: actual received packets, side,seq,device and Android
  receive timestamps,8 sensor columns,6 canonical IMU columns,label.
- synchronized_frames.csv: existing bilateral synchronized stream, if produced.
  Sensor columns now contain mapped/interpolated frame values rather than the
  nearest raw packet values; legacy fsr column names retained for compatibility.
- metadata.json: subject/session/label/notes,source30Hz vs timeline100Hz, units
  and electrical/anatomical mapping for every channel.

Export CSV + metadata shares a ZIP using a FileProvider limited to cached dataset
exports. Latest saved dataset can be exported through the Record tab. No model
training or fake predictions added. ML still requires valid bilateral data and
walking detection. The installed functional-test model remains labelled as such;
retraining for this capacitive layout/source rate is outstanding.100Hz timeline
is resampled, not100 independently measured samples/s.

Existing DeepSeek edits were preserved. No ESP/laptop code changed in this task.
