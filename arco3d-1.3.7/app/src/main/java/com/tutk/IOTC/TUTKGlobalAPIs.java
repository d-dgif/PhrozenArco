package com.tutk.IOTC;

import com.tutk.IOTC.util.LoadLibrary;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public class TUTKGlobalAPIs {
    public static final int TUTK_ER_ALREADY_INITIALIZED = -1001;
    public static final int TUTK_ER_INVALID_ARG = -1002;
    public static final int TUTK_ER_INVALID_LICENSE_KEY = -1004;
    public static final int TUTK_ER_MEM_INSUFFICIENT = -1003;
    public static final int TUTK_ER_NOT_SUPPORT = -1006;
    public static final int TUTK_ER_NO_LICENSE_KEY = -1005;
    public static final int TUTK_ER_NoERROR = 0;

    static {
        LoadLibrary.load("TUTKGlobalAPIs");
    }

    public static native String TUTK_Get_Version_String();

    public static native int TUTK_SDK_Set_License_Key(String str);

    public static native int TUTK_SDK_Set_Region(TUTKRegion tUTKRegion);

    public static native int TUTK_SDK_Set_Region_Code(String str);

    public static native int TUTK_Set_Log_Attr(St_LogAttr st_LogAttr);
}
