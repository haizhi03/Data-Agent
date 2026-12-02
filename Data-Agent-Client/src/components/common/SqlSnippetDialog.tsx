import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Plus, Pencil, Trash2 } from 'lucide-react';
import { Dialog, DialogContent, DialogHeader, DialogTitle, DialogDescription, DialogFooter } from '../ui/Dialog';
import { Button } from '../ui/Button';
import { Input } from '../ui/Input';
import { sqlSnippetService } from '../../services/sqlSnippet.service';
import { useUiStore } from '../../store/uiStore';
import type { SqlSnippet } from '../../types/sqlSnippet';
import { I18N_KEYS } from '../../constants/i18nKeys';

const MAX_SNIPPETS = 20;

/** Form draft for creating/editing a snippet. */
interface SnippetDraft {
  id: number | null;
  name: string;
  triggerKey: string;
  template: string;
  enabled: boolean;
}

const emptyDraft: SnippetDraft = { id: null, name: '', triggerKey: '', template: '', enabled: true };

/** A snippet edit/create form, reused inside its own dialog. */
function SnippetForm({ draft, onChange, error }: {
  draft: SnippetDraft;
  onChange: (draft: SnippetDraft) => void;
  error: string | null;
}) {
  const { t } = useTranslation();
  return (
    <div className="space-y-3">
      {error && <p className="text-xs text-red-500">{error}</p>}
      <div className="grid grid-cols-2 gap-3">
        <div className="space-y-1">
          <label className="text-xs theme-text-secondary">{t(I18N_KEYS.SQL_SNIPPET.NAME)}</label>
          <Input value={draft.name} onChange={(e) => onChange({ ...draft, name: e.target.value })}
            placeholder={t(I18N_KEYS.SQL_SNIPPET.NAME_PLACEHOLDER)} />
        </div>
        <div className="space-y-1">
          <label className="text-xs theme-text-secondary">{t(I18N_KEYS.SQL_SNIPPET.TRIGGER_KEY)}</label>
          <Input value={draft.triggerKey} onChange={(e) => onChange({ ...draft, triggerKey: e.target.value })}
            placeholder="sel" />
        </div>
      </div>
      <div className="space-y-1">
        <label className="text-xs theme-text-secondary">{t(I18N_KEYS.SQL_SNIPPET.TEMPLATE)}</label>
        <textarea
          className="w-full rounded-md border theme-border bg-background px-3 py-2 font-mono text-xs min-h-[120px]"
          value={draft.template}
          onChange={(e) => onChange({ ...draft, template: e.target.value })}
          placeholder="SELECT ${1:columns} FROM ${2:table};"
        />
      </div>
      <p className="text-xs theme-text-secondary">{t(I18N_KEYS.SQL_SNIPPET.PLACEHOLDER_HINT)}</p>
    </div>
  );
}

