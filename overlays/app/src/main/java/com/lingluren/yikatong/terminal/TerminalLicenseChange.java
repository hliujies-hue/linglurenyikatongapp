package com.lingluren.yikatong.terminal;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import com.baidu.idl.main.facesdk.utils.PreferencesUtil;
import com.baidu.vis.facecollect.license.AndroidLicenser;
import com.baidu.vis.facecollect.license.BDLicenseAuthInfo;
import com.example.authlibrary.data.SituationData;
import com.example.authlibrary.util.BdFileUtils;
import java.io.File;
import java.io.IOException;

/** One private staging directory per attempt. The vendor's online helper
 * deletes its target before the HTTP request. Never point it at the live pair.
 * The serial, selected pair and durable server outbox change in one commit. */
final class TerminalLicenseChange {
    private static final String SLOT="license_slot", STAGED="change_staged", PREVIOUS="change_previous";
    private static final String SCOPE="change_scope", JOURNAL="change_expected", PROOF="change_proof";
    private static final String ONLINE="activate_online_key";
    private static final int ALGORITHM=3;
    private final Context context;
    private final SharedPreferences store;

    TerminalLicenseChange(Context context){
        this.context=context;
        store=context.getSharedPreferences("terminal_license",Context.MODE_PRIVATE);
    }

    private File folder(String name) {
        File root=context.getFilesDir();
        if(name.isEmpty())return root;
        if(!name.matches("change-[a-f0-9]{32}"))throw new IllegalStateException("授权文件路径异常");
        return new File(root,name);
    }
    boolean switched(){return !store.getString(SLOT,"").isEmpty();}
    File active(){return folder(store.getString(SLOT,""));}
    boolean interrupted(){return !store.getString(STAGED,"").isEmpty();}
    boolean pending(){return !previous().isEmpty()&&!interrupted();}
    String previous(){return store.getString(PREVIOUS,"");}
    String proof(){return store.getString(PROOF,"");}
    String scope(){return store.getString(SCOPE,"");}
    boolean hasPrior(){
        return !store.getString("successful_code","").isEmpty()||interrupted()||pending();
    }
    static void protectLogs(){com.example.datalibrary.utils.LogUtils.setIsDebug(false);}

    Context prepare(String scope,String previous,String expected,String proof)throws IOException {
        String name="change-"+java.util.UUID.randomUUID().toString().replace("-","");
        File dir=folder(name);
        if(scope.isEmpty()||previous.isEmpty()||expected.isEmpty()||pending()||interrupted()
                ||!dir.mkdirs()||!store.edit().putString(STAGED,name).putString(SCOPE,scope)
                .putString(PREVIOUS,previous).putString(PROOF,proof).putString(JOURNAL,expected).commit())
            throw new IOException("无法保存授权校验进度");
        return new ContextWrapper(context){
            @Override public File getFilesDir(){return dir;}
        };
    }

    private SituationData read(File dir){
        File key=new File(dir,"license.key"),ini=new File(dir,"license.ini");
        if(!key.isFile()||!ini.isFile())return null;
        SituationData pair=BdFileUtils.readAuthFile(context,key,ini);
        return pair!=null&&pair.getCode()==0&&pair.getValue()!=null&&pair.getValue().length==2?pair:null;
    }
    private boolean matches(String code){
        AndroidLicenser sdk=AndroidLicenser.getInstance();
        if(sdk.getAuthStatus(ALGORITHM)!=AndroidLicenser.ErrorCode.SUCCESS)return false;
        BDLicenseAuthInfo info=sdk.authGetAuthInfo(context,ALGORITHM);
        if(info==null||info.algorithmId!=ALGORITHM||info.licenseKey==null)return false;
        try{return code.equals(TerminalActivationGate.normalizeCode(info.licenseKey));}
        catch(IllegalArgumentException unavailable){return false;}
    }

    // A lost replacement callback can be recovered without consuming
    // another activation. Do not reload a key while the SDK may be writing.
    boolean stagedConfirmed(){
        String slot=store.getString(STAGED,""),expected=store.getString(JOURNAL,"");
        if(slot.isEmpty()||expected.isEmpty())return false;
        try{
            SituationData pair=read(folder(slot));
            if(pair==null)return false;
            String code=TerminalActivationGate.normalizeCode(pair.getKey());
            return expected.equals(TerminalLicensePacket.checksum(code))&&matches(code);
        }catch(Exception|LinkageError unavailable){return false;}
    }

    // A generic SUCCESS may still refer to an earlier activation. Require the
    // requested serial in both the new files and the current SDK authorization.
    // Recovery is offline only. Never order another activation during a retry.
    String verify(File dir,String expected,boolean reload)throws Exception{
        SituationData pair=read(dir);
        if(pair==null)throw new IOException("授权文件不完整");
        String code=TerminalActivationGate.normalizeCode(pair.getKey());
        if(!TerminalLicensePacket.checksum(code).equals(expected))throw new IOException("授权文件不匹配");
        if(reload||!matches(code)){
            if(AndroidLicenser.getInstance().authFromMemory(context,code,pair.getValue(),"idl-license.face-android",ALGORITHM)
                    !=AndroidLicenser.ErrorCode.SUCCESS)throw new IOException("授权校验未通过");
            new com.baidu.idl.main.facesdk.FaceAuth().createInstance();
        }
        if(!matches(code))throw new IOException("当前授权与新码不一致");
        return code;
    }
    static final class StorageFailure extends IOException {
        StorageFailure(){super("新授权尚未保存，请释放手机存储空间后重试本机授权校验，勿清除应用数据。");}
    }
    String activateStaged(boolean reload)throws Exception{
        String slot=store.getString(STAGED,""),expected=store.getString(JOURNAL,"");
        if(slot.isEmpty()||expected.isEmpty())throw new IOException("没有待校验的授权");
        String code=verify(folder(slot),expected,reload);
        String oldSlot=store.getString(SLOT,""),oldCode=store.getString("successful_code","");
        String oldVerified=store.getString("verified_single_v1","");
        if(!store.edit().putString("successful_code",code).putString("verified_single_v1",expected)
                .putString(SLOT,slot).putString(STAGED,"").putString(JOURNAL,"").commit()){
            // SharedPreferences changes its in-memory map before the disk write.
            // Keep the vendor result staged for offline verification, even on ENOSPC.
            store.edit().putString("successful_code",oldCode).putString("verified_single_v1",oldVerified)
                .putString(SLOT,oldSlot).putString(STAGED,slot).putString(JOURNAL,expected).commit();
            throw new StorageFailure();
        }
        PreferencesUtil.putString(ONLINE,code);
        return code;
    }
    boolean restore(String old,boolean wasAuthorized){
        if(!interrupted())return false;
        boolean valid=false;
        try{
            PreferencesUtil.putString(ONLINE,old);
            if(wasAuthorized){
                if(!matches(old))verify(active(),TerminalLicensePacket.checksum(old),true);
                valid=matches(old);
            }
        }catch(Exception|LinkageError ignored){/* Unconfirmed authorization cannot open the gate. */}
        return store.edit().putString(STAGED,"").putString(JOURNAL,"")
            .putString(PREVIOUS,"").putString(SCOPE,"").putString(PROOF,"").commit()&&valid;
    }
    boolean acknowledged(){
        String old=previous(),owner=scope(),ticket=proof();
        if(store.edit().putString(PREVIOUS,"").putString(SCOPE,"").putString(PROOF,"").commit())return true;
        // Android can update memory even when the durable commit failed.
        store.edit().putString(PREVIOUS,old).putString(SCOPE,owner).putString(PROOF,ticket).commit();
        return false;
    }
}
