package com.xiaomi.xms.wearable.auth;
import android.os.Parcel;
import android.os.Parcelable;
public final class Permission implements Parcelable {
    public static final Permission DEVICE_MANAGER = new Permission("data_manager");
    public static final Permission NOTIFY = new Permission("notify");
    public final String name;
    public Permission(String name) { this.name = name; }
    public static final Creator<Permission> CREATOR = new Creator<Permission>() {
        public Permission createFromParcel(Parcel p) { return new Permission(p.readString()); }
        public Permission[] newArray(int n) { return new Permission[n]; }
    };
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel d, int f) { d.writeString(name); }
}
