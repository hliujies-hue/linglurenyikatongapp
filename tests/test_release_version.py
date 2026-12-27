"""Run the same version guard used by packaging, against isolated fixtures."""
from pathlib import Path
import shutil
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
guard = root / 'scripts' / 'Test-ReleaseVersion.ps1'
shell = shutil.which('pwsh') or shutil.which('powershell')
if not shell:
    raise SystemExit('PowerShell required to validate the release guard')


def check(code, name, protocol, allowed):
    with tempfile.TemporaryDirectory() as work:
        app = Path(work)
        api = app / "src/main/java/com/lingluren/yikatong/terminal/TerminalProtocol.java"
        api.parent.mkdir(parents=True)
        api.write_bytes(('static final String VERSION="' + protocol + '";\n').encode())
        (app / 'build.gradle').write_bytes(
            ('versionCode ' + str(code) + '\nversionName "' + name + '"\n').encode())
        result = subprocess.run([shell, '-NoProfile', '-NonInteractive', '-File',
                                 str(guard), '-AppDirectory', str(app)],
                                capture_output=True, timeout=30)
        assert (result.returncode == 0) == allowed, (code, name, protocol, result.stderr[-200:])


check(215, "0.7.95", "0.7.95", True)
check(214, "0.7.95", "0.7.95", False)
check(215, "0.7.94", "0.7.94", False)
check(216, "0.7.96-rc4", "0.7.96-rc4", False)
check(216, "0.7.96", "0.7.95", False)
check(250, "0.8.0", "0.8.0", True)
print("Release version guard accepted 2 valid fixtures and rejected 4 invalid fixtures.")
