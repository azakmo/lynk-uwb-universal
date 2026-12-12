import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import android.os.Binder;
import android.os.IBinder;
import android.os.RemoteException;
import android.os.WorkSource;
import com.oplus.app.IOplusHansFreezeManager;
import com.oplus.app.IOplusProtectConnection;

public class LynkHansWake {
  private static final String STAGE_PROTECT_CALLER = "OplusCustomizeProtectService";
  private static final int STAGE_PROTECT_TYPE_ALL = 12; // OplusWhiteListManager.TYPE_FILTER_ALL_SELF_PROTECT_PKG (queried by Athena q0.g.u)
  private static final long STAGE_PROTECT_TIMEOUT_MS = 3600_000L; // 60 min (renewed every 15 min)
  private static final long STAGE_PROTECT_RENEW_MS = 900_000L;    // 15 min

  private static boolean isFrozen(Object oam, Method mFrozen, String pkg, int uid) {
    try {
      return Boolean.TRUE.equals(mFrozen.invoke(oam, pkg, uid));
    } catch (Throwable t) {
      return false;
    }
  }

  private static boolean addStageProtect(Object oam, String pkg, IOplusProtectConnection conn) {
    try {
      Method mAdd = oam.getClass().getMethod(
          "addStageProtectInfo",
          String.class, String.class, List.class, String.class, long.class, IOplusProtectConnection.class);
      // Arg1 = callerPkg ("OplusCustomizeProtectService"), Arg2 = protectPkg ("com.lynkco.customer"), reason = "legacy_call"
      mAdd.invoke(oam, STAGE_PROTECT_CALLER, pkg, null, "legacy_call", STAGE_PROTECT_TIMEOUT_MS, conn);
      return true;
    } catch (Throwable t) {
      System.out.println("STAGE_PROTECT_ADD_ERR " + t);
      System.out.flush();
      return false;
    }
  }

  private static void removeStageProtect(Object oam, String pkg) {
    try {
      Method mRm = oam.getClass().getMethod("removeStageProtectInfo", String.class, String.class);
      mRm.invoke(oam, pkg, STAGE_PROTECT_CALLER);
    } catch (Throwable ignored) {}
  }

  private static boolean hasStageProtect(Object oam, String pkg) {
    try {
      Method mGet = oam.getClass().getMethod("getStageProtectList", int.class);
      Object res = mGet.invoke(oam, STAGE_PROTECT_TYPE_ALL);
      if (res instanceof List<?>) {
        for (Object item : (List<?>) res) {
          if (item != null && item.toString().contains(pkg)) {
            return true;
          }
        }
      }
    } catch (Throwable ignored) {}
    return false;
  }

  private static void doWake(Object oam, Method mFrozen, String pkg, int uid, int holdMs) throws Exception {
    boolean frozenBefore = isFrozen(oam, mFrozen, pkg, uid);

    Class<?> smCls = Class.forName("android.os.ServiceManager");
    IBinder b = (IBinder) smCls.getMethod("getService", String.class).invoke(null, "power");
    Object pm = Class.forName("android.os.IPowerManager$Stub")
        .getMethod("asInterface", IBinder.class)
        .invoke(null, b);

    WorkSource ws = new WorkSource();
    ws.getClass().getMethod("add", int.class, String.class).invoke(ws, uid, pkg);
    Binder token = new Binder();

    Method acq = null;
    for (Method m : pm.getClass().getMethods()) {
      if ("acquireWakeLock".equals(m.getName())) {
        acq = m;
        break;
      }
    }
    if (acq == null) {
      System.out.println("ERR_NO_ACQUIRE");
      return;
    }

    Class<?>[] pt = acq.getParameterTypes();
    Object[] params = new Object[pt.length];
    params[0] = token;
    params[1] = 1; // PARTIAL_WAKE_LOCK
    params[2] = "lynk:key_unfreeze";
    params[3] = "android";
    params[4] = ws;
    for (int i = 5; i < pt.length; i++) {
      if (pt[i] == int.class) params[i] = 0;
      else if (pt[i] == boolean.class) params[i] = false;
      else params[i] = null;
    }

    try {
      acq.invoke(pm, params);
      long deadline = System.currentTimeMillis() + 500L;
      while (isFrozen(oam, mFrozen, pkg, uid) && System.currentTimeMillis() < deadline) {
        Thread.sleep(20L);
      }
      if (holdMs > 0) {
        Thread.sleep(holdMs);
      }
    } finally {
      try {
        pm.getClass().getMethod("releaseWakeLock", IBinder.class, int.class).invoke(pm, token, 0);
      } catch (Throwable ignored) {}
    }

    boolean frozenAfter = isFrozen(oam, mFrozen, pkg, uid);
    System.out.println("WAKE " + (frozenBefore ? "WAS_FROZEN" : "WAS_ACTIVE")
        + " -> " + (frozenAfter ? "FROZEN" : "UNFROZEN"));
  }

