package local.workspace.bridge;

interface IHostBridge {
    int identity() = 0;
    String procSnapshot() = 1;
    String radioSnapshot(boolean wifi, boolean bluetooth) = 2;
    void destroy() = 16777114;
}
