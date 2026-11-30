package local.workspace.bridge;

interface IHostBridge {
    int identity() = 0;
    String procSnapshot() = 1;
    void destroy() = 16777114;
}
