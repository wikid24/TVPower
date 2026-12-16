# TV Power PC Server Changelog

## v2.1.4 (2026-12-16)
- Removed **Hide Tray Icon (Service Keeps Running)** from the Windows tray menu so the taskbar icon always stays visible whenever the Windows Service is running.

## v2.1.3 (2026-12-16)
- Synthesized Windows keyboard input using direct PS/2 Set-1 hardware scan codes (`KEYEVENTF_SCANCODE`) with a 40 ms key hold (plus matching Linux `uinput`/`XTest` hold timing) so function keys (`F1`–`F12`), arrows, modifiers, and shortcuts work reliably across all apps, including DirectInput/Raw Input and polling emulators.
- Added a brief one-time first-run prompt offering the optional Windows Service setup for controlling apps that require administrator rights, UAC prompts, and the Windows login screen.
- Added a warning confirmation dialog before uninstalling the Windows Service and clarified tray menu and README descriptions.

## v2.1.2 (2026-12-16)
- Fixed resuming User Mode automatically after uninstalling the Windows Service so paired devices stay responsive immediately.

## v2.1.1 (2026-12-16)
- Improved seamless handoff between Windows Service mode and User Mode when installing or uninstalling the service from the tray icon.

## v2.1.0 (2026-12-16)
- Added live host Caps Lock & Scroll Lock state streaming (Windows & Linux) to reflect physical keyboard lock state on the Android remote.
- Cleaned up the Windows tray menu (Install/Uninstall Windows Service, Start on Windows Boot when service is not installed, Clear All Paired Devices, and mutually exclusive Firewall toggle).
