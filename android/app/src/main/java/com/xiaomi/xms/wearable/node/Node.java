package com.xiaomi.xms.wearable.node;
import android.os.Parcel;
import android.os.Parcelable;
public final class Node implements Parcelable {
    public final String id, name;
    public Node(String id, String name) { this.id = id; this.name = name; }
    public static final Creator<Node> CREATOR = new Creator<Node>() {
        public Node createFromParcel(Parcel p) { return new Node(p.readString(), p.readString()); }
        public Node[] newArray(int n) { return new Node[n]; }
    };
    public int describeContents() { return 0; }
    public void writeToParcel(Parcel d, int f) { d.writeString(id); d.writeString(name); }
}
