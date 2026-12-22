# Crest Explorer Architecture Study & Lazy-Loading Adoption Plan

Status: **Research only — no application source has been modified.**
Scope: VS Code Explorer/Tree internals vs. Crest IDE's Kotlin + Jetpack Compose Explorer, plus an incremental proposal for lazy directory loading.

Verified sources:

- VS Code checkout: `/data/data/com.crestide/files/workspace/main/vscode-explorer-study`
  - Commit `1c91914aed890a383db08033967cda600038c34a` (`2026-12-22`).
  - Sparse checkout of 7 core files; additional VS Code files were read via `git show HEAD:<path>` from the same commit.
- Crest IDE: `/data/data/com.crestide/files/workspace/main/Crest-IDE`
  - Commit `9e7a70ee383e5ca5cb63941de1344c6aaf258fc6` (`main`).
  - Working tree was clean before this report was created.

Legend used below:

- **[Verified]** — directly observed in the cited source at the cited lines.
- **[Recommendation]** — proposed design/migration choice, not current code.

---

## Phase 1 — VS Code Explorer / Tree Architecture

### 1.1 Key components and files

| Component | File | Role |
|---|---|---|
| Explorer model | `src/vs/workbench/contrib/files/common/explorerModel.ts` | In-memory folder tree (`ExplorerModel`, `ExplorerItem`), per-folder child map, resolution state, sorting |
| Explorer service | `src/vs/workbench/contrib/files/browser/explorerService.ts` | Owns model + view, reacts to file changes/operations/configuration, refresh orchestration |
| Explorer view | `src/vs/workbench/contrib/files/browser/views/explorerView.ts` | Creates tree, feeds input, saves/restores view state, refresh/select |
| Explorer data source / renderers | `src/vs/workbench/contrib/files/browser/views/explorerViewer.ts` | Bridges `AsyncDataTree` to `ExplorerItem`/`ExplorerService`; filtering; row rendering |
| Async tree | `src/vs/base/browser/ui/tree/asyncDataTree.ts` | Lazy async data-source tree with stale/refresh/single-flight guards |
| Object tree | `src/vs/base/browser/ui/tree/objectTree.ts` | Synchronous object-backed tree used inside `AsyncDataTree` |
| Abstract tree + list | `src/vs/base/browser/ui/tree/abstractTree.ts` (and `tree.ts`, `listView`) | Virtualized tree/list rendering |
| File service | `src/vs/platform/files/common/fileService.ts` | Resolves resources through providers and fans provider watches into `FileChangesEvent` |

**[Verified]** The Explorer is not one monolithic widget. The model owns per-directory state; `ExplorerService` owns lifecycle/invalidation; `ExplorerView` owns the widget/view state; `AsyncDataTree` owns lazy child loading and stale-node behavior; `FileService` owns provider resolution and file-watch events.

---

### 1.2 How root children are initially loaded

**[Verified]** Call chain:

1. `ExplorerView.doSetTreeInput()` builds the root input and obtains saved view state:
   - `explorerView.ts:890-918` — reads persisted `TREE_VIEW_STATE_STORAGE_KEY`, captures `previousInput`, then calls `this.tree.setInput(input, viewState)` at `explorerView.ts:917`.
   - If single-folder workspace and no previous input, it explicitly expands the root: `explorerView.ts:929-931`. For newly added roots, it expands each root: `explorerView.ts:936-943`.
2. `AsyncDataTree.setInput()` at `asyncDataTree.ts:780-797`:
   - cancels all pending refresh promises (`:781`),
   - assigns `this.root.element = input` (`:783`),
   - calls `_updateChildren(input, true, false, viewStateContext)` (`:787`).
3. `_updateChildren` -> `refreshAndRenderNode` -> `doRefreshNode` -> `doGetChildren` -> `dataSource.getChildren(node.element)`:
   - `doGetChildren` at `asyncDataTree.ts:1192-1204` returns an existing in-flight `refreshPromises.get(node)` or starts a new one; `refreshPromises` keys by tree node, preventing duplicate concurrent child loads.
4. `ExplorerDataSource.getChildren()` (`explorerViewer.ts:120-168`) asks the model item for children:
   - `ExplorerItem.fetchChildren(sortOrder)` is called at `explorerViewer.ts:131`.
   - If it returns an array (fast path, e.g. already-known nested children), returned immediately (`:132-135`). Otherwise the Promise is wrapped with error handling and progress (`:136-168`).
5. `ExplorerItem.fetchChildren()` at `explorerModel.ts:363-410`:
   - If `!_isDirectoryResolved && !childrenLimitExceeded`, calls:
     ```ts
     this.fileService.resolve(this.resource, {
       resolveSingleChildDescendants: !override,
       resolveMetadata,
       maxChildren: override ? undefined : ExplorerItem.MAX_CHILDREN
     })
     ```
     at `explorerModel.ts:371-384`.
   - `ExplorerItem.MAX_CHILDREN = 50_000` at `explorerModel.ts:91`.
   - The resolved stat is merged into the existing `ExplorerItem` via `ExplorerItem.mergeLocalWithDisk(resolved, this)` (`:385-386`), preserving local/new-item state.
6. `FileService.resolve()` (`fileService.ts:190-304`) selects the provider, stats the resource, and for directories calls `provider.readdir(resource, options?.maxChildren)` (`fileService.ts:267-271`) to obtain children in one provider call. `IFileService`/provider contracts are defined in `files.ts:28-135`, `IFileSystemProvider` around `files.ts:118+`.

So root loading is already one-level lazy in VS Code: a root `ExplorerItem` resolves only its immediate children; it does **not** recursively walk the workspace.

---

### 1.3 When nested directory children are enumerated

**[Verified]** Nested directories are resolved only when their node is expanded/rendered as expanded:

- `ExplorerDataSource.hasChildren()` (`explorerViewer.ts:115-118`) reports whether an item can have children without resolving them. `ExplorerItem.hasChildren` returns `isDirectory` (or nested-file check) at `explorerModel.ts:138-144`, i.e. a directory can be rendered expandable before its children are loaded.
- `AsyncDataTree.expand(element)` (`asyncDataTree.ts:889-922`) waits for an existing `node.refreshPromise` if present, asks the underlying `ObjectTree` to expand, then awaits pending refresh and render events.
- `AsyncDataTree.doRefreshNode` (`asyncDataTree.ts:1148-1183`) calls `dataSource.getChildren(node.element)`; only then are children fetched. It sets a "slow" indicator if the promise takes > 800 ms (`:1156-1168`).
- `doGetChildren` (`asyncDataTree.ts:1192-1204`) checks `refreshPromises` before invoking the data source, so two expansions or a refresh+expand race collapse onto one request.

**[Verified]** Collapsed directories avoid work:

- `ExplorerItem._isDirectoryResolved` starts `false` (`explorerModel.ts:93`, `:120`) and `fetchChildren` returns memoized `children` without touching disk while unresolved and collapsed.
- `ExplorerItem.children` is a lazy memoized `Map` (`explorerModel.ts:195-197`).
- Because `AsyncDataTree` only calls `getChildren` for nodes being expanded/refreshed, collapsed subtrees are never enumerated.
- `forgetChildren()` (`explorerModel.ts:470-476`) clears children and resets `_isDirectoryResolved = false`; it is used on explicit full refresh/provider changes, not on every collapse.

**[Verified]** Expansion state retention:

- `ObjectTree`/`AbstractTree` nodes keep their expanded/collapsed state; collapsing does not clear `ExplorerItem.children` or the resolved flag.
- `AsyncDataTree.getViewState()` (`asyncDataTree.ts:1445-1469`) walks the tree and records IDs of all expanded nodes plus focus/selection/scroll (`:1461-1468`).
- `ExplorerView.doSetTreeInput()` saves/restores this state through `storageService` (`explorerView.ts:719`, `:906-917`) and passes it to `setInput(input, viewState)`.
- During `setChildren`/`_updateChildren` (`asyncDataTree.ts:1241-1320`), child nodes listed in `viewState.expanded` are queued to be refreshed/expanded (`:1315-1319`), so restored expanded folders lazily resolve on demand rather than during a full recursive scan.

---

### 1.4 Refresh and invalidation

**[Verified]** There are several refresh granularities:

1. **File-change driven, model-aware refresh** — `ExplorerService` listens to `fileService.onDidFilesChange` (`explorerService.ts:161-171`), queues events into `fileChangeEvents` (`:162`), and schedules a debounced handler via `RunOnceScheduler` (`:117-119`) with `EXPLORER_FILE_CHANGES_REACT_DELAY = 500` ms (`explorerService.ts:50`). The handler walks change events and only sets `shouldRefresh = true` when an added resource's parent is resolved in the model and the child is missing (`explorerService.ts:121-158`). It then calls `refresh(false)` only if needed.
2. **Targeted node refresh** — `ExplorerView.refresh(recursive, item)` (`explorerView.ts:859-871`):
   - ignores nodes not in the tree or hidden views (`:860-863`),
   - calls `this.tree.updateChildren(toRefresh, recursive, !!item)` (`:869-870`).
   `AsyncDataTree.updateChildren()` (`asyncDataTree.ts:799-834`) refreshes the specified node (or root) and only that subtree; `recursive` controls whether descendants also refresh.
