package local.workspace.bridge;

interface IHostBridge {
    int identity() = 0;
    String cpuTimes() = 1;
    void destroy() = 16777114;
}
