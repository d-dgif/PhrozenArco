package com.tutk.IOTC;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public enum LogLevel {
    LEVEL_VERBOSE(0),
    LEVEL_DEBUG(1),
    LEVEL_INFO(2),
    LEVEL_WARNING(3),
    LEVEL_ERROR(4),
    LEVEL_SILENCE(5);

    private int value;

    LogLevel(int i) {
        this.value = i;
    }

    public int getValue() {
        return this.value;
    }
}