/** DBX-style SQL snippet management dialog, opened from the settings entry. */
export function SqlSnippetDialog() {
  const { t } = useTranslation();
  const [snippets, setSnippets] = useState<SqlSnippet[]>([]);
  // null = no edit dialog open; otherwise the draft being created/edited.
  const [editing, setEditing] = useState<SnippetDraft | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState<SqlSnippet | null>(null);

  const reload = useCallback(() => {
    void sqlSnippetService.list().then(setSnippets).catch(() => { /* stay silent on load failure */ });
  }, []);

  useEffect(() => { reload(); }, [reload]);

  const atLimit = snippets.length >= MAX_SNIPPETS;

  const startCreate = () => {
    if (atLimit) return;
    setEditing({ ...emptyDraft });
    setError(null);
  };

  const startEdit = (snippet: SqlSnippet) => {
    setEditing({
      id: snippet.id ?? null,
      name: snippet.name ?? '',
      triggerKey: snippet.triggerKey,
      template: snippet.template,
      enabled: snippet.enabled,
    });
    setError(null);
  };

  const closeEdit = () => {
    setEditing(null);
    setError(null);
  };

  const save = async () => {
    if (!editing) return;
    if (!editing.triggerKey.trim() || !editing.template.trim()) {
      setError(t(I18N_KEYS.SQL_SNIPPET.REQUIRED));
      return;
    }
    try {
      await sqlSnippetService.upsert({
        id: editing.id,
        name: editing.name.trim() || null,
        triggerKey: editing.triggerKey.trim(),
        template: editing.template,
        enabled: editing.enabled,
      });
      setEditing(null);
      setError(null);
      reload();
    } catch {
      setError(t(I18N_KEYS.SQL_SNIPPET.SAVE_FAILED));
    }
  };

  const confirmDelete = async () => {
    if (!deleting || deleting.id == null) return;
    await sqlSnippetService.delete(deleting.id);
    setDeleting(null);
    reload();
  };

  const toggle = async (snippet: SqlSnippet) => {
    if (snippet.id == null) return;
    await sqlSnippetService.upsert({
      id: snippet.id,
      name: snippet.name,
      triggerKey: snippet.triggerKey,
      template: snippet.template,
      enabled: !snippet.enabled,
    });
    reload();
  };

  return (
    <DialogContent className="sm:max-w-2xl max-h-[80vh] overflow-y-auto">
      <DialogHeader>
        <DialogTitle>{t(I18N_KEYS.SQL_SNIPPET.TITLE)}</DialogTitle>
        <DialogDescription>{t(I18N_KEYS.SQL_SNIPPET.HINT)}</DialogDescription>
      </DialogHeader>

      <div className="flex items-center justify-between">
        <span className="text-xs theme-text-secondary">
          {snippets.length}/{MAX_SNIPPETS}
        </span>
        <Button size="sm" onClick={startCreate} disabled={atLimit}>
          <Plus size={14} className="mr-1" />{t(I18N_KEYS.SQL_SNIPPET.ADD)}
        </Button>
      </div>

      {snippets.length === 0 ? (
        <p className="py-8 text-center text-sm theme-text-secondary">{t(I18N_KEYS.SQL_SNIPPET.EMPTY)}</p>
      ) : (
        <div className="rounded-md border theme-border overflow-hidden">
          <table className="w-full text-sm">
            <thead className="theme-bg-tertiary text-xs theme-text-secondary">
              <tr>
                <th className="text-left px-3 py-2 font-medium">{t(I18N_KEYS.SQL_SNIPPET.NAME)}</th>
                <th className="text-left px-3 py-2 font-medium">{t(I18N_KEYS.SQL_SNIPPET.TRIGGER_KEY)}</th>
                <th className="text-left px-3 py-2 font-medium">{t(I18N_KEYS.SQL_SNIPPET.STATUS)}</th>
                <th className="text-left px-3 py-2 font-medium">{t(I18N_KEYS.SQL_SNIPPET.TEMPLATE)}</th>
                <th className="text-right px-3 py-2 font-medium">{t(I18N_KEYS.SQL_SNIPPET.ACTIONS)}</th>
              </tr>
            </thead>
            <tbody className="divide-y theme-border">
              {snippets.map((snippet) => (
                <tr key={snippet.id} className="hover:bg-accent/30">
                  <td className="px-3 py-2 theme-text-primary">{snippet.name || snippet.triggerKey}</td>
                  <td className="px-3 py-2">
                    <code className="rounded bg-accent/50 px-1.5 py-0.5 font-mono text-xs">{snippet.triggerKey}</code>
                  </td>
                  <td className="px-3 py-2">
                    <button
                      type="button"
                      role="switch"
                      aria-checked={snippet.enabled}
                      onClick={() => void toggle(snippet)}
                      className={`relative inline-flex h-5 w-9 items-center rounded-full transition-colors ${snippet.enabled ? 'bg-primary' : 'bg-muted'}`}
                    >
                      <span className={`inline-block h-3.5 w-3.5 transform rounded-full bg-white transition-transform ${snippet.enabled ? 'translate-x-4' : 'translate-x-0.5'}`} />
                    </button>
                  </td>
                  <td className="px-3 py-2 font-mono text-xs theme-text-secondary truncate max-w-[200px]">
                    {snippet.template}
                  </td>
                  <td className="px-3 py-2 text-right whitespace-nowrap">
                    <button type="button" onClick={() => startEdit(snippet)} className="p-1.5 rounded hover:bg-accent/50" aria-label={t(I18N_KEYS.SQL_SNIPPET.EDIT)}>
                      <Pencil size={14} />
                    </button>
                    <button type="button" onClick={() => setDeleting(snippet)} className="p-1.5 rounded hover:bg-accent/50 text-red-500" aria-label={t(I18N_KEYS.SQL_SNIPPET.DELETE)}>
                      <Trash2 size={14} />
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {/* Edit / create dialog */}
      <Dialog open={editing !== null} onOpenChange={(open) => { if (!open) closeEdit(); }}>
        <DialogContent className="sm:max-w-lg">
          <DialogHeader>
            <DialogTitle>
              {editing?.id != null ? t(I18N_KEYS.SQL_SNIPPET.EDIT_TITLE) : t(I18N_KEYS.SQL_SNIPPET.ADD)}
            </DialogTitle>
            <DialogDescription>{t(I18N_KEYS.SQL_SNIPPET.HINT)}</DialogDescription>
          </DialogHeader>
          {editing && <SnippetForm draft={editing} onChange={setEditing} error={error} />}
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={closeEdit}>
              {t(I18N_KEYS.SQL_SNIPPET.CANCEL)}
            </Button>
            <Button size="sm" onClick={() => void save()}>{t(I18N_KEYS.SQL_SNIPPET.SAVE)}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      {/* Delete confirmation dialog */}
      <Dialog open={deleting !== null} onOpenChange={(open) => { if (!open) setDeleting(null); }}>
        <DialogContent className="sm:max-w-md">
          <DialogHeader>
            <DialogTitle>{t(I18N_KEYS.SQL_SNIPPET.DELETE_TITLE)}</DialogTitle>
            <DialogDescription>
              {t(I18N_KEYS.SQL_SNIPPET.DELETE_DESCRIPTION, {
                name: deleting ? (deleting.name || deleting.triggerKey) : '',
              })}
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="ghost" size="sm" onClick={() => setDeleting(null)}>
              {t(I18N_KEYS.SQL_SNIPPET.CANCEL)}
            </Button>
            <Button size="sm" variant="destructive" onClick={() => void confirmDelete()}>
              {t(I18N_KEYS.SQL_SNIPPET.DELETE_CONFIRM)}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </DialogContent>
  );
}

export function SqlSnippetDialogRoot() {
  const isSqlSnippetOpen = useUiStore((s) => s.isSqlSnippetOpen);
  const setSqlSnippetOpen = useUiStore((s) => s.setSqlSnippetOpen);
  return (
    <Dialog open={isSqlSnippetOpen} onOpenChange={setSqlSnippetOpen}>
      <SqlSnippetDialog />
    </Dialog>
  );
}
