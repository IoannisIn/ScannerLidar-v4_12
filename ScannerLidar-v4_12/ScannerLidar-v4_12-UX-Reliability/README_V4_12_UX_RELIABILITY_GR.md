# ScannerLidar v4.12 — UX & Reliability

Η v4.12 βασίζεται στην v4.11 CAD Navigation και δεν αλλάζει ESP32 firmware, UDP protocol, ARCore pose model, IMU fusion ή LiDAR scan-matching algorithm. Η έκδοση επικεντρώνεται στην εμπειρία χειριστή και στην ανθεκτικότητα μιας πραγματικής σάρωσης πεδίου.

## 1. Scan Quality Assistant

Στο compact HUD εμφανίζεται πλέον ένα ενιαίο operator-facing metric:

- EXCELLENT
- GOOD
- FAIR
- POOR
- PAUSED / STARTING

Το score είναι heuristic ένδειξη και **δεν επηρεάζει το SLAM**. Συνδυάζει υπάρχοντα σήματα υγείας: time sync, UDP/LiDAR ροή, localization mode, LiDAR ICP confidence/RMSE, spacing διαδοχικών scan slices και ταχύτητα scanner.

Μαζί εμφανίζεται μία μόνο actionable οδηγία, π.χ. `Move slower`, `Waiting for LiDAR data`, `Point the camera at textured surfaces`, ώστε ο χειριστής να μην χρειάζεται να ερμηνεύει RMSE/ICP/ARCore diagnostics.

## 2. Scanner speed και slice spacing

Η εφαρμογή υπολογίζει ανά ολοκληρωμένη περιστροφή LiDAR:

- εκτιμώμενη μετατόπιση scanner μεταξύ διαδοχικών slices,
- slice spacing σε cm,
- στιγμιαία/εξομαλυμένη ταχύτητα σε m/s,
- μέγιστη ταχύτητα και μέσο slice spacing για το session.

Τα metrics προέρχονται από τη fused pose και χρησιμοποιούνται για guidance, όχι για αλλαγή της pose estimation.

## 3. Haptic guidance

Νέο `ScannerHaptics` με μικρά vibration patterns για:

- start/stop,
- pause/resume,
- μετάβαση σε POOR scan quality,
- recovery σε GOOD/EXCELLENT,
- successful recovery.

Ρύθμιση: `SETUP → SYSTEM → OPERATOR ASSIST → Haptic guidance`.

## 4. Pause / Resume

Όσο υπάρχει ενεργό scan εμφανίζεται `PAUSE / RESUME`.

Σε PAUSE:

- UDP, ARCore και IMU συνεχίζουν να λειτουργούν,
- η localization βάση παραμένει ζωντανή,
- δεν προστίθενται νέα points στον χάρτη,
- γίνεται autosave των pending points.

Στο RESUME γίνεται reset μόνο του scan-matcher baseline ώστε να μη γίνει ICP match ανάμεσα σε scan πριν και μετά από μεγάλο pause.

## 5. Undo last 5 seconds

Το `UNDO 5s` αφαιρεί τα points του τελευταίου περίπου 5-second mapped segment και ενημερώνει το recovery journal με truncate marker.

Σημαντικό: το Undo αφαιρεί map data· **δεν γυρίζει πίσω τη φυσική fused pose του τηλεφώνου**. Είναι εργαλείο για γρήγορη αφαίρεση κακής γεωμετρίας μετά από tracking disturbance.

## 6. Autosave / Recovery

Προστέθηκε append-only binary recovery journal στο private app storage.

- νέα world points γίνονται journal περίπου κάθε 5 s,
- σε normal ViewModel teardown γίνεται final flush,
- partial tail από crash αγνοείται με ασφάλεια και τα πλήρη προηγούμενα commands παραμένουν ανακτήσιμα,
- `CLEAR` και `UNDO` γράφονται ως journal commands χωρίς να απαιτείται rewrite όλου του point cloud.

Με επανεκκίνηση, αν υπάρχει recoverable map, εμφανίζεται explicit dialog:

- `RECOVER` → φόρτωση του map για review/export,
- `DISCARD` → διαγραφή journal.

Η recovery **δεν επιχειρεί να επαναφέρει παλιά ARCore/IMU live state**. Επαναφέρει μόνο αποθηκευμένα world points.

Ρύθμιση: `SETUP → SYSTEM → OPERATOR ASSIST → Autosave & recovery`.

## 7. Persistent settings

Οι AppConfig/Calibration ρυθμίσεις αποθηκεύονται πλέον τοπικά με SharedPreferences και επιβιώνουν από πλήρες restart:

- ESP32 IP / UDP port,
- point size / color / display toggles,
- haptics / autosave,
- LiDAR XYZ offsets,
- roll/pitch/yaw,
- mirror / angle offset,
- mount preset,
- protocol/custom protocol settings.

Αυτό είναι ιδιαίτερα σημαντικό ώστε η Guided LiDAR Calibration να μη χρειάζεται επανάληψη μετά από restart.

## 8. Scan summary

Με STOP εμφανίζεται session summary με:

- active scan duration,
- estimated scanner travel distance,
- points added,
- average quality score,
- average slice spacing,
- max scanner speed,
- tracking loss count,
- time spent in POOR quality.

Υπάρχει άμεσο `EXPORT` από το summary.

## 9. Diagnostics

Στο DETAILS προστέθηκαν:

- processing latency ανά LiDAR frame,
- autosave status,
- tracking loss counter,
- speed / slice spacing,
- scan quality score.

Το Point Cloud Stats dialog διορθώθηκε ώστε το `Total Registered Points` να δείχνει το πραγματικό map count και όχι μόνο το bounded UI snapshot. Το render snapshot αναφέρεται χωριστά ως `Map UI Snapshot` έως 30.000 points.

## Test checklist

1. Κάνε `Clean Project → Rebuild Project` στο Android Studio.
2. START SCAN και επιβεβαίωσε ότι εμφανίζεται Scan Quality + guidance.
3. Περπάτησε αργά/γρήγορα και έλεγξε speed + slice spacing και `Move slower` guidance.
4. PAUSE: ο χάρτης πρέπει να σταματήσει να μεγαλώνει ενώ tracking/UDP παραμένουν ζωντανά.
5. RESUME: η χαρτογράφηση πρέπει να συνεχίσει χωρίς ICP jump από το pre-pause scan.
6. UNDO 5s: τα τελευταία points πρέπει να αφαιρεθούν χωρίς να μετακινηθεί ο current scanner cursor προς τα πίσω.
7. STOP: πρέπει να εμφανιστεί Scan Summary.
8. Άλλαξε calibration/display setting, SAVE & CLOSE, κάνε force-close/reopen και επιβεβαίωσε ότι παραμένει.
9. Για recovery test: κάνε scan >10 s, force-close χωρίς STOP, ξανάνοιξε και επίλεξε RECOVER.

## Validation που έγινε πριν το packaging

- `ScanQualityEngine`: standalone Kotlin tests σε good/fast/lost cases.
- `ScanSessionStore`: standalone journal append/truncate/clear/recovery test.
- `AppConfigStore`: standalone SharedPreferences persistence test με stubs.
- Structural Kotlin delimiter checks στα τροποποιημένα sources.

Το repository δεν περιλαμβάνει `gradlew` wrapper και το runtime παραγωγής του patch δεν διαθέτει system Gradle/Android SDK build environment, επομένως το τελικό Android compile πρέπει να γίνει στο Android Studio.
