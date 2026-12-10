# Third-party notices

## Stockfish

This application packages the Stockfish chess engine, built from the official upstream source during GitHub Actions:

- Source: https://github.com/official-stockfish/Stockfish
- Website: https://stockfishchess.org/
- License: GNU General Public License, version 3 or later (GPL-3.0-or-later)
- Build target: Android ARM64 (armv8), using the Android NDK.
- NNUE evaluation networks are embedded in the engine binary during the build.

The exact upstream commit used for a particular APK is printed in that build's GitHub Actions log. The engine is not modified by this project. The upstream license text is included in `THIRD_PARTY_STOCKFISH_COPYING.txt`.

Source and license information should accompany redistributed builds containing Stockfish, in accordance with the GPL.
