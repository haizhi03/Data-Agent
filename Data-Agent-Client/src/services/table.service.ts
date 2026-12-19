import http from '../lib/http';
import { ApiPaths } from '../constants/apiPaths';
import { sqlExecutionService } from './sqlExecution.service';
import type { ExecuteSqlResponse } from '../types/sql';
import type { SqlStatementType } from '../utils/sqlGenerator';

export interface CreateTableParams {
  connectionId: number;
  databaseName?: string | null;
  schemaName?: string | null;
  /** CREATE TABLE DDL SQL */
  sql: string;
}

export interface ErColumn {
  name: string;
  typeName: string;
  comment: string;
  primaryKey: boolean;
}

export interface ErTableRef {
  name: string;
  catalog?: string | null;
  schema?: string | null;
}

export interface ErTable extends ErTableRef {
  /** True when the table lives outside the opened schema. */
  external?: boolean;
  comment: string;
  columns: ErColumn[];
  /** Keep all fields visible while column or primary-key metadata is incomplete. */
  metadataIncomplete?: boolean;
}

/**
 * ONE_TO_ONE and ONE_TO_MANY describe a foreign key: the referenced side is one.
 * MANY_TO_MANY connects the two tables referenced by a junction table.
 */
export type ErCardinality = 'ONE_TO_ONE' | 'ONE_TO_MANY' | 'MANY_TO_MANY';

export interface ErRelation {
  name: string;
  fromCatalog?: string | null;
  fromSchema?: string | null;
  fromTable: string;
  /** First foreign-key column. Composite keys also fill fromColumns. */
  fromColumn: string;
  fromColumns: string[];
  toCatalog?: string | null;
  toSchema?: string | null;
  toTable: string;
  /** First referenced column. Composite keys also fill toColumns. */
  toColumn: string;
  toColumns: string[];
  cardinality: ErCardinality;
  /** Junction table for MANY_TO_MANY. */
  viaCatalog?: string | null;
  viaSchema?: string | null;
  viaTable?: string | null;
}

export interface ErDiagram {
  tables: ErTable[];
  relations: ErRelation[];
  truncated: boolean;
  /** Tables in this schema. The picker appears when this is above the default cap. */
  tableCount?: number;
  /** Other schemas contributed more tables than the diagram keeps. */
  externalTruncated?: boolean;
}

export type ErNeighborDirection = 'both' | 'incoming' | 'outgoing';

export interface ErNeighborRequest {
  table: ErTableRef;
  direction: ErNeighborDirection;
  depth: 0 | 1 | 2;
}

export interface ErNeighbors extends ErDiagram {
  metadataIncomplete: boolean;
}

export const tableService = {
  async loadErNeighbors(connectionId: number, request: ErNeighborRequest, signal?: AbortSignal): Promise<ErNeighbors> {
    const { table, direction, depth } = request;
    const response = await http.post<ErNeighbors>(ApiPaths.TABLES_ER_NEIGHBORS, {
      connectionId, table: { name: table.name, catalog: table.catalog, schema: table.schema }, direction, depth,
    }, { signal, timeout: 60000 });
    return response.data;
  },

  getErDiagram: async (connectionId: string, catalog?: string, schema?: string): Promise<ErDiagram> => {
    const params: Record<string, string> = { connectionId };
    if (catalog) params.catalog = catalog;
    if (schema) params.schema = schema;
    const response = await http.get<ErDiagram>(ApiPaths.TABLES_ER_DIAGRAM, { params, timeout: 60000 });
    return response.data;
  },

  /** Reloads one diagram for the checked tables. `all` omits the name list. */
  loadErDiagram: async (
    connectionId: number,
    options: { catalog?: string | null; schema?: string | null; all?: boolean; tables?: string[] },
  ): Promise<ErDiagram> => {
    const body: {
      connectionId: number;
      catalog?: string;
      schema?: string;
      all: boolean;
      tables?: string[];
    } = {
      connectionId,
      all: options.all === true,
    };
    if (options.catalog) body.catalog = options.catalog;
    if (options.schema) body.schema = options.schema;
    if (!body.all && options.tables) body.tables = options.tables;
    const response = await http.post<ErDiagram>(ApiPaths.TABLES_ER_DIAGRAM, body, { timeout: 180000 });
    return response.data;
  },

  listTables: async (connectionId: string, catalog?: string, schema?: string): Promise<string[]> => {
    const params: Record<string, string> = { connectionId };
    if (catalog != null && catalog !== '') params.catalog = catalog;
    if (schema != null && schema !== '') params.schema = schema;
    
    const response = await http.get<string[]>(ApiPaths.TABLES, { params });
    return response.data;
  },

  getTableComments: async (
    connectionId: string,
    catalog?: string,
    schema?: string
  ): Promise<Record<string, string>> => {
    const params: Record<string, string> = { connectionId };
    if (catalog != null && catalog !== '') params.catalog = catalog;
    if (schema != null && schema !== '') params.schema = schema;

    const response = await http.get<Record<string, string>>(ApiPaths.TABLES_COMMENTS, { params });
    return response.data ?? {};
  },

  updateTableComment: async (
    connectionId: string,
    tableName: string,
    comment: string,
    catalog?: string,
    schema?: string
  ): Promise<void> => {
    await http.put(ApiPaths.TABLES_COMMENT, {
      connectionId,
      tableName,
      comment,
      catalog,
      schema,
    });
  },

  getTableDdl: async (
    connectionId: string,
    tableName: string,
    catalog?: string,
    schema?: string
  ): Promise<string> => {
    const params: Record<string, string> = {
      connectionId,
      tableName
    };
    if (catalog != null && catalog !== '') params.catalog = catalog;
    if (schema != null && schema !== '') params.schema = schema;

    const response = await http.get<string>(ApiPaths.TABLES_DDL, { params });
    return response.data;
  },

  /** Builds a SELECT/INSERT/UPDATE/DELETE template from the table's column metadata. */
  generateSqlTemplate: async (
    connectionId: string,
    tableName: string,
    statementType: SqlStatementType,
    catalog?: string,
    schema?: string
  ): Promise<string> => {
    const params: Record<string, string> = { connectionId, tableName, statementType };
    if (catalog != null && catalog !== '') params.catalog = catalog;
    if (schema != null && schema !== '') params.schema = schema;

    const response = await http.get<string>(ApiPaths.TABLES_SQL_TEMPLATE, { params });
    return response.data;
  },

  /**
   * Create table by executing CREATE TABLE DDL.
   * Uses POST /api/db/sql/execute.
   */
  createTable: async (params: CreateTableParams): Promise<ExecuteSqlResponse> => {
    return sqlExecutionService.executeSql({
      connectionId: params.connectionId,
      databaseName: params.databaseName ?? undefined,
      schemaName: params.schemaName ?? undefined,
      sql: params.sql,
    });
  },

  deleteTable: async (
    connectionId: string,
    tableName: string,
    catalog?: string,
    schema?: string
  ): Promise<void> => {
    await http.delete(ApiPaths.TABLES, {
      data: {
        connectionId,
        tableName,
        catalog,
        schema
      }
    });
  },

  renameTable: async (
    connectionId: string,
    tableName: string,
    newTableName: string,
    catalog?: string,
    schema?: string
  ): Promise<void> => {
    await http.put(ApiPaths.TABLES_RENAME, {
      connectionId,
      tableName,
      newTableName,
      catalog,
      schema
    });
  },
};
