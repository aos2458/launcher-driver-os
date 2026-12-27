package com.bt;

import android.os.Parcel;
import android.os.Parcelable;

/**
 * Wire-compatible Parcelable matching the NWD Car Stereo factory Bluetooth service (com.bt.bc03).
 * Used to unpack com.bt.ACTION_GET_PAIR_DEVICE_RECORD, ACTION_BT_CONNECTION_CHANGE, and related
 * OEM Bluetooth broadcasts cleanly across 6-, 7-, and 8-field BC03 firmware revisions.
 */
public class BTDevice implements Parcelable {

    public String address;
    public String name;
    public int deviceClass;
    public int service;
    public int isPair;
    public int pairRecordIndex;
    public String obdPassword;
    public int isSinkDevice;

    public BTDevice() {
    }

    public BTDevice(String address, String name) {
        this.address = address;
        this.name = name;
    }

    private BTDevice(Parcel in) {
        address = in.readString();
        name = in.readString();
        deviceClass = in.readInt();
        service = in.readInt();
        isPair = in.readInt();
        pairRecordIndex = in.readInt();
        if (in.dataAvail() > 0) {
            obdPassword = in.readString();
        }
        if (in.dataAvail() > 0) {
            isSinkDevice = in.readInt();
        }
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeString(address);
        dest.writeString(name);
        dest.writeInt(deviceClass);
        dest.writeInt(service);
        dest.writeInt(isPair);
        dest.writeInt(pairRecordIndex);
        if (obdPassword != null) {
            dest.writeString(obdPassword);
        }
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<BTDevice> CREATOR = new Creator<BTDevice>() {
        @Override
        public BTDevice createFromParcel(Parcel source) {
            return new BTDevice(source);
        }

        @Override
        public BTDevice[] newArray(int size) {
            return new BTDevice[size];
        }
    };
}
