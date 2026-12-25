package com.tutk.IOTC;

import java.util.ArrayList;
import java.util.Iterator;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public class NebulaAbort {
    private ArrayList<Long> mAbortTargets = new ArrayList<>();
    private boolean mAbort = false;

    private native void Nebula_API_Abort(long j);

    private synchronized void onAvailable(long j) {
        try {
            if (this.mAbort) {
                Nebula_API_Abort(j);
            } else {
                this.mAbortTargets.add(Long.valueOf(j));
            }
        } catch (Throwable th) {
            throw th;
        }
    }

    private synchronized void onUnavailable(long j) {
        this.mAbortTargets.remove(Long.valueOf(j));
    }

    public synchronized void abort() {
        this.mAbort = true;
        Iterator<Long> it = this.mAbortTargets.iterator();
        while (it.hasNext()) {
            Nebula_API_Abort(it.next().longValue());
        }
    }
}
