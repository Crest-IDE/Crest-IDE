<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher_round.png" width="110" alt="Crest-IDE logo" />
</p>

<h1 align="center">Crest-IDE</h1>

<p align="center"><sub><em>Desktop-grade code editor &amp; Linux workspace on Android.</em></sub></p>

<p align="center">
  Built with Jetpack Compose, Mythic-Editor (Monaco), and a Void Linux PRoot environment — bringing VS Code's workflow and Zed's clean UI density to mobile without compromise.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(SDK%2026--34)-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4?logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
  <a href="https://github.com/Crest-IDE/Crest-IDE/actions/workflows/crest-ci.yml"><img src="https://github.com/Crest-IDE/Crest-IDE/actions/workflows/crest-ci.yml/badge.svg" alt="CI Build" /></a>
  <a href="https://github.com/Crest-IDE/Crest-IDE/releases/latest"><img src="https://img.shields.io/github/downloads/Crest-IDE/Crest-IDE/total?label=downloads" alt="Total downloads" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-brightgreen" alt="GPL-3.0 License" /></a>
</p>

Crest-IDE combines a touch-optimized Monaco editor (`Mythic-Editor`), a native Jetpack Compose shell with runtime VS Code color theming, and an integrated Void Linux PRoot terminal. Multi-tab editing, file exploration, workspace search, extensions, command palette, and real CLI tooling all live in one cohesive Android workspace.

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
2. **Linux environment.** Open the integrated terminal panel to initialize and use the bundled Void Linux PRoot environment for `xbps-install`, `git`, compilers, and CLI tooling.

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

- **Mythic-Editor (`editor-core`).** Monaco-based editing with VS Code keybindings/behavior, multi-tab workspace, auto-save, dirty state tracking, and touch-friendly selection & floating actions.
- **Extensions & VS Code Themes.** Install extensions and switch Dark, Light, or VS Code-compatible color themes dynamically at runtime via `ThemeRegistry` and `LocalCrestColors`.
- **Integrated Terminal & Extra Keys.** Bottom-docked, draggable/resizable terminal panel powered by `terminal-emulator` + `terminal-view` with Void Linux PRoot and a theme-aware 2-row extra keys toolbar (hold-repeat arrows, tap-to-activate / long-press-to-lock `CTRL` & `ALT`).
- **Workspace Drawer.** File Explorer with inline creation/rename/context menus, Workspace Search, and Source Control panes.
- **Command Palette & Quick Pick.** Fast keyboard/touch command runner and picker shell.
- **Zed-inspired Settings UI.** Searchable settings with `@modified` filter, 4dp Zed-style segmented number steppers (`[ - | value | + ]`), dropdowns, pattern lists, and direct `settings.json` editing.
- **In-house Iconography.** Custom 16x16 stroke-based `CrestIcons` inspired by Zed and Lucide.

---

## <img src="https://api.iconify.design/lucide/folder-tree.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Project structure

```text
Crest-IDE/
├── app/                 # Jetpack Compose UI, theming, extensions, settings, PRoot runtime
├── editor-core/         # Mythic-Editor (Monaco) integration & bridge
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

## <img src="https://api.iconify.design/lucide/handshake.svg?color=%23999999&height=22" valign="middle" /> &nbsp;Acknowledgments

- [Monaco Editor](https://microsoft.github.io/monaco-editor/) for the desktop-grade editing engine behind Mythic-Editor.
- [The Termux project](https://termux.dev/) for `terminal-emulator`, `terminal-view`, and Linux-on-Android inspiration.
- [Zed](https://zed.dev/) and [VS Code](https://code.visualstudio.com/) for UI density, theme schema, and ergonomics inspiration.

---

## <img src="https://api.iconify.design/lucide/file-text.svg?color=%23999999&height=22" valign="middle" /> &nbsp;License

Licensed under the GNU General Public License v3.0 (GPL-3.0). See [LICENSE](LICENSE) for details.
