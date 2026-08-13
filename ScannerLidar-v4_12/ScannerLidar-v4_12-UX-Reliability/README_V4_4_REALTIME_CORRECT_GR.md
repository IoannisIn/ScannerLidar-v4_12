# ScannerLidar v4.4 — Realtime Plot Fix

Βάση: το πραγματικό `123-main.zip` που δόθηκε στις 12/08/2026.

## Τι βρέθηκε στον πραγματικό κώδικα

1. `UdpLidarReceiver.kt` κρατούσε μέχρι 64 ολοκληρωμένα `LidarFrame360` σε `MutableSharedFlow`.
   Αν το processing/rendering καθυστερούσε, τα παλιά frames συνέχιζαν να επεξεργάζονται αργότερα.
2. `SlamViewModel.kt` έκανε `ArrayList(internalPoints)` σε κάθε πλήρη περιστροφή, ενώ το stored cloud μπορεί να φτάσει 500.000 points.
3. Το Compose viewport μπορούσε να επαναπροβάλει έως 50.000 accumulated points σε κάθε redraw.
4. Τα 30–60 Hz pose updates συλλέγονταν στο top-level `SlamHudUi`, προκαλώντας recomposition πολύ μεγαλύτερου UI scope από όσο χρειάζεται.
5. `ImuPoseTracker` και `LidarScanMatcher` στο συγκεκριμένο ZIP είναι placeholders. Το παρόν patch ΔΕΝ τα παρουσιάζει ως ενεργό hybrid SLAM.
6. Το `phoneQuaternion` περνούσε στο viewport αλλά δεν χρησιμοποιούνταν για την κατεύθυνση του phone cursor.

## Αλλαγές

### `network/UdpLidarReceiver.kt`
- `extraBufferCapacity: 64 -> 1`
- `BufferOverflow.DROP_OLDEST`
- Στόχος: latest-frame semantics. Δεν επεξεργαζόμαστε αργότερα παλιά scans αν το UI/CPU έμεινε πίσω.

### `ui/SlamViewModel.kt`
- Προστέθηκε `livePointList`: το πιο πρόσφατο fused scan δημοσιεύεται αμέσως.
- `reassembledFrames.conflate()` ώστε ο consumer να πηγαίνει στο νεότερο scan.
- Ο full-resolution `internalPoints` παραμένει έως 500.000 για export.
- Το Compose render snapshot περιορίζεται σε 30.000 evenly sampled points.
- Το accumulated map δημοσιεύεται το πολύ 4 Hz (`250 ms`), όχι σε κάθε revolution.
- Clear/mounting changes καθαρίζουν και το live overlay.

### `ui/SlamHudUi.kt`
- Τα 30–60 Hz `currentPosition/currentQuaternion` και `livePointList` συλλέγονται σε μικρό child composable (`RealtimeLidarViewport`).
- Έτσι δεν invalidates το σύνολο του μεγάλου HUD σε κάθε ARCore pose update.

### `ui/Lidar3DViewport.kt`
- Νέο `livePoints` overlay, σχεδιασμένο σε amber/orange.
- Accumulated map render budget: `50.000 -> 20.000` points.
- Το phone frustum χρησιμοποιεί πλέον το `phoneQuaternion` για orientation.

## Τι ΔΕΝ αλλάζει

- ESP32 firmware
- UDP port / binary protocol
- Time synchronization
- ARCore frame pump
- Exported full-resolution point cloud

## Αναμενόμενη συμπεριφορά

- Amber/orange: το τελευταίο fused LiDAR revolution (άμεση οπτική ανάδραση).
- Normal map colors: accumulated map, που ανανεώνεται ελεγχόμενα.
- Αν Android καθυστερήσει στιγμιαία, δεν θα αναπαράγει ουρά παλιών scans.

## Φυσικό latency που παραμένει

Το τρέχον ESP32 protocol στέλνει μετά την ολοκλήρωση ολόκληρης περιστροφής 360°. Στα ~370 RPM μία περιστροφή είναι ~162 ms. Αυτό είναι φυσικό minimum latency της σημερινής αρχιτεκτονικής.

Για πραγματικό live plotting ~10 ms απαιτείται επόμενη έκδοση protocol όπου το ESP32 στέλνει κάθε native Delta-2G packet αμέσως και το Android κρατά παράλληλα δικό του 360° assembler για scan matching/SLAM.

## Σημαντικό για Hybrid Localization

Στο συγκεκριμένο ZIP:

- `ImuPoseTracker.start()/stop()/reset()` είναι κενά.
- `LidarScanMatcher.update()` δεν κάνει matching και επιστρέφει `lastResult`.

Άρα το project ΔΕΝ έχει ακόμη πραγματικό IMU + LiDAR odometry fallback. Αυτό πρέπει να γίνει ως ξεχωριστή επόμενη αλλαγή, αφού πρώτα σταθεροποιηθεί το realtime pipeline.
