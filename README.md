# Aura XR Launcher — Immersive (Jetpack XR)

A real-space holographic Android XR app launcher (`com.charli.auraxrlauncher.immersive`) built with **Jetpack XR** (`androidx.xr.runtime:1.0.0`, `androidx.xr.scenecore:1.0.1`, `androidx.xr.compose:1.0.0-rc02`, `androidx.xr.arcore:1.0.0`).

Instead of displaying apps inside a flat floating window, every app appears as a **3D holographic glass orb** (`GltfModelEntity` + borderless circular icon medallion) arranged in a curved 3D spherical constellation around you. Reach out and grab/pull an orb toward you (or pinch-tap) to launch the app.

## Features
- **Real-space 3D spherical constellation:** 3×6 main grid (`1.05 m` radius, `±46°` azimuth) + upper active/open halo arc (`0.94 m` radius, `+24°` elevation) facing inward toward you.
- **Physical grab-to-launch:** Uses `MovableComponent.createCustomMovable` + `InteractableComponent` + `GrabLaunchDetector` (`>= 0.08 m` pull toward user or `>= 0.12 m` total drag arms the orb glowing emerald-cyan → release to launch; short accidental drags snap cleanly back home; quick pinch-tap `< 450 ms` also launches).
- **Bare-hand proximity tracking:** Optional `androidx.xr.arcore.Hand` listener (`HandTrackingMode.BOTH`) highlights nearby orbs and lets you pinch-grab directly with your fingers.
- **Holographic control pill:** One compact lower-arc control pill (`-28°`, `0.86 m`) for pagination, `A–Z` / `Recent` sort, refresh, `2×Home` Accessibility setup, and Usage Access setup.
- **Retains Aura XR Launcher conveniences:** Double-tap glasses Home trigger (`DoubleTapHomeService` with off-main-thread coalesced window refresh) and Home Wi-Fi Auto Wireless ADB (`vodafone040F5B`, `2.4G-vodafone040F5B_EXT`, `5G-vodafone040F5B_EXT`, `The OP`).
- **Side-by-side install:** Uses `com.charli.auraxrlauncher.immersive` so it coexists cleanly with `com.charli.auraxrlauncher`.

## Building
```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
```
