# Third-party notices

## Stockfish 19

This application bundles the Stockfish 19 chess engine, built for Android ARM64 from the unmodified upstream tag `sf_19`.

- Source: https://github.com/official-stockfish/Stockfish/tree/sf_19
- License: GNU General Public License, version 3 (GPL-3.0-or-later)
- The corresponding license text is bundled in the APK at `assets/engine/STOCKFISH-GPL-3.0.txt`.
- The build workflow checks out the exact upstream tag and compiles it with Android NDK r27c.

Stockfish is a separate UCI engine; the app provides its own interface and screen-recognition code.
