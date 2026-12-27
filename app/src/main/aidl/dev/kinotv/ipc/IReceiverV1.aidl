package dev.kinotv.ipc;

import dev.kinotv.ipc.IReceiverCallbackV1;
import dev.kinotv.ipc.ReceiverSnapshotParcel;

interface IReceiverV1 {
    int getVersion();
    ReceiverSnapshotParcel getSnapshot();
    void setMode(int mode, long requestId);
    void reject(String sessionId, long requestId);
    void stop(String sessionId, long requestId);
    void registerCallback(IReceiverCallbackV1 callback);
    void unregisterCallback(IReceiverCallbackV1 callback);
    void setLocale(String locale);
}
