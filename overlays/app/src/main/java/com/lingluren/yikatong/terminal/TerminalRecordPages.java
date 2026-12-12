package com.lingluren.yikatong.terminal;

import java.util.Arrays;

/** Lives only on the records screen. No history rows are retained here. */
final class TerminalRecordPages {
    private static final long MAX_AGE_MS=60000L;
    private Request active,summary;
    private String key="";
    private long total,expires;

    static final class Request {
        final String scope,key;
        final String[] filters;
        final long scenic;
        final int page;
        Request(String scope,String[] filters,long scenic,int page,String key){
            this.scope=scope;
            this.filters=filters.clone();
            this.scenic=scenic;
            this.page=page;
            this.key=key;
        }
    }
    void clear(){active=summary=null;key="";}
    Request begin(String scope,String[] filters,long scenic,int page,long now){
        boolean same=summary!=null&&now<expires&&summary.scope.equals(scope)
            &&summary.scenic==scenic&&Arrays.equals(summary.filters,filters);
        active=new Request(scope,filters,scenic,page,same?key:"");
        return active;
    }
    boolean current(Request request){return active==request;}
    private boolean matchesSummary(Request request,String scope,int page,long count,String responseKey){
        return current(request)&&!scope.isEmpty()&&request.scope.equals(scope)&&request.page==page
            &&!request.key.isEmpty()&&request.key.equals(responseKey)&&count==total;
    }
    Request refreshExpired(Request request,String scope,int page,long count,String responseKey,long now){
        if(now<expires||!matchesSummary(request,scope,page,count,responseKey))return null;
        // Only compact responses with the original key can enter this branch.
        // A full reread has no key and cannot start a second retry.
        clear();
        return begin(scope,request.filters,request.scenic,request.page,now);
    }
    boolean accept(Request request,String scope,int page,long count,String responseKey,
                   boolean unchanged,boolean full,long now){
        if(unchanged){
            return now<expires&&matchesSummary(request,scope,page,count,responseKey);
        }
        if(!full||!current(request)||scope.isEmpty()||!request.scope.equals(scope)||page!=request.page||count<0)return false;
        // An older server always returns the full response without a key.
        summary=request;
        total=count;
        key=responseKey.matches("[a-f0-9]{64}")?responseKey:"";
        expires=now+MAX_AGE_MS;
        return true;
    }
}
