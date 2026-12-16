package com.mobileslicer.nativebridge;

import java.nio.ByteBuffer;

/* loaded from: classes.dex */
public abstract class NativeEngineBridge {

    /* renamed from: a, reason: collision with root package name */
    public static final /* synthetic */ int f19547a = 0;

    static {
        System.loadLibrary("orca_engine");
    }

    public static final native boolean nativeAddSliceThumbnailRgba(long j5, int i, int i5, String str, String str2, byte[] bArr);

    public static final native boolean nativeCancelPlanning(long j5);

    public static final native void nativeClearGeneratedGcode(long j5);

    public static final native void nativeClearSliceThumbnails(long j5);

    public static final native void nativeConfigureRuntimePaths(String str, String str2);

    public static final native boolean nativeConvertStepToStl(long j5, String str, String str2, double d3, double d5);

    public static final native long nativeCreateEngine();

    public static final native long nativeCreateGcodeViewer();

    public static final native boolean nativeCutObject(long j5, String str);

    public static final native void nativeDestroyEngine(long j5);

    public static final native void nativeDestroyGcodeViewer(long j5);

    public static final native boolean nativeExtractModelMeshToStl(long j5, String str, String str2);

    public static final native String nativeGetEnrichedGcodeSummary(long j5);

    public static final native String nativeGetGcodeSummary(long j5);

    public static final native String nativeGetGcodeViewerLastError(long j5);

    public static final native String nativeGetGcodeViewerLastLoadMetrics(long j5);

    public static final native String nativeGetLastCutResultJson(long j5);

    public static final native String nativeGetLastError(long j5);

    public static final native String nativeGetLastSplitResultJson(long j5);

    public static final native String nativeGetThumbnailRequestsJson(long j5);

    public static final native boolean nativeLoadLatestSliceIntoGcodeViewer(long j5, long j6, long j7, long j8, int i, long j9);

    public static final native boolean nativeLoadModel(long j5, String str);

    public static final native boolean nativeLoadPlateModelsV2(long j5, String[] strArr, double[] dArr, int[] iArr, long[] jArr, String str);

    public static final native boolean nativeLoadPlateModelsV2WithSourcePaths(long j5, String[] strArr, String[] strArr2, double[] dArr, int[] iArr, long[] jArr, String str);

    public static final native boolean nativeLoadProject3mf(long j5, String str, long[] jArr);

    public static final native boolean nativePaintBeginSession(long j5, long j6, int i);

    public static final native boolean nativePaintCanRedo(long j5);

    public static final native boolean nativePaintCanUndo(long j5);

    public static final native boolean nativePaintClear(long j5);

    public static final native boolean nativePaintEndSession(long j5, boolean z5);

    public static final native String nativePaintGetOverlay(long j5);

    public static final native float[] nativePaintGetOverlayDeltaInterleaved(long j5);

    public static final native ByteBuffer nativePaintGetOverlayDeltaInterleavedBuffer(long j5);

    public static final native float[] nativePaintGetOverlayInterleaved(long j5);

    public static final native ByteBuffer nativePaintGetOverlayInterleavedBuffer(long j5);

    public static final native String nativePaintObjectBoundsJson(long j5, long j6);

    public static final native boolean nativePaintRedo(long j5);

    public static final native String nativePaintRemapColorSlots(long j5, String str, int[] iArr);

    public static final native String nativePaintSerialize(long j5);

    public static final native boolean nativePaintSetTool(long j5, int i, int i5, float f5, float f6, int i6);

    public static final native boolean nativePaintSetToolOptions(long j5, float f5, float f6, float[] fArr);

    public static final native boolean nativePaintStrokeBeginRay(long j5, float[] fArr, int i, int i5, float f5);

    public static final native boolean nativePaintStrokeEnd(long j5, boolean z5);

    public static final native boolean nativePaintStrokeMoveRay(long j5, float[] fArr, int i, int i5, float f5);

    public static final native boolean nativePaintUndo(long j5);

    public static final native double[] nativePlanAutoOrientation(long j5, String[] strArr, double[] dArr, int[] iArr, String str);

    public static final native String nativePlanLatestSlicePreviewRanges(long j5, long j6, long j7, long j8);

    public static final native double[] nativePlanPlateArrangement(long j5, String[] strArr, double[] dArr, int[] iArr, String str, boolean z5);

    public static final native boolean nativePrewarmPlatePlanningModels(long j5, String[] strArr);

    public static final native boolean nativeRenderGcodeViewer(long j5, float[] fArr, float[] fArr2);

    public static final native boolean nativeSetConfigJson(long j5, String str);

    public static final native boolean nativeSetGcodePreviewGeneration(long j5, long j6);

    public static final native boolean nativeSetGcodeViewerLayerRange(long j5, long j6, long j7);

    public static final native boolean nativeSetGcodeViewerPathVisibility(long j5, int i, int i5, boolean z5);

    public static final native boolean nativeSetGcodeViewerViewType(long j5, int i);

    public static final native boolean nativeShutdownGcodeViewer(long j5);

    public static final native boolean nativeSlice(long j5);

    public static final native boolean nativeSplitModelMeshToStls(long j5, String str, String str2, int i);

    public static final native void nativeTrimMemory();

    public static final native boolean nativeWriteBambuGcode3mfToFile(long j5, String str);

    public static final native boolean nativeWriteGcodeToFile(long j5, String str);

    public static final native boolean nativeWriteProject3mfToFile(long j5, String str);
}
