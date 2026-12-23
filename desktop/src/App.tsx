/**
 * Shizuku 文件管理器 — Windows 电脑版主应用入口
 * 实现 Win11 风格多窗格 (1 / 2左右 / 2上下 / 4)、多标签页、系统剪贴板互通、
 * 内置互联服务端与客户端、传输进度浮条与深浅色主题切换。
 */
import React, { useEffect, useRef, useState } from 'react';
import {
  Minus,
  Square,
  X,
  Columns,
  Rows,
  LayoutGrid,
  Maximize2,
  Sun,
  Moon,
  Wifi,
} from 'lucide-react';
import type {
  AppSettings,
  ClipboardState,
  DriveInfo,
  FileItem,
  LayoutMode,
  LinkDevice,
  PaneSessionModel,
  PaneTab,
  SortField,
  SortOrder,
  TransferProgressEvent,
  ViewMode,
  WindowSessionState,
} from './types';
import { Sidebar } from './components/Sidebar';
import { FilePane } from './components/FilePane';
import {
  ArchiveViewerModal,
  ChatModal,
  CompressModal,
  LinkSettingsModal,
  PropertiesModal,
} from './components/Modals';
import { baseName, formatBytes } from './utils/format';

function createInitialTab(): PaneTab {
  return {
    id: `tab-${Math.random().toString(36).slice(2, 9)}`,
    title: '此电脑',
    kind: 'thispc',
    path: '',
    history: [{ kind: 'thispc', path: '' }],
    historyIndex: 0,
    viewMode: 'details',
    sortField: 'name',
    sortOrder: 'asc',
    filterText: '',
    searchQuery: '',
    searchMode: false,
  };
}

type PaneModel = PaneSessionModel;

const PANE_IDS = ['pane-1', 'pane-2', 'pane-3', 'pane-4'] as const;
const VALID_VIEW_MODES: ViewMode[] = ['details', 'list', 'icons'];
const VALID_SORT_FIELDS: SortField[] = ['name', 'mtime', 'type', 'size'];
const VALID_SORT_ORDERS: SortOrder[] = ['asc', 'desc'];

function createInitialPanes(): PaneModel[] {
  return PANE_IDS.map((id) => {
    const t = createInitialTab();
    return { id, tabs: [t], activeTabId: t.id };
  });
}

function hydrateTabFromSession(
  raw: Partial<PaneTab> | null | undefined,
  validDeviceIds: Set<string>,
): PaneTab | null {
  if (!raw || typeof raw !== 'object') return null;
  const kind: PaneTab['kind'] = raw.kind === 'local' || raw.kind === 'remote' ? raw.kind : 'thispc';
  if (kind === 'remote') {
    if (!raw.deviceId || !validDeviceIds.has(raw.deviceId)) return null;
  }
  const path = typeof raw.path === 'string' ? raw.path : '';
  if (kind === 'local' && !path) return null;

  const fallbackEntry: PaneTab['history'][number] = {
    kind,
    path,
    deviceId: kind === 'remote' ? raw.deviceId : undefined,
  };
  const rawHistory = Array.isArray(raw.history)
    ? raw.history.filter(
        (h) =>
          h &&
          (h.kind === 'thispc' ||
            (h.kind === 'local' && typeof h.path === 'string' && h.path.length > 0) ||
            (h.kind === 'remote' && typeof h.deviceId === 'string' && validDeviceIds.has(h.deviceId))),
      )
    : [];
  const history = rawHistory.length > 0 ? rawHistory.slice(-25) : [fallbackEntry];
  const rawIdx = typeof raw.historyIndex === 'number' ? raw.historyIndex : history.length - 1;
  const historyIndex = Math.max(0, Math.min(rawIdx, history.length - 1));

  return {
    id: typeof raw.id === 'string' && raw.id ? raw.id : `tab-${Math.random().toString(36).slice(2, 9)}`,
    title:
      typeof raw.title === 'string' && raw.title
        ? raw.title
        : kind === 'thispc'
          ? '此电脑'
          : baseName(path) || '根目录',
    kind,
    path,
    deviceId: kind === 'remote' ? raw.deviceId : undefined,
    history,
    historyIndex,
    viewMode: VALID_VIEW_MODES.includes(raw.viewMode as ViewMode) ? (raw.viewMode as ViewMode) : 'details',
    sortField: VALID_SORT_FIELDS.includes(raw.sortField as SortField)
      ? (raw.sortField as SortField)
      : 'name',
    sortOrder: VALID_SORT_ORDERS.includes(raw.sortOrder as SortOrder)
      ? (raw.sortOrder as SortOrder)
      : 'asc',
    filterText: '',
    searchQuery: '',
    searchMode: false,
  };
}

