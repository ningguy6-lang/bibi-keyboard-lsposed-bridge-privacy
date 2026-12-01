-keep class com.brycewg.asrkb.imebridge.ImeBridgeHook { *; }
-keep class com.brycewg.asrkb.imebridge.BridgeVisualPrefsProvider { *; }
-keep class com.brycewg.asrkb.imebridge.BridgeVisualPrefs { *; }
-keep class com.brycewg.asrkb.imebridge.BridgeVisualPrefs$VisualConfig { *; }
-keep class com.brycewg.asrkb.imebridge.BridgeContract { *; }
-keep class com.brycewg.asrkb.imebridge.BridgeVisualSettingsActivity { *; }

# The settings screen has no paste targets. Compose can skip the clipboard
# type check when constructing its accessibility actions.
-assumenosideeffects class androidx.compose.ui.platform.AndroidClipboardManager {
    public boolean hasText() return false;
}
