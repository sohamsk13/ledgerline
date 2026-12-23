export const API_BASE = (
  (import.meta.env.VITE_API_BASE as string | undefined) ?? 'http://localhost:8080'
).replace(/\/+$/, '');

export type AccountSummary = {
  id: string;
  ownerName: string;
  currency: string;
};

export type AccountBalance = AccountSummary & {
  balanceMinor: number;
};

export type TransferEntry = {
  id: string;
  status: string;
  fromAccountId: string;
  toAccountId: string;
  amountMinor: number;
  currency: string;
  reference: string | null;
  idempotencyKey: string;
  createdAt: string;
};

export type TransferRequest = {
  fromAccountId: string;
  toAccountId: string;
  amountMinor: number;
  currency: string;
  reference?: string | null;
};

export type Reconciliation = {
  runAt: string;
  accountsChecked: number;
  drifts: {
    accountId: string;
    storedBalanceMinor: number;
    ledgerBalanceMinor: number;
    deltaMinor: number;
  }[];
};

/** An error the API answered with, carrying the stable `code` clients branch on. */
export class ApiRequestFailed extends Error {
  readonly httpStatus: number;
  readonly code: string;

  constructor(httpStatus: number, code: string, message: string) {
    super(message);
    this.name = 'ApiRequestFailed';
    this.httpStatus = httpStatus;
    this.code = code;
  }
}

/**
 * The outcome of one POST /transfers attempt. A refusal is a normal answer here, not an exception:
 * the console shows the 409 with its code and message instead of hiding it behind a thrown error.
 */
export type TransferAttempt =
  | { ok: true; httpStatus: number; transfer: TransferEntry & { replayed: boolean } }
  | { ok: false; httpStatus: number; code: string; message: string };

type ErrorBody = { status?: number; code?: string; message?: string };

async function parseBody(response: Response): Promise<unknown> {
  const text = await response.text();
  if (!text) {
    return null;
  }
  try {
    return JSON.parse(text);
  } catch {
    return text;
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(`${API_BASE}${path}`, init);
  const body = await parseBody(response);
  if (!response.ok) {
    const error = (body ?? {}) as ErrorBody;
    throw new ApiRequestFailed(
      response.status,
      error.code ?? 'http_error',
      error.message ?? response.statusText,
    );
  }
  return body as T;
}

export function listAccounts(): Promise<AccountSummary[]> {
  return request<AccountSummary[]>('/api/v1/accounts');
}

export function readBalance(accountId: string, caller: string): Promise<AccountBalance> {
  return request<AccountBalance>(`/api/v1/accounts/${accountId}`, {
    headers: { 'X-Caller-Id': caller },
  });
}

export function createAccount(input: {
  ownerName: string;
  currency: string;
  openingBalanceMinor: number;
}): Promise<AccountBalance> {
  return request<AccountBalance>('/api/v1/accounts', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(input),
  });
}

export type TransferCursor = { before: string; beforeId: string };

/**
 * One page of transfers, newest first. Pass the cursor of the last row you have to read further back:
 * the pair is the row's createdAt and id, so rows that share an instant are not skipped.
 */
export function listTransfers(caller: string, cursor?: TransferCursor): Promise<TransferEntry[]> {
  const params = new URLSearchParams();
  if (cursor) {
    params.set('before', cursor.before);
    params.set('beforeId', cursor.beforeId);
  }
  const query = params.toString();

  return request<TransferEntry[]>(`/api/v1/transfers${query ? `?${query}` : ''}`, {
    headers: { 'X-Caller-Id': caller },
  });
}

export function reconcile(): Promise<Reconciliation> {
  return request<Reconciliation>('/api/v1/reconciliation');
}

export async function postTransfer(
  transfer: TransferRequest,
  idempotencyKey: string,
  caller: string,
): Promise<TransferAttempt> {
  const response = await fetch(`${API_BASE}/api/v1/transfers`, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': idempotencyKey,
      'X-Caller-Id': caller,
    },
    body: JSON.stringify(transfer),
  });
  const body = await parseBody(response);

  if (!response.ok) {
    const error = (body ?? {}) as ErrorBody;
    return {
      ok: false,
      httpStatus: response.status,
      code: error.code ?? 'http_error',
      message: error.message ?? response.statusText,
    };
  }

  return {
    ok: true,
    httpStatus: response.status,
    transfer: body as TransferEntry & { replayed: boolean },
  };
}

/** A short, human sentence for any failure the console can hit. */
export function describeError(error: unknown): string {
  if (error instanceof ApiRequestFailed) {
    return `${error.code} · ${error.message}`;
  }
  if (error instanceof TypeError) {
    return `Cannot reach the API at ${API_BASE}. Is the service running?`;
  }
  return error instanceof Error ? error.message : String(error);
}