3. **Stale-on-collapse optimization** — `refreshNode` checks collapsed nodes: if a node is collapsed it does not fetch children; it updates `hasChildren` and marks `node.stale = true`, clearing children (see `asyncDataTree.ts:1116-1123`, verified in snippet around lines 1116-1127). When the node is later expanded, `_onDidChangeCollapseState` (`asyncDataTree.ts:1208-1220`) sees `node.element.stale` and calls `refreshStaleNode` (`:1228-1238`) to reload only that node.
4. **Subtree guard** — `doRefreshSubTree` / `refreshNode` track `subTreeRefreshPromises` and wait for intersecting in-flight refreshes (`asyncDataTree.ts:1103-1113`, `:1129-1145`) before starting another, avoiding duplicate work and races.
5. **Full/top-level refresh** — `ExplorerService.refresh()` (`explorerService.ts:460-477`) calls `this.model.roots.forEach(r => r.forgetChildren())` (`:466`), then `view.refresh(true)` (`:468`), and optionally re-selects the active file (`:469-475`). So even a top-level refresh discards cached children and then lazily resolves again from the root; it does not synchronously walk the whole tree.
6. **Provider capability/registration changes** — when a provider for a root's scheme changes, affected roots call `forgetChildren()` and re-set tree input (`explorerService.ts:172-183`).

**[Verified]** File-watcher integration:

- `ExplorerService` subscribes to `fileService.onDidFilesChange` (`explorerService.ts:161-171`).
- `FileService.watch()` (`fileService.ts:1271+`) delegates to `provider.watch(resource, options)` and deduplicates active watchers by hash (`fileService.ts:1298-1340`), turning provider events into `FileChangesEvent`s consumed by Explorer.
- Internal file operations (`onDidRunOperation`) update/move model nodes in batches without a full recursive rescan (`explorerService.ts:102-115`, move batch handling around `:481-644`).
- Configuration changes affect sorting/excludes and can trigger refresh (`explorerService.ts:698-712`).

---

### 1.5 Error handling and inaccessible directories

**[Verified]**

- `ExplorerItem.fetchChildren()` wraps `fileService.resolve` in `try/catch` (`explorerModel.ts:377-391`): on failure it clears `childLimit`, stores `this.error = e`, and rethrows.
- `ExplorerDataSource.getChildren()` handles rejection (`explorerViewer.ts:136-161`):
  - for root items it reports explorer decoration/progress differently depending on workspace type (`:139-158`),
  - for non-roots it shows `notificationService.error(e)` (`:157`),
  - returns `[]` so the tree renders the folder as empty rather than crashing (`:160`).
- `ExplorerService.select()` catches resolve failures and assigns `parent.error = error` then refreshes parent (`explorerService.ts:454-457`).
- `FileService.resolve` handles `provider.readdir` errors and provider permissions (`fileService.ts:270-301`) and converts provider errors; directory permission errors propagate as rejected resolution, handled by the data source as above.
- `AsyncDataTree.doRefreshNode` catches failures (`asyncDataTree.ts:1174-1183`): if a non-root expanded node fails, it collapses the node (`:1175-1177`) and resets `refreshPromise` in `finally` (`:1184+`); no stuck "loading forever" node.
- Deleted/renamed nodes: `ExplorerService` reacts to file events and operations to remove/move model items; targeted refreshes avoid refreshing non-existent nodes (`explorerView.ts:860-863`).

---

### 1.6 Depth limits and folder-size limits

**[Verified]**

- There is **no recursion-depth limit** in the Explorer model/tree. Recursion is not used to enumerate the workspace; each expanded directory calls `fileService.resolve()` for one level.
- There is a **per-directory child limit** `ExplorerItem.MAX_CHILDREN = 50_000` (`explorerModel.ts:91`), passed as `maxChildren` on resolve (`explorerModel.ts:383`). If exceeded, `childrenLimitExceeded` becomes true (`explorerModel.ts:154-156`) and `fetchChildren` returns a single `LargeFolderExplorerItem` placeholder plus local new items (`explorerModel.ts:394-397`). `LargeFolderExplorerItem` (`explorerModel.ts:584-600`) renders a warning and "Expand Anyway" override; the override removes `maxChildren` for that folder only (`explorerModel.ts:378-384`).
- VS Code also limits *requested* children via provider API (`maxChildren` in `IFileService.resolve`/`provider.readdir`, `files.ts:127-132`, `fileService.ts:270-271`), not via depth.
- For the Explorer, depth is naturally bounded by which folders the user expands.

---

### 1.7 Large workspace performance and virtualization

**[Verified]**

- **Rendering virtualization**: `AbstractTree` creates a `TreeNodeList` backed by a list view (`abstractTree.ts:2864-2966`; `TreeNodeList` extends/wraps the virtualized list with fixed row height delegates). Explorer's delegate uses fixed `ITEM_HEIGHT = 22` (`explorerViewer.ts:78-89`), so only visible rows are rendered.
- **Data virtualization**: because children are resolved per expanded directory (`explorerModel.ts:371-386`, `asyncDataTree.ts:1192-1204`), unexpanded subtrees consume neither disk enumeration nor memory.
- **In-flight collapsing**: `AsyncDataTree` maintains `refreshPromises` per node (`asyncDataTree.ts:1192-1205`) and `subTreeRefreshPromises` for subtree refreshes (`:1103-1113`), preventing duplicate concurrent loads.
- **Slow-load feedback**: a node is flagged `slow` after 800 ms (`asyncDataTree.ts:1156-1168`); `ExplorerDataSource` wraps loading in `progressService.withProgress` with delay 800/1500 ms (`explorerViewer.ts:163-166`).
- **Watch scoping**: `FileService` deduplicates active watchers (`fileService.ts:1298-1340`); Explorer relies on provider watchers and `FileChangesEvent`s rather than rescanning on a timer.
- **Filtering**: `FilesFilter` (`explorerViewer.ts:1215+`) applies exclude/visibility logic; `ExplorerDataSource.hasChildren` consults it (`explorerViewer.ts:115-118`). Filtering does not enumerate collapsed subtrees.

---

## Phase 2 — Crest IDE Audit

### 2.1 Complete current flow (verified)

```
java.io.File (workspace/workspace dir)
  -> WorkspaceManager.listRootFiles() / listFilesRecursively()
      (synchronous File.listFiles + sort + filters; called from MainViewModel on Dispatchers.IO)
  -> MainViewModel._fileTreeItems: StateFlow<List<FileTreeItem>>  (flat, eager full tree)
  -> MainActivity passes fileTreeItems to CrestFileDrawer -> ExplorerPane
  -> ExplorerPane:
       visibleFiles = filterVisibleFiles(fileList, expandedPaths)   // flat pre-order + level skipping
       explorerRowItems = buildExplorerRowItems(visibleFiles, inlineOpState)
       LazyColumn items(explorerRowItems, key = row path/id)
  -> ExplorerTreeRow renders icon/name/indent/menu; taps call ExplorerPane.handleRowTap
       -> onExplorerStateChange { expandedPaths +/- path } -> MainViewModel.updateExplorerState()
```

File-by-file findings:

#### WorkspaceManager.kt (`app/src/main/java/com/crestide/workspace/WorkspaceManager.kt`)

- `getWorkspaceDir()` / workspace metadata: workspace root is app internal `filesDir/workspace` (see comments at `WorkspaceManager.kt:31-35`; starter files seeded in `ensureStarterFiles`, around `:86-105`).
- `listRootFiles(dir, excludePatterns, showHiddenFiles)` at `WorkspaceManager.kt:111-138`:
  - synchronous `dir.listFiles()` + sort `compareBy({ !it.isDirectory }, { it.name.lowercase() })` at `:117`;
  - skips dot-files unless `showHiddenFiles` (`:120-122`);
  - applies `GlobMatcher.isFileExcluded(file, dir, excludePatterns)` (`:123-125`);
  - emits `FileTreeItem(id=absolutePath, name, isDirectory, level=0, path)` (`:127-135`).
- `isHeavyDir(name)` at `WorkspaceManager.kt:140-142` excludes `.git`, `node_modules`, `.gradle`, `build`, `.svn`, `.hg`.
- `listFilesRecursively(dir, level=0, excludePatterns, rootDir, maxDepth=8, showHiddenFiles)` at `WorkspaceManager.kt:144-177`:
  - **hard depth cap**: `if (level > maxDepth) return emptyList()` at `:152` (default `maxDepth = 8` at `:149`);
  - same sort/filter logic at `:154-162`;
  - emits item at `level` (`:164-170`), then recursively appends children for non-heavy directories at `:172-174`.
  - This is the **eager full-tree enumeration** and the source of the previously investigated missing `core/*` files (depth 8 dirs emitted childless, depth 9 files never returned).
