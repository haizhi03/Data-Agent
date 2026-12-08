import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { I18N_KEYS } from '../../constants/i18nKeys';
import { adoptStructure, structuresEqual, toStructurePayload } from '../../lib/tableStructureDraft';
import type { TableStructure } from '../../types/tableStructure';
import type { TableTabMetadata } from '../../types/tab';

const spies = vi.hoisted(() => ({ states: [] as unknown[], index: 0, apply: vi.fn(), confirm: vi.fn(), success: vi.fn(), error: vi.fn() }));
vi.mock('react', async (original) => ({
  ...await original<typeof import('react')>(),
  useState: () => [spies.states[spies.index++], vi.fn()],
  useEffect: () => {},
  useCallback: (fn: unknown) => fn,
}));
vi.mock('react-i18next', async (original) => ({ ...await original<typeof import('react-i18next')>(), useTranslation: () => ({ t: (key: string) => key }) }));
vi.mock('../../hooks/useToast', () => ({ useToast: () => ({ success: spies.success, error: spies.error }) }));
vi.mock('../../store/structureEditorStore', () => ({ useStructureEditorStore: () => vi.fn() }));
vi.mock('../../services/tableStructure.service', () => ({ tableStructureService: { apply: spies.apply, load: vi.fn(), preview: vi.fn() } }));
vi.mock('../../services/table.service', () => ({ tableService: { getTableDdl: vi.fn().mockResolvedValue('DDL') } }));
vi.mock('../../services/trigger.service', () => ({ triggerService: { listTriggers: vi.fn().mockResolvedValue([]) } }));
import { TableStructureTab } from './TableStructureTab';

const baseline: TableStructure = {
  name: 't', comment: '', engine: 'InnoDB', charset: 'utf8mb4', collation: 'utf8mb4_unicode_ci',
  columns: ['id', 'name'].map((name) => ({name, originalName: name, typeName:'varchar', columnType:'varchar(20)',
    nullable:true, autoIncrement:false, unsigned:false, defaultKind:'NONE', defaultValue:null, onUpdate:null, comment:'', charset:null, collation:null,
    length:20, scale:null})),
  primaryKey:null, indexes:[], foreignKeys:[], checks:[],
};
beforeEach(() => { vi.clearAllMocks(); spies.index=0; spies.states=[]; vi.stubGlobal('window', { confirm:spies.confirm, dispatchEvent:vi.fn() }); });
afterEach(() => vi.unstubAllGlobals());

it('must not execute a newly destructive draft using an old harmless preview', async () => {
  const draft=adoptStructure(baseline); draft.columns=draft.columns.slice(0,1);
  const oldPreview={statements:["ALTER TABLE t COMMENT='old safe edit'"],changes:[{objectType:'TABLE',action:'MODIFY',name:'t',destructive:false}],warnings:[]};
  // Real reachable state during the 300ms debounce after changing the draft.
  spies.states=[baseline,draft,oldPreview,'columns',false,false,false,null,'',null,[],null,''];
  spies.confirm.mockReturnValue(false);
  spies.apply.mockResolvedValue({structure:baseline,statements:[],changes:[],failedIndex:-1,errorMessage:null});
  const element=TableStructureTab({tabId:'test',metadata:{connectionId:1,dbType:'MYSQL',databaseName:'db',objectName:'t',objectType:'table'} as TableTabMetadata});
  const button=find(element,(props) => props.children === I18N_KEYS.EXPLORER.STRUCTURE_EXECUTE);
  expect(button).toBeTruthy();
  if(button.props.disabled) return; // Disabling until this draft is previewed would also be correct.
  button.props.onClick();
  await vi.waitFor(() => expect(spies.apply).toHaveBeenCalledOnce());
  expect(spies.confirm).toHaveBeenCalledOnce();
});

it('must keep an unchanged expression index unchanged or reject it before editing', () => {
  const functional={...baseline,indexes:[{name:'idx_expr',originalName:'idx_expr',type:'BTREE',unique:false,
    columns:[null as unknown as string],prefixLengths:[null]}]};
  const payload=toStructurePayload(adoptStructure(functional));
  expect(structuresEqual(payload,functional)).toBe(true);
});

function find(node: any, predicate: (props: any) => boolean): any {
  if(Array.isArray(node)) { for(const item of node){const match=find(item,predicate); if(match)return match;} }
  else if(node && typeof node==='object' && node.props) { if(predicate(node.props))return node; return find(node.props.children,predicate); }
  return null;
}
