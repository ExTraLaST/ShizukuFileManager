/**
 * 文件夹自动刷新监听模块（250ms 静默防抖 + 1000ms 最大等待节流）
 * 本机磁盘使用 fs.watch；即使存在持续写入（如 Chrome 下载 .crdownload），也保证每秒至少触发一次刷新。
 * 映射网络盘或远程目录由渲染层自动切换轮询刷新。
 */
import fs from 'fs';

export const DEBOUNCE_MS = 250;
export const MAX_WAIT_MS = 1000;

interface WatchEntry {
  watcher: fs.FSWatcher;
  dirPath: string;
  debounceTimer: NodeJS.Timeout | null;
  maxTimer: NodeJS.Timeout | null;
}

export function createFolderWatcher({
  onChanged,
  onFailed,
}: {
  onChanged?: (paneId: string) => void;
  onFailed?: (paneId: string) => void;
}) {
  const watchers = new Map<string, WatchEntry>();

  function clearTimers(w: WatchEntry) {
    if (w.debounceTimer) {
      clearTimeout(w.debounceTimer);
      w.debounceTimer = null;
    }
    if (w.maxTimer) {
      clearTimeout(w.maxTimer);
      w.maxTimer = null;
    }
  }

  function clear(paneId: string) {
    const w = watchers.get(paneId);
    if (!w) return;
    clearTimers(w);
    try {
      w.watcher.close();
    } catch {}
    watchers.delete(paneId);
  }

  function watch(paneId: string, dirPath: string): 'none' | 'same' | 'watch' | 'error' {
    if (!dirPath) {
      clear(paneId);
      return 'none';
    }
    const cur = watchers.get(paneId);
    if (cur && cur.dirPath === dirPath) return 'same';
    clear(paneId);

    const flush = () => {
      const entry = watchers.get(paneId);
      if (!entry) return;
      clearTimers(entry);
      if (onChanged) onChanged(paneId);
    };

    let watcher: fs.FSWatcher;
    try {
      watcher = fs.watch(dirPath, { persistent: false }, () => {
        const entry = watchers.get(paneId);
        if (!entry) return;
        if (entry.debounceTimer) clearTimeout(entry.debounceTimer);
        entry.debounceTimer = setTimeout(flush, DEBOUNCE_MS);
        if (!entry.maxTimer) {
          entry.maxTimer = setTimeout(flush, MAX_WAIT_MS);
        }
      });
    } catch {
      return 'error';
    }
    watcher.on('error', () => {
      clear(paneId);
      if (onFailed) onFailed(paneId);
    });
    watchers.set(paneId, { watcher, dirPath, debounceTimer: null, maxTimer: null });
    return 'watch';
  }

  function clearAll() {
    for (const paneId of [...watchers.keys()]) clear(paneId);
  }

  return { watch, clear, clearAll };
}