- `detectLanguage` delegates to `FileTypeRegistry` (`:179`).
- No caching and no single-flight dedup in `WorkspaceManager` itself.

#### MainViewModel.kt (`app/src/main/java/com/crestide/ui/MainViewModel.kt`)

- Explorer-related state: `ExplorerUiState` includes `expandedPaths: Set<String>`, `activeFolderPath`, scroll state (`MainViewModel.kt:66-74`), held in `_explorerState` and persisted via `persistExplorerState` (`:691-706`; relative paths via `WorkspaceStateStore.relativize`).
- `_fileTreeItems = MutableStateFlow<List<FileTreeItem>>(emptyList())` at `:83-84`; `_workspaceTreeLoaded` flag exists (used for one-shot scroll restore).
- `loadWorkspace(context, webView)` at `MainViewModel.kt:413-457`:
  - starts watcher (`:415`);
  - `viewModelScope.launch(Dispatchers.IO)` (`:416`);
  - computes `filesExclude = settingsManager.getFilesExclude()` and `showHiddenFiles`;
  - fast-path: publishes root items from `WorkspaceManager.listRootFiles(...)` (`:435`);
  - starts `projectFileIndex.indexWorkspace(...)` in background (`:449-451`);
  - then **eagerly** computes full recursive list `WorkspaceManager.listFilesRecursively(workspaceDir, 0, filesExclude, workspaceDir, showHiddenFiles = showHiddenFiles)` and publishes it at `:454-455`, then `_workspaceTreeLoaded.value = true` (`:456`).
- `refreshWorkspace(context)` at `MainViewModel.kt:553-581`: same pattern — root items then full recursive rescan (`:572-580`).
- Watcher callbacks at `MainViewModel.kt:467-482`: `WorkspaceFileWatcher.onWorkspaceChanged` calls `refreshWorkspace(context)` (`:479-481`); file modified/deleted callbacks update open editor panes (`:508-540`).
- `updateExplorerState(transform)` at `MainViewModel.kt:673-678`: updates `_explorerState`, persists it; **no directory load trigger** here today.
- Navigation/CRUD operations call `refreshWorkspace(context)` after create/rename/delete/paste (`MainViewModel.kt:1490`, `:1537`, `:1585`, `:1589`, `:1630`).
- Expanded paths are restored from state snapshot at `MainViewModel.kt:632` (and persisted at `:701`).

#### ExplorerModels.kt (`app/src/main/java/com/crestide/ui/components/drawer/ExplorerModels.kt`)

- `filterVisibleFiles(fileList, expandedPaths)` at `ExplorerModels.kt:17-36`:
  - if `expandedPaths` empty, returns only `level == 0` items (`:22`);
  - otherwise linear scan over the **entire flat list**; adds item if `item.level <= skipLevel`; when adding a collapsed directory, sets `skipLevel = item.level` so its descendants (which must be contiguous in pre-order DFS) are skipped (`:24-35`).
  - Correct for a pre-order flat list; O(N) over all allocated items on every expansion/fileList change.
- `buildExplorerRowItems(visibleFiles, inlineOpState)` at `ExplorerModels.kt:38+` maps visible items to `ExplorerRowItem.Existing/InlineCreate/InlineRename`.

#### ExplorerPane.kt (`app/src/main/java/com/crestide/ui/components/drawer/ExplorerPane.kt`)

- Receives `fileList`, `expandedPaths`, `explorerState`, and callbacks including `onExplorerStateChange` (`ExplorerPane.kt:47-90`).
- `updateExpanded(...)` helper manipulates `expandedPaths` (via `onExplorerStateChange`); tapping a directory toggles expansion (`handleRowTap` at `:121-148`); folder rows are expanded by adding `item.path` to `expandedPaths` (`:126-140`).
- Visible rows computed in Compose:
  - `visibleFiles = remember(fileList, expandedPaths) { filterVisibleFiles(fileList, expandedPaths) }` (`ExplorerPane.kt:235-237`);
  - `buildExplorerRowItems(visibleFiles, inlineOpState)` (`:250` area).
- Renders `LazyColumn` with `items(explorerRowItems, key = ...)` (`ExplorerPane.kt:304+`) — **UI virtualization exists**; dataset construction is eager.
- Expansion UI does not request filesystem work; it only updates `expandedPaths`.
- `LaunchedEffect(activeTabId, fileList)` updates `activeFolderPath` if parent is already expanded (`:150-156`).
- Context menu new-file/new-folder calls `startInlineCreation` which auto-expands parent by adding to `expandedPaths` (`:98-102`).

#### ExplorerTreeRow.kt (`app/src/main/java/com/crestide/ui/components/drawer/ExplorerTreeRow.kt`)

- Pure row renderer (icon by `FileTypeRegistry`, indentation via `level`, selection/cut styling, tap/long-press handlers, context menu). **[Verified]** No filtering/enumeration logic; all filesystem data is already materialized in `FileTreeItem`.
- `ExplorerTreeRow` receives `item: FileTreeItem`, `isExpanded`, callbacks; no lazy-load state or spinner today.

#### WorkspaceFileWatcher.kt (`app/src/main/java/com/crestide/workspace/WorkspaceFileWatcher.kt`)

- Uses Android `FileObserver` (`:3-6`), recursively attaches observers to workspace root and every non-excluded subdirectory at start (`:61-78`), with `WATCH_FLAGS` (`:31`) and `isExcludedDir` mirroring `.git/.svn/.hg/.gradle/build/node_modules` (`:47-50`).
- On event: attaches observer for newly created non-excluded dir (`:108-122`), forwards `onFileCreated`/`onFileModified`/`onFileDeleted` callbacks (`:124-138`), then **500 ms debounce** (`DEBOUNCE_DELAY_MS = 500L`, `:30`) and calls `onWorkspaceChanged()` once on `Dispatchers.Main` (`:142-151`).
- It does not report the affected directory/path to `onWorkspaceChanged` — only a global "something changed" signal.
- Watcher registration itself is eager and recursive over all non-heavy directories (cost scales with directory count, not just loaded/expanded dirs).

#### ProjectFileIndex.kt (`app/src/main/java/com/crestide/workspace/ProjectFileIndex.kt`)

- Separate from Explorer: builds flat `IndexedFile` list for Quick Pick/command palette search.
- `indexWorkspace(rootDir, effectiveExcludes, gitignoreMatcher)` runs on `Dispatchers.IO` (`ProjectFileIndex.kt:60-62`), recursively scans all non-pruned directories (`scanDir` around `:89-125`), skips heavy dirs/excludes/gitignore, sets `fileListRef` at `:126`.
- **[Verified]** It is **eager and recursive with no depth cap** (so it may index files the current Explorer misses), plus `GitignoreMatcher` per file/path. This remains a separate full-scan cost regardless of Explorer lazy loading.

#### FileSystem.kt / LocalFileSystem.kt / FileEntry.kt

- `FileSystem` is a small suspend abstraction: `list(path): List<FileEntry>`, plus copy/move/delete etc. (`core/filesystem/FileSystem.kt:5-30`).
- `LocalFileSystem.list(path)` (`core/filesystem/LocalFileSystem.kt`) uses native/JNI `nativeListFiles` (`:62-63`), snapshot/`FileSystemCache` timestamp validation (`:129-146`), and **single-flight request collapsing** via `inFlightScans: Map<String, CompletableDeferred<...>>` (`:148-150+`), returning `FileEntry` DTOs.
- `FileEntry` (`core/model/FileEntry.kt:6-17`) is a flat metadata DTO (`name, path, isDirectory, size, lastModified, type, isSelected`) — used by `LocalFileSystem`, `ArchiveFileSystem`, `RootShellManager`, not by the Explorer.
- **[Verified]** Explorer currently does **not** call `FileSystem`/`LocalFileSystem`; it uses `java.io.File` directly in `WorkspaceManager`. `LocalFileSystem` already has useful single-flight/cache patterns to reuse conceptually, but it does not apply `WorkspaceManager`'s hidden/exclude/heavy-dir rules nor carry tree `level`; switching Explorer to it wholesale would be a larger behavior change.

---

### 2.2 Current audit checklist

