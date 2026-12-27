export function formatBytes(bytes: number | string): string {
  const n = typeof bytes === 'string' ? Number(bytes) : bytes;
  if (!Number.isFinite(n) || n < 0) return '—';
  if (n < 1024) return `${n.toFixed(0)} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KiB`;
  if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(2)} MiB`;
  return `${(n / (1024 * 1024 * 1024)).toFixed(2)} GiB`;
}

export function formatNsToMs(ns: number | string, digits = 2): string {
  const n = typeof ns === 'string' ? Number(ns) : ns;
  if (!Number.isFinite(n)) return '—';
  return `${(n / 1_000_000).toFixed(digits)} ms`;
}

export function formatPct(share: number, digits = 2): string {
  if (!Number.isFinite(share)) return '—';
  return `${(share * 100).toFixed(digits)}%`;
}

export function formatInt(v: number | string): string {
  if (typeof v === 'string') {
    const trimmed = v.trim();
    if (/^-?\d+$/.test(trimmed)) {
      return trimmed.replace(/\B(?=(\d{3})+(?!\d))/g, ',');
    }
  }
  const n = typeof v === 'string' ? Number(v) : v;
  if (!Number.isFinite(n)) return String(v);
  return Math.round(n).toLocaleString('en-US');
}

export function shortSymbol(sym: string): string {
  const paren = sym.indexOf('(');
  const head = paren >= 0 ? sym.slice(0, paren) : sym;
  const parts = head.split('.');
  if (parts.length >= 2) {
    return `${parts[parts.length - 2]}.${parts[parts.length - 1]}`;
  }
  return head;
}

export function tone(id: string) {
  if (id.startsWith('flare2d') || id === 'sso_render' || id === 'combat_render') return 'violet';
  if (id === 'combat_ai' || id === 'stride_scheduler') return 'teal';
  if (id.startsWith('opengl') || id === 'particles') return 'amber';
  if (id === 'combat_sim' || id === 'campaign') return 'blue';
  if (id === 'loading' || id === 'save_load' || id === 'font_render') return 'pink';
  return 'neutral';
}

export function clock(ns: number | string, decimals = 0): string {
  if (Number(ns) < 0) return '−' + clock(-Number(ns), decimals);
  const seconds = Number(ns) / 1e9;
  const whole = Math.floor(seconds / 60);
  const tail = (seconds - whole * 60).toFixed(decimals);
  const carry = Number(tail) >= 60;
  return (
    String(whole + Number(carry)).padStart(2, '0') +
    ':' +
    (carry ? (0).toFixed(decimals) : tail).padStart(decimals ? 3 + decimals : 2, '0')
  );
}
