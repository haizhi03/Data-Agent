import { ChevronDown, Columns3 } from 'lucide-react';
import { useTranslation } from 'react-i18next';
import { I18N_KEYS } from '../../constants/i18nKeys';
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuRadioGroup,
  DropdownMenuRadioItem,
  DropdownMenuTrigger,
} from '../ui/DropdownMenu';
import type { ErColumnMode, ErTableColumnMode } from './erDiagramColumns';

type ColumnMenuProps = { disabled?: boolean } & (
  | { tableName?: undefined; mode: ErColumnMode; onModeChange: (mode: ErColumnMode) => void }
  | { tableName: string; mode: ErTableColumnMode; onModeChange: (mode: ErTableColumnMode) => void }
);

export function ErDiagramColumnMenu(props: ColumnMenuProps) {
  const { t } = useTranslation();
  const keys = I18N_KEYS.EXPLORER;
  const labels = {
    all: t(keys.ER_DIAGRAM_COLUMNS_ALL),
    compact: t(keys.ER_DIAGRAM_COLUMNS_COMPACT),
    inherit: t(keys.ER_DIAGRAM_COLUMNS_INHERIT),
  };
  const tableMenu = props.tableName !== undefined;
  const label = tableMenu
    ? t(keys.ER_DIAGRAM_TABLE_COLUMNS_MODE, { table: props.tableName, mode: labels[props.mode] })
    : labels[props.mode];
  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          data-er-export-hidden
          className={tableMenu
            ? 'nodrag nopan inline-flex shrink-0 items-center rounded border theme-border px-1 py-0.5 theme-text-primary disabled:opacity-40'
            : 'inline-flex items-center gap-1 rounded border theme-border px-2 py-0.5 theme-text-primary disabled:opacity-40'}
          disabled={props.disabled}
          aria-label={label}
          title={label}
          onPointerDown={(event) => {
            if (tableMenu) event.stopPropagation();
          }}
          onClick={(event) => {
            if (tableMenu) event.stopPropagation();
          }}
          onDoubleClick={(event) => {
            if (tableMenu) event.stopPropagation();
          }}
        >
          {tableMenu ? <Columns3 className="h-3 w-3" /> : <>{label}<ChevronDown className="h-3 w-3" /></>}
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent
        align={tableMenu ? 'end' : 'start'}
        onClick={(event) => {
          if (tableMenu) event.stopPropagation();
        }}
        onDoubleClick={(event) => {
          if (tableMenu) event.stopPropagation();
        }}
      >
        <DropdownMenuRadioGroup value={props.mode} onValueChange={(value) => {
          if (value === 'all' || value === 'compact') props.onModeChange(value);
          if (value === 'inherit' && props.tableName !== undefined) props.onModeChange(value);
        }}>
          {tableMenu && <DropdownMenuRadioItem value="inherit" className="text-xs">{labels.inherit}</DropdownMenuRadioItem>}
          <DropdownMenuRadioItem value="all" className="text-xs">{labels.all}</DropdownMenuRadioItem>
          <DropdownMenuRadioItem value="compact" className="text-xs">{labels.compact}</DropdownMenuRadioItem>
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
