<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="110" alt="Crest-IDE logo" />
</p>

<h1 align="center">Crest-IDE</h1>

<p align="center"><sub><em>Desktop-grade code editor &amp; Linux workspace on Android.</em></sub></p>

<p align="center">
  Built with Jetpack Compose, Mythic-Editor, and Xt_Loader — bringing desktop editor ergonomics and a fast ptrace-free Linux terminal environment to Android.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(SDK%2026--34)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <a href="https://github.com/Crest-IDE/Crest-IDE/actions/workflows/crest-ci.yml"><img src="https://github.com/Crest-IDE/Crest-IDE/actions/workflows/crest-ci.yml/badge.svg" alt="CI Build" /></a>
  <a href="https://github.com/Crest-IDE/Crest-IDE/releases/latest"><img src="https://img.shields.io/github/downloads/Crest-IDE/Crest-IDE/total?label=downloads" alt="Total downloads" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-brightgreen" alt="GPL-3.0 License" /></a>
</p>

Crest-IDE combines `Mythic-Editor`, a native Jetpack Compose shell with runtime color theming, and an integrated Void Linux terminal powered by `Xt_Loader` (a fast, `ptrace`-free PRoot alternative). Multi-tab editing, file exploration, workspace search, command palette, and real CLI tooling via `cpm` all live in one cohesive Android workspace.

---

<!-- Uncomment and point to your hero screenshot when ready:
<p align="center">
  <img src="docs/screenshots/hero.png" alt="Crest-IDE workspace" width="100%" />
</p>
-->

## <img src="https://api.iconify.design/lucide/download.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Install

Grab the latest APK from the [releases page](https://github.com/Crest-IDE/Crest-IDE/releases/latest) (or from the latest [GitHub Actions](https://github.com/Crest-IDE/Crest-IDE/actions/workflows/crest-ci.yml) build artifact) and open it in your file manager. Grant unknown-source install permission if prompted.

### First launch
1. **Storage access.** Grant storage / all-files access when prompted so Crest-IDE can open and edit workspace folders on your device.
2. **Linux environment & packages.** Open the integrated terminal panel to initialize the `Xt_Loader` environment, then install CLI tools and packages using **`cpm`** (Crest's package manager, similar to `pkg` in Termux). Developers can also package and upload their own tools for the terminal.

---

## <img src="https://api.iconify.design/lucide/layers.svg?color=%23999999&height=22" valign="middle" /> &nbsp;What's inside

<!-- Uncomment and add screenshots when ready:
<p align="center">
  <table>
    <tr>
      <td><img src="docs/screenshots/editor.png" alt="Editor" /></td>
      <td><img src="docs/screenshots/terminal.png" alt="Terminal" /></td>
      <td><img src="docs/screenshots/settings.png" alt="Settings" /></td>
    </tr>
  </table>
</p>
-->

- **Mythic-Editor (`editor-core`).** Custom touch-optimized code editor (independent of Monaco) with multi-tab workspace, auto-save, dirty state tracking, and floating selection actions.
- **Integrated Terminal (`Xt_Loader` + `cpm`).** Bottom-docked, draggable/resizable terminal panel powered by `terminal-emulator`, `terminal-view`, and `Xt_Loader` (a fast `ptrace`-free Linux userland loader) with `cpm` package management and 2-row extra keys toolbar (hold-repeat arrows, tap-to-activate / long-press-to-lock `CTRL` & `ALT`).
- **LSP Support (Completions & Diagnostics).** Language Server Protocol (`stdio` JSON-RPC 2.0) powered by `.cpm` extensions running inside the `Xt_Loader` Linux environment, delivering real-time autocomplete suggestions and inline diagnostic squiggles (`MarkerService`). See [LSP_EXTENSION_GUIDE.md](docs/LSP_EXTENSION_GUIDE.md) to build language extensions.
- **Extensions & Themes (`.cpm`).** Extensions and color themes are loaded via Crest's `.cpm` format (sandboxed WebWorker host + `MainThread*` RPC) and applied reactively across the UI via `LocalCrestColors`.
- **Workspace Drawer.** File Explorer with inline creation/rename/context menus, Workspace Search, and Source Control panes.
- **Command Palette & Quick Pick.** Fast keyboard/touch command runner and picker shell.

---

## <img src="https://api.iconify.design/lucide/folder-tree.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Project structure

```text
Crest-IDE/
├── app/                 # Jetpack Compose UI, theming, extensions, settings, Xt_Loader runtime
├── editor-core/         # Mythic-Editor core & bridge
├── terminal-emulator/   # Core terminal session & PTY emulation
├── terminal-view/       # Android TerminalView rendering & input handling
└── .github/workflows/   # Automated CI/CD builds (crest-ci.yml)
```

---

## <img src="https://api.iconify.design/lucide/hammer.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Build from source

Requirements:
- JDK 17+
- Android SDK (API 34, `minSdk` 26)
- Gradle wrapper (`./gradlew`)

```sh
git clone https://github.com/Crest-IDE/Crest-IDE.git
cd Crest-IDE
./gradlew assembleDebug
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. Pull requests and pushes to `main` are also built automatically via [GitHub Actions](.github/workflows/crest-ci.yml).

---

## <img src="https://api.iconify.design/lucide/users.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Contributing

Contributions are welcome. Open an issue or submit a pull request with a clear description of your change. See [CONTRIBUTING.md](docs/CONTRIBUTING.md) for guidelines.

---

## <img src="https://api.iconify.design/lucide/file-text.svg?color=%23999999&height=22" valign="middle" /> &nbsp;License

Licensed under the GNU General Public License v3.0 (GPL-3.0). See [LICENSE](LICENSE) for details.
