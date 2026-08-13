# ScannerLidar Android v4.7 — Pose Timebase Fix

Δεν αλλάζει τίποτα στο ESP32 firmware ή στο UDP packet format.

## Πρόβλημα που διορθώνει
Το LiDAR/TimeSync χρησιμοποιούσε `System.nanoTime()` (uptime clock), ενώ τα Android IMU `SensorEvent.timestamp` χρησιμοποιούν `SystemClock.elapsedRealtimeNanos()` (boot-time clock). Το ARCore `Frame.timestamp` είναι capture timestamp με μη τυπικά ορισμένο time base και σε Android συσκευές είναι συνήθως boot-time based.

Μετά από deep sleep τα δύο clocks μπορεί να έχουν μεγάλο σταθερό offset. Το παλιό `SensorFusionEngine.getInterpolatedPose()` έκρυβε το mismatch επειδή έκανε clamp κάθε out-of-range LiDAR timestamp στο πρώτο ή τελευταίο pose. Το αποτέλεσμα ήταν ο cursor να μετακινείται, αλλά τα νέα LiDAR points να προβάλλονται επανειλημμένα πάνω στο ίδιο παλιό plane.

## Αλλαγές
1. `TimeSyncManager.kt`: t1/t4 και ESP→Android mapping πλέον χρησιμοποιούν `SystemClock.elapsedRealtimeNanos()`.
2. `UdpLidarReceiver.kt`: demo timestamps στην ίδια timebase.
3. `HybridPoseEstimator.kt`: freshness comparisons χρησιμοποιούν elapsedRealtime domain.
4. `ARCorePoseManager.kt`: simulated timestamps στην ίδια domain και documentation για το πραγματικό Frame timestamp.
5. `SensorFusionEngine.kt`: επιτρέπεται μόνο ±250 ms extrapolation. Μεγαλύτερο mismatch επιστρέφει null αντί να χρησιμοποιεί stale pose.

## Αναμενόμενη συμπεριφορά
Με ενεργό scan, όταν το τηλέφωνο μετακινηθεί κατά 0.5–1 m, το νέο amber live revolution και τα νέα accumulated points πρέπει να εμφανίζονται γύρω από τη νέα fused pose, όχι πάνω στο αρχικό plane.

Μετά την εγκατάσταση κάνε STOP/START SCAN ώστε να γίνει νέο time-sync handshake με τη νέα Android clock domain.
