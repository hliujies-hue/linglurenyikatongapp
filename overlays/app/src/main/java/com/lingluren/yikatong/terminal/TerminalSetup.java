package com.lingluren.yikatong.terminal;

import com.lingluren.yikatong.terminal.TerminalPermissionSettings.Item;
import com.lingluren.yikatong.terminal.TerminalPermissionSettings.State;

/** Installation and admission are independent. A manual acknowledgement is never a system grant. */
final class TerminalSetup {
    enum Step {
        CAMERA(Item.CAMERA,"允许使用相机","人脸核验需要相机。请选择「仅在使用中允许」。",""),
        NOTIFICATIONS(Item.NOTIFICATIONS,"允许同步通知","开启「允许通知」。如果下方有「核验端数据同步」，也请打开。","已开启通知"),
        BATTERY(Item.BATTERY,"设置省电策略","找到「年票核验端」，选择「无限制」，再按返回键。","已设为无限制"),
        AUTOSTART(Item.AUTOSTART,"允许自启动","在自启动管理中打开「年票核验端」的开关，再按返回键。","已开启自启动"),
        BACKGROUND(Item.BACKGROUND,"允许后台运行","请在应用信息的电量设置中解除后台运行限制。",""),
        VOICE(null,"检查语音播报","请点试听。听到完整的中文提示后，点「听到了」。","听到了");

        final Item item;
        final String title,help,answer;
        Step(Item item,String title,String help,String answer){
            this.item=item;this.title=title;this.help=help;this.answer=answer;
        }
    }

    interface Checks {
        State state(Item item);
        boolean confirmed(Item item);
        boolean testVoice();
        boolean heard();
    }
    static Step next(Checks checks){
        for(Step step:Step.values()){
            if(step==Step.VOICE)return checks.testVoice()&&!checks.heard()?step:null;
            State state=checks.state(step.item);
            if(step==Step.BACKGROUND){
                if(state==State.BLOCKED)return step;
                continue;
            }
            if(state==State.REVIEW&&!step.answer.isEmpty()){
                if(!checks.confirmed(step.item))return step;
                continue;
            }
            if(state!=State.ALLOWED&&state!=State.ENABLED&&state!=State.EXEMPT&&state!=State.UNRESTRICTED)return step;
        }
        return null;
    }
}
