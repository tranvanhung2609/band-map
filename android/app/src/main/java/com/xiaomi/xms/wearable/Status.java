package com.xiaomi.xms.wearable;
import android.os.Parcel;
import android.os.Parcelable;
/** Kết quả trả về từ dịch vụ XMS của Mi Fitness. */
public final class Status implements Parcelable {
    public final int code;
    public Status(int code) { this.code = code; }
    public static final Creator<Status> CREATOR = new Creator<Status>() {
        public Status createFromParcel(Parcel p) { return new Status(p.readInt()); }
        public Status[] newArray(int n) { return new Status[n]; }
    };
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel d, int f) { d.writeInt(code); }
    public boolean isSuccess() { return code == 0; }
    public String describe() {
        switch (code) {
            case 0: return "SUCCESS";
            case -1: return "CANCELLED";
            case -2: return "TIMEOUT";
            case -3: return "INTERRUPTED";
            case -4: return "DISCONNECTED";
            case -5: return "PACKAGE_NOT_INSTALLED";
            case -6: return "SIGNATURE_VERIFY_FAILED";
            case -7: return "PERMISSION_DENIED";
            default: return "UNKNOWN(" + code + ")";
        }
    }
}
