import { useState } from 'preact/hooks';
import bench from '../data/bench.json';
import mods from '../data/mods.json';

type Mod = (typeof mods.enabled)[number];
function ModList({ items }: { items: Mod[] }) {
  return (
    <ul class="mod-list">
      {items.map((mod) => (
        <li key={mod.id}>
          <span>
            {mod.name}
            <code>{mod.id}</code>
          </span>
          <small>{mod.version}</small>
        </li>
      ))}
    </ul>
  );
}

export function Conditions() {
  const [search, setSearch] = useState('');
  const term = search.trim().toLowerCase();
  const selected = mods.enabled.filter((mod) =>
    [mod.name, mod.id, mod.version].some((field) => field.toLowerCase().includes(term)),
  );
  return (
    <section class="conditions">
      <div class="condition-title">
        <h3>SectorBench 模组混战</h3>
        <span>
          {bench.date}　·　Starsector {bench.game}
        </span>
      </div>
      <dl>
        <dt>测试场景</dt>
        <dd>
          {bench.size} DP，{bench.resolution}。无优化基线保留相同的 {bench.mods}{' '}
          个基础模组，关闭所有参测优化方案。
        </dd>
        <dt>记录时长</dt>
        <dd>{bench.sampling}。倍率按显示舍入前的数值计算。</dd>
        <dt>运行配置</dt>
        <dd>
          {bench.config}。{bench.exceptions && bench.exceptions + '。'}SSO {bench.version} 本次开启了 BC7
          纹理压缩，该选项默认关闭。
        </dd>
        <dt>参测方案</dt>
        <dd>{bench.versions}。</dd>
        <dt>Mesa Zink</dt>
        <dd>{bench.devices.map((d) => d.gpu + ' 使用 ' + d.mesa).join('，')}。</dd>
      </dl>
      <h3>因兼容性问题统一停用的 {mods.excluded.length} 个模组</h3>
      <p>
        初测时 FastRender 在绘制 Moci
        近战火花特效时崩溃，未能完成测评。正式横评中，所有方案都停用了下列船包和两个前置。原版与 SSO
        在初测中均未遇到这一问题。
      </p>
      <ModList items={mods.excluded} />
      <div class="condition-title">
        <h3>
          已启用的基础模组{' '}
          <small aria-live="polite">
            {selected.length} / {mods.enabled.length}
          </small>
        </h3>
        <input
          type="search"
          aria-label="查找基础模组"
          placeholder="搜索名称、ID 或版本"
          value={search}
          onInput={(e) => setSearch(e.currentTarget.value)}
        />
      </div>
      {selected.length ? (
        <ModList items={selected} />
      ) : (
        <p>
          没有匹配的基础模组。
          <button class="reset" onClick={() => setSearch('')}>
            清除搜索
          </button>
        </p>
      )}
      <p>
        模组清单指纹 <code>{mods.fingerprint}</code>
      </p>
    </section>
  );
}
