package com.example.backgroundkiller;

interface IShizukuShellService {
    void destroy() = 16777114;
    String executeArgs(String argsJson) = 1;
    int getUid() = 2;
    boolean isProcessAlive(String packageName) = 3;
}