function hydratePanesFromSession(
  rawPanes: PaneSessionModel[] | undefined,
  validDeviceIds: Set<string>,
): PaneModel[] {
  const byId = new Map<string, PaneSessionModel>();
  if (Array.isArray(rawPanes)) {
    for (const p of rawPanes) {
      if (p && typeof p.id === 'string') byId.set(p.id, p);
    }
  }
  return PANE_IDS.map((id, idx) => {
    const src = byId.get(id) || (Array.isArray(rawPanes) ? rawPanes[idx] : undefined);
    const tabs = Array.isArray(src?.tabs)
      ? src.tabs
          .map((t) => hydrateTabFromSession(t, validDeviceIds))
          .filter((t): t is PaneTab => t !== null)
      : [];
    const finalTabs = tabs.length > 0 ? tabs : [createInitialTab()];
    const activeTabId =
      src?.activeTabId && finalTabs.some((t) => t.id === src.activeTabId)
        ? src.activeTabId
        : finalTabs[0].id;
    return { id, tabs: finalTabs, activeTabId };
  });
}

function sanitizePanesForSave(panes: PaneModel[]): PaneSessionModel[] {
  return panes.map((p) => ({
    id: p.id,
    activeTabId: p.activeTabId,
    tabs: p.tabs.map((t) => {
      const sliceStart = Math.max(0, t.history.length - 25);
      const trimmedHistory = t.history.slice(sliceStart);
      const nextIdx = Math.max(
        0,
        Math.min(t.historyIndex - sliceStart, Math.max(0, trimmedHistory.length - 1)),
      );
      return {
        ...t,
        history: trimmedHistory,
        historyIndex: nextIdx,
        filterText: '',
        searchQuery: '',
        searchMode: false,
      };
    }),
  }));
}