  private static void doHold(final Object oam, Method mFrozen, final String pkg, final int uid) throws Exception {
    Class<?> smCls = Class.forName("android.os.ServiceManager");
    IBinder b = (IBinder) smCls.getMethod("getService", String.class).invoke(null, "oplus_freeze");
    if (b == null) {
      System.out.println("HOLD_ERR no oplus_freeze service");
      System.exit(2);
    }
    final IOplusHansFreezeManager mgr = IOplusHansFreezeManager.Stub.asInterface(b);
    final CountDownLatch resultLatch = new CountDownLatch(1);
    final int[] errCode = new int[] { 0 };
    final boolean[] ok = new boolean[] { false };
    final Object stayLock = new Object();

    b.linkToDeath(new IBinder.DeathRecipient() {
      @Override
      public void binderDied() {
        synchronized (stayLock) {
          stayLock.notifyAll();
        }
        System.exit(3);
      }
    }, 0);

    IOplusProtectConnection.Stub conn = new IOplusProtectConnection.Stub() {
      @Override
      public void onSuccess() throws RemoteException {
        ok[0] = true;
        System.out.println("HOLD_OK uid=" + uid + " pkg=" + pkg);
        System.out.flush();
        resultLatch.countDown();
      }

      @Override
      public void onError(int code) throws RemoteException {
        errCode[0] = code;
        System.out.println("HOLD_ERR code=" + code);
        System.out.flush();
        resultLatch.countDown();
      }

      @Override
      public void onTimeout() throws RemoteException {
        System.out.println("HOLD_TIMEOUT uid=" + uid);
        System.out.flush();
        synchronized (stayLock) {
          stayLock.notifyAll();
        }
      }
    };

    Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
      @Override
      public void run() {
        try {
          removeStageProtect(oam, pkg);
        } catch (Throwable ignored) {}
        try {
          mgr.cancelFrozenDelay(uid);
        } catch (Throwable ignored) {}
      }
    }));

    // 1. Hans FreezerExempt (timeout=0L -> ColorOS Internal keep-alive, blocks StrictMode-3 & LcdOff freeze)
    mgr.requestFrozenDelay(uid, pkg, 0L, "lynk_dk_ble", conn);

    resultLatch.await(3, TimeUnit.SECONDS);
    if (!ok[0]) {
      System.out.println("HOLD_FAIL err=" + errCode[0]);
      System.out.flush();
      System.exit(1);
    }

    // 2. ColorOS StageProtect (Athena Ln1/o0 type=4 highest-priority anti-kill, blocks o-kill(4008) & FastClear[4012])
    final IOplusProtectConnection.Stub spConn = new IOplusProtectConnection.Stub() {
      @Override public void onSuccess() throws RemoteException {}
      @Override public void onError(int code) throws RemoteException {
        System.out.println("STAGE_PROTECT_CB_ERR code=" + code);
        System.out.flush();
      }
      @Override public void onTimeout() throws RemoteException {}
    };
    addStageProtect(oam, pkg, spConn);
    boolean spActive = hasStageProtect(oam, pkg);
    System.out.println("STAGE_PROTECT=" + (spActive ? "OK" : "FAIL") + " pkg=" + pkg);
    System.out.flush();

    // Also ensure currently unfrozen if it was frozen before
    if (isFrozen(oam, mFrozen, pkg, uid)) {
      doWake(oam, mFrozen, pkg, uid, 80);
    }

    // Block silently at 0% CPU; renew StageProtect every 15 min until killed on HOME_SLEEP
    synchronized (stayLock) {
      while (true) {
        try {
          stayLock.wait(STAGE_PROTECT_RENEW_MS);
          addStageProtect(oam, pkg, spConn);
        } catch (InterruptedException e) {
          break;
        }
      }
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length < 3) {
      System.out.println("USAGE: LynkHansWake <check|wake|hold|cancel> <pkg> <uid> [holdMs]");
      return;
    }
    String mode = args[0];
    String pkg = args[1];
    int uid = Integer.parseInt(args[2]);
    int holdMs = args.length >= 4 ? Integer.parseInt(args[3]) : 180;

    Class<?> oamCls = Class.forName("android.app.OplusActivityManager");
    Object oam = oamCls.getDeclaredConstructor().newInstance();
    Method mFrozen = oamCls.getMethod("isFrozenByHans", String.class, int.class);

    if ("check".equals(mode)) {
      boolean frozenBefore = isFrozen(oam, mFrozen, pkg, uid);
      boolean sp = hasStageProtect(oam, pkg);
      System.out.println((frozenBefore ? "FROZEN" : "UNFROZEN") + " STAGE_PROTECT=" + (sp ? "YES" : "NO"));
      return;
    }

    if ("cancel".equals(mode)) {
      removeStageProtect(oam, pkg);
      Class<?> smCls = Class.forName("android.os.ServiceManager");
      IBinder b = (IBinder) smCls.getMethod("getService", String.class).invoke(null, "oplus_freeze");
      if (b != null) {
        IOplusHansFreezeManager mgr = IOplusHansFreezeManager.Stub.asInterface(b);
        mgr.cancelFrozenDelay(uid);
      }
      boolean spAfter = hasStageProtect(oam, pkg);
      System.out.println("CANCEL_OK uid=" + uid + " STAGE_PROTECT=" + (spAfter ? "YES" : "NO"));
      return;
    }

    if ("hold".equals(mode)) {
      doHold(oam, mFrozen, pkg, uid);
      return;
    }

    doWake(oam, mFrozen, pkg, uid, holdMs);
  }
}
