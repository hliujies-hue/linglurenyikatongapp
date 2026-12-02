package com.lingluren.yikatong.terminal;

import android.content.Intent;
import android.test.InstrumentationTestCase;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.json.JSONObject;

/** Drives the native result renderer without a camera frame or an admission request. */
public final class TerminalResultLayoutInstrumentedTest extends InstrumentationTestCase {
    public void testConfirmedAndPendingResultsKeepOneStickyActionBar() throws Exception {
        Intent intent=new Intent(getInstrumentation().getTargetContext(),TerminalEntryActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        TerminalEntryActivity activity=(TerminalEntryActivity)getInstrumentation().startActivitySync(intent);
        try{
            JSONObject confirmed=new JSONObject().put("eventId","layout-fixture")
                .put("occurredAt","2026-12-01T12:00:00.000Z").put("confirmed",true).put("persisted",true);
            render(activity,TerminalDecisionText.describe(false,"NO_MATCH","人员不存在"),"noMatch",confirmed);
            View root=activity.getWindow().getDecorView();
            assertEquals(1,countLabel(root,"人员不存在"));
            assertCenteredOutcome(root,"人员不存在","本机未匹配到这位游客。");
            assertEquals(1,countLabel(root,"平台已确认"));
            assertEquals(0,countContaining(root,"上一笔"));
            assertEquals(1,countContaining(root,"已录入且人员同步完成"));
            assertStickyActions(activity,root);

            JSONObject pending=new JSONObject().put("eventId","layout-pending");
            render(activity,"","review",pending);
            root=activity.getWindow().getDecorView();
            assertEquals(1,countLabel(root,"核验结果待确认"));
            assertCenteredOutcome(root,"核验结果待确认",TerminalDecisionText.resultDetail("review",""));
            assertEquals(1,countLabel(root,"等待平台确认"));
            assertEquals(1,countContaining(root,"请勿让同一位游客重复刷脸"));
            assertEquals(1,countLabel(root,"查看本次结果"));
            assertEquals(0,countLabel(root,"继续核验"));
            assertStickyActions(activity,root);
        }finally{
            getInstrumentation().runOnMainSync(activity::finish);
        }
    }

    private void render(TerminalEntryActivity activity,String body,String type,JSONObject record) throws Exception {
        Method method=TerminalEntryActivity.class.getDeclaredMethod("renderResult",
            String.class,String.class,boolean.class,String.class,JSONObject.class);
        method.setAccessible(true);
        getInstrumentation().runOnMainSync(()->{
            try{
                method.invoke(activity,body,"",false,type,record);
            }catch(ReflectiveOperationException e){throw new AssertionError(e);}
        });
        getInstrumentation().waitForIdleSync();
    }

    private void assertCenteredOutcome(View root,String heading,String detail){
        TextView title=findLabel(root,heading);
        TextView description=findLabel(root,detail);
        assertNotNull(title);
        assertNotNull(description);
        assertEquals(Gravity.CENTER_HORIZONTAL,title.getGravity()&Gravity.HORIZONTAL_GRAVITY_MASK);
        assertEquals(Gravity.CENTER_HORIZONTAL,description.getGravity()&Gravity.HORIZONTAL_GRAVITY_MASK);
        LinearLayout outcome=(LinearLayout)title.getParent();
        View icon=outcome.getChildAt(0);
        assertTrue(icon instanceof TerminalIconView);
        assertTrue("result icon is off center",Math.abs(icon.getLeft()+icon.getRight()-outcome.getWidth())<=1);
    }

    private TextView findLabel(View view,String label){
        if(view instanceof TextView&&label.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                TextView result=findLabel(group.getChildAt(i),label);
                if(result!=null)return result;
            }
        }
        return null;
    }

    private void assertStickyActions(TerminalEntryActivity activity,View root) throws Exception {
        Field field=TerminalEntryActivity.class.getDeclaredField("pageActions");
        field.setAccessible(true);
        LinearLayout actions=(LinearLayout)field.get(activity);
        assertEquals(2,countButtons(actions));
        assertEquals(1,countLabel(actions,"返回首页"));
        assertTrue(actions.isShown()&&actions.getHeight()>0);
        ScrollView content=findScroll(root);
        assertNotNull(content);
        int[] actionPosition=new int[2],contentPosition=new int[2];
        actions.getLocationOnScreen(actionPosition);
        content.getLocationOnScreen(contentPosition);
        assertTrue("actions overlap content",actionPosition[1]>=contentPosition[1]+content.getHeight());
    }

    private int countLabel(View view,String label){return countText(view,label,false);}
    private int countContaining(View view,String label){return countText(view,label,true);}
    private int countText(View view,String label,boolean substring){
        if(!view.isShown())return 0;
        int total=0;
        if(view instanceof TextView){
            String value=((TextView)view).getText().toString();
            total=(substring?value.contains(label):value.equals(label))?1:0;
        }
        if(view instanceof ViewGroup){
            ViewGroup children=(ViewGroup)view;
            for(int i=0;i<children.getChildCount();i++)total+=countText(children.getChildAt(i),label,substring);
        }
        return total;
    }

    private int countButtons(View view){
        if(view instanceof Button)return 1;
        if(!(view instanceof ViewGroup))return 0;
        ViewGroup group=(ViewGroup)view;
        int count=0;
        for(int i=0;i<group.getChildCount();i++)count+=countButtons(group.getChildAt(i));
        return count;
    }

    private ScrollView findScroll(View view){
        if(view instanceof ScrollView)return (ScrollView)view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                ScrollView child=findScroll(group.getChildAt(i));
                if(child!=null)return child;
            }
        }
        return null;
    }
}
