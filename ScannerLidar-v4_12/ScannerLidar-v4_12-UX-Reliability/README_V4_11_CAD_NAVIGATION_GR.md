# ScannerLidar v4.11 — CAD-style 3D Navigation

Η v4.11 βασίζεται στην v4.10 και αλλάζει μόνο την πλοήγηση/κάμερα του 3D viewport και το σχετικό UI help.
Δεν αλλάζει ESP32 firmware, UDP protocol, Time Sync, ARCore, IMU, LiDAR odometry, calibration ή point-cloud fusion.

## Νέα gestures

- **1 finger drag** → Orbit / yaw + pitch.
- **2 finger drag** → Pan στο πραγματικό camera screen plane.
- **Pinch** → Zoom με pivot στο centroid των δύο δαχτύλων (`zoom-to-fingers`).
- **Double tap σε point** → το κοντινότερο ορατό point γίνεται νέο orbit pivot.
- **Single tap** → διατηρεί την υπάρχουσα λειτουργία show/hide HUD.
- **RESET** → πλέον λειτουργεί ως CAD `Fit All`, κεντράροντας το τρέχον point cloud και υπολογίζοντας κατάλληλη απόσταση κάμερας.

## Βελτιώσεις χειρισμού

Η παλιά υλοποίηση έκανε pan με απλοποιημένο X/Y/Z mapping. Η v4.11 υπολογίζει το πραγματικό camera `right` και `up` basis από yaw/pitch, ώστε το two-finger pan να ακολουθεί φυσικά τα δάχτυλα ανεξάρτητα από τη γωνία θέασης.

Το pinch χρησιμοποιεί bounded direct scale ratio και μετακινεί το camera target ώστε το σημείο ανάμεσα στα δύο δάχτυλα να μένει περίπου σταθερό στην οθόνη κατά το zoom.

Μετά από multi-touch gesture, αν σηκωθεί το ένα δάχτυλο, η εφαρμογή **δεν μεταπηδά ξαφνικά σε orbit**. Απαιτείται νέο one-finger gesture.

Το double tap ψάχνει μέχρι ~8.000 οπτικά sampled points και επιλέγει το κοντινότερο point στην οθόνη ως νέο orbit center. Ο scanner cursor μπορεί επίσης να γίνει focus target.

## VIEW menu

Προστέθηκε μικρός οδηγός:
- 1 finger: Orbit / tilt
- 2 fingers: Pan
- Pinch: Zoom at fingers
- Double tap: Set orbit pivot
- RESET: Fit complete map

## Αρχεία που αλλάζουν

- `app/src/main/java/com/example/ui/Lidar3DViewport.kt`
- `app/src/main/java/com/example/ui/SlamHudUi.kt`
- `app/src/main/java/com/example/ui/SettingsV48.kt`
- `app/build.gradle.kts`

Version: **4.11.0**
