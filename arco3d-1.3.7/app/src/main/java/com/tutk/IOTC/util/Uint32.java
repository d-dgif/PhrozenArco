package com.tutk.IOTC.util;

import java.nio.ByteBuffer;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public class Uint32 {
    public static byte[] toByteArray(int i) {
        ByteBuffer byteBuffer = toByteBuffer(i);
        byte[] bArr = new byte[byteBuffer.remaining()];
        byteBuffer.get(bArr);
        return bArr;
    }

    public static ByteBuffer toByteBuffer(int i) {
        ByteBuffer allocate = ByteBuffer.allocate(4);
        allocate.putInt(i);
        allocate.position(0);
        return allocate;
    }

    public static int toInteger(ByteBuffer byteBuffer, int i) {
        return byteBuffer.getInt(i);
    }
}
