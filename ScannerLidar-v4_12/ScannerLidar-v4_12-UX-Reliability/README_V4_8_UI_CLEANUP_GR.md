# ScannerLidar Android v4.8 — UI Cleanup

Η v4.8 βασίζεται στη v4.7 Pose Timebase Fix και αλλάζει μόνο το Android UI/rendering layer. Δεν αλλάζει ESP32 firmware, UDP packet format, Time Sync, ARCore fusion, IMU tracking ή LiDAR scan matching.

## Κύριες αλλαγές

### 1. Νέο SETUP
Το παλιό ενιαίο settings sheet αντικαταστάθηκε από τρεις καθαρές καρτέλες:
- **SCANNER**: physical mount, Visual LiDAR Calibration, advanced extrinsic parameters.
- **DISPLAY**: point color, point size, grid/cursor/live scan/LiDAR plane/axes, HUD auto-hide.
- **SYSTEM**: connection/tracking status και ένα κλειστό **ADVANCED** για IP, UDP port, protocol, Demo, custom packet format, manual resync και About.

### 2. Καθαρό main toolbar
Η κάτω μπάρα έχει πλέον μόνο έξι actions:
- SCAN / STOP
- RESET
- VIEW
- CLEAR
- EXPORT
- SETUP

Τα HW/Demo, DOT size και duplicate STATS αφαιρέθηκαν από την καθημερινή toolbar. Παραμένουν διαθέσιμα εκεί που έχουν νόημα.

### 3. VIEW menu
Το VIEW ανοίγει καθαρό selector αντί να κάνει cyclic αλλαγή χωρίς προεπισκόπηση. Υποστηρίζονται όλα τα υπάρχοντα PointColorScheme modes.

### 4. Compact HUD
Το normal HUD δείχνει μόνο:
- total points
- localization mode
- floor/wall/ceiling count

Με **DETAILS** εμφανίζονται UDP, sync, IMU, LiDAR odometry, confidence/RMSE, pose/attitude και ARCore failure reason. Τα πλήρη map statistics ανοίγουν από εκεί.

### 5. Μικρότερο tracking status
Το μεγάλο `TRACKING READY / RELOCALIZING / WAITING` pill έγινε μικρό `TRACKING / RELOCALIZING` indicator.

### 6. Display-only overlay switches
Νέα AppConfig flags:
- showFloorGrid
- showScannerCursor
- showLiveScan
- showLidarPlane
- showCoordinateAxes

Δεν αλλάζουν map geometry ή localization.

### 7. LiDAR plane diagnostic ring
Προστέθηκε προαιρετικό orange ring που ακολουθεί το phone quaternion και τα LiDAR extrinsics, ώστε να φαίνεται ο φυσικός προσανατολισμός του scan plane.

### 8. Floor grid
Το grid χρησιμοποιεί το `detectedFloorY` όταν είναι διαθέσιμο, αντί να βρίσκεται πάντα αυθαίρετα στο Y=0.

### 9. Surface Type colors
- Floor: green
- Wall: cyan
- Ceiling: magenta
- Other horizontal: amber
- Unknown: gray

## Αρχεία που αλλάζουν
- `app/src/main/java/com/example/model/LidarModels.kt`
- `app/src/main/java/com/example/ui/SlamViewModel.kt`
- `app/src/main/java/com/example/ui/SlamHudUi.kt`
- `app/src/main/java/com/example/ui/Lidar3DViewport.kt`
- **NEW:** `app/src/main/java/com/example/ui/SettingsV48.kt`
- `app/build.gradle.kts` (versionCode/versionName μόνο)

## Build
Στο Android Studio:
1. Build → Clean Project
2. Build → Rebuild Project
3. Install στο κινητό

Η έκδοση έχει `versionName = 4.8.0`.
