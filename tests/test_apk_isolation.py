"""Loopback TLS test using the real APK worker and PlatformClient. Run after Gradle resolves release dependencies."""
from pathlib import Path
import os
import subprocess
import tempfile

root = Path(__file__).resolve().parents[1]
src = root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal"
cache = Path(os.getenv("GRADLE_USER_HOME", Path.home()/".gradle"))/"caches/modules-2/files-2.1"

def dependency(path):
    match = next((cache/path).glob("*/*.jar"), None)
    if not match:
        raise FileNotFoundError("Resolve Gradle dependencies before running this test: " + path)
    return str(match)

jars = os.pathsep.join(map(dependency, (
    "com.squareup.okhttp3/okhttp/4.12.0", "com.squareup.okio/okio-jvm/3.6.0",
    "org.jetbrains.kotlin/kotlin-stdlib/1.9.10", "org.json/json/20180813",
)))
sources = [src / (name + ".java") for name in (
    "TerminalApkTransfer", "TerminalDownloadRange", "TerminalEndpointPolicy",
    "TerminalProtocol", "TerminalDrainCoordinator", "PlatformClient"
)]
sources.append(root / "tests/java/TerminalApkIsolationTest.java")
with tempfile.TemporaryDirectory(prefix="ykt-apk-") as tmp:
    store = str(Path(tmp) / "fixture.p12")
    subprocess.run(["javac", "-encoding", "UTF-8", "-cp", jars, "-d", tmp, *sources], check=True)
    subprocess.run(["keytool", "-genkeypair", "-alias", "loopback", "-dname", "CN=localhost",
                    "-ext", "SAN=ip:127.0.0.1,dns:localhost", "-keyalg", "RSA", "-validity", "2",
                    "-storetype", "pkcs12", "-keystore", store, "-storepass", "fixture-only"], check=True)
    subprocess.run(["java", "-cp", tmp + os.pathsep + jars, "-Djavax.net.ssl.trustStore=" + store,
                    "-Djavax.net.ssl.trustStorePassword=fixture-only", "-Djava.net.preferIPv4Stack=true",
                    "com.lingluren.yikatong.terminal.TerminalApkIsolationTest", tmp], check=True, timeout=100)
