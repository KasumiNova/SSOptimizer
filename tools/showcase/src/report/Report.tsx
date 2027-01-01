import { render } from 'preact';
import { Results } from './Results';
import { Compare } from './Compare';
import { Conditions } from './Conditions';
import reportCss from './report.css?inline';

// 独立横评的样式随交互代码一次下载，不阻塞静态首屏。
const stylesheet = new CSSStyleSheet();
stylesheet.replaceSync(reportCss);
document.adoptedStyleSheets.push(stylesheet);

export function mount(
  host: HTMLElement,
  device: number,
  tab: 'full' | 'compare' | 'mods',
  onDevice: (index: number) => void,
) {
  render(
    tab === 'mods' ? (
      <Conditions />
    ) : tab === 'compare' ? (
      <Compare />
    ) : (
      <Results device={device} onDevice={onDevice} />
    ),
    host,
  );
  return () => render(null, host);
}
