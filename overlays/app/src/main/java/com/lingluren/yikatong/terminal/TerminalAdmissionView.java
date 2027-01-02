package com.lingluren.yikatong.terminal;

import android.content.Context;
import android.graphics.Typeface;
import android.os.Build;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

/** The two success measures shared by the home, records and daily screens. */
final class TerminalAdmissionView {
    private static final int INK=0xff162741, MUTED=0xff52637a, BLUE=0xff145ee6;
    private static final String PEOPLE="入园人数（去重）", VISITS="入园人次（不去重）";

    private TerminalAdmissionView(){}

    static boolean valid(JSONObject counts){
        if(counts==null)return false;
        long people=counts.optLong("settlement",-1),visits=counts.optLong("passed",-1);
        return people>=0 && visits>=people;
    }

    static boolean validPage(JSONObject data,String start,String end,JSONArray rows){
        int page=data.optInt("page"),days=data.optInt("total");
        if(rows==null||days<1||days>366||page<1||page>(days+19)/20||data.optInt("pageSize")!=20
            ||!start.equals(data.optString("startDate"))||!end.equals(data.optString("endDate"))
            ||rows.length()!=Math.min(20,days-(page-1)*20))return false;
        java.text.SimpleDateFormat day=new java.text.SimpleDateFormat("yyyy-MM-dd",java.util.Locale.US);
        day.setLenient(false);
        day.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        try{
            long last=day.parse(end).getTime();
            if(last-day.parse(start).getTime()!=(days-1)*86400000L)return false;
            for(int i=0;i<rows.length();i++){
                JSONObject row=rows.optJSONObject(i);
                String expected=day.format(new java.util.Date(last-((page-1)*20+i)*86400000L));
                if(!valid(row)||!expected.equals(row.optString("date")))return false;
            }
            return true;
        }catch(java.text.ParseException invalid){return false;}
    }

    static void bind(TextView[] values,JSONObject counts){
        if(!valid(counts)){
            values[0].setText("—");
            values[1].setText("—");
            return;
        }
        values[0].setText(String.format(java.util.Locale.US,"%d 人",counts.optLong("settlement")));
        values[1].setText(String.format(java.util.Locale.US,"%d 人次",counts.optLong("passed")));
    }

    private static TextView text(Context context,String label,int size,int color){
        TextView v=new TextView(context);
        v.setText(label);
        v.setTextSize(size);
        v.setTextColor(color);
        v.setGravity(Gravity.CENTER);
        v.setIncludeFontPadding(false);
        return v;
    }

    private static int dp(Context context,int size){
        return Math.round(context.getResources().getDisplayMetrics().density*size);
    }

    static TextView[] addTotals(LinearLayout box){
        Context context=box.getContext();
        LinearLayout pair=new LinearLayout(context);
        pair.setGravity(Gravity.CENTER_VERTICAL);
        boolean stack=narrow(context,264);
        boolean inline=stack&&!narrow(context,236);
        pair.setOrientation(stack?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        box.addView(pair,new LinearLayout.LayoutParams(-1,-2));
        TextView[] values=new TextView[2];
        for(int i=0;i<2;i++){
            LinearLayout cell=new LinearLayout(context);
            cell.setOrientation(inline?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_VERTICAL);
            int gap=dp(context,6);
            cell.setPadding(0,gap,0,gap);
            TextView name=text(context,i==0?PEOPLE:VISITS,14,MUTED);
            TextView value=text(context,"—",25,i==0?BLUE:INK);
            value.setTypeface(Typeface.DEFAULT_BOLD);
            value.setMinHeight(dp(context,36));
            if(inline){
                name.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                value.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            }
            if(Build.VERSION.SDK_INT>=26){
                value.setMaxLines(1);
                value.setAutoSizeTextTypeUniformWithConfiguration(14,25,1,TypedValue.COMPLEX_UNIT_SP);
            }
            cell.addView(name,inline?new LinearLayout.LayoutParams(-2,-2):new LinearLayout.LayoutParams(-1,-2));
            cell.addView(value,inline?new LinearLayout.LayoutParams(0,-2,1):new LinearLayout.LayoutParams(-1,-2));
            pair.addView(cell,stack?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
            values[i]=value;
        }
        return values;
    }

    private static boolean narrow(Context context,int requiredWidth){
        android.content.res.Configuration c=context.getResources().getConfiguration();
        return c.screenWidthDp-64 < requiredWidth*c.fontScale;
    }

    static void addDays(LinearLayout box,JSONArray items){
        Context context=box.getContext();

        boolean dateAbove=narrow(context,236);
        int gap=dp(context,10);
        for(int i=-1;i<items.length();i++){
            JSONObject item=i<0?null:items.optJSONObject(i);
            LinearLayout row=new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0,gap,0,gap);
            if(i<0)row.setBackgroundColor(0xfff2f6fd);
            String[] labels=i<0
                ?new String[]{"日期","入园人数\n（去重）","入园人次\n（不去重）"}
                :new String[]{item.optString("date"),String.valueOf(item.optLong("settlement")),String.valueOf(item.optLong("passed"))};
            if(dateAbove&&i>=0){
                TextView date=text(context,labels[0],14,MUTED);
                date.setPadding(0,gap,0,0);
                box.addView(date,new LinearLayout.LayoutParams(-1,-2));
            }
            for(int col=dateAbove?1:0;col<3;col++){
                int size=i<0||col==0?14:16;
                TextView field=text(context,labels[col],size,i<0?MUTED:col==1?BLUE:INK);
                if(Build.VERSION.SDK_INT>=26){
                    field.setMaxLines(i<0?2:1);
                    field.setAutoSizeTextTypeUniformWithConfiguration(12,size,1,TypedValue.COMPLEX_UNIT_SP);
                }
                if(i<0&&col!=0)field.setContentDescription(col==1?PEOPLE:VISITS);
                row.addView(field,new LinearLayout.LayoutParams(0,-2,col==0?1.18f:1));
            }
            box.addView(row,new LinearLayout.LayoutParams(-1,-2));
            if(i>=0&&i<items.length()-1){
                android.view.View line=new android.view.View(context);
                line.setBackgroundColor(0xffe5ebf4);
                box.addView(line,new LinearLayout.LayoutParams(-1,dp(context,1)));
            }
        }
    }
}
