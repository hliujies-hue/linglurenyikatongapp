"""The diagnostics badge must not turn green just because a saved address exists."""
from pathlib import Path
from tempfile import TemporaryDirectory
import subprocess

root = Path(__file__).resolve().parents[1]
src = (root / "overlays/app/src/main/java/com/lingluren/yikatong/terminal/TerminalEntryActivity.java").read_text(encoding="utf-8")
section = src[src.index("private void showMaintenance()"):src.index("private void showMaintenanceCounts")]
links = [
    'menu(menus,CONNECTION_DIAGNOSTICS,this::showDiagnostics)',
    'menu(menus,"运维配置管理",this::openOperations)',
    'menu(menus,"APP版本更新",this::checkAppUpdate)',
]
assert [section.index(x) for x in links] == sorted(section.index(x) for x in links)
assert 'private static final String CONNECTION_DIAGNOSTICS="连接与诊断页";' in src
assert 'root=page(CONNECTION_DIAGNOSTICS);' in src and 'APP版本与更新' not in src
assert 'maintenanceDiagnostic=null;' in src
assert 'if(maintenancePage){updateMaintenanceConnection(runtime.communicationStatus());' in src
assert '!connected?"网络断开":online?"在线"' in src
home = src[src.index("private String connectionLabel()"):src.index("private Runnable pendingConnectionCheck")]
assert home.index('!runtime.syncConnected()') < home.index("runtime.connectionHealthy()")
assert 'void updateMaintenanceConnection(String value){\n        refreshDiagnosticLabel();' in src
assert 'diagnosticMenuRow=link' in src and 'diagnosticMenuRow=null' in src
assert 'row=diagnosticMenuRow' in src and 'maintenanceDiagnostic.getParent()' not in src
assert 'detail!=null&&compact()' in src
assert 'TerminalSyncSchedule.uninstallNotice(pending,runtime.hasSession())' in src
method = src[src.index("private static String diagnosticLabel("):src.index("private void refreshDiagnosticLabel()")]
program = """public class Maintenance {
""" + method + """
    static void expect(String expected,boolean network,boolean expired,boolean platform,boolean busy,String text){
        String actual=diagnosticLabel(network,expired,platform,busy,"平台通信："+text);
        if(!expected.equals(actual))throw new AssertionError(actual+" != "+expected);
    }
    public static void main(String[] args){
        expect("正常",true,false,true,false,"在线 · 核验端");
        expect("正常",true,false,true,true,"在线 · 核验端");
        expect("网络断开",false,false,true,false,"在线 · 核验端");
        expect("平台未连接",true,false,false,false,"在线 · 核验端");
        expect("已停用",true,false,true,true,"在线 · 核验端（后台已停用核验）");
        expect("已删除",true,false,true,false,"未连接 · 设备已删除");
        expect("需登录",true,true,true,false,"在线 · 核验端");
        expect("检查中",true,false,false,true,"正在核对设备登记");
        expect("未登记",true,false,true,false,"未连接 · 尚未登记");
        expect("未连接",true,false,true,false,"未连接 · 通信失败");
    }
}
"""
with TemporaryDirectory() as work:
    path = Path(work) / "Maintenance.java"
    path.write_bytes(program.encode())
    subprocess.run(["javac", "-encoding", "UTF-8", str(path)], check=True)
    subprocess.run(["java", "-cp", work, "Maintenance"], check=True)
print("Maintenance connection states and direct update entry verified.")
