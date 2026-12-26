package com.lingluren.yikatong.terminal;
/** One stable decision per presentation; 1.5 seconds without a face rearms. */
public final class TerminalAttemptGate {
    private boolean consumed,unknownReported,repeatReported,repeatReady;
    private boolean hasPrevious,previousConsumed,previousUnknown,previousRepeat;
    private long previousUser;
    private long absentSince=-1,lastAbsent=-1,candidateSince=-1,lastSample=-1,candidateUser;
    private int samples;
    private long consumedUser;
    private String candidateFailure="";
    public boolean face(long now){absentSince=-1;if(consumed)return false;consumed=true;return true;}
    public boolean observing(){absentSince=-1;clearCandidate();return !consumed;}
    public boolean samePerson(long user){return consumed&&user>0&&user==consumedUser;}
    private synchronized void clearCandidate(){candidateSince=-1;lastSample=-1;samples=0;candidateFailure="";candidateUser=0;repeatReady=false;}
    public synchronized boolean repeatPending(){return repeatReady&&!repeatReported;}
    // Only consume the reminder after the previous on-screen result and speech
    // have finished. This never starts a new presentation or writes an event.
    public synchronized boolean claimRepeat(){
        if(!repeatPending())return false;
        repeatReported=true;return true;
    }
    public synchronized boolean decision(long user,String failure,long now){
        absentSince=-1;
        boolean matched=user>0&&failure.isEmpty();
        if(!matched&&unknownReported){clearCandidate();return false;}
        if(candidateSince<0||user!=candidateUser||!failure.equals(candidateFailure)||now-lastSample>1500){
            repeatReady=false;
            candidateSince=now;samples=0;candidateUser=user;candidateFailure=failure;
        }
        lastSample=now;samples++;
        if(matched&&samePerson(user)){
            repeatReady=samples>=3&&now-candidateSince>=600;
            return false;
        }
        if(samples<(matched?2:3)||now-candidateSince<(matched?200:600))return false;
        // A stable rejection is reportable once even directly after A. Never
        // erase A's lock on an intermittent mismatch or a failed liveness test.
        previousUser=consumedUser;previousConsumed=consumed;
        previousUnknown=unknownReported;previousRepeat=repeatReported;hasPrevious=true;
        consumed=true;unknownReported=!matched;
        if(matched){consumedUser=user;repeatReported=false;}
        clearCandidate();return true;
    }
    // No further SDK frame can start until the actor has either journaled this
    // decision or requested rollback. Never release A because B timed out.
    public synchronized void rollbackUnjournaled(){
        if(!hasPrevious)return;
        consumedUser=previousUser;consumed=previousConsumed;
        unknownReported=previousUnknown;repeatReported=previousRepeat;hasPrevious=false;
        interruptFrames();
    }
    public void absent(long now){
        clearCandidate();
        if(absentSince<0||now-lastAbsent>1500)absentSince=now;
        lastAbsent=now;
        if(now-absentSince>=500)unknownReported=false;
        if(now-absentSince>=1500){consumed=false;consumedUser=0;repeatReported=false;}
    }
    public void interruptFrames(){absentSince=-1;clearCandidate();}
    public synchronized void reset(){hasPrevious=false;consumed=false;consumedUser=0;unknownReported=false;repeatReported=false;interruptFrames();}
}
