# ScannerLidar v4.10 — Back & Settings UX Fix

Η v4.10 βασίζεται στην v4.9 Guided Calibration και αλλάζει μόνο Android navigation/settings UX. Δεν αλλάζει ESP32 firmware, UDP protocol, Time Sync, ARCore, IMU, LiDAR odometry ή point-cloud fusion.

## 1. Double-back exit

Στην κύρια οθόνη:
- πρώτο Back → εμφανίζει `Press Back again to exit`
- δεύτερο Back μέσα σε 2 s → κλείνει το Activity/app
- μετά από 2 s η διαδικασία μηδενίζεται και απαιτούνται ξανά δύο Back

Υλοποίηση: `MainActivity.kt` μέσω `OnBackPressedDispatcher` / `OnBackPressedCallback`.

## 2. Settings: Back δεν κλείνει το menu

Στο `SettingsV48BottomSheet`:
- το Android Back καταναλώνεται από `BackHandler`
- αν είναι ανοικτό το πληκτρολόγιο, κλείνει και γίνεται clear focus
- το settings sheet παραμένει ανοικτό
- το `onDismissRequest` δεν κλείνει πλέον το sheet από Back/scrim

Η έξοδος από τα Settings γίνεται μόνο με:
- `SAVE & CLOSE` → αποθήκευση και κλείσιμο
- `X` → κλείσιμο χωρίς αποθήκευση

## 3. SAVE button πάντα ολόκληρο

Το settings layout χωρίστηκε σε:
- fixed header με τίτλο + `X`
- fixed tabs
- scrollable settings body
- fixed footer με `SAVE & CLOSE`

Το footer έχει `navigationBarsPadding()` και δεν βρίσκεται πλέον μέσα στο scrolling content, ώστε να μην κόβεται από system navigation area ή μικρό viewport.

## Αρχεία που αλλάζουν

- `app/src/main/java/com/example/MainActivity.kt`
- `app/src/main/java/com/example/ui/SettingsV48.kt`
- `app/build.gradle.kts` (version 4.10.0)

## Test checklist

1. Main screen → Back μία φορά: toast, app παραμένει ανοικτή.
2. Back δεύτερη φορά εντός 2 s: app κλείνει.
3. Setup → Advanced → πάτησε σε numeric/text field → άνοιξε keyboard.
4. Back: keyboard κλείνει, Setup παραμένει ανοικτό.
5. Back ξανά: Setup παραμένει ανοικτό.
6. `X`: Setup κλείνει χωρίς save.
7. Άλλαξε setting → `SAVE & CLOSE`: setting αποθηκεύεται και Setup κλείνει.
8. Έλεγξε portrait/small screen: το `SAVE & CLOSE` φαίνεται πλήρως.

## Build

Το project δεν περιλαμβάνει `gradlew`, οπότε δεν έγινε πλήρες Gradle compile στο runtime. Στο Android Studio: `Build → Clean Project → Rebuild Project`.
