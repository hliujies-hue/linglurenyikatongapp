package com.lingluren.yikatong.terminal;

/** Stabilize a presentation. Only a live PASS can arm a repeat reminder. */
public final class TerminalAttemptGate {
    private static final long LEAVE_MS=1500, REPEAT_MS=3000;
    private long absentSince=-1,lastAbsent=-1,candidateSince=-1,lastSample=-1;
    private int samples;
    private long candidateUser,candidateUnknown;
    private String candidateFailure="";
    private long lastPassed,repeatAt=-1;
    private boolean repeatReady,returning;
    private static final class Presentation {
        long user,unknown;
        boolean consumed;
        String failure="";
        void copy(Presentation p){user=p.user;unknown=p.unknown;consumed=p.consumed;failure=p.failure;}
        void clear(){user=unknown=0;consumed=false;failure="";}
    }
    private final Presentation current=new Presentation(),previous=new Presentation();
    private boolean hasPrevious,updateDuringDecision;

    public synchronized boolean face(long now){
        absentSince=-1;
        if(current.consumed)return false;
        current.consumed=true;
        return true;
    }
    public synchronized boolean observing(){absentSince=-1;clearCandidate();return !current.consumed;}
    public synchronized boolean samePerson(long user){return user>0&&user==lastPassed;}
    public synchronized boolean vacant(){return absentSince>=0&&lastAbsent-absentSince>=LEAVE_MS;}
    public synchronized boolean returning(){return returning;}
    private void clearCandidate(){candidateSince=lastSample=-1;samples=0;candidateFailure="";candidateUser=candidateUnknown=0;repeatReady=returning=false;}
    public synchronized boolean repeatPending(){
        return repeatReady&&(repeatAt<0||lastSample-repeatAt>=REPEAT_MS);
    }
    // Always called after the prior live result and any speech have finished.
    // Time alone cannot trigger a reminder. The camera must see this person again.
    public synchronized boolean claimRepeat(){
        if(!repeatPending())return false;
        repeatAt=lastSample;returning=false;
        return true;
    }
    public synchronized void presented(boolean passed){
        if(!hasPrevious)return;
        hasPrevious=false;
        if(passed&&current.user>0&&current.failure.isEmpty()){
            lastPassed=current.user;
            repeatAt=-1;
        }else if(updateDuringDecision){
            current.clear();
            clearCandidate();
        }
        updateDuringDecision=false;
    }
    // A changed, acknowledged enrollment can invalidate a denial on this
    // handset. Never let somebody else's sync re-arm the current visitor.
    public synchronized void memberUpdated(long user){
        if(user>0&&user==current.user&&user!=lastPassed){
            if(hasPrevious){updateDuringDecision=true;return;}
            current.clear();
            clearCandidate();
        }
    }
    public synchronized boolean decision(long user,String failure,long now){
        return decision(user,failure,now,0);
    }
    public synchronized boolean decision(long user,String failure,long now,long unknown){
        absentSince=-1;
        boolean matched=user>0&&failure.isEmpty();
        boolean noMatch="NO_MATCH".equals(failure);
        // For the very first denial, unstable optional comparison scores
        // must not delay a valid no-match. Later denials require a stable switch.
        boolean comparing=noMatch&&"NO_MATCH".equals(current.failure);
        if(candidateSince<0||user!=candidateUser||(comparing&&unknown!=candidateUnknown)||
                !failure.equals(candidateFailure)||now-lastSample>LEAVE_MS){
            clearCandidate();
            candidateSince=now;candidateUser=user;candidateUnknown=unknown;candidateFailure=failure;
        }
        lastSample=now;samples++;
        long elapsed=now-candidateSince;
        if(matched&&samePerson(user)){
            boolean stayed=current.user==user;
            repeatReady=repeatReady||samples>=(stayed?3:2)&&elapsed>=(stayed?600:200);
            if(repeatReady&&!stayed){
                current.clear();current.consumed=true;current.user=user;returning=true;
                repeatAt=-1;
            }
            return false;
        }
        if(matched&&current.user==user)return false;
        if(!matched&&current.consumed&&current.user==0){
            // A failed liveness probe is not a second admission. A subsequent
            // live unknown, or a different stable unknown, deserves its own answer.
            if(!noMatch||("NO_MATCH".equals(current.failure)&&current.unknown==unknown))return false;
        }
        boolean quick=matched||(noMatch&&unknown>0);
        if(samples<(quick?2:3)||elapsed<(quick?200:600))return false;
        previous.copy(current);hasPrevious=true;updateDuringDecision=false;
        current.consumed=true;current.user=matched?user:0;
        current.failure=failure;current.unknown=unknown;
        clearCandidate();
        return true;
    }
    // Only an attempt that never reached the journal may be rolled back.
    public synchronized void rollbackUnjournaled(){
        if(!hasPrevious)return;
        current.copy(previous);hasPrevious=false;
        interruptFrames();
    }
    public synchronized void absent(long now){
        clearCandidate();
        if(absentSince<0||now-lastAbsent>LEAVE_MS)absentSince=now;
        lastAbsent=now;
        if(now-absentSince>=500&&current.user==0&&!current.failure.isEmpty())current.clear();
        if(vacant()){
            // A gap ends this presentation, not the last successful admission.
            current.clear();repeatAt=-1;hasPrevious=false;
        }
    }
    public synchronized void interruptFrames(){absentSince=lastAbsent=-1;clearCandidate();}
    public synchronized void reset(){hasPrevious=false;previous.clear();current.clear();lastPassed=0;repeatAt=-1;interruptFrames();}
}
