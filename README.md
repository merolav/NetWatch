# NetWatch 34567 (App Android Nativa)

App Android nativa in Kotlin per collegarsi direttamente ai DVR generici (protocollo binario DVRIP / Sofia su porta TCP `34567`) senza usare XAMPP o server intermedi.

## Funzionalità
- Connessione diretta TCP porta `34567` (`Socket` + `sofiaHash` MD5).
- Decodifica video hardware H.264 / H.265 tramite `MediaCodec`.
- Modalità **Singola** (con selettore canali e scelta stream `Extra1` / `Main`), **Visione 1–8** e **Visione 9–16** (toccando un riquadro si ingrandisce in vista singola).

## Come compilare l'APK con GitHub Actions
1. Crea un nuovo repository su GitHub (anche privato).
2. Carica nel repository **tutto il contenuto** di questa cartella `android-dvr-app/` (assicurati che `.github/workflows/build-apk.yml`, `build.gradle.kts`, `settings.gradle.kts`, `gradle.properties` e `app/` siano nella radice del repository).
3. Su GitHub vai nella scheda **Actions** → seleziona **Build Android APK** (parte automaticamente al push, oppure premi **Run workflow**).
4. Al termine della build (circa 1–2 minuti), apri il workflow completato e scarica l'artifact **`NetWatch-34567-debug-apk`** contenente `app-debug.apk`.
5. Trasferisci `app-debug.apk` sul telefono Android e installalo.
# NetWatch