1. **Eager vs lazy enumeration:** Eager full recursive enumeration at startup and on every refresh (`WorkspaceManager.listFilesRecursively` at `:144-177`; `MainViewModel.kt:453-456`, `:575-580`). Root fast-path exists (`listRootFiles` at `:111-138`, `MainViewModel:433-435`) but is immediately followed by full scan.
2. **Recursion/depth limits:** Eager recursion capped at `maxDepth = 8` (`WorkspaceManager.kt:149`, `:152`). Heavy-dir skip at `:172` via `isHeavyDir` (`:140-142`).
3. **Expanded state:** `expandedPaths: Set<String>` absolute paths in `ExplorerUiState` (`MainViewModel.kt:73`), persisted relativized via `WorkspaceStateStore` (`MainViewModel.kt:701`; `WorkspaceStateStore` snapshot fields around `:105`, `:157`, `:216`, `:249`). Restored at `MainViewModel.kt:632`. Expand/collapse only mutates set; no lazy fetch.
4. **Sorting/exclusion:** Per-directory sort `compareBy({ !it.isDirectory }, { it.name.lowercase() })` (`WorkspaceManager.kt:117`, `:154`); hidden dot-files skipped unless `showHiddenFiles` (`:120-122`); `GlobMatcher.isFileExcluded` (`:123-125`, implementation `GlobMatcher.kt:80-94`); heavy dirs skipped (`:140-142`); default `files.exclude` in `SettingsManager.kt:180-187` (`.git`, `.svn`, `.hg`, `.DS_Store`, `Thumbs.db`).
5. **Watcher integration:** `WorkspaceFileWatcher` (Android `FileObserver`, recursive watcher registration, 500 ms debounce) -> `MainViewModel.startFileWatcher` callback `refreshWorkspace` (`MainViewModel.kt:467-482`) -> full rescan; no per-directory invalidation. Watcher also updates open editors for modified/deleted files (`MainViewModel.kt:508-540`).
6. **Background dispatchers:** `loadWorkspace` and `refreshWorkspace` run inside `viewModelScope.launch(Dispatchers.IO)` (`MainViewModel.kt:416`, `:554` area); watcher callback hops to `Dispatchers.Main` (`WorkspaceFileWatcher.kt:147-149`); `ProjectFileIndex` uses `withContext(Dispatchers.IO)` (`ProjectFileIndex.kt:62`).
7. **Refresh/cache invalidation:** No Explorer directory cache; every refresh recomputes whole flat list; `_fileTreeItems` replaced atomically. `FileSystemCache`/`SnapshotCacheManager` exist but are used by `LocalFileSystem`/archive snapshots, not Explorer. `ProjectFileIndex` caches flat index in `AtomicReference` and rebuilds on `indexWorkspace`.
8. **Large-repo performance problems:**
   - Startup/refresh performs synchronous recursive `File.listFiles()` + per-entry glob matching for every non-heavy directory; time and allocation scale with total repo size even though collapsed folders are invisible.
   - `_fileTreeItems` holds every entry; `filterVisibleFiles` scans the whole flat list on each `expandedPaths`/`fileList` change (`ExplorerPane.kt:235-237`, `ExplorerModels.kt:17-36`), and `buildExplorerRowItems` allocates wrappers for visible rows each change.
   - `WorkspaceFileWatcher` eagerly creates one `FileObserver` per non-heavy directory at startup (`WorkspaceFileWatcher.kt:61-78`) — fd/battery/memory cost on large trees; watcher events trigger full-tree rescan.
   - `ProjectFileIndex.indexWorkspace` runs a second full recursive scan and holds all indexed files; `GitignoreMatcher`/`GlobMatcher` per entry.
   - LazyColumn virtualization is already present (`ExplorerPane.kt:304+`), so the bottleneck is data enumeration/state churn, not row composition.

---

## Phase 3 — Architecture Comparison

| Feature | VS Code | Crest Current | Crest Proposed |
|---|---|---|---|
| Initial enumeration | Root inputs resolved one level via `fileService.resolve` (`explorerView.ts:917` → `asyncDataTree.ts:780-787` → `explorerViewer.ts:131` → `explorerModel.ts:380-384`); no recursive walk | Root fast-path `listRootFiles` (`MainViewModel.kt:435`) then immediately full eager `listFilesRecursively` (`MainViewModel.kt:453-455`) | Root children only via `listRootFiles` / `listDirectoryChildren(root, level=0)`; no recursive walk; expanded restored paths requested lazily after root |
| Nested loading | On expand / render of expanded node (`asyncDataTree.ts:889-922`, `:1148-1183`, `:1192-1204`); per-item `_isDirectoryResolved` memo (`explorerModel.ts:371-386`) | None — all nested children already in flat list; expansion only filters (`ExplorerModels.kt:17-36`) | On directory expand, `MainViewModel.ensureDirectoryLoaded(path)` calls `WorkspaceManager.listDirectoryChildren(path)` on IO; cache result and publish flat/visible update |
| Expansion state | Tree node state + persisted `AsyncDataTree.getViewState()` expanded IDs (`asyncDataTree.ts:1445-1469`, `explorerView.ts:719`, `:906-917`); collapsed nodes retain children, stale on refresh (`asyncDataTree.ts:1116-1123`, `:1208-1220`) | `expandedPaths` absolute paths in `ExplorerUiState` (`MainViewModel.kt:73`), persisted relative (`:632`, `:701`) | Keep `expandedPaths` as-is (source of truth), preserve across refreshes; prune missing dirs; lazily load any expanded path missing from cache |
| Refresh | Debounced (500 ms) file events, model-aware `shouldRefresh` (`explorerService.ts:50`, `:117-159`); targeted `view.refresh(recursive, item)` → `tree.updateChildren` (`explorerView.ts:859-871`, `asyncDataTree.ts:799-834`); full refresh forgets root children only (`explorerService.ts:460-477`) | Full recursive rescan on every watcher/manual/CRUD refresh (`MainViewModel.kt:479-481`, `:553-580`, CRUD at `:1490/1537/1585/1630`); replaces entire list | Targeted directory invalidation: watcher/CRUD reports changed parent dir; `refreshDirectory(path)` invalidates/reloads that dir only; manual/root refresh invalidates root + loaded/expanded caches while preserving `expandedPaths`; generation token discards stale async results |
| File watching | `FileService.onDidFilesChange` fan-in from provider watchers; ExplorerService debounces/coalesces and refreshes affected nodes (`explorerService.ts:161-171`; `fileService.ts:1271-1340`) | `WorkspaceFileWatcher` Android `FileObserver` per directory recursively at start (`:61-78`), 500 ms debounce then global `onWorkspaceChanged` → full rescan (`WorkspaceFileWatcher.kt:142-151`, `MainViewModel.kt:479-481`) | Keep `WorkspaceFileWatcher`; extend event payload to include parent path/type; coalesce per-directory invalidation in VM; optionally register observers lazily for loaded dirs (future optimization) |
| Caching | In-memory `ExplorerItem.children` map + `_isDirectoryResolved` (`explorerModel.ts:93`, `:150-152`, `:195-197`, `:470-476`); node stale flag | None for Explorer; flat list held in `_fileTreeItems`; `FileSystemCache`/`SnapshotCacheManager` used by `LocalFileSystem`/archives only | Per-directory cache in new `WorkspaceDirectoryCache` (`Map<absPath, DirectoryEntry>` with status/items/generation/error); single-flight in-flight map; reuse `FileSystemCache` timestamp idea if desired; keep `FileTreeItem` UI type unchanged |
| Large workspace handling | Per-expanded-dir async loads, `refreshPromises` dedup (`asyncDataTree.ts:1192-1205`), 800 ms slow feedback (`:1156-1168`), `MAX_CHILDREN=50_000` + large-folder placeholder (`explorerModel.ts:91`, `:394-397`, `:584-600`), virtualized list (`explorerViewer.ts:78-89`) | Eager full recursion capped at depth 8 (`WorkspaceManager.kt:149-152`), which drops deep files; LazyColumn virtualizes UI (`ExplorerPane.kt:304+`) but full list allocations remain; watcher also eager | No depth cap; lazy per-directory enumeration on IO; cache + single-flight; virtualized `LazyColumn` unchanged; optional per-directory entry safety cap/placeholder; background IO via `Dispatchers.IO`; flush updates off main construction path |
| Error handling | `ExplorerItem.fetchChildren` stores `error`/rethrows (`explorerModel.ts:377-391`); data source catches, notifies, returns `[]` for root vs non-root (`explorerViewer.ts:136-161`); failed expand collapses node (`asyncDataTree.ts:1174-1183`) | `File.listFiles()` null returns empty list (`WorkspaceManager.kt:117`, `:154`); no permission/error distinction; deleted dir yields empty rows silently | `listDirectoryChildren` returns `DirectoryListing(items, error)`; catches `SecurityException`/IO/deleted checks; cache stores `Error`/`Missing` state; VM keeps parent row with empty/error placeholder (optional) and retries on refresh; stale results dropped by generation |

---

## Phase 4 — Crest Implementation Proposal

### 4.1 Goals and non-goals

Goals:

