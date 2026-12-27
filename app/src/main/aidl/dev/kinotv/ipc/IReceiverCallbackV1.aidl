package dev.kinotv.ipc;

import dev.kinotv.ipc.ReceiverSnapshotParcel;

interface IReceiverCallbackV1 {
    oneway void onSnapshotChanged(in ReceiverSnapshotParcel snapshot);
}
