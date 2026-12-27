package com.lingluren.yikatong.terminal;

import com.lingluren.yikatong.terminal.TerminalPermissionSettings.Item;
import com.lingluren.yikatong.terminal.TerminalPermissionSettings.State;

/** Only runtime grants and the enabled voice test belong in the operator flow. */
final class TerminalSetup {
    enum Step {
        CAMERA(Item.CAMERA,"允许使用相机","刷脸核验需要相机。请在系统提示中点「仅在使用中允许」。"),
        NOTIFICATIONS(Item.NOTIFICATIONS,"允许发送通知","接收人员同步通知。请在系统提示中点「允许」。"),
        VOICE(null,"检查语音播报","请点试听。听到完整的中文提示后，点「听到了」。");

        final Item item;
        final String title,help;
        Step(Item item,String title,String help){
            this.item=item;this.title=title;this.help=help;
        }
    }

    interface Checks {
        State state(Item item);
        boolean testVoice();
        boolean heard();
    }
    static Step next(Checks checks){
        if(checks.state(Item.CAMERA)!=State.ALLOWED)return Step.CAMERA;
        State notices=checks.state(Item.NOTIFICATIONS);
        // Before API 24 Android has neither a public status read nor a runtime prompt.
        if(notices!=State.ENABLED&&notices!=State.REVIEW)return Step.NOTIFICATIONS;
        return checks.testVoice()&&!checks.heard()?Step.VOICE:null;
    }

    static boolean canPrompt(Step step,int sdk,boolean systemGranted,boolean denied,boolean rationale){
        if(step==null||step==Step.VOICE||systemGranted)return false;
        if(sdk<(step==Step.CAMERA?23:33))return false;
        return !denied||rationale;
    }
}
