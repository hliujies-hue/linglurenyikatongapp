import com.lingluren.yikatong.terminal.TerminalAttemptGate;
public final class TerminalAttemptGateTest {
 static void check(boolean value){if(!value)throw new AssertionError("Attempt gate violated");}
 public static void main(String[] args){TerminalAttemptGate g=new TerminalAttemptGate();check(g.face(0));for(int t=1;t<1000;t++)check(!g.face(t));g.absent(1000);g.absent(2499);check(!g.face(2500));g.absent(3000);g.absent(4500);check(g.face(4501));check(!g.face(4502));g.reset();check(g.face(4503));g.reset();check(!g.decision(0,"NO_MATCH",0));check(g.observing());check(!g.decision(42,"",100));check(g.decision(42,"",300));check(!g.observing());check(!g.decision(42,"",500));
 g.absent(1000);g.absent(2500);check(!g.decision(0,"NO_MATCH",2501));check(!g.decision(0,"NO_MATCH",2801));check(g.decision(0,"NO_MATCH",3101));
 g.reset();check(!g.decision(42,"",0));check(!g.decision(43,"",250));check(g.decision(43,"",450));
 g.reset();check(!g.decision(42,"",0));check(!g.decision(42,"",2000));check(g.decision(42,"",2200));
 g.reset();long clock=10000;
 for(int cycle=0;cycle<30;cycle++){
  g.reset();check(!g.decision(0,"NO_MATCH",clock));check(!g.decision(0,"NO_MATCH",clock+300));check(g.decision(0,"NO_MATCH",clock+600));
  check(!g.decision(42,"",clock+1900));check(g.decision(42,"",clock+2100));check(!g.decision(42,"",clock+2400));
  check(!g.decision(43,"",clock+3500));check(g.decision(43,"",clock+3700));clock+=5000;
 }
 g.reset();
 check(!g.decision(42,"",10));check(g.decision(42,"",210));
 g.absent(800);g.interruptFrames();
 check(!g.decision(42,"",3100));check(!g.decision(42,"",3400));
 check(!g.decision(43,"",3700));g.interruptFrames();
 check(!g.decision(43,"",4050));check(g.decision(43,"",4250));
 g.absent(4800);g.absent(6300);
 check(!g.decision(42,"",6400));check(g.decision(42,"",6600));
 g.reset();check(!g.decision(42,"",7000));check(g.decision(42,"",7200));
 g.reset();check(!g.decision(42,"",10));check(g.decision(42,"",210));
 g.absent(400);check(!g.observing());check(!g.observing());g.absent(1950);
 check(!g.decision(42,"",2200));check(!g.decision(42,"",2450));
 // No empty frame between visitors. An unknown must get one stable denial
 // without erasing A's admission guard if it was only a temporary mismatch.
 for(String failure:new String[]{"NO_MATCH","LIVENESS_FAILED"}){
  g.reset();check(!g.decision(42,"",0));check(g.decision(42,"",200));g.presented(true);
  check(!g.decision(0,failure,400));check(!g.decision(0,failure,700));
  check(g.decision(0,failure,1000));
  for(long now=1300;now<9500;now+=300)check(!g.decision(0,failure,now));
  check(!g.decision(42,"",9700));check(!g.decision(42,"",10000));
  check(!g.decision(0,"NO_MATCH",10400));check(!g.decision(0,"NO_MATCH",10700));check(g.decision(0,"NO_MATCH",11000));
  check(!g.decision(43,"",11200));check(g.decision(43,"",11400));
 }
 g.reset();check(!g.decision(42,"",0));check(g.decision(42,"",200));g.presented(true);
 g.absent(300);g.absent(850);
 check(!g.decision(42,"",900));check(!g.decision(42,"",1200));
 check(!g.decision(0,"NO_MATCH",1400));check(!g.decision(0,"NO_MATCH",1700));check(g.decision(0,"NO_MATCH",2000));
 g.absent(2150);g.absent(2700);
 check(!g.decision(0,"NO_MATCH",2800));check(!g.decision(0,"NO_MATCH",3100));check(g.decision(0,"NO_MATCH",3400));
 check(!g.decision(42,"",3500));check(!g.decision(42,"",3800));
 // A timeout before journaling B must restore A's lock. Interrupted frame
 // delivery is not proof that A left, even after a large gap on the clock.
 g.reset();check(!g.decision(42,"",0));check(g.decision(42,"",200));g.presented(true);
 check(!g.decision(43,"",300));check(g.decision(43,"",500));g.rollbackUnjournaled();
 check(!g.decision(42,"",600));check(!g.decision(42,"",900));check(!g.claimRepeat());
 check(!g.decision(42,"",1200));check(g.claimRepeat());check(!g.claimRepeat());
 check(!g.decision(0,"NO_MATCH",1300));check(!g.decision(0,"NO_MATCH",1600));check(g.decision(0,"NO_MATCH",1900));
 g.rollbackUnjournaled();
 g.absent(2200);g.absent(6000);
 check(!g.decision(42,"",6100));check(!g.decision(42,"",6400));check(!g.decision(42,"",6700));check(g.claimRepeat());
 check(!g.decision(43,"",6800));check(g.decision(43,"",7000));g.presented(true);
 check(!g.decision(43,"",7300));check(!g.decision(43,"",7600));check(!g.decision(43,"",7900));check(g.claimRepeat());
 g.reset();g.rollbackUnjournaled();check(!g.decision(43,"",8000));check(g.decision(43,"",8200));
 // Known denials are never announced as a repeat and cannot erase the last pass.
 g.reset();check(!g.decision(7,"",0));check(g.decision(7,"",200));g.presented(true);
 for(int i=1;i<=5;i++){
  long t=4000L*i;
  check(!g.decision(7,"",t));check(!g.decision(7,"",t+300));check(!g.decision(7,"",t+600));
  check(g.claimRepeat());check(!g.claimRepeat());
 }
 check(!g.decision(8,"",21000));check(g.decision(8,"",21200));
 for(long t=21400;t<=25000;t+=200){check(!g.decision(8,"",t));check(!g.claimRepeat());}
 check(!g.decision(7,"",25200));check(!g.decision(7,"",25400));check(g.claimRepeat());
 g.absent(26000);g.absent(27500);
 check(!g.decision(7,"",27700));check(!g.decision(7,"",27900));check(g.claimRepeat());
 System.out.println("PASS: stable identity, transient rejection, quality guidance, known to unknown, short gap, same-person lock, stale frame gap and camera restart");}
}
