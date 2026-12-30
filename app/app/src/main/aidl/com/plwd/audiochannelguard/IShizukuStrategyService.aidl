package com.plwd.audiochannelguard;

interface IShizukuStrategyService {
    String probePermissions();
    int findAccessibilityStrategyId();
    String[] getPreferredDevices(int strategyId);
    boolean applyPreferredDevice(int strategyId, int deviceType, String address);
    boolean restorePreferredDevices(int strategyId, in String[] previousDevices);
    void destroy();
}
