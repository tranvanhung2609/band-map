package com.xiaomi.xms.wearable;
import com.xiaomi.xms.wearable.Status;
import com.xiaomi.xms.wearable.IServiceConnectedListener;
import com.xiaomi.xms.wearable.auth.Permission;
import com.xiaomi.xms.wearable.auth.IPermissionCallback;
import com.xiaomi.xms.wearable.auth.IPermissionCheckCallback;
import com.xiaomi.xms.wearable.message.IMessageCallback;
import com.xiaomi.xms.wearable.message.IMessageListener;
import com.xiaomi.xms.wearable.node.INodeCallback;
import com.xiaomi.xms.wearable.node.IWearAppInstalledCallback;
import com.xiaomi.xms.wearable.node.IWearAppLaunchedCallback;
interface IWearableInterface {
    int getServiceApiLevel();                                                                   // 1
    void checkPermission(String did, in Permission p, IPermissionCheckCallback cb);            // 2
    void checkPermissionsPlaceholder3();                                                        // 3 (chưa dùng, giữ chỗ)
    void requestPermission(String did, in Permission[] ps, IPermissionCallback cb);           // 4
    void getConnectedNodes(INodeCallback cb);                                                   // 5
    void isWearAppInstalled(String did, IWearAppInstalledCallback cb);                         // 6
    void launchWearApp(String did, String pkg, IWearAppLaunchedCallback cb);                   // 7
    void queryPlaceholder8();                                                                   // 8
    void subscribePlaceholder9();                                                               // 9
    void unsubscribePlaceholder10();                                                            // 10
    void sendMessage(String did, in byte[] data, IMessageCallback cb);                         // 11
    void addListener(String did, IMessageListener l, IMessageCallback cb);                     // 12
    void removeListener(String did, IMessageCallback cb);                                      // 13
    void setServiceConnectedListener(IServiceConnectedListener l);                              // 14
}
