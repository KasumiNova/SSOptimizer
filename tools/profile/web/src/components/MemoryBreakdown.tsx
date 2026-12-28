import { useText } from '../workspace';
import type { MemorySnapshotDto, SystemMemoryPointDto, SystemStatsResponse } from '../types/protocol';
import { clock, formatBytes, formatPct } from '../utils/format';

interface Capacity {
  label: string;
  timeNs: string;
  usedBytes: string;
  committedBytes?: string | null;
  maxBytes: string | null;
  afterGcUsedBytes?: string | null;
  afterGcTimeNs?: string | null;
  afterGcId?: number | null;
  ram?: 'system' | 'rss';
  total?: boolean;
}

function CapacityCard({
  label,
  timeNs,
  usedBytes,
  committedBytes,
  maxBytes,
  afterGcUsedBytes,
  afterGcTimeNs,
  afterGcId,
  ram,
  total,
}: Capacity) {
  const { t } = useText();
  const scale = Number(maxBytes ?? committedBytes);
  const ratio = scale > 0 ? Number(usedBytes) / scale : null;
  let tone = 'neutral';
  if (ram) tone = ram === 'rss' ? 'pink' : 'blue';
  else if (maxBytes && ratio != null) tone = ratio >= 0.9 ? 'red' : ratio >= 0.65 ? 'amber' : 'teal';
  const width = (bytes: string) => Math.min(100, (Number(bytes) * 100) / scale) + '%';
  return (
    <article className={'sys-capacity sys-card ' + tone + (total ? ' sys-total' : '')}>
      <div className="sys-cap-head">
        <strong>{label}</strong>
        <span>{clock(timeNs, 2)}</span>
        {ratio == null && committedBytes === '0' && <b>{t('未提交', 'No committed memory')}</b>}
        {ratio != null && (
          <b>
            {!maxBytes && t('占已提交 ', 'Of committed ')}
            {ram === 'rss' && t('占物理内存 ', 'Of RAM ')}
            {formatPct(ratio, 1)}
          </b>
        )}
      </div>
      {ratio == null && committedBytes === '0' && <div className="sys-track" aria-hidden="true" />}
      {ratio != null && (
        <div className="sys-track" aria-hidden="true">
          {committedBytes != null && (
            <i className="sys-committed" style={{ width: width(committedBytes) }} />
          )}
          <i style={{ width: width(usedBytes) }} />
        </div>
      )}
      <div className="sys-sizes">
        <span>
          <i />
          {ram === 'rss' ? 'RSS' : t('已用', 'Used')} <b>{formatBytes(usedBytes)}</b>
        </span>
        {committedBytes != null && (
          <span>
            <i className="sys-committed" />
            {t('已提交', 'Committed')} <b>{formatBytes(committedBytes)}</b>
          </span>
        )}
        {maxBytes != null && (
          <span>
            <i className="sys-limit" />
            {ram ? t('物理内存', 'RAM') : t('上限', 'Max')} <b>{formatBytes(maxBytes)}</b>
          </span>
        )}
      </div>
      {afterGcUsedBytes != null && (
        <div className="sys-gc">
          <span>
            {afterGcTimeNs != null
              ? t('最近一次 GC 后', 'After last GC in range') +
                ' · #' +
                afterGcId +
                ' · ' +
                clock(afterGcTimeNs, 2)
              : t('该池上次回收后', 'After last pool collection')}
          </span>
          <b>{formatBytes(afterGcUsedBytes)}</b>
          {scale > 0 && Number(afterGcUsedBytes) <= scale && (
            <div className="sys-track" aria-hidden="true">
              <i style={{ width: width(afterGcUsedBytes) }} />
            </div>
          )}
        </div>
      )}
    </article>
  );
}

export function MemoryBreakdown({ data }: { data: SystemStatsResponse }) {
  const { t } = useText();
  let system: SystemMemoryPointDto | undefined;
  let process: SystemMemoryPointDto | undefined;
  for (let i = data.memoryPoints.length - 1; i >= 0 && (!system || !process); i--) {
    const point = data.memoryPoints[i];
    if (!system && point.systemUsedBytes != null) system = point;
    if (!process && point.processRssBytes != null) process = point;
  }
  const group = (heap: boolean) => {
    const rows = data.memorySnapshots.filter((row) => row.heap === heap);
    if (!rows.length) return null;
    const total = rows.find((row) => row.name == null);
    const pools = rows.filter((row): row is MemorySnapshotDto & { name: string } => row.name != null);
    return (
      <div className="sys-memory-group">
        {total && (
          <CapacityCard
            {...total}
            total
            label={heap ? t('JVM 堆', 'JVM heap') : t('JVM 非堆', 'JVM non-heap')}
          />
        )}
        {pools.length > 0 && (
          <div className="sys-pools">
            {pools.map((row) => (
              <CapacityCard key={row.name} {...row} label={row.name} />
            ))}
          </div>
        )}
      </div>
    );
  };
  return (
    <div className="sys-breakdown">
      <div className="sys-note">
        {t(
          '显示选区内各项最后一次读数。无上限数据时按已提交容量计算占比。',
          'Last reading per metric in the selection. Where no maximum is recorded, percentages use committed capacity.',
        )}
      </div>
      {group(true)}
      {group(false)}
      {(system || process) && (
        <div className="sys-ram">
          {system?.systemUsedBytes != null && (
            <CapacityCard
              label={t('系统内存', 'System RAM')}
              timeNs={system.timeNs}
              usedBytes={system.systemUsedBytes}
              maxBytes={system.systemTotalBytes}
              ram="system"
            />
          )}
          {process?.processRssBytes != null && (
            <CapacityCard
              label={t('进程常驻内存', 'Process resident memory')}
              timeNs={process.timeNs}
              usedBytes={process.processRssBytes}
              maxBytes={process.systemTotalBytes}
              ram="rss"
            />
          )}
        </div>
      )}
      {!data.memorySnapshots.some((row) => row.name != null) && (
        <div className="sys-note">
          {t(
            '选区内没有内存池明细。分池数据来自 sso.MemoryPool 或 jdk.GCHeapMemoryPoolUsage。',
            'No pool readings in this range. Pool details require sso.MemoryPool or jdk.GCHeapMemoryPoolUsage.',
          )}
        </div>
      )}
    </div>
  );
}
