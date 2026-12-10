from pathlib import Path

root = Path(".")
pkg = root / "android/app/src/main/java/com/letitchessify/offline"
pkg.mkdir(parents=True, exist_ok=True)
for name in ("ChessLiveCoachService.kt", "ChessLiveCoachPlugin.kt"):
    source = Path("../integration") / name
    assert source.is_file(), f"Missing integration file: {source}"
    (pkg / name).write_text(source.read_text())

main = root / "android/app/src/main/java/com/letitchessify/offline/MainActivity.java"
s = main.read_text()
needle = "registerPlugin(ChessOfflinePlugin.class);"
assert needle in s, "MainActivity registration anchor not found"
if "registerPlugin(ChessLiveCoachPlugin.class);" not in s:
    s = s.replace(needle, needle + "\n        registerPlugin(ChessLiveCoachPlugin.class);", 1)
main.write_text(s)

manifest = root / "android/app/src/main/AndroidManifest.xml"
s = manifest.read_text()
perms = [
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION" />',
    '<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW" />',
    '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
]
for perm in perms:
    if perm not in s:
        s = s.replace("</manifest>", "    " + perm + "\n</manifest>", 1)
service_decl = '<service android:name=".ChessLiveCoachService" android:exported="false" android:foregroundServiceType="mediaProjection" />'
receiver_decl = '<receiver android:name=".CoachActionReceiver" android:exported="false" />'
if service_decl not in s:
    s = s.replace("</application>", "        " + service_decl + "\n        " + receiver_decl + "\n    </application>", 1)
assert service_decl in s and receiver_decl in s
manifest.write_text(s)

bridge = root / "src/api/chessNative.ts"
s = bridge.read_text()
if "interface ChessLiveCoachPlugin" not in s:
    s += """

interface ChessLiveCoachPlugin {
  start(options: { side: 'w' | 'b' }): Promise<{ success: boolean }>;
  stop(): Promise<{ success: boolean }>;
}
const ChessLiveCoach = registerPlugin<ChessLiveCoachPlugin>('ChessLiveCoach');
export async function startLiveCoach(side: 'w' | 'b' = 'w') {
  return ChessLiveCoach.start({ side });
}
export async function stopLiveCoach() {
  return ChessLiveCoach.stop();
}
"""
bridge.write_text(s)

app = root / "src/App.jsx"
s = app.read_text()
s = s.replace(
    "import { detectCorners, classify } from './api/chessNative'",
    "import { detectCorners, classify, startLiveCoach } from './api/chessNative'",
    1
)
if "const handleStartLiveCoach" not in s:
    marker = "  return ("
    # Insert immediately before the main render return, after all component handlers.
    idx = s.rfind(marker)
    assert idx >= 0, "App render return anchor not found"
    handler = """  const handleStartLiveCoach = useCallback(async (side) => {
    clearError()
    try {
      await startLiveCoach(side)
    } catch (e) {
      setError(e?.message || 'Не удалось запустить Live Coach.')
    }
  }, [])

"""
    s = s[:idx] + handler + s[idx:]
assert "onStartLiveCoach={handleStartLiveCoach}" not in s or "handleStartLiveCoach" in s
s = s.replace(
    "              onImportFen={handleImportFen}\n              loading={loading}",
    "              onImportFen={handleImportFen}\n              onStartLiveCoach={handleStartLiveCoach}\n              loading={loading}",
    1
)
assert "onStartLiveCoach={handleStartLiveCoach}" in s, "Live Coach callback not wired"
app.write_text(s)

upload = root / "src/components/UploadStep.jsx"
s = upload.read_text()
s = s.replace(
    "export default function UploadStep({ onUpload, onStartFromScratch, onImportPgn, onImportFen, loading })",
    "export default function UploadStep({ onUpload, onStartFromScratch, onImportPgn, onImportFen, onStartLiveCoach, loading })",
    1
)
if "const [liveSide, setLiveSide]" not in s:
    anchor = "  const [isPhysical, setIsPhysical] = useState(false)"
    assert anchor in s, "UploadStep state anchor not found"
    s = s.replace(anchor, anchor + "\n  const [liveSide, setLiveSide] = useState('w')", 1)
if "Start Live Coach" not in s:
    marker = "        {/* Mode hint */}"
    assert marker in s, "UploadStep Live Coach insertion point not found"
    block = """
        {Capacitor.isNativePlatform() && onStartLiveCoach && (
          <div className="flex flex-col items-center gap-2 mt-3">
            <div className="flex items-center gap-2 text-xs" style={{ color: 'var(--stone)' }}>
              <span>Сторона:</span>
              <select value={liveSide} onChange={(e) => setLiveSide(e.target.value)}
                className="rounded-lg px-2 py-1" style={{ background: 'var(--felt)', color: 'var(--ivory)', border: '1px solid var(--felt-bright)' }}>
                <option value="w">Белые</option>
                <option value="b">Чёрные</option>
              </select>
            </div>
            <button type="button" disabled={loading}
              onClick={() => onStartLiveCoach(liveSide)}
              className="rounded-xl px-5 py-3 text-sm font-semibold disabled:opacity-50"
              style={{ background: '#1D9B58', color: '#FFFFFF' }}>
              ♟ Запустить Live Coach
            </button>
            <p className="text-xs text-center max-w-sm" style={{ color: 'var(--stone)' }}>
              Стрелки и до 4 вариантов будут отображаться поверх шахматного приложения. Остановка — в уведомлении Chess AI.
            </p>
          </div>
        )}

"""
    s = s.replace(marker, block + marker, 1)
assert "Start Live Coach" in s or "Запустить Live Coach" in s
upload.write_text(s)
print("Live Coach integration patch applied.")
