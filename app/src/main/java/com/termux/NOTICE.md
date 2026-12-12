# Termux terminal libraries

`com.termux.terminal` (terminal-emulator), `com.termux.view` (terminal-view) and
`app/src/main/cpp/termux.c` are copied from
https://github.com/termux/termux-app at commit 8629e632fcb95da272221be327db653fb24befe9.

They derive from Terminal Emulator for Android (https://github.com/jackpal/Android-Terminal-Emulator)
and are released under the Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0),
as stated in termux-app's LICENSE.md. The rest of termux-app (GPLv3) is not used.

Only change: `com.termux.view.R` imports point to the app's `com.owlex.ai.R`.
