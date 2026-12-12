# Compose and AndroidX ship their own keep rules.

# Termux terminal: termux.c's JNI symbols are Java_com_termux_terminal_JNI_*.
-keep class com.termux.terminal.JNI { *; }
