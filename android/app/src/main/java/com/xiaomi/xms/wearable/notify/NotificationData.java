package com.xiaomi.xms.wearable.notify;
import android.os.Parcel;
import android.os.Parcelable;
public final class NotificationData implements Parcelable {
    public final String title, content;
    public NotificationData(String title, String content) { this.title = title; this.content = content; }
    public static final Creator<NotificationData> CREATOR = new Creator<NotificationData>() {
        public NotificationData createFromParcel(Parcel p) { return new NotificationData(p.readString(), p.readString()); }
        public NotificationData[] newArray(int n) { return new NotificationData[n]; }
    };
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel d, int f) { d.writeString(title); d.writeString(content); }
}
