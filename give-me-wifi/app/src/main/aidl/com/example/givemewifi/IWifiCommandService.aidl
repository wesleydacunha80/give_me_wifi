package com.example.givemewifi;

import android.os.Bundle;

interface IWifiCommandService {
    void destroy() = 16777114;
    Bundle executeDisconnect() = 1;
    Bundle executeConnectNetwork(String ssid, String mode, String passphrase) = 2;
}
