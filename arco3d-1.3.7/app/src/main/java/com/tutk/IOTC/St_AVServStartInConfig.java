package com.tutk.IOTC;

import com.tutk.IOTC.AVAPIs;

/* compiled from: r8-map-id-ff211b773b48a99aef7d9355af51d6ba16974bc22c42b165cd8199dfac3465e3 */
/* loaded from: /home/user/work/phrozengo/apk/classes2.dex */
public class St_AVServStartInConfig {
    public int accept_empty_password;
    public int disable_fec;
    public int iotc_channel_id;
    public int iotc_session_id;
    public int resend;
    public int security_mode;
    public int server_type;
    public int support_audio_on_connect;
    public int support_video_on_connect;
    public int timeout_sec;
    public AVAPIs.avPasswordAuthFn password_auth = null;
    public AVAPIs.avTokenAuthFn token_auth = null;
    public AVAPIs.avTokenRequestFn token_request = null;
    public AVAPIs.avTokenDeleteFn token_delete = null;
    public AVAPIs.avIdentityArrayRequestFn identity_array_request = null;
    public AVAPIs.avAbilityRequestFn ability_request = null;
    public AVAPIs.avChangePasswordRequestFn change_password_request = null;
    public AVAPIs.avJsonCtrlRequestFn json_request = null;
    public String dtls_cipher_suites = null;
}
