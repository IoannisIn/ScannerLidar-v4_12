# ScannerLidar v4.9 — Guided Scanner Calibration

Η v4.9 βασίζεται στην v4.8 UI Cleanup και δεν αλλάζει ESP32 firmware, UDP protocol, Time Sync, ARCore pose fusion ή LiDAR scan matching.

## Στόχος

Η βαθμονόμηση είναι πλέον ειδικά σχεδιασμένη για τη φυσική κατασκευή του scanner:

- Delta‑2G στην πλάτη του κινητού
- κατακόρυφο scan plane
- scan plane περίπου παράλληλο με την πλάτη/οθόνη του κινητού
- ο χρήστης περπατά κάθετα στις διαδοχικές LiDAR φέτες

Ο κανονικός χρήστης δεν χρειάζεται να γνωρίζει Mirror, Roll/Pitch/Yaw ή angle offset.

## Guided flow

### Step 1 — Detect Floor
1. Ξεκίνα κανονικό SCAN.
2. SETUP → SCANNER → GUIDED CALIBRATION.
3. Κράτησε το κινητό όρθιο και ακίνητο, με το δάπεδο ορατό στη LiDAR φέτα.
4. Πάτησε DETECT FLOOR.
5. Η εφαρμογή παγώνει το επόμενο πλήρες 360° scan.
6. Hough-style line detector βρίσκει την πιθανότερη γραμμή δαπέδου.
7. Αν το ARCore έχει ήδη floor plane, το πραγματικό ύψος του scanner από το floor χρησιμοποιείται ως ισχυρό prior.
8. Το Android gravity vector καθορίζει την πραγματική κατεύθυνση DOWN στο device frame.
9. Υπολογίζεται αυτόματα το LiDAR angle offset.

Στο preview:
- γκρι = raw scan
- πράσινο = διορθωμένο scan
- amber = detected floor points

Αν η αυτόματη επιλογή floor είναι λάθος, ο χρήστης απλώς πατά στο γκρι scan προς την κατεύθυνση του πραγματικού δαπέδου. Δεν εισάγει μοίρες.

### Step 2 — Detect Left / Right
1. Χωρίς να μετακινήσεις το τηλέφωνο, βάλε το χέρι ή ένα αντικείμενο 30–100 cm στην ΑΡΙΣΤΕΡΗ πλευρά του scanner.
2. Πάτησε OBJECT IS ON MY LEFT · CAPTURE.
3. Η εφαρμογή συγκρίνει το νέο 360° scan με το baseline του Step 1.
4. Εντοπίζει το νέο κοντινό cluster.
5. Δοκιμάζει αυτόματα normal και mirrored handedness.
6. Επιλέγει τη λύση που τοποθετεί το cluster στη φυσική LEFT πλευρά του Android device frame, ενώ διατηρεί το floor προς τα κάτω.

### Step 3 — Confirm
Ο χρήστης βλέπει το τελικό πράσινο scan και πατά SAVE & USE.

Υπάρχει ακόμη:
- SWAP LEFT / RIGHT για γρήγορη χειροκίνητη διόρθωση
- Advanced manual calibration για engineering/debugging

## Νέα calibration math

Νέο αρχείο:
`app/src/main/java/com/example/localization/GuidedCalibrationMath.kt`

Περιλαμβάνει:
- dominant straight-line floor detection
- ARCore floor-distance prior
- gravity-to-scan-plane alignment
- inserted-left-object detection
- automatic mirror/handedness solution
- confidence values

## IMU change

Το `ImuPoseTracker` διαβάζει επιπλέον `TYPE_GRAVITY` και παρέχει το τελευταίο gravity vector στο calibration wizard. Η αλλαγή αυτή δεν αλλάζει το HybridPoseEstimator ούτε το κανονικό localization pipeline.

## Mount preset

Το υπάρχον `VERTICAL_PARALLEL_PHONE` πλέον εμφανίζεται ως:
`Back-mounted vertical LiDAR`

και είναι το default hardware preset για τη συγκεκριμένη συσκευή.

Default rigid orientation:
- Roll = -90°
- Pitch = 0°
- Yaw = 0°

Τα XYZ offsets παραμένουν όπως πριν και μπορούν να ρυθμιστούν μόνο στο Advanced.

## Advanced manual calibration

Η παλιά visual calibration δεν αφαιρέθηκε. Μεταφέρθηκε σε ξεχωριστό `ManualLidarCalibrationDialog.kt` και ανοίγει μόνο μέσω `Advanced manual calibration`.

## Αρχεία που αλλάζουν / προστίθενται

- `app/build.gradle.kts`
- `model/LidarModels.kt`
- `localization/ImuPoseTracker.kt`
- `localization/GuidedCalibrationMath.kt` (new)
- `ui/LidarCalibrationDialog.kt` (guided wizard)
- `ui/ManualLidarCalibrationDialog.kt` (new; παλιό manual wizard)
- `ui/SettingsV48.kt`
- `ui/SlamHudUi.kt`

## Validation

Το pure Kotlin calibration geometry πέρασε standalone compilation και synthetic tests.

Ενδεικτικά synthetic tests:
- πραγματικό Mirror = ON, offset = +37° → εκτίμηση Mirror = ON, offset ≈ +36°
- πραγματικό Mirror = OFF, offset = -73° → εκτίμηση Mirror = OFF, offset ≈ -72°
- floor distance 1.05–1.20 m → σωστή floor-line επιλογή
- inserted-left object → τελικό corrected direction ≈ 179–181° (LEFT = 180°)

Δεν έγινε πλήρες Android Gradle build στο runtime επειδή το project δεν περιλαμβάνει Gradle wrapper. Κάνε Android Studio → Clean Project → Rebuild Project.
