# Stable APK updates

Android only installs an APK over an existing installation when the package ID and signing certificate match and the new versionCode is higher.

The app keeps the package ID `com.xradiuzz.chessai` and increments versionCode for each update. To keep the signing certificate stable between GitHub Actions runs, add these repository Actions secrets:

- `CHESS_KEYSTORE_BASE64`
- `CHESS_KEYSTORE_PASSWORD`
- `CHESS_KEY_ALIAS`
- `CHESS_KEY_PASSWORD`

Open repository **Settings → Secrets and variables → Actions → New repository secret** and add each value from the secure setup file supplied in the conversation. Do not commit the keystore or its values to the repository.

After adding all four secrets, run the **Build Chess AI Android** workflow manually. The workflow signs the APK with this persistent key. If the secrets are absent, it falls back to the temporary runner debug key and updates cannot be guaranteed.

The currently installed 0.3.0 APK was signed by a temporary GitHub runner key that was not preserved. Therefore, a one-time uninstall may still be required when switching to the persistent key. After that transition, later APKs can be installed over the previous version.
