package github.kasuminova.ssoptimizer.common.profiler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 将折叠栈样本构建为前缀调用树并导出为单文件自包含交互式火焰图 HTML。
 */
final class JfrFlameGraphHtmlWriter {
    private JfrFlameGraphHtmlWriter() {
    }

    /**
     * 将折叠栈样本写出为交互式 HTML 火焰图文件。
     */
    static void writeHtml(final List<JfrCollapsedExporter.StackSample> samples,
                          final String title,
                          final String unitLabel,
                          final Path outputFile) throws IOException {
        Objects.requireNonNull(samples, "samples");
        Objects.requireNonNull(outputFile, "outputFile");
        final Path parent = outputFile.toAbsolutePath().normalize().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        final String html = renderHtml(samples, title, unitLabel);
        Files.writeString(outputFile, html, StandardCharsets.UTF_8);
    }

    static String renderHtml(final List<JfrCollapsedExporter.StackSample> samples,
                             final String title,
                             final String unitLabel) {
        final TreeNode root = buildTree(samples);
        final String safeTitle = title == null || title.isBlank() ? "SSOptimizer JFR Flame Graph" : title;
        final String safeUnit = unitLabel == null || unitLabel.isBlank() ? "samples" : unitLabel;
        final String treeJson = serializeNodeJson(root);

        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <title>%s</title>
                <style>
                *{box-sizing:border-box}
                body{margin:0;padding:16px;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;background:#11161d;color:#e6edf3}
                .bar{display:flex;flex-wrap:wrap;gap:10px;align-items:center;margin-bottom:12px}
                .title{font-size:16px;font-weight:600;margin-right:auto}
                .bar input{background:#1b222c;border:1px solid #303a47;color:#e6edf3;padding:6px 10px;border-radius:4px;min-width:240px}
                .bar button{background:#232d3b;border:1px solid #3c4858;color:#e6edf3;padding:6px 12px;border-radius:4px;cursor:pointer}
                .bar button:hover{background:#2f3c4e}
                .meta{font-size:12px;color:#9fb1c4;margin-bottom:8px;min-height:18px}
                #wrap{position:relative;overflow-x:auto;border:1px solid #26303d;border-radius:6px;background:#0d1117;padding:8px}
                canvas{display:block;width:100%%}
                #tip{position:fixed;pointer-events:none;background:rgba(13,17,23,.95);border:1px solid #44556b;border-radius:4px;padding:6px 10px;font-size:12px;color:#f0f6fc;max-width:640px;word-break:break-all;display:none;z-index:10}
                </style>
                </head>
                <body>
                <div class="bar">
                  <div class="title">%s</div>
                  <input id="q" type="text" placeholder="搜索类/方法名（支持普通子串）">
                  <button id="reset" type="button">重置视图</button>
                </div>
                <div class="meta" id="meta"></div>
                <div id="wrap"><canvas id="cv"></canvas></div>
                <div id="tip"></div>
                <script>
                const DATA = %s;
                const UNIT = %s;
                const ROW_H = 20;
                const cv = document.getElementById('cv');
                const ctx = cv.getContext('2d');
                const meta = document.getElementById('meta');
                const tip = document.getElementById('tip');
                const q = document.getElementById('q');
                let focusNode = DATA;
                let rects = [];
                let search = '';

                function hashColor(name, matched) {
                  if (search && matched) return '#d946ef';
                  let h = 2166136261;
                  for (let i = 0; i < name.length; i++) {
                    h ^= name.charCodeAt(i);
                    h = Math.imul(h, 16777619);
                  }
                  const hue = 18 + (Math.abs(h) %% 38);
                  const sat = 68 + (Math.abs(h >> 8) %% 18);
                  const light = 42 + (Math.abs(h >> 16) %% 14);
                  return `hsl(${hue},${sat}%%,${light}%%)`;
                }

                function maxDepth(node, depth) {
                  let m = depth;
                  if (node.c) {
                    for (const ch of node.c) {
                      const d = maxDepth(ch, depth + 1);
                      if (d > m) m = d;
                    }
                  }
                  return m;
                }

                function render() {
                  const total = DATA.v || 0;
                  const focusVal = focusNode.v || 0;
                  if (total <= 0 || focusVal <= 0) {
                    const dpr = window.devicePixelRatio || 1;
                    cv.width = Math.floor(960 * dpr);
                    cv.height = Math.floor(80 * dpr);
                    cv.style.width = '960px';
                    cv.style.height = '80px';
                    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
                    ctx.clearRect(0, 0, 960, 80);
                    ctx.fillStyle = '#9fb1c4';
                    ctx.font = '14px sans-serif';
                    ctx.fillText('本次录制未采集到样本。', 16, 44);
                    meta.textContent = '总样本: 0';
                    rects = [];
                    return;
                  }
                  const cssW = Math.max(900, document.getElementById('wrap').clientWidth - 16);
                  const depth = maxDepth(focusNode, 0) + 1;
                  const cssH = Math.max(120, depth * ROW_H + 8);
                  const dpr = window.devicePixelRatio || 1;
                  cv.width = Math.floor(cssW * dpr);
                  cv.height = Math.floor(cssH * dpr);
                  cv.style.width = cssW + 'px';
                  cv.style.height = cssH + 'px';
                  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
                  ctx.clearRect(0, 0, cssW, cssH);
                  ctx.font = '12px ui-monospace,SFMono-Regular,Consolas,monospace';
                  ctx.textBaseline = 'middle';

                  rects = [];
                  let matchedTotal = 0;

                  function walk(node, level, x, w, ancestorMatched) {
                    const y = cssH - (level + 1) * ROW_H - 4;
                    const matched = search ? node.n.toLowerCase().includes(search) : false;
                    if (matched && !ancestorMatched) matchedTotal += node.v;
                    if (w >= 0.8) {
                      ctx.fillStyle = hashColor(node.n, matched);
                      ctx.fillRect(x, y, Math.max(1, w - 0.7), ROW_H - 1);
                      if (w >= 28) {
                        ctx.fillStyle = '#0b0f14';
                        let label = node.n;
                        const maxChars = Math.floor((w - 6) / 7.2);
                        if (label.length > maxChars) {
                          label = maxChars > 2 ? label.slice(0, maxChars - 1) + '…' : '';
                        }
                        if (label) {
                          ctx.fillText(label, x + 3, y + ROW_H / 2);
                        }
                      }
                      rects.push({x, y, w, h: ROW_H - 1, node});
                    }
                    if (!node.c || node.c.length === 0) return;
                    const childAncestorMatched = ancestorMatched || matched;
                    let cx = x;
                    for (const ch of node.c) {
                      const cw = (ch.v / focusVal) * cssW;
                      walk(ch, level + 1, cx, cw, childAncestorMatched);
                      cx += cw;
                    }
                  }

                  walk(focusNode, 0, 0, cssW, false);
                  const pct = ((focusVal / total) * 100).toFixed(2);
                  let summary = `当前视图: ${focusNode.n} (${focusVal} ${UNIT}, ${pct}%% / 总计 ${total} ${UNIT})`;
                  if (search) {
                    summary += `  |  搜索匹配累计: ${((matchedTotal / total) * 100).toFixed(2)}%%`;
                  }
                  meta.textContent = summary;
                }

                function hitTest(ev) {
                  const r = cv.getBoundingClientRect();
                  const x = ev.clientX - r.left;
                  const y = ev.clientY - r.top;
                  for (let i = rects.length - 1; i >= 0; i--) {
                    const item = rects[i];
                    if (x >= item.x && x <= item.x + item.w && y >= item.y && y <= item.y + item.h) {
                      return item.node;
                    }
                  }
                  return null;
                }

                cv.addEventListener('mousemove', ev => {
                  const node = hitTest(ev);
                  if (!node) {
                    tip.style.display = 'none';
                    return;
                  }
                  const total = DATA.v || 1;
                  const pct = ((node.v / total) * 100).toFixed(2);
                  tip.textContent = `${node.n}  |  ${node.v} ${UNIT} (${pct}%%)`;
                  tip.style.display = 'block';
                  tip.style.left = Math.min(window.innerWidth - 360, ev.clientX + 14) + 'px';
                  tip.style.top = (ev.clientY + 14) + 'px';
                });
                cv.addEventListener('mouseleave', () => { tip.style.display = 'none'; });
                cv.addEventListener('click', ev => {
                  const node = hitTest(ev);
                  if (node) {
                    focusNode = node;
                    render();
                  }
                });
                document.getElementById('reset').addEventListener('click', () => {
                  focusNode = DATA;
                  render();
                });
                q.addEventListener('input', () => {
                  search = q.value.trim().toLowerCase();
                  render();
                });
                window.addEventListener('resize', render);
                render();
                </script>
                </body>
                </html>
                """.formatted(
                escapeHtml(safeTitle),
                escapeHtml(safeTitle),
                treeJson,
                quoteJson(safeUnit)
        );
    }

    static TreeNode buildTree(final List<JfrCollapsedExporter.StackSample> samples) {
        final TreeNode root = new TreeNode("all");
        for (final JfrCollapsedExporter.StackSample sample : samples) {
            if (sample == null || sample.weight() <= 0L || sample.stack() == null || sample.stack().isBlank()) {
                continue;
            }
            root.value += sample.weight();
            TreeNode current = root;
            final String stack = sample.stack();
            int start = 0;
            while (start <= stack.length()) {
                final int sep = stack.indexOf(';', start);
                final String frame = sep < 0 ? stack.substring(start) : stack.substring(start, sep);
                if (!frame.isEmpty()) {
                    current = current.child(frame);
                    current.value += sample.weight();
                }
                if (sep < 0) {
                    break;
                }
                start = sep + 1;
            }
        }
        return root;
    }

    static String serializeNodeJson(final TreeNode node) {
        final StringBuilder out = new StringBuilder(1024);
        appendNodeJson(out, node);
        return out.toString();
    }

    private static void appendNodeJson(final StringBuilder out, final TreeNode node) {
        out.append("{\"n\":").append(quoteJson(node.name)).append(",\"v\":").append(node.value);
        if (!node.children.isEmpty()) {
            final List<TreeNode> sorted = new ArrayList<>(node.children.values());
            sorted.sort(Comparator.comparing(child -> child.name));
            out.append(",\"c\":[");
            for (int i = 0; i < sorted.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                appendNodeJson(out, sorted.get(i));
            }
            out.append(']');
        }
        out.append('}');
    }

    static String quoteJson(final String value) {
        final StringBuilder out = new StringBuilder(value.length() + 2);
        out.append('"');
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '<' -> out.append("\\u003c");
                case '>' -> out.append("\\u003e");
                case '&' -> out.append("\\u0026");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
        return out.toString();
    }

    static String escapeHtml(final String value) {
        final StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            final char c = value.charAt(i);
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    static final class TreeNode {
        final String name;
        long value;
        final Map<String, TreeNode> children = new LinkedHashMap<>();

        TreeNode(final String name) {
            this.name = name;
        }

        TreeNode child(final String frameName) {
            return children.computeIfAbsent(frameName, TreeNode::new);
        }
    }
}
