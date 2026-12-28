import { createContext, useContext, useEffect, useState } from 'react';
import { getDict, type Locale } from './i18n';
import type { ProfilerWorkerClient } from './worker/profilerClient';
import type { OpenRecordingInfo, SelectionState } from './types/protocol';

export type Page =
  'tree' | 'flame' | 'hot' | 'frames' | 'render' | 'workers' | 'attribution' | 'compare';
export const Language = createContext<Locale>('zh-CN');
export function useText() {
  const locale = useContext(Language);
  return { t: (zh: string, en: string) => (locale === 'zh-CN' ? zh : en), d: getDict(locale), locale };
}
interface View {
  client: ProfilerWorkerClient;
  rec: OpenRecordingInfo;
  sel: SelectionState;
  back?: () => void;
  change: (patch: Partial<SelectionState>, page?: Page) => void;
  page: Page;
  trailing: boolean;
  setTrailing: (v: boolean) => void;
  report: (err: unknown) => void;
}
export const Workspace = createContext<View | null>(null);
export function useProfile() {
  const view = useContext(Workspace);
  if (!view) throw new Error('No recording selected');
  const { sel, rec } = view;
  const base = { recordingId: rec.recordingId, revision: rec.revision };
  const range = { ...base, window: sel.window };
  const threads = {
    ...range,
    threadRole: sel.threadRole || undefined,
    threadIds: sel.thread?.threadIds,
  };
  const sample = { ...threads, eventType: sel.eventType, symbolMode: sel.symbolMode };
  return { ...view, base, range, threads, sample };
}

// Keyed results prevent previous selections from being painted under a new label.
export function useQuery<T>(tool: string, args: Record<string, unknown> | null) {
  const { client, report } = useProfile();
  const key = JSON.stringify(args);
  const [state, set] = useState<{ key: string; tool: string; data: T | null }>();
  useEffect(() => {
    if (key === 'null') return;
    let live = true;
    client
      .query<T>(tool, JSON.parse(key))
      .then((data) => {
        if (live) set({ key, tool, data });
      })
      .catch((error) => {
        if (live) {
          set({ key, tool, data: null });
          report(error);
        }
      });
    return () => {
      live = false;
    };
  }, [client, key, tool, report]);
  return state?.key === key && state.tool === tool ? state.data : undefined;
}