- **[Recommendation]** No arbitrary recursion-depth cap (eliminates the `maxDepth = 8` loss without raising a magic number).
- Enumerate root children immediately on workspace load.
- Enumerate nested children only when a directory is expanded (or needed for restored expanded state).
- Preserve existing `ExplorerPane` UI, `FileTreeItem` shape, `ExplorerTreeRow` rendering, inline create/rename, context menus, cut/copy/paste, sorting, hidden-file rule, `files.exclude`, heavy-directory exclusions.
- Keep all filesystem work off the main thread; single-flight per directory.
- Discard stale async results when workspace generations change.
- Integrate with existing `WorkspaceFileWatcher` (and its 500 ms debounce) with targeted invalidation.
- Preserve expansion state across refreshes where appropriate; avoid full-tree rebuilds.
- Handle permission errors and deleted directories gracefully.

Non-goals for this increment:

- Rewriting the UI to a hierarchical tree widget; keeping the flat loaded list + existing `filterVisibleFiles` avoids touching row rendering.
- Replacing `WorkspaceFileWatcher` with a new watch engine (reuse it; only optionally make observer registration lazy later).
- Changing `ProjectFileIndex`/Quick Pick indexing (separate full-scan subsystem).
- Porting VS Code TypeScript classes literally. Only architectural concepts are adopted; implementation stays Kotlin/Compose/`java.io.File`.

### 4.2 Core model: per-directory cache instead of one flat eager list

**[Recommendation]** Keep `FileTreeItem` exactly as-is (`ui/components/CrestFileDrawer.kt:26-34`: `id, name, isDirectory, level, path`). UI code continues to consume `List<FileTreeItem>` and `expandedPaths`.

Add an internal cache entry (new file, e.g. `app/src/main/java/com/crestide/workspace/WorkspaceDirectoryCache.kt`):

```kotlin
sealed interface DirectoryLoadState {
    data object Unloaded : DirectoryLoadState
    data object Loading : DirectoryLoadState
    data class Loaded(val items: List<FileTreeItem>) : DirectoryLoadState
    data class Failed(val message: String) : DirectoryLoadState
    data object Missing : DirectoryLoadState
}

data class CachedDirectory(
    val path: String,
    val state: DirectoryLoadState,
    val generation: Long,
    val loadedAtMs: Long = 0L
)
```

