import { useState, type ReactNode, type ButtonHTMLAttributes } from 'react';
import { useText } from '../workspace';
import * as Dropdown from '@radix-ui/react-dropdown-menu';
import * as Dialog from '@radix-ui/react-dialog';
import * as Tooltip from '@radix-ui/react-tooltip';
import {
  Check,
  ChevronDown,
  CircleAlert,
  LoaderCircle,
  SearchX,
  X,
  type LucideIcon,
} from 'lucide-react';
export function Pending({ failed = false }: { failed?: boolean }) {
  const { t } = useText();
  return (
    <div className="pending" role="status">
      {failed ? (
        <>
          <CircleAlert />
          {t('查询失败，请查看错误详情', 'Query failed. See error details.')}
        </>
      ) : (
        <>
          <LoaderCircle className="spin" />
          {t('正在分析…', 'Analyzing…')}
        </>
      )}
    </div>
  );
}
export function Empty({ children }: { children: ReactNode }) {
  return (
    <div className="empty">
      <SearchX />
      {children}
    </div>
  );
}
export function Hint({ label, children }: { label: ReactNode; children: ReactNode }) {
  return (
    <Tooltip.Root>
      <Tooltip.Trigger asChild>{children}</Tooltip.Trigger>
      <Tooltip.Portal>
        <Tooltip.Content className="tip" sideOffset={7}>
          {label}
        </Tooltip.Content>
      </Tooltip.Portal>
    </Tooltip.Root>
  );
}
export function IconButton({
  label,
  icon: Icon,
  className = '',
  ...props
}: { label: string; icon: LucideIcon } & ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <Hint label={label}>
      <button type="button" className={'icon ' + className} aria-label={label} {...props}>
        <Icon />
      </button>
    </Hint>
  );
}
/** 退场动画期间焦点若已转移到浮层外的其他交互元素，禁止旧浮层卸载时把焦点强行拉回原触发器。 */
export function keepMovedFocus(event: Event) {
  const active = document.activeElement;
  if (
    active instanceof HTMLElement &&
    active !== document.body &&
    (!(event.target instanceof Node) || !event.target.contains(active))
  ) {
    event.preventDefault();
  }
}
export function Menu({
  label,
  trigger,
  current,
  children,
  className = '',
  disabled = false,
  align = 'start',
}: {
  label: string;
  trigger: ReactNode;
  current?: string;
  children: ReactNode;
  className?: string;
  disabled?: boolean;
  align?: 'start' | 'end';
}) {
  return (
    <Dropdown.Root modal={false}>
      <Dropdown.Trigger
        className={'control ' + className}
        aria-label={label}
        aria-description={current}
        aria-current={current ? 'page' : undefined}
        disabled={disabled}
      >
        {trigger}
        <ChevronDown className="chevron" />
      </Dropdown.Trigger>
      <Dropdown.Portal>
        <Dropdown.Content
          className="menu"
          align={align}
          collisionPadding={10}
          sideOffset={6}
          onCloseAutoFocus={keepMovedFocus}
        >
          {children}
        </Dropdown.Content>
      </Dropdown.Portal>
    </Dropdown.Root>
  );
}
export const Item = Dropdown.Item;
export const Divider = Dropdown.Separator;
export const Group = Dropdown.Label;
export function Choice<T extends string>({
  label,
  icon: Icon,
  value,
  options,
  onChange,
  className = '',
}: {
  label: string;
  icon?: LucideIcon;
  value: T;
  options: readonly (readonly [T, string])[];
  onChange: (v: T) => void;
  className?: string;
}) {
  const current = options.find(([key]) => key === value)?.[1];
  return (
    <Menu
      label={label}
      className={className}
      trigger={
        <>
          {Icon && <Icon />}
          <span className="truncate">{current}</span>
        </>
      }
    >
      <Group>{label}</Group>
      <Dropdown.RadioGroup value={value} onValueChange={(v) => onChange(v as T)}>
        {options.map(([key, text]) => (
          <Dropdown.RadioItem key={key} value={key}>
            {text}
            <Dropdown.ItemIndicator>
              <Check />
            </Dropdown.ItemIndicator>
          </Dropdown.RadioItem>
        ))}
      </Dropdown.RadioGroup>
    </Menu>
  );
}
export function Sheet({
  title,
  children,
  onClose,
}: {
  title: string;
  children: ReactNode;
  onClose: () => void;
}) {
  const { t } = useText();
  const [anchor] = useState(() => document.activeElement);
  return (
    <Dialog.Root
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <Dialog.Portal>
        <Dialog.Overlay className="overlay" />
        <Dialog.Content
          aria-describedby={undefined}
          className="sheet"
          onCloseAutoFocus={(e) => {
            if (anchor instanceof HTMLElement) {
              e.preventDefault();
              anchor.focus();
            }
          }}
        >
          <div className="line">
            <Dialog.Title>{title}</Dialog.Title>
            <Dialog.Close className="icon" aria-label={t('关闭', 'Close')}>
              <X />
            </Dialog.Close>
          </div>
          {children}
        </Dialog.Content>
      </Dialog.Portal>
    </Dialog.Root>
  );
}
export function Bar({
  share,
  colour = 'violet',
  execShare,
  waitShare,
  title,
}: {
  share: number;
  colour?: string;
  execShare?: number;
  waitShare?: number;
  title?: string;
}) {
  if (execShare != null && waitShare != null) {
    const execPct = Math.min(100, Math.max(execShare, 0) * 100);
    const waitPct = Math.min(100 - execPct, Math.max(waitShare, 0) * 100);
    return (
      <span className="bar split" title={title}>
        {execPct > 0 && <i className="seg-exec" style={{ width: execPct + '%' }} />}
        {waitPct > 0 && <i className="seg-wait" style={{ width: waitPct + '%' }} />}
      </span>
    );
  }
  return (
    <span className={'bar ' + colour} title={title}>
      <i style={{ transform: 'scaleX(' + Math.min(1, Math.max(share, 0)) + ')' }} />
    </span>
  );
}
export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="facts">
      {items.map(([name, val]) => (
        <div key={name}>
          <dt>{name}</dt>
          <dd>{val === '' || val == null ? '—' : val}</dd>
        </div>
      ))}
    </dl>
  );
}