export const App: React.FC = () => {
  const [windowId, setWindowId] = useState<number>(-1);
  const [settings, setSettings] = useState<AppSettings>({});
  const [dark, setDark] = useState(false);
  const [layoutMode, setLayoutMode] = useState<LayoutMode>('2h');
  const [panes, setPanes] = useState<PaneModel[]>(createInitialPanes);
  const [activePaneId, setActivePaneId] = useState('pane-1');
  const [sessionReady, setSessionReady] = useState(false);
  const [drives, setDrives] = useState<DriveInfo[]>([]);
  const [specialPaths, setSpecialPaths] = useState<Record<string, string>>({});
  const [serverStatus, setServerStatus] = useState({ running: false, port: 0, error: '' });
  const [unreadCounts, setUnreadCounts] = useState<Record<string, number>>({});
  const [clipboardState, setClipboardState] = useState<ClipboardState | null>(null);
  const [refreshToken, setRefreshToken] = useState(0);

  const layoutModeRef = useRef<LayoutMode>(layoutMode);
  const activePaneIdRef = useRef<string>(activePaneId);
  const panesRef = useRef<PaneModel[]>(panes);
  const sessionReadyRef = useRef(false);
  const finishedTransferIdsRef = useRef<Set<string>>(new Set());
  useEffect(() => {
    layoutModeRef.current = layoutMode;
  }, [layoutMode]);
  useEffect(() => {
    activePaneIdRef.current = activePaneId;
  }, [activePaneId]);
  useEffect(() => {
    panesRef.current = panes;
  }, [panes]);

  const markTransferFinished = (id: string) => {
    finishedTransferIdsRef.current.add(id);
    setTimeout(() => finishedTransferIdsRef.current.delete(id), 15_000);
    setTransfer((cur) => (cur && cur.id === id ? null : cur));
  };

  // 弹窗与浮条状态
  const [showLinkSettings, setShowLinkSettings] = useState(false);
  const [chatDevice, setChatDevice] = useState<LinkDevice | null>(null);
  const [archiveViewPath, setArchiveViewPath] = useState<string | null>(null);
  const [compressReq, setCompressReq] = useState<{ destDir: string; sources: string[] } | null>(
    null,
  );
  const [propsModal, setPropsModal] = useState<{ kind: 'local' | 'remote'; item: FileItem } | null>(
    null,
  );
  const [transfer, setTransfer] = useState<TransferProgressEvent | null>(null);
  const [toast, setToast] = useState('');

  const notify = (msg: string) => {
    setToast(msg);
    setTimeout(() => setToast((cur) => (cur === msg ? '' : cur)), 3200);
  };

  const refreshDrives = () => window.api.drives().then(setDrives).catch(() => {});
  const refreshUnread = () => window.api.msgUnread().then(setUnreadCounts).catch(() => {});
  const refreshServerStatus = () => window.api.linkServerStatus().then(setServerStatus).catch(() => {});

  const removeTabFromSourcePane = (sourcePaneId: string, tabId: string) => {
    let shouldCloseWindow = false;
    setPanes((prev) => {
      const curVisibleCount =
        layoutModeRef.current === '1' ? 1 : layoutModeRef.current === '4' ? 4 : 2;
      const srcPane = prev.find((p) => p.id === sourcePaneId);
      if (!srcPane || !srcPane.tabs.some((t) => t.id === tabId)) return prev;

      if (curVisibleCount === 1 && srcPane.tabs.length <= 1) {
        shouldCloseWindow = true;
        return prev;
      }

      return prev.map((p) => {
        if (p.id !== sourcePaneId) return p;
        const remaining = p.tabs.filter((t) => t.id !== tabId);
        if (remaining.length === 0) {
          const fallback = createInitialTab();
          return { ...p, tabs: [fallback], activeTabId: fallback.id };
        }
        return {
          ...p,
          tabs: remaining,
          activeTabId: p.activeTabId === tabId ? remaining[0].id : p.activeTabId,
        };
      });
    });
    if (shouldCloseWindow) {
      window.api.winClose();
    }
  };

  useEffect(() => {
    window.api.winGetId().then(setWindowId).catch(() => {});
    Promise.all([
      window.api.settingsGet(),
      window.api.winConsumeInitTab(),
      window.api.winConsumeInitSession(),
    ]).then(([s, initTab, initSession]) => {
      setSettings(s);
      const validDeviceIds = new Set((s.linkDevices || []).map((d) => d.id));
      if (initTab) {
        const hydrated: PaneTab = {
          ...initTab,
          id: `tab-${Math.random().toString(36).slice(2, 9)}`,
          filterText: '',
          searchQuery: '',
          searchMode: false,
        };
        setLayoutMode('1');
        setPanes((prev) =>
          prev.map((p, idx) =>
            idx === 0 ? { ...p, tabs: [hydrated], activeTabId: hydrated.id } : p,
          ),
        );
        setActivePaneId('pane-1');
      } else if (initSession) {
        const nextLayout: LayoutMode =
          initSession.layoutMode && ['1', '2h', '2v', '4'].includes(initSession.layoutMode)
            ? initSession.layoutMode
            : s.layoutMode || '2h';
        const restoredPanes = hydratePanesFromSession(initSession.panes, validDeviceIds);
        setLayoutMode(nextLayout);
        setPanes(restoredPanes);
        setActivePaneId(
          restoredPanes.some((p) => p.id === initSession.activePaneId)
            ? initSession.activePaneId
            : 'pane-1',
        );
      } else if (s.layoutMode) {
        setLayoutMode(s.layoutMode);
      }
      sessionReadyRef.current = true;
      setSessionReady(true);
    });
    window.api.themeGet().then((t) => setDark(t.dark));
    window.api.special().then(setSpecialPaths);
    refreshDrives();
    refreshUnread();
    refreshServerStatus();

    const offTheme = window.api.onThemeUpdated(setDark);
    const offTransfer = window.api.onTransferProgress((evt) => {
      if (!evt || evt.done) {
        if (evt?.id) {
          finishedTransferIdsRef.current.add(evt.id);
          setTimeout(() => finishedTransferIdsRef.current.delete(evt.id), 15_000);
        }
        setTransfer((cur) => (!evt || !cur || cur.id === evt.id ? null : cur));
        return;
      }
      if (finishedTransferIdsRef.current.has(evt.id)) return;
      setTransfer(evt);
    });
    const offMessage = window.api.onMessage(() => refreshUnread());
    const offTabRemoved = window.api.onTabRemovedByTransfer(({ sourcePaneId, tabId }) => {
      removeTabFromSourcePane(sourcePaneId, tabId);
    });
    const offTabReceived = window.api.onTabReceivedFromWindow(({ tab }) => {
      const incoming: PaneTab = {
        ...tab,
        id: `tab-${Math.random().toString(36).slice(2, 9)}`,
      };
      const targetId = activePaneIdRef.current || 'pane-1';
      setPanes((prev) =>
        prev.map((p) =>
          p.id === targetId
            ? { ...p, tabs: [...p.tabs, incoming], activeTabId: incoming.id }
            : p,
        ),
      );
      setActivePaneId(targetId);
    });
    const onBeforeUnload = () => {
      if (!sessionReadyRef.current) return;
      const snap: WindowSessionState = {
        layoutMode: layoutModeRef.current,
        activePaneId: activePaneIdRef.current,
        panes: sanitizePanesForSave(panesRef.current),
      };
      window.api.winSaveSessionSync(snap);
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    return () => {
      window.removeEventListener('beforeunload', onBeforeUnload);
      offTheme();
      offTransfer();
      offMessage();
      offTabRemoved();
      offTabReceived();
    };
  }, []);

  // 布局、窗格、标签页变更时自动防抖同步至主进程持久化，确保下次启动完整恢复
  useEffect(() => {
    if (!sessionReady) return;
    const timer = setTimeout(() => {
      window.api
        .winSaveSession({
          layoutMode,
          activePaneId,
          panes: sanitizePanesForSave(panes),
        })
        .catch(() => {});
    }, 250);
    return () => clearTimeout(timer);
  }, [sessionReady, layoutMode, activePaneId, panes]);

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', dark ? 'dark' : 'light');
  }, [dark]);

  const visibleCount = layoutMode === '1' ? 1 : layoutMode === '4' ? 4 : 2;
  const visiblePanes = panes.slice(0, visibleCount);
  const activePane = visiblePanes.find((p) => p.id === activePaneId) || visiblePanes[0];
  const activeTab =
    activePane.tabs.find((t) => t.id === activePane.activeTabId) || activePane.tabs[0];

  const saveSettings = async (patch: Partial<AppSettings>) => {
    const merged = await window.api.settingsSet(patch);
    setSettings(merged);
  };

  const updatePane = (paneId: string, updater: (p: PaneModel) => PaneModel) => {
    setPanes((prev) => prev.map((p) => (p.id === paneId ? updater(p) : p)));
  };

  const navigateInPane = (
    paneId: string,
    tabId: string,
    target: { kind: 'thispc' | 'local' | 'remote'; path: string; deviceId?: string; title?: string },
  ) => {
    updatePane(paneId, (pane) => ({
      ...pane,
      tabs: pane.tabs.map((t) => {
        if (t.id !== tabId) return t;
        const nextHistory = [
          ...t.history.slice(0, t.historyIndex + 1),
          { kind: target.kind, path: target.path, deviceId: target.deviceId },
        ];
        return {
          ...t,
          kind: target.kind,
          path: target.path,
          deviceId: target.deviceId,
          title:
            target.title ||
            (target.kind === 'thispc' ? '此电脑' : baseName(target.path) || '根目录'),
          history: nextHistory,
          historyIndex: nextHistory.length - 1,
          filterText: '',
          searchMode: false,
        };
      }),
    }));
  };

  // 同窗格排序 / 跨窗格移动 / 跨独立窗口移入标签页
  const handleMoveTab = (
    payload: { sourceWindowId: number; sourcePaneId: string; tab: PaneTab },
    targetPaneId: string,
    insertIndex?: number,
  ) => {
    if (payload.sourceWindowId === windowId) {
      setPanes((prev) => {
        const srcPane = prev.find((p) => p.id === payload.sourcePaneId);
        const movingTab = srcPane?.tabs.find((t) => t.id === payload.tab.id);
        if (!srcPane || !movingTab) return prev;

        if (payload.sourcePaneId === targetPaneId) {
          const oldIdx = srcPane.tabs.findIndex((t) => t.id === movingTab.id);
          const list = srcPane.tabs.filter((t) => t.id !== movingTab.id);
          let targetIdx = insertIndex === undefined ? list.length : insertIndex;
          if (insertIndex !== undefined && oldIdx < insertIndex) targetIdx -= 1;
          targetIdx = Math.max(0, Math.min(targetIdx, list.length));
          list.splice(targetIdx, 0, movingTab);
          return prev.map((p) =>
            p.id === targetPaneId ? { ...p, tabs: list, activeTabId: movingTab.id } : p,
          );
        }

        return prev.map((p) => {
          if (p.id === payload.sourcePaneId) {
            const remaining = p.tabs.filter((t) => t.id !== movingTab.id);
            if (remaining.length === 0) {
              const fallback = createInitialTab();
              return { ...p, tabs: [fallback], activeTabId: fallback.id };
            }
            return {
              ...p,
              tabs: remaining,
              activeTabId: p.activeTabId === movingTab.id ? remaining[0].id : p.activeTabId,
            };
          }
          if (p.id === targetPaneId) {
            const nextTabs = [...p.tabs];
            const idx =
              insertIndex === undefined
                ? nextTabs.length
                : Math.max(0, Math.min(insertIndex, nextTabs.length));
            nextTabs.splice(idx, 0, movingTab);
            return { ...p, tabs: nextTabs, activeTabId: movingTab.id };
          }
          return p;
        });
      });
      setActivePaneId(targetPaneId);
      return;
    }

    // 跨独立窗口移入：在目标窗格插入副本并通知源窗口移除原标签页
    const incoming: PaneTab = {
      ...payload.tab,
      id: `tab-${Math.random().toString(36).slice(2, 9)}`,
    };
    setPanes((prev) =>
      prev.map((p) => {
        if (p.id !== targetPaneId) return p;
        const nextTabs = [...p.tabs];
        const idx =
          insertIndex === undefined
            ? nextTabs.length
            : Math.max(0, Math.min(insertIndex, nextTabs.length));
        nextTabs.splice(idx, 0, incoming);
        return { ...p, tabs: nextTabs, activeTabId: incoming.id };
      }),
    );
    setActivePaneId(targetPaneId);
    window.api
      .winCompleteTabTransfer({
        sourceWindowId: payload.sourceWindowId,
        sourcePaneId: payload.sourcePaneId,
        tabId: payload.tab.id,
      })
      .catch(() => {});
  };

  // 将标签页拖出窗口外部新建独立窗口（或并入其他已打开窗口）
  const handleDetachTab = async (sourcePaneId: string, tab: PaneTab, force = false) => {
    try {
      const res = await window.api.winDetachTab({ tab, tabId: tab.id, force });
      if (res.detached || res.transferred) {
        removeTabFromSourcePane(sourcePaneId, tab.id);
      }
    } catch {}
  };

  const getDevice = (id?: string) => (settings.linkDevices || []).find((d) => d.id === id);

  // 剪贴板复制/剪切（本机文件同步写入 Windows 系统剪贴板 CF_HDROP）
  const handleCopyOrCut = async (
    mode: 'copy' | 'cut',
    srcKind: 'local' | 'remote',
    deviceId: string | undefined,
    items: FileItem[],
  ) => {
    setClipboardState({ mode, srcKind, deviceId, items });
    if (srcKind === 'local') {
      await window.api.clipWriteFiles(
        mode,
        items.map((i) => i.path),
      );
    }
    notify(`已${mode === 'cut' ? '剪切' : '复制'} ${items.length} 个项目`);
  };

  // 粘贴（优先内部剪贴板；若为空则自动读取 Windows 系统剪贴板以互通资源管理器）
  const handlePaste = async (
    dstKind: 'local' | 'remote',
    dstDeviceId: string | undefined,
    destDir: string,
  ) => {
    let clip = clipboardState;
    if (!clip) {
      const sys = await window.api.clipReadFiles();
      if (sys && sys.paths.length > 0) {
        clip = {
          mode: sys.mode,
          srcKind: 'local',
          items: sys.paths.map((p) => ({
            name: baseName(p),
            path: p,
            isDirectory: false,
            size: 0,
            mtime: 0,
            extension: '',
          })),
        };
      }
    }
    if (!clip || !clip.items.length) {
      notify('剪贴板为空');
      return;
    }

    try {
      if (clip.srcKind === 'local' && dstKind === 'local') {
        const paths = clip.items.map((i) => i.path);
        if (clip.mode === 'cut') {
          await window.api.move(paths, destDir);
          await window.api.clipClearIfMatch(paths);
          setClipboardState(null);
        } else {
          await window.api.copy(paths, destDir);
        }
        setRefreshToken((n) => n + 1);
        notify('粘贴完成');
        return;
      }

      const srcDev = getDevice(clip.deviceId);
      const dstDev = getDevice(dstDeviceId);
      const id = `tr-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
      try {
        const res = await window.api.linkTransfer({
          id,
          mode: clip.mode,
          srcKind: clip.srcKind,
          srcConn: srcDev
            ? { host: srcDev.host, port: srcDev.port, password: srcDev.password }
            : undefined,
          sources: clip.items.map((i) => ({
            path: i.path,
            name: i.name,
            isDirectory: i.isDirectory,
            size: i.size,
          })),
          dstKind,
          dstConn: dstDev
            ? { host: dstDev.host, port: dstDev.port, password: dstDev.password }
            : undefined,
          destDir,
        });
        if (res.ok) {
          if (clip.mode === 'cut') setClipboardState(null);
          setRefreshToken((n) => n + 1);
          notify('跨设备传输完成');
        } else {
          notify(res.error || '传输失败');
        }
      } finally {
        markTransferFinished(id);
      }
    } catch (e) {
      setTransfer(null);
      notify((e as Error).message || '粘贴失败');
    }
  };

  // 防止把外部文件误拖到非文件列表区域时触发浏览器默认打开行为
  useEffect(() => {
    const preventFileNav = (e: DragEvent) => {
      if (e.dataTransfer && Array.from(e.dataTransfer.types || []).includes('Files')) {
        e.preventDefault();
      }
    };
    window.addEventListener('dragover', preventFileNav);
    window.addEventListener('drop', preventFileNav);
    return () => {
      window.removeEventListener('dragover', preventFileNav);
      window.removeEventListener('drop', preventFileNav);
    };
  }, []);

  // 拖放传输（支持应用内跨窗格拖放以及从桌面/系统资源管理器拖入本机或互联设备）
  const handleDropTransfer = async (
    payload: { srcKind: 'local' | 'remote'; srcDeviceId?: string; items: FileItem[] },
    dstKind: 'local' | 'remote',
    dstDeviceId: string | undefined,
    destDir: string,
    copy: boolean,
  ) => {
    if (!payload.items.length || !destDir) return;
    const mode: 'copy' | 'cut' =
      copy || payload.srcKind !== dstKind || payload.srcDeviceId !== dstDeviceId ? 'copy' : 'cut';
    try {
      if (payload.srcKind === 'local' && dstKind === 'local') {
        const paths = payload.items.map((i) => i.path);
        const ok =
          mode === 'cut'
            ? await window.api.move(paths, destDir)
            : await window.api.copy(paths, destDir);
        if (!ok) {
          notify('拖放操作失败');
          return;
        }
        setRefreshToken((n) => n + 1);
        notify(`${mode === 'cut' ? '已移动' : '已复制'} ${paths.length} 项`);
        return;
      }
      const srcDev = getDevice(payload.srcDeviceId);
      const dstDev = getDevice(dstDeviceId);
      if (payload.srcKind === 'remote' && !srcDev) {
        notify('未找到源互联设备');
        return;
      }
      if (dstKind === 'remote' && !dstDev) {
        notify('未找到目标互联设备');
        return;
      }
      const id = `drop-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`;
      try {
        const res = await window.api.linkTransfer({
          id,
          mode,
          srcKind: payload.srcKind,
          srcConn: srcDev
            ? { host: srcDev.host, port: srcDev.port, password: srcDev.password }
            : undefined,
          sources: payload.items.map((i) => ({
            path: i.path,
            name: i.name,
            isDirectory: i.isDirectory,
            size: i.size,
          })),
          dstKind,
          dstConn: dstDev
            ? { host: dstDev.host, port: dstDev.port, password: dstDev.password }
            : undefined,
          destDir,
        });
        if (res.ok) {
          setRefreshToken((n) => n + 1);
          notify(
            dstKind === 'remote' && dstDev
              ? `已传输 ${payload.items.length} 项到 ${dstDev.name}`
              : `已完成传输 ${payload.items.length} 项`,
          );
        } else {
          notify(res.error || '拖放传输失败');
        }
      } finally {
        markTransferFinished(id);
      }
    } catch (e) {
      setTransfer(null);
      notify((e as Error).message || '拖放传输失败');
    }
  };

  return (
    <div className="app-shell">
      {/* Win11 顶部标题栏 */}
      <header className="titlebar">
        <div className="titlebar-left">
          <div className="app-brand">
            <svg viewBox="0 0 108 108" width="18" height="18" aria-hidden="true" style={{ flexShrink: 0 }}>
              <rect x="2" y="2" width="104" height="104" rx="22" ry="22" fill="#45619D" />
              <path
                fill="#FFFFFF"
                d="M14,46 a4,4 0 0 1 4,-4 h12 l6,6 h18 a4,4 0 0 1 4,4 v24 a4,4 0 0 1 -4,4 H18 a4,4 0 0 1 -4,-4 z"
              />
              <path
                fill="#FFFFFF"
                fillOpacity="0.55"
                d="M50,32 a4,4 0 0 1 4,-4 h12 l6,6 h18 a4,4 0 0 1 4,4 v24 a4,4 0 0 1 -4,4 H54 a4,4 0 0 1 -4,-4 z"
              />
            </svg>
            <span>Shizuku 文件管理器</span>
          </div>

          <button
            title="单窗格"
            style={{ background: layoutMode === '1' ? 'var(--bg-selected)' : undefined }}
            onClick={() => {
              setLayoutMode('1');
              saveSettings({ layoutMode: '1' });
            }}
          >
            <Maximize2 size={14} />
          </button>
          <button
            title="左右双窗格"
            style={{ background: layoutMode === '2h' ? 'var(--bg-selected)' : undefined }}
            onClick={() => {
              setLayoutMode('2h');
              saveSettings({ layoutMode: '2h' });
            }}
          >
            <Columns size={14} />
          </button>
          <button
            title="上下双窗格"
            style={{ background: layoutMode === '2v' ? 'var(--bg-selected)' : undefined }}
            onClick={() => {
              setLayoutMode('2v');
              saveSettings({ layoutMode: '2v' });
            }}
          >
            <Rows size={14} />
          </button>
          <button
            title="四窗格"
            style={{ background: layoutMode === '4' ? 'var(--bg-selected)' : undefined }}
            onClick={() => {
              setLayoutMode('4');
              saveSettings({ layoutMode: '4' });
            }}
          >
            <LayoutGrid size={14} />
          </button>
        </div>

        <div className="titlebar-actions">
          <button onClick={() => setShowLinkSettings(true)} title="互联服务与设备设置">
            <Wifi size={14} color={serverStatus.running ? 'var(--success)' : undefined} />
            <span>互联</span>
          </button>
          <button
            title="切换深浅色主题"
            onClick={async () => {
              const res = await window.api.themeSet(dark ? 'light' : 'dark');
              setDark(res.dark);
            }}
          >
            {dark ? <Sun size={14} /> : <Moon size={14} />}
          </button>
          <div className="win-controls">
            <button className="win-btn" onClick={() => window.api.winMinimize()}>
              <Minus size={14} />
            </button>
            <button className="win-btn" onClick={() => window.api.winMaximize()}>
              <Square size={12} />
            </button>
            <button className="win-btn close" onClick={() => window.api.winClose()}>
              <X size={15} />
            </button>
          </div>
        </div>
      </header>

      {/* 主体：侧边栏 + 多窗格 */}
      <div className="workspace">
        <Sidebar
          specialPaths={specialPaths}
          qaNames={settings.qaNames || {}}
          quickAccess={settings.quickAccess || []}
          linkDevices={settings.linkDevices || []}
          unreadCounts={unreadCounts}
          serverStatus={serverStatus}
          activeKind={activeTab.kind}
          activePath={activeTab.path}
          activeDeviceId={activeTab.deviceId}
          onNavigateThisPc={() => {
            refreshDrives();
            navigateInPane(activePane.id, activeTab.id, { kind: 'thispc', path: '', title: '此电脑' });
          }}
          onNavigateLocal={(p) =>
            navigateInPane(activePane.id, activeTab.id, { kind: 'local', path: p, title: baseName(p) })
          }
          onNavigateDevice={(dev) =>
            navigateInPane(activePane.id, activeTab.id, {
              kind: 'remote',
              path: '',
              deviceId: dev.id,
              title: dev.name,
            })
          }
          onOpenChat={setChatDevice}
          onRemoveQuickAccess={(p) => {
            const next = (settings.quickAccess || []).filter((x) => x.path !== p);
            saveSettings({ quickAccess: next });
          }}
          onOpenLinkSettings={() => setShowLinkSettings(true)}
        />

        <main className={`panes-grid layout-${layoutMode}`}>
          {visiblePanes.map((pane) => (
            <FilePane
              key={pane.id}
              windowId={windowId}
              paneId={pane.id}
              isActive={pane.id === activePane.id}
              tabs={pane.tabs}
              activeTabId={pane.activeTabId}
              drives={drives}
              linkDevices={settings.linkDevices || []}
              refreshToken={refreshToken}
              onFocusPane={() => setActivePaneId(pane.id)}
              onSelectTab={(tabId) => updatePane(pane.id, (p) => ({ ...p, activeTabId: tabId }))}
              onNewTab={() =>
                updatePane(pane.id, (p) => {
                  const nt = createInitialTab();
                  return { ...p, tabs: [...p.tabs, nt], activeTabId: nt.id };
                })
              }
              onCloseTab={(tabId) =>
                updatePane(pane.id, (p) => {
                  if (p.tabs.length <= 1) return p;
                  const next = p.tabs.filter((t) => t.id !== tabId);
                  return {
                    ...p,
                    tabs: next,
                    activeTabId: p.activeTabId === tabId ? next[0].id : p.activeTabId,
                  };
                })
              }
              onCloseOtherTabs={(keepTabId) =>
                updatePane(pane.id, (p) => {
                  const kept = p.tabs.find((t) => t.id === keepTabId);
                  return kept ? { ...p, tabs: [kept], activeTabId: kept.id } : p;
                })
              }
              onMoveTab={handleMoveTab}
              onDetachTab={(tab, force) => handleDetachTab(pane.id, tab, force)}
              onUpdateTab={(tabId, updater) =>
                updatePane(pane.id, (p) => ({
                  ...p,
                  tabs: p.tabs.map((t) => (t.id === tabId ? updater(t) : t)),
                }))
              }
              onNavigate={(tabId, target) => navigateInPane(pane.id, tabId, target)}
              onCopyItems={(kind, devId, items) => handleCopyOrCut('copy', kind, devId, items)}
              onCutItems={(kind, devId, items) => handleCopyOrCut('cut', kind, devId, items)}
              onPasteHere={handlePaste}
              onDropTransfer={handleDropTransfer}
              onPinQuickAccess={(p, n) => {
                const cur = settings.quickAccess || [];
                if (cur.some((x) => x.path === p)) return;
                saveSettings({ quickAccess: [...cur, { path: p, name: n }] });
                notify(`已固定 ${n} 到快速访问`);
              }}
              onOpenArchiveViewer={setArchiveViewPath}
              onOpenCompressDialog={(destDir, sources) => setCompressReq({ destDir, sources })}
              onOpenProps={(kind, _dev, item) => setPropsModal({ kind, item })}
              onNotify={notify}
            />
          ))}
        </main>
      </div>

      {/* 弹窗集合 */}
      {archiveViewPath && (
        <ArchiveViewerModal
          archivePath={archiveViewPath}
          onClose={() => setArchiveViewPath(null)}
          onExtracted={() => setRefreshToken((n) => n + 1)}
          onNotify={notify}
        />
      )}
      {compressReq && (
        <CompressModal
          destDir={compressReq.destDir}
          sources={compressReq.sources}
          onClose={() => setCompressReq(null)}
          onDone={() => setRefreshToken((n) => n + 1)}
          onNotify={notify}
        />
      )}
      {chatDevice && (
        <ChatModal
          device={chatDevice}
          onClose={() => setChatDevice(null)}
          onRefreshUnread={refreshUnread}
          onNotify={notify}
        />
      )}
      {showLinkSettings && (
        <LinkSettingsModal
          settings={settings}
          serverStatus={serverStatus}
          onClose={() => setShowLinkSettings(false)}
          onSaveSettings={saveSettings}
          onApplyServer={async () => {
            const st = await window.api.linkApplyServer();
            setServerStatus(st);
          }}
          onNotify={notify}
        />
      )}
      {propsModal && (
        <PropertiesModal
          kind={propsModal.kind}
          item={propsModal.item}
          onClose={() => setPropsModal(null)}
        />
      )}

      {/* 实时传输进度与速率浮条 */}
      {transfer && (
        <div className="floating-bar">
          <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 6 }}>
            <strong style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              正在传输：{transfer.currentFile}
            </strong>
            <button
              onClick={() => {
                const tid = transfer.id;
                markTransferFinished(tid);
                window.api.linkCancelTransfer(tid).catch(() => {});
              }}
            >
              取消
            </button>
          </div>
          <div className="capacity-bar" style={{ marginBottom: 6 }}>
            <div
              className="capacity-fill"
              style={{
                width: `${transfer.totalBytes > 0 ? Math.min(100, Math.round((transfer.doneBytes / transfer.totalBytes) * 100)) : 50}%`,
              }}
            />
          </div>
          <div style={{ fontSize: 11.5, color: 'var(--text-secondary)', display: 'flex', justifyContent: 'space-between' }}>
            <span>
              {formatBytes(transfer.doneBytes)} / {formatBytes(transfer.totalBytes)} ({transfer.doneCount}/
              {transfer.totalCount})
            </span>
            <span>{formatBytes(transfer.speedBytesPerSec)}/s</span>
          </div>
        </div>
      )}

      {toast && <div className="toast">{toast}</div>}
    </div>
  );
};
