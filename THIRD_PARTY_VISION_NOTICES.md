# Third-party notices

## Let-It-Chessify Android vision pipeline

The full offline board-recognition and analysis APK workflow checks out and builds:

- Project: https://github.com/shivanshbtr/Let-It-Chessify-apk
- Pinned revision: 914d6f83cfaf76c2657965c83b96f3d9572ed65c
- License: MIT (see the upstream repository's LICENSE file)

The workflow changes the Android application ID to `com.xradiuzz.chessai` and the display name to `Chess AI`. The upstream source is not modified in its repository.

## Stockfish

The Android build downloads the upstream ARM64 Stockfish executable. Stockfish is licensed under GNU GPL v3 or later. Its corresponding source and license notices are provided by the upstream project and must be retained when redistributing the binary.

## OpenCV and ONNX Runtime

The full vision build uses OpenCV and ONNX Runtime Android dependencies. Their respective licenses and notices are distributed with their packages; review the exact dependency versions before public redistribution.
