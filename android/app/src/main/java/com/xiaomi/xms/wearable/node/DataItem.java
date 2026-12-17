package com.xiaomi.xms.wearable.node;
import android.os.Parcel;
import android.os.Parcelable;
public final class DataItem implements Parcelable {
    public final int id;
    public DataItem(int id) { this.id = id; }
    public static final Creator<DataItem> CREATOR = new Creator<DataItem>() {
        public DataItem createFromParcel(Parcel p) { return new DataItem(p.readInt()); }
        public DataItem[] newArray(int n) { return new DataItem[n]; }
    };
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel d, int f) { d.writeInt(id); }
}