- Cache key: canonical/absolute directory path. Store `FileTreeItem`s whose `level` is computed from the directory's depth (root children `level = 0`, children of root dir `level = 1`, …). Depth can be computed from relative path segment count or passed from the parent's cached level + 1; prefer deriving from parent level at load request to stay consistent with current `FileTreeItem.level` semantics used by `filterVisibleFiles` (`ExplorerModels.kt:27-32`).
- Keeping the cache in memory only; no persistence of file listings (matching VS Code's in-memory `ExplorerItem.children` while persisting expanded IDs).
- The cache must **not** contain recursive children; each entry contains exactly one directory's immediate children.

Flattening for UI:

- Keep `_fileTreeItems` as `StateFlow<List<FileTreeItem>>` containing all *loaded* items in pre-order (root first, then loaded descendants) so `ExplorerPane`/`filterVisibleFiles` and inline-create insertion logic remain valid with minimal changes.
- Rebuild flat list in VM only when cache changes (a directory load completes or targeted refresh replaces one directory); do not rebuild on every recomposition. Alternative: expose `visibleTreeItems` computed from cache + `expandedPaths` in VM and keep `ExplorerPane` unchanged (or simplify later). For smallest safe change, keep flat list + existing filter.

### 4.3 WorkspaceManager API (conceptual names)

**[Recommendation]** Keep `WorkspaceManager` as the single owner of sorting/exclusion/heavy rules; expose:

```kotlin
fun listRootFiles(
    dir: File,
    excludePatterns: Map<String, Boolean> = emptyMap(),
    showHiddenFiles: Boolean = false
): List<FileTreeItem> // existing; reuse

fun listDirectoryChildren(
    directory: File,
    level: Int,
    rootDir: File = directory,
    excludePatterns: Map<String, Boolean> = emptyMap(),
    showHiddenFiles: Boolean = false
): DirectoryListing // NEW: one level only, no recursion

fun refreshDirectory(
    directory: File,
    level: Int,
    rootDir: File = directory,
    excludePatterns: Map<String, Boolean> = emptyMap(),
    showHiddenFiles: Boolean = false
): DirectoryListing // NEW: alias/semantic invalidation helper; same one-level scan
```

Where:

```kotlin
sealed interface DirectoryListing {
    data class Success(val items: List<FileTreeItem>) : DirectoryListing
    data class Failed(val error: Throwable) : DirectoryListing // permission/IO
    data object Missing : DirectoryListing // directory deleted or not a directory
    data object Excluded : DirectoryListing // optional: heavy dir / excluded path
}
```

Behavior details:

- Extract the existing per-directory loop from `listRootFiles` (`WorkspaceManager.kt:111-138`) and `listFilesRecursively` (`:144-177`) into a private helper `listChildrenOnce(dir, level, rootDir, excludePatterns, showHiddenFiles)` that preserves:
  - sort `compareBy({ !it.isDirectory }, { it.name.lowercase() })` (`:117`, `:154`),
  - hidden skip `file.name.startsWith(".")` unless `showHiddenFiles` (`:120-122`),
  - `GlobMatcher.isFileExcluded(file, rootDir, excludePatterns)` (`:123-125`),
  - `FileTreeItem(id = file.absolutePath, name = file.name, isDirectory = file.isDirectory, level = level, path = file.absolutePath)` (`:127-135`, `:164-170`).
- `listDirectoryChildren` must **not** recurse (`maxDepth` parameter disappears for lazy path). `isHeavyDir` (`:140-142`) remains: do not descend into heavy directories; for Explorer display, decision whether heavy directory rows appear at all should match current behavior (`listFilesRecursively` emits a heavy dir row at `:171` then skips children at `:172-174`; keep that exact behavior: row shown, expansion yields zero children or optionally excluded state).
- Error handling inside `listDirectoryChildren`:
  - check `directory.exists() && directory.isDirectory`; if not -> `Missing`;
  - `val files = try { directory.listFiles() } catch (e: SecurityException) { return Failed(e) } ?: return Failed(IOException(...))` (note `listFiles()` returns `null` for I/O/permission errors as well as deleted path; distinguish via `exists`/`canRead` first).
  - Never throw for expected permission/deleted cases; VM decides UI policy.
- Keep legacy `listFilesRecursively` temporarily for non-Explorer callers/tests (command palette? currently not; maybe none after migration) or mark deprecated. **[Recommendation]** While the lazy migration is incremental, raise/remove its `maxDepth` default or stop using it for Explorer early, so the depth bug is fixed without waiting for all phases.

Why `WorkspaceManager` and not `LocalFileSystem`:

- **[Verified]** Explorer currently uses `WorkspaceManager` + `java.io.File`; `LocalFileSystem` returns `FileEntry` without `level` and has archive/native/caching semantics not aligned with Explorer filters. Reusing `WorkspaceManager`'s existing rules minimizes behavior drift and avoids reviving the unused `FileEntry` path for Explorer.
- **[Recommendation]** Borrow `LocalFileSystem`'s proven patterns (`FileSystemCache` timestamp validation, `inFlightScans` single-flight at `LocalFileSystem.kt:148-150`) conceptually in the new directory cache rather than wiring Explorer through `LocalFileSystem`.

### 4.4 MainViewModel consumption

**[Recommendation]** MainViewModel becomes the orchestrator/state owner:

State additions:

```kotlin
private val directoryCache = WorkspaceDirectoryCache()
private val directoryLoadJobs = mutableMapOf<String, Job>() // keyed by canonical path
private val explorerGeneration = AtomicLong(0L)
private val _directoryLoadStates = MutableStateFlow<Map<String, DirectoryLoadState>>(emptyMap())
```

Root load (`loadWorkspace` / `refreshWorkspace`):

1. Start watcher as today (`MainViewModel.kt:415`).
2. Increment generation; cancel in-flight directory load jobs; clear cache on explicit full refresh/workspace switch.
3. On `Dispatchers.IO`, call `WorkspaceManager.listRootFiles(rootDir, filesExclude, showHiddenFiles)` (or `listDirectoryChildren(rootDir, level=0)`). Publish root items immediately; publish `_fileTreeItems.value` with root items (and any previously loaded entries only if preserving stale tree; initial load just root).
4. Kick off `ProjectFileIndex.indexWorkspace(...)` as today (`:449-451`, unchanged).
5. Restore expanded state paths from persisted `ExplorerUiState.expandedPaths` (already restored at `:632` / snapshot): after root items publish, enqueue `ensureDirectoryLoaded(path)` for each existing expanded path in shallow-to-deep order (or rely on user expansion). Check that parent path exists in loaded cache before loading; otherwise skip/prune stale entry.

Expansion reaction:

- `updateExplorerState` (`MainViewModel.kt:673-678`) already receives every expansion change from `ExplorerPane`/`CrestFileDrawer`. In `updateExplorerState`, compute `newlyExpanded = next.expandedPaths - current.expandedPaths`; for each directory path newly in `expandedPaths` that exists in current loaded items, call `ensureDirectoryLoaded(path)`.
- Also handle restored expanded paths on initial load and `onDirectoryExpandRequested` if added explicitly. Because expansion state is already hoisted to VM, `ExplorerPane` need not own IO.
- If a directory is expanded while its load is already in flight, `ensureDirectoryLoaded` returns immediately (single-flight map/job check).

`ensureDirectoryLoaded(path)` flow:

```kotlin
fun ensureDirectoryLoaded(path: String) {
    val dir = File(path)
    val existing = directoryCache.get(path)
    if (existing?.state is DirectoryLoadState.Loaded || existing?.state is DirectoryLoadState.Loading) return
    if (directoryLoadJobs.containsKey(path)) return
    val generation = explorerGeneration.get()
    val parentLevel = loadedItems.value.firstOrNull { it.path == parentPathOf(path) }?.level ?: 0
    val job = viewModelScope.launch {
        val listing = withContext(Dispatchers.IO) {
            WorkspaceManager.listDirectoryChildren(dir, parentLevel + 1, workspaceDir, filesExclude, showHiddenFiles)
        }
        if (generation != explorerGeneration.get()) return@launch // stale
        when (listing) { ... update cache + publish flat list ... }
    }
    directoryLoadJobs[path] = job
    job.invokeOnCompletion { directoryLoadJobs.remove(path) }
}
```

- Note current-level computation: for a path at root's child, `level` for its children = parent level + 1; deriving via loaded parent avoids storing global depth.
- Publishing: merge loaded directory children into flat pre-order list. Simplest safe approach: maintain a `Map<String, List<FileTreeItem>>` of loaded directories and compute a flat list via DFS over loaded cache according to expandedPaths? Wait — `ExplorerPane.filterVisibleFiles` expects a flat list containing all loaded descendants of expanded dirs; if collapsed dirs have no loaded children in flat list that's fine because filter skips them anyway. Build flat list in VM from cache in deterministic pre-order (root items, then for each item in order if directory and cache has Loaded children append recursively). This avoids O(N^2) inserts and keeps sorting order. Run/list update on main or produce immutable list on IO then assign StateFlow.
  - If a directory was expanded and load failed/missing, keep row present with no children; optionally record error for future diagnostics/UI placeholder (not required to preserve UI).
  - If a directory is already in cache and `Loaded`, expansion is instant: updating `expandedPaths` causes `filterVisibleFiles` to reveal cached children with no IO.

CRUD/rename/create/paste/delete:

- Existing operations call `refreshWorkspace(context)` (`MainViewModel.kt:1490`, `:1537`, `:1585`, `:1589`, `:1630`). Migrate them to targeted invalidation where easy: after operation, call `refreshDirectory(parentPath)` (and clear/invalidate old path if rename/delete). If retaining full `refreshWorkspace` first for safety, update it to reload root + expanded dirs only (not recursive eager scan).

Watcher integration:

- Keep `WorkspaceFileWatcher`'s 500 ms debounce and heavy-dir filtering (`WorkspaceFileWatcher.kt:30`, `:47-50`, `:142-151`).
- Extend callback (e.g., `onDirectoryChanged: (path: String) -> Unit` or `onWorkspaceChanged(changedParentDirs: Set<String>)`) while keeping `onWorkspaceChanged` for compatibility. In `handleFileEvent`, the watcher knows `parentDir` and `targetFile` (`:103-106`); it can batch `parentDir.absolutePath` (and `targetFile.absolutePath` if directory rename/delete) during the debounce window.
- MainViewModel maps affected paths to:
  - invalidate cache entry for affected parent dir;
  - if parent dir is currently loaded/expanded (or root), enqueue `refreshDirectory(parent)`; if affected path was a directory that is loaded, invalidate its subtree cache entries;
  - if it is a newly created directory, add watcher (already done in `WorkspaceFileWatcher.kt:108-122`) and leave unloaded until expanded;
  - if rename/delete removed an expanded path, prune `expandedPaths` entries under that path and reload parent.
- Fallback: if watcher reports unknown/overflow/full refresh, invalidate all loaded caches and reload root + currently expanded directories, preserving `expandedPaths` where paths still exist.
- Optional later optimization: register `FileObserver`s lazily per directory as it is loaded/expanded (and stop when workspace closes) instead of `registerObserversRecursively` at startup (`WorkspaceFileWatcher.kt:61-78`). Keep excluded heavy dirs skipped. This aligns watch cost with lazy loading but is a separate step; existing recursive registration still works functionally.

### 4.5 ExplorerPane / ExplorerTreeRow consumption

**[Recommendation]** Preserve Explorer UI with minimal changes:

- `CrestFileDrawer`/`MainActivity` continues to pass `fileTreeItems` to `ExplorerPane` (flow collection unchanged, `MainActivity.kt:882`).
- `ExplorerPane` keeps `visibleFiles = filterVisibleFiles(fileList, expandedPaths)` (`ExplorerPane.kt:235-237`) and `buildExplorerRowItems` (`:250`). Since `fileList` now contains root items plus children of loaded directories, `filterVisibleFiles` works unchanged and still handles collapsed-dir skipping (`ExplorerModels.kt:17-36`). No change needed to `ExplorerTreeRow.kt` for core lazy behavior.
- Expansion path:
  - Tapping a directory in `ExplorerPane.handleRowTap` updates `expandedPaths` via `onExplorerStateChange` (`:121-140`) → `MainViewModel.updateExplorerState` detects newly expanded path and loads children. Optionally add explicit `onDirectoryExpandRequested: (String) -> Unit` callback from `ExplorerPane` on expand to trigger immediately without relying solely on state diff; VM must dedupe either way. Prefer keeping the diff in VM as single source of truth, plus optional direct callback for responsiveness.
  - "Collapse all" simply clears `expandedPaths` (`ExplorerPane.kt:229-231`); no cache clear required, avoiding re-enumeration on re-expand.
- Restored expansion state: persisted `expandedPaths` are applied; VM lazily loads required dirs in background. Until a dir loads, the directory row shows expanded but with no visible children; once loaded, children appear. Optional small loading indicator can be added in `ExplorerTreeRow` from a `loadingPaths` set, but not needed to satisfy functional requirements.
- Inline creation (`startInlineCreation` at `ExplorerPane.kt:98-102`) already adds parent path to `expandedPaths`; VM will trigger load if parent was not loaded. `resolveInlineCreateInsertion` (`ExplorerModels.kt`) works on the visible list; ensure parent children loaded before rendering; if parent newly expanded and still loading, inline row may need a placeholder/wait or VM can eagerly load parent before opening inline create via callback. Flag this as an edge case/test.
- Active file reveal: `LaunchedEffect(activeTabId, fileList)` (`ExplorerPane.kt:150-156`) only sets activeFolderPath when parent already expanded; if product wants auto-reveal into collapsed dirs, VM should expand+load ancestor chain before reveal (future enhancement, not required for parity).
- Search pane uses `fileList` (`CrestFileDrawer.kt:144`, `SearchPane.kt:36`, `:204-221`). With lazy Explorer, `SearchPane` would only see loaded files if it consumes `fileList`. **Important compatibility note:** `SearchPane` currently receives Explorer's `fileList`; either keep `WorkspaceTextSearch`'s own scanning behavior and change SearchPane to not depend on Explorer list, or accept that search results are independent (check `WorkspaceTextSearch` scan path—it walks disk itself in `WorkspaceTextSearch.kt`, while `SearchPane` takes `fileList` likely for quick filtering). Migration plan must verify/update `SearchPane` data source if it expects full tree; alternatively keep a separate `projectFileIndex`-backed file list for Search. This is a key risk to test.
- File opening still uses `FileTreeItem.path` from rows; loaded rows carry absolute path, unchanged.

### 4.6 Concurrency, cancellation, stale results

**[Recommendation]**

- All `File.listFiles`, sorting, glob matching, and flat-list assembly run on `Dispatchers.IO` inside VM coroutines (`viewModelScope`). Only StateFlow assignments happen on Main.
- Single-flight per directory: `directoryLoadJobs` map + cache `Loading` state (or `ConcurrentHashMap.computeIfAbsent` with `CompletableDeferred`, mirroring `LocalFileSystem`'s `inFlightScans` at `LocalFileSystem.kt:148-150`). If a load for path is already in flight, expansion/refresh does not spawn another.
- Workspace generation: `AtomicLong` incremented on full refresh/workspace change; each job captures generation and checks before mutating cache/state. On mismatch, drop result silently.
- Cancellation: cancel all `directoryLoadJobs` on `onCleared()` (`MainViewModel.kt:548-551` already cancels `viewModelScope`), on workspace switch/full reset, and when a directory is deleted/renamed (cancel its job and descendants). Cancel watcher debounce job as today (`WorkspaceFileWatcher.kt:143-151`).
- Refresh coalescing: if multiple watcher events hit the same parent directory, debounce/invalidate queue dedupes by path (Set) before launching one reload per generation. If a refresh is requested while a load is in-flight for that dir, either await existing or mark stale and reload once after (VS Code's `stale` + `subTreeRefreshPromises` concept, `asyncDataTree.ts:1103-1123`, `:1208-1238`).
- Stale results: never merge a completed load into a cache whose generation changed; if directory was deleted, list returns `Missing`; parent refresh/removal handles row cleanup.

---

## Phase 5 — Migration Strategy

### 5.1 Smallest safe implementation sequence

1. **Baseline + guardrail** (no UI change): add tests around `WorkspaceManager` listing (filters/sort/heavy/depth) and decide legacy `listFilesRecursively` disposition. If lazy migration will span more than one release, immediately stop Explorer depending on `listFilesRecursively`/raise its cap so deep folders don't stay broken in the interim.
2. **Extract one-level listing API**: add `listDirectoryChildren` / `DirectoryListing` in `WorkspaceManager.kt` using shared private `listChildrenOnce` helper with identical sort/hidden/exclude/heavy semantics. Keep `listRootFiles` behavior intact. Add unit tests for this API.
3. **Introduce directory cache + single-flight helper** in a new Kotlin file (pure, testable, no Compose/Android dependencies beyond `java.io.File`), with unit tests for generation staleness, dedup, error states, deleted dirs.
4. **Switch MainViewModel load/refresh**: `loadWorkspace` publishes root only then loads expanded paths from persisted state; `updateExplorerState` launches `ensureDirectoryLoaded` for newly expanded dirs; flat list assembled from cache. Keep `refreshWorkspace` as targeted invalidation of root + loaded/expanded dirs, not recursive scan.
5. **Wire CRUD + watcher targeted refresh**: extend `WorkspaceFileWatcher` callback with affected paths/batched dirs (backward-compatible default), map to `refreshDirectory` in VM; keep fallback full invalidation on watcher start/unknown events. Prune deleted paths from `expandedPaths`.
6. **UI compatibility pass**: verify `ExplorerPane` expansion/context menus/inline create/cut-copy-paste/rename/delete, active file state, scroll restore, `SearchPane` file-list dependency, and `MainActivity` callbacks. Only add optional loading/error row treatment if required; avoid row architecture rewrite.
7. **Cleanup/optimization** (optional follow-up): lazy `FileObserver` registration per loaded directory; remove/deprecate `listFilesRecursively` if no callers remain; evaluate shared cache timestamp checks like `FileSystemCache` (`core/filesystem/FileSystemCache.kt`) if repeated app restarts benefit.

### 5.2 Exact files needing modification

Application code:

- `app/src/main/java/com/crestide/workspace/WorkspaceManager.kt` — add shared per-directory helper, `listDirectoryChildren`, `DirectoryListing` (or separate model file), keep `listRootFiles`, adjust/deprecate `listFilesRecursively` maxDepth behavior.
- `app/src/main/java/com/crestide/ui/MainViewModel.kt` — replace eager `listFilesRecursively` calls (`:453-456`, `:575-580`) with root + lazy expanded loading; add directory cache/job/generation state; trigger loads from `updateExplorerState` (`:673-678`); targeted `refreshDirectory` for watcher/CRUD (`:479-481`, CRUD sites `:1490/1537/1585/1589/1630`); preserve `expandedPaths` persistence (`:632`, `:701`).
- `app/src/main/java/com/crestide/workspace/WorkspaceFileWatcher.kt` — extend debounced callback with affected parent dirs/paths; keep debounce and existing file modified/deleted callbacks (`:103-151`).
- `app/src/main/java/com/crestide/ui/components/drawer/ExplorerPane.kt` — minimal/no change for rendering; optionally add explicit expand-load callback or loading/error placeholder; verify inline create auto-expand (`:98-102`) and active folder handling (`:150-156`).
- `app/src/main/java/com/crestide/ui/components/drawer/ExplorerModels.kt` — likely unchanged (`filterVisibleFiles` works on loaded flat list), unless adding loading placeholder row types or simplifying visible computation.
- `app/src/main/java/com/crestide/ui/components/drawer/ExplorerTreeRow.kt` — unchanged in core migration; optional loading/error visual state.
- `app/src/main/java/com/crestide/MainActivity.kt` — only if ExplorerPane callback signature changes (currently passes `fileTreeItems` at `:882` and `onExplorerStateChange` at `:889-890`).
- `app/src/main/java/com/crestide/ui/components/drawer/SearchPane.kt` / `CrestFileDrawer.kt` — only if `SearchPane` must stop relying on Explorer's full `fileList`; verify during step 6.
- `app/src/main/java/com/crestide/workspace/WorkspaceStateStore.kt` — likely unchanged; existing `expandedPaths` relativize/absolutize already supports lazy restoration (`:105`, `:157`, `:216`, `:249`).

### 5.3 New files (genuinely necessary)

- `app/src/main/java/com/crestide/workspace/WorkspaceDirectoryCache.kt` (or `ExplorerDirectoryStore.kt`) — directory cache entry/state, single-flight map, generation handling; keeps MainViewModel from becoming more monolithic. Genuinely useful because the cache is testable pure Kotlin and separates persistence of loaded dirs from ViewModel/Compose.
- `app/src/test/java/com/crestide/workspace/WorkspaceManagerDirectoryListingTest.kt` — unit tests for new one-level API.
- `app/src/test/java/com/crestide/workspace/WorkspaceDirectoryCacheTest.kt` — cache/single-flight/generation tests.
- Optionally `app/src/test/java/com/crestide/ui/ExplorerLazyLoadingTest.kt` — ViewModel/coroutine tests (fake dispatcher) for expansion-triggered loading and targeted refresh.

No new dependencies are required. Use `kotlinx.coroutines` and existing `MutableStateFlow`/`StateFlow` already in the project (`MainViewModel.kt:83-84`).

### 5.4 Data model changes

- **`FileTreeItem`**: no change. Keep `level` semantics: root children `0`, each nesting adds 1 (`CrestFileDrawer.kt:26-34`, `WorkspaceManager.kt:164-170`, `ExplorerModels.kt:27-32`). Compute child `level` from loading parent's level + 1; for restored expanded dirs ensure ancestor levels resolved first or compute depth from relative path segment count.
- **`ExplorerUiState`**: no required schema change; `expandedPaths` remains absolute path set (`MainViewModel.kt:73`), persisted relative (`WorkspaceStateStore`). Optionally add transient (non-persisted) `loadingPaths`/`errorPaths` in VM state if UI feedback is desired — keep out of `WorkspaceStateStore` snapshot.
- **New internal models**: `DirectoryLoadState` / `CachedDirectory` / `DirectoryListing` as sketched. Not persisted to disk.
- **`User settings`**: no changes; reuse `files.exclude` (`SettingsManager.kt:180-194`), `showHiddenFiles` (`SettingsManager.kt:1422-1424`), and `files.exclude` glob matcher (`GlobMatcher.kt:80-94`).

### 5.5 State management strategy

- Single source of truth for tree contents: `WorkspaceDirectoryCache` (per-directory results + status) owned by `MainViewModel`, mirrored to Compose via `_fileTreeItems: StateFlow<List<FileTreeItem>>` and optional `_directoryLoadStates: StateFlow<Map<String, DirectoryLoadState>>`.
- `expandedPaths` remains UI/VM state in `ExplorerUiState` (`MainViewModel.kt:66-74`) and drives both visibility (`filterVisibleFiles`, `ExplorerModels.kt:17-36`) and lazy-load triggers. Persist as today (`MainViewModel.kt:701`), restore via `WorkspaceStateStore.absolutize` (`MainViewModel.kt:632`).
- Flat list assembly from cache preserves pre-order DFS expected by `filterVisibleFiles` (`ExplorerModels.kt:24-35`): item ordering matches existing sort per directory (`WorkspaceManager.kt:117`), so indent/skip logic stays correct.
- Keep `_workspaceTreeLoaded` semantics adapted: mark loaded after root publication (or after restored expanded dirs complete) consistent with scroll restore code in `MainActivity`/`ExplorerPane` (search `_workspaceTreeLoaded` usage before changing timing).
- Avoid recomputing full visible list in Compose on every unrelated recomposition by keying `remember(fileList, expandedPaths)` as today (`ExplorerPane.kt:235`); with lazy loading `fileList` only grows when dirs load and `filterVisibleFiles` scans only loaded items, reducing cost substantially.

### 5.6 Concurrency and cancellation strategy

- `viewModelScope` (SupervisorJob) + `Dispatchers.IO` for listing; Compose collectors only read StateFlow.
- Dedup: `directoryLoadJobs: MutableMap<String, Job>` (or `ConcurrentHashMap`) + cache `Loading`; return early if a load is running. Optionally `CompletableDeferred` single-flight like `LocalFileSystem.kt:148-150`.
- Generation: `AtomicLong`; increment on full refresh/workspace start; check after IO before committing cache/state. Cancel prior jobs on full refresh to avoid wasted I/O.
- Targeted refresh vs in-flight load: if `refreshDirectory(path)` fires while `path` is loading, cancel that job (or let finish then mark stale) and launch one new load; use per-path reload generation or job cancellation to prevent out-of-order overwrite.
- Cancellation on lifecycle: `onCleared()` cancels scope (already stops watcher at `MainViewModel.kt:548-551`); watcher `stop()` clears debounce and observers (`WorkspaceFileWatcher.kt:52-59`).
- Main-thread discipline: no `File` APIs in composables; `WorkspaceManager.listRootFiles/listDirectoryChildren` called only inside `withContext(Dispatchers.IO)` in VM. `ExplorerPane` remains pure UI.

### 5.7 Regression test plan

Unit tests (JUnit4 + `TemporaryFolder`, same style as `WorkspaceTextSearchTest.kt`):

1. **`listDirectoryChildren` parity**:
   - one level only; nested dirs returned as `isDirectory=true` rows without recursing;
   - sorting dirs-first then case-insensitive name matches legacy `listRootFiles`/recursive ordering;
   - hidden dot-files skipped by default, included when `showHiddenFiles=true`;
   - `files.exclude` patterns prune matching files/dirs and don't leak into returned children;
   - heavy dirs (`node_modules`, `build`, `.git`, etc.) still represented/skipped exactly as current recursive behavior;
   - deep nesting (e.g. 20 levels) is fully loadable by successive calls — **no depth cap**;
   - deleted directory -> `Missing`; unreadable directory (use `setReadable(false)` where platform permits or fake) -> `Failed`, no exception crash;
   - deleted between calls returns `Missing`, parent refresh removes row.
2. **Cache/single-flight tests**:
   - two concurrent `ensureDirectoryLoaded(samePath)` calls invoke listing once (count via fake provider/lister);
   - generation change while load in flight discards result and does not mutate state;
   - `refreshDirectory(parent)` replaces only that directory's cache entry; other loaded dirs remain;
   - `refreshDirectory` after directory delete removes it from parent list on next load.
3. **ViewModel state tests** (fake IO dispatcher / `kotlinx-coroutines-test` if already available; otherwise plain suspend orchestrator extracted for test):
   - `loadWorkspace` publishes root items before any nested load completes;
   - adding a path to `expandedPaths` via `updateExplorerState` triggers exactly one child load;
   - collapsed dirs never trigger loads;
   - restored `expandedPaths` load their dirs after root and preserve expansion;
   - collapse-all does not clear cache; re-expanding uses cached children without IO;
   - targeted watcher event for parent dir refreshes only that dir, not others;
   - CRUD rename/create/delete updates affected dir(s) and prunes stale `expandedPaths`.
4. **UI/interaction regression (Compose or logic-level)**:
   - `filterVisibleFiles` still yields identical visible rows for a loaded fixture tree compared with current eager list behavior;
   - tapping folder expands and shows loaded children; collapse hides; re-expand shows immediately from cache;
   - inline create auto-expands parent and inserts row at correct location; rename/delete row actions still work;
   - active folder highlight/scroll restore unaffected.

### 5.8 Performance test plan

- **Fixture generator** (temporary dirs, not committed heavy): synthetic tree with N directories and M files at depth 1..20; e.g. 1k dirs / 20k files and 10k dirs / 200k files (run on CI host / instrumented where feasible).
- **Measure**:
  1. time from `loadWorkspace` to root rows visible (target comparable to current `listRootFiles` fast path; nested dirs not enumerated at startup);
  2. `File.listFiles()` calls before first expansion (should equal 1 for root, vs total dirs for today's eager scan);
  3. time to expand a shallow dir and a deep dir (single `listDirectoryChildren` cost; no full tree recompute);
  4. repeated collapse/re-expand: second expand should hit cache with ~0 IO;
  5. watcher burst of 100 events: number of directory listings performed should be bounded by affected dirs after debounce, not total tree;
  6. memory retained for unexpanded tree (cache should scale with loaded dirs, not full repo);
  7. main-thread frame/recomposition cost when a load completes: `_fileTreeItems` emission + `filterVisibleFiles` on loaded items only.
- **Correctness under load**: verify no duplicate listings for same path under rapid expand/refresh races (assert listing counts), and generation/cancel behavior on rapid refresh.
- **Android-specific**: check `FileObserver` count and fd usage if lazy watcher registration is deferred; at minimum confirm current watcher unchanged in behavior during migration.

### 5.9 Risks and compatibility concerns

1. **`SearchPane` depends on Explorer `fileList`** (`CrestFileDrawer.kt:144`, `SearchPane.kt:36`, `:204-221`). If it expects all workspace files, lazy Explorer list will shrink it. Mitigation: verify usage; if full-list semantics needed, back it with `ProjectFileIndex` (already indexing full workspace at `MainViewModel.kt:449-451`, `ProjectFileIndex.kt:44-130`) or let `WorkspaceTextSearch` scan disk as designed (`WorkspaceTextSearch.kt:106+`). Must be checked before release.
2. **`expandedPaths` restoration timing**: persisted expanded paths may contain dirs whose ancestors are not yet loaded; loading children by path directly can work via `File(path)` without parent rows, but flat-list insertion/level requires ancestor chain. Mitigation: compute level from relative path depth, and only expose loaded children when their parent chain exists (or load ancestor chain first). Test restored deep expansion.
3. **Scroll restore timing**: `_workspaceTreeLoaded` currently gates one-shot scroll restore (`ExplorerPane` comments/`MainActivity` usage). With lazy tree, "loaded" meaning changes; ensure scroll restore does not run before restored expanded rows exist or it will restore to wrong index.
4. **Inline create while parent loading**: `startInlineCreation` auto-expands parent and immediately inserts inline row based on `resolveInlineCreateInsertion` (`ExplorerModels.kt`); if children aren't loaded yet, insertion index may be wrong. Mitigation: load parent synchronously/await before entering inline create, or insert inline row relative to parent row until children load; test.
5. **Stale `expandedPaths` after delete/rename**: watcher/CRUD must prune removed paths; otherwise restore/expand attempts on nonexistent dirs repeatedly fail. Use `Missing` state and prune on parent refresh; preserve unaffected expanded paths.
6. **Heavy/excluded dir behavior parity**: current `listFilesRecursively` emits heavy dir row then skips recursion (`WorkspaceManager.kt:171-174`); ensure `listDirectoryChildren` on an expanded heavy dir does not enumerate it (returns empty/excluded) so behavior stays identical.
7. **Watcher event granularity**: current watcher only emits a global signal (`WorkspaceFileWatcher.kt:142-151`). Extending callback touches MainViewModel wiring; keep backward-compatible default param or overload and retain full-refresh fallback if path unknown.
8. **Recursive watcher registration cost** remains unless optimized later; not a correctness blocker, but large repos may still see many `FileObserver`s/fds. Lazy watcher registration must handle directories created before watcher attaches and watcher cleanup on delete/move.
9. **Concurrency races**: rapid expand/collapse/refresh/delete must not publish late results; generation + single-flight + cancellation tests are mandatory. Don't mutate `_fileTreeItems` from IO thread; only assign after building immutable list.
10. **Legacy `listFilesRecursively` callers/tests**: keep API until all callers migrate or remove cleanly; if raising `maxDepth` in the interim, document, but do not rely on it as the final architecture.
11. **No porting of VS Code code**: concepts (per-node resolved flag, single-flight, stale-on-collapse, generation) only; no TypeScript structure duplication. Keep Kotlin/Compose idiomatic and mobile-friendly.

---

## Summary

- **[Verified]** VS Code Explorer is lazily loaded per folder: root input resolves only immediate children via `FileService`, `AsyncDataTree` requests children only for expanded nodes (with in-flight dedup and stale tracking), expansion state is persisted as expanded IDs, refresh is targeted/debounced and marks collapsed nodes stale instead of rescanning, and there is no recursion-depth limit (only a 50k per-folder child guard with a placeholder).
- **[Verified]** Crest Explorer is eager: `MainViewModel` calls recursive `WorkspaceManager.listFilesRecursively(..., maxDepth = 8)` at startup/refresh (`MainViewModel.kt:454`, `:579`), handing a flat list to `ExplorerPane`, which only filters visible rows via `expandedPaths`; expansion performs no IO, watcher events rebuild the entire tree, and the 8-level cap causes childless boundary dirs / missing deep files.
- **[Recommendation]** Adopt a native lazy design: one-level `WorkspaceManager.listDirectoryChildren` API preserving current sorting/excludes/heavy rules, a per-directory cache with single-flight/generation in a new Kotlin helper, `MainViewModel` triggering loads on newly expanded `expandedPaths` and publishing loaded flat lists to the existing Compose Explorer unchanged, and targeted `refreshDirectory` invalidation fed by the existing `WorkspaceFileWatcher`.
