package io.github.nixnaug.flow;

import android.os.ParcelFileDescriptor;

/** 以 shell 身份运行的一端，由自带的热点助手或 Shizuku 启动，见 HotspotShell。 */
interface IHotspotShell {
    /** Shizuku 用固定编号通知旧版本退出。 */
    void destroy() = 16777114;

    /**
     * 准备好热点的出口网络，返回它的 TUN。current 是 App 手里还开着的网络名：
     * 仍然有效时接着用它，返回 null。
     */
    ParcelFileDescriptor open(String current, IBinder client) = 1;

    /** 出口网络的网卡名。 */
    String name() = 2;

    /** 热点现在实际走的网卡，没有就是空串。 */
    String upstream() = 3;

    /** 重启这些类型的共享，让系统重新选出口。返回空串表示成功。 */
    String restart(in int[] types) = 4;

    /** 打开这种共享。返回空串表示成功。 */
    String start(int type) = 7;

    /** 只关掉这些类型的共享。 */
    void stop(in int[] types) = 6;

    /** 关掉这些类型的共享，然后撤掉出口网络。 */
    void close(in int[] types) = 5;

    /** App 更新后，用新的安装包重新启动自己。只用于自带的热点助手。 */
    void relaunch() = 8;
}
