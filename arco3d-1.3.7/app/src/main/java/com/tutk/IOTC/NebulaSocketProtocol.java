package com.tutk.IOTC;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public enum NebulaSocketProtocol {
    NEBULA_PROTO_TCP(0),
    NEBULA_PROTO_UDP(1);

    private int value;

    NebulaSocketProtocol(int i) {
        this.value = i;
    }

    public int getValue() {
        return this.value;
    }
}
