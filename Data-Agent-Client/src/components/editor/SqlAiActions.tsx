import {
  ChevronDown,
  Bug,
  KeyRound,
  ListTree,
  MessageSquarePlus,
  ScanSearch,
  Sparkles,
  Wand2,
} from 'lucide-react';
import { useTranslation } from 'react-i18next';
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from '../ui/DropdownMenu';
import { I18N_KEYS } from '../../constants/i18nKeys';

export type SqlAiAction = 'explain' | 'plan' | 'issues' | 'rewrite' | 'indexes';

const ACTIONS: Array<{
  action: SqlAiAction;
  icon: React.ElementType;
  labelKey: string;
  descKey: string;
}> = [
  {
    action: 'explain',
    icon: ScanSearch,
    labelKey: I18N_KEYS.AI.SQL_ACTION_EXPLAIN,
    descKey: I18N_KEYS.AI.SQL_ACTION_EXPLAIN_DESC,
  },
  {
    action: 'plan',
    icon: ListTree,
    labelKey: I18N_KEYS.AI.SQL_ACTION_PLAN,
    descKey: I18N_KEYS.AI.SQL_ACTION_PLAN_DESC,
  },
  {
    action: 'issues',
    icon: Bug,
    labelKey: I18N_KEYS.AI.SQL_ACTION_ISSUES,
    descKey: I18N_KEYS.AI.SQL_ACTION_ISSUES_DESC,
  },
  {
    action: 'rewrite',
    icon: Wand2,
    labelKey: I18N_KEYS.AI.SQL_ACTION_REWRITE,
    descKey: I18N_KEYS.AI.SQL_ACTION_REWRITE_DESC,
  },
  {
    action: 'indexes',
    icon: KeyRound,
    labelKey: I18N_KEYS.AI.SQL_ACTION_INDEXES,
    descKey: I18N_KEYS.AI.SQL_ACTION_INDEXES_DESC,
  },
];

interface SqlAiActionsProps {
  disabled?: boolean;
  /** What the actions will apply to, e.g. "book_library · MySQL". */
  contextLabel?: string;
  onAction: (action: SqlAiAction) => void;
  /** Escape hatch: always routes back to the free-form input. */
  onFreeform: () => void;
}

/**
 * Quick AI prompts for the statement under the cursor / current selection.
 * Every entry only prefills the assistant input, so a wrong pick costs an edit
 * instead of a wasted turn; the last item is the always-available free-form exit.
 */
export function SqlAiActions({
  disabled = false,
  contextLabel,
  onAction,
  onFreeform,
}: SqlAiActionsProps) {
  const { t } = useTranslation();

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button
          type="button"
          disabled={disabled}
          className="ml-auto flex h-7 items-center gap-1 rounded-lg border theme-border theme-bg-panel px-2 text-[11px] theme-text-secondary transition-colors hover:theme-text-primary disabled:cursor-not-allowed disabled:opacity-50"
        >
          <Sparkles className="h-3 w-3" />
          <span className="font-medium">{t(I18N_KEYS.AI.SQL_ACTION_LABEL)}</span>
          <ChevronDown className="h-2.5 w-2.5 opacity-50" />
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-60">
        {contextLabel ? (
          <div className="px-2 pb-1 pt-1.5 text-[10px] theme-text-secondary opacity-80">
            {t(I18N_KEYS.AI.SQL_ACTION_CONTEXT, { context: contextLabel })}
          </div>
        ) : null}
        {ACTIONS.map(({ action, icon: Icon, labelKey, descKey }) => (
          <DropdownMenuItem
            key={action}
            onClick={() => onAction(action)}
            className="flex items-start gap-2 text-[11px]"
          >
            <Icon className="mt-0.5 h-3 w-3 shrink-0" />
            <span className="flex min-w-0 flex-col">
              <span className="truncate">{t(labelKey)}</span>
              <span className="truncate text-[10px] theme-text-secondary opacity-70">
                {t(descKey)}
              </span>
            </span>
          </DropdownMenuItem>
        ))}
        <div className="my-1 border-t theme-border" />
        <DropdownMenuItem
          onClick={onFreeform}
          className="flex items-start gap-2 text-[11px]"
        >
          <MessageSquarePlus className="mt-0.5 h-3 w-3 shrink-0" />
          <span className="flex min-w-0 flex-col">
            <span className="truncate">{t(I18N_KEYS.AI.SQL_ACTION_FREEFORM)}</span>
            <span className="truncate text-[10px] theme-text-secondary opacity-70">
              {t(I18N_KEYS.AI.SQL_ACTION_FREEFORM_DESC)}
            </span>
          </span>
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
