import { useEffect, useMemo, useState } from 'react';
import {
  describeError,
  postTransfer,
  type AccountSummary,
  type TransferAttempt,
  type TransferRequest,
} from '../api';
import { formatMinor, generateIdempotencyKey, parseAmountToMinor, shortId } from '../format';
import { Field, Pill } from '../ui';

type Props = {
  caller: string;
  directory: AccountSummary[];
  balances: Record<string, number | 'error'>;
  onLedgerChanged: () => Promise<void> | void;
};

type SentRequest = { body: TransferRequest; key: string; caller: string };

export function TransferPage({ caller, directory, balances, onLedgerChanged }: Props) {
  const owned = useMemo(
    () => directory.filter((account) => account.ownerName === caller),
    [directory, caller],
  );

  const [fromId, setFromId] = useState('');
  const [toId, setToId] = useState('');
  const [amount, setAmount] = useState('25000.00');
  const [reference, setReference] = useState('invoice-1042');
  const [idempotencyKey, setIdempotencyKey] = useState(generateIdempotencyKey);
  const [pending, setPending] = useState(false);
  const [attempt, setAttempt] = useState<TransferAttempt | null>(null);
  const [sent, setSent] = useState<SentRequest | null>(null);

  useEffect(() => {
    if (owned.length === 0) {
      setFromId('');
      return;
    }
    if (!owned.some((account) => account.id === fromId)) {
      setFromId(owned[0].id);
    }
  }, [owned, fromId]);

  useEffect(() => {
    const candidates = directory.filter((account) => account.id !== fromId);
    if (!candidates.some((account) => account.id === toId)) {
      const otherOwner = candidates.find((account) => account.ownerName !== caller);
      setToId((otherOwner ?? candidates[0])?.id ?? '');
    }
  }, [directory, fromId, toId, caller]);

  const from = directory.find((account) => account.id === fromId);
  const currency = from?.currency ?? 'INR';
  const amountMinor = parseAmountToMinor(amount, currency);
  const fromBalance = from ? balances[from.id] : undefined;

  const body: TransferRequest = {
    fromAccountId: fromId,
    toAccountId: toId,
    amountMinor: amountMinor ?? 0,
    currency,
    reference: reference.trim() === '' ? null : reference.trim(),
  };

  const canSend =
    !pending && Boolean(fromId) && Boolean(toId) && fromId !== toId && amountMinor !== null;

  async function send(request: TransferRequest, key: string) {
    setPending(true);
    setSent({ body: request, key, caller });
    try {
      const result = await postTransfer(request, key, caller);
      setAttempt(result);
      if (result.ok) {
        await onLedgerChanged();
      }
    } catch (error) {
      setAttempt({
        ok: false,
        httpStatus: 0,
        code: 'network_error',
        message: describeError(error),
      });
    } finally {
      setPending(false);
    }
  }

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    if (!canSend) {
      return;
    }
    await send(body, idempotencyKey.trim());
  }

  async function replay() {
    if (sent) {
      await send(sent.body, sent.key);
    }
  }

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>Transfer</h1>
          <p className="sub">
            One posting writes a debit and a credit plus the outbox event in a single transaction.
            The idempotency key is what makes a retry safe.
          </p>
        </div>
      </header>

      <div className="transfer-layout">
        <div className="stack">
          <form className="card card-pad form" onSubmit={submit}>
            <div className="form-row">
              <Field label="From account" htmlFor="from">
                <select
                  id="from"
                  value={fromId}
                  onChange={(event) => {
                    setFromId(event.target.value);
                    setAttempt(null);
                  }}
                  disabled={owned.length === 0}
                >
                  {owned.length === 0 ? <option value="">No accounts owned by {caller}</option> : null}
                  {owned.map((account) => (
                    <option key={account.id} value={account.id}>
                      {account.ownerName} · {shortId(account.id)} ·{' '}
                      {typeof balances[account.id] === 'number'
                        ? formatMinor(balances[account.id] as number, account.currency)
                        : 'balance unread'}
                    </option>
                  ))}
                </select>
              </Field>
              <Field label="To account" htmlFor="to">
                <select
                  id="to"
                  value={toId}
                  onChange={(event) => {
                    setToId(event.target.value);
                    setAttempt(null);
                  }}
                >
                  {directory
                    .filter((account) => account.id !== fromId)
                    .map((account) => (
                      <option key={account.id} value={account.id}>
                        {account.ownerName} · {shortId(account.id)} · {account.currency}
                      </option>
                    ))}
                </select>
              </Field>
            </div>

            <div className="form-row">
              <Field
                label="Amount"
                htmlFor="amount"
                hint={
                  amountMinor === null
                    ? 'Enter an amount above zero.'
                    : `Sent as amountMinor: ${amountMinor}`
                }
              >
                <div className="amount-input">
                  <span className="amount-symbol">{currencySymbol(currency)}</span>
                  <input
                    id="amount"
                    value={amount}
                    onChange={(event) => {
                      setAmount(event.target.value);
                      setAttempt(null);
                    }}
                    inputMode="decimal"
                    className="mono"
                    autoComplete="off"
                  />
                </div>
              </Field>
              <Field label="Reference" htmlFor="reference" hint="Optional, up to 140 characters.">
                <input
                  id="reference"
                  value={reference}
                  onChange={(event) => {
                    setReference(event.target.value);
                    setAttempt(null);
                  }}
                  maxLength={140}
                  autoComplete="off"
                />
              </Field>
            </div>

            <Field
              label="Idempotency key"
              htmlFor="key"
              hint="Reuse this key with the same body and the ledger answers with the original transfer instead of moving money again. Reuse it with a different amount and the request is refused with 409 idempotency_conflict."
            >
              <div className="key-row">
                <input
                  id="key"
                  value={idempotencyKey}
                  onChange={(event) => setIdempotencyKey(event.target.value)}
                  maxLength={80}
                  className="mono"
                  autoComplete="off"
                  spellCheck={false}
                />
                <button
                  type="button"
                  className="btn btn-ghost"
                  onClick={() => {
                    setIdempotencyKey(generateIdempotencyKey());
                    setAttempt(null);
                  }}
                >
                  New key
                </button>
              </div>
            </Field>

            <div className="form-actions">
              <button type="submit" className="btn btn-primary" disabled={!canSend}>
                {pending ? 'Posting…' : 'Post transfer'}
              </button>
              <span className="form-actions-note">
                {from && typeof fromBalance === 'number'
                  ? `${formatMinor(fromBalance, currency)} available on the source account`
                  : 'Posting as ' + (caller || 'nobody')}
              </span>
            </div>
          </form>

          {attempt ? <TransferResult attempt={attempt} sent={sent} onReplay={replay} pending={pending} /> : null}
        </div>

        <div className="stack">
          <Wire title="Request" lines={requestLines(sent?.body ?? body, idempotencyKey.trim(), caller)} />
          <Wire
            title="Response"
            lines={attempt ? responseLines(attempt) : [['muted', 'Nothing sent yet.']]}
            tone={attempt ? (attempt.ok ? (attempt.transfer.replayed ? 'amber' : 'mint') : 'rose') : 'slate'}
          />
        </div>
      </div>
    </div>
  );
}

function currencySymbol(currency: string): string {
  const parts = new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: currency.toUpperCase(),
  }).formatToParts(0);
  return parts.find((part) => part.type === 'currency')?.value ?? currency;
}

type Line = [kind: 'line' | 'muted' | 'ok' | 'bad' | 'head', text: string];

const LINE_CLASS: Record<Line[0], string> = {
  line: 'wire-line',
  muted: 'wire-muted',
  ok: 'wire-ok',
  bad: 'wire-bad',
  head: 'wire-head-line',
};

function requestLines(body: TransferRequest, key: string, caller: string): Line[] {
  const payload = {
    fromAccountId: body.fromAccountId,
    toAccountId: body.toAccountId,
    amountMinor: body.amountMinor,
    currency: body.currency,
    reference: body.reference,
  };
  return [
    ['head', 'POST /api/v1/transfers'],
    ['muted', `X-Caller-Id: ${caller || '—'}`],
    ['muted', `Idempotency-Key: ${key || '—'}`],
    ['muted', 'Content-Type: application/json'],
    ['line', ''],
    ...JSON.stringify(payload, null, 2)
      .split('\n')
      .map((text) => ['line', text] as Line),
  ];
}

function responseLines(attempt: TransferAttempt): Line[] {
  if (!attempt.ok) {
    return [
      ['bad', `HTTP ${attempt.httpStatus} · ${attempt.code}`],
      ['line', ''],
      ['line', '{'],
      ['line', `  "code": "${attempt.code}",`],
      ['line', `  "message": "${attempt.message}"`],
      ['line', '}'],
    ];
  }
  const transfer = attempt.transfer;
  const payload = {
    id: transfer.id,
    status: transfer.status,
    fromAccountId: transfer.fromAccountId,
    toAccountId: transfer.toAccountId,
    amountMinor: transfer.amountMinor,
    currency: transfer.currency,
    reference: transfer.reference,
    createdAt: transfer.createdAt,
    replayed: transfer.replayed,
  };
  return [
    ['ok', `HTTP ${attempt.httpStatus} · ${transfer.replayed ? 'OK (replayed)' : 'Created'}`],
    ['line', ''],
    ...JSON.stringify(payload, null, 2)
      .split('\n')
      .map((text) => ['line', text] as Line),
  ];
}

function Wire({ title, lines, tone = 'slate' }: { title: string; lines: Line[]; tone?: string }) {
  return (
    <section className={`card wire-card wire-${tone}`}>
      <header className="wire-head">
        <span>{title}</span>
        <span className="wire-dot" />
      </header>
      <pre className="wire">
        {lines.map(([kind, text], index) => (
          <span key={index} className={LINE_CLASS[kind]}>
            {text}
            {'\n'}
          </span>
        ))}
      </pre>
    </section>
  );
}

function TransferResult({
  attempt,
  sent,
  onReplay,
  pending,
}: {
  attempt: TransferAttempt;
  sent: SentRequest | null;
  onReplay: () => Promise<void>;
  pending: boolean;
}) {
  if (!attempt.ok) {
    const refusedForFunds = attempt.code === 'insufficient_funds';
    return (
      <section className="result refused">
        <div className="result-head">
          <Pill tone="rose">refused</Pill>
          <span className="result-status mono">HTTP {attempt.httpStatus}</span>
        </div>
        <p className="result-lead">
          {refusedForFunds
            ? 'The source account does not hold enough for this transfer, so no entry was written.'
            : 'The ledger refused the request.'}
        </p>
        <dl className="kv">
          <dt>code</dt>
          <dd>{attempt.code}</dd>
          <dt>message</dt>
          <dd className="kv-wrap">{attempt.message}</dd>
        </dl>
        {refusedForFunds ? (
          <p className="result-note">
            The funds check runs under a row lock on both accounts, so two spends against the same
            balance cannot both pass. Balances are unchanged.
          </p>
        ) : null}
      </section>
    );
  }

  const transfer = attempt.transfer;
  const replayed = transfer.replayed;
  return (
    <section className={`result ${replayed ? 'replay' : 'ok'}`}>
      <div className="result-head">
        <Pill tone={replayed ? 'amber' : 'mint'}>{replayed ? 'replayed' : 'posted'}</Pill>
        <span className="result-status mono">HTTP {attempt.httpStatus}</span>
      </div>
      <p className="result-lead">
        {replayed
          ? 'The key was already used with this exact body, so the ledger returned the original transfer. No money moved this time.'
          : 'Debit, credit and the outbox event committed in one transaction.'}
      </p>
      <dl className="kv">
        <dt>transfer</dt>
        <dd>{transfer.id}</dd>
        <dt>status</dt>
        <dd>{transfer.status}</dd>
        <dt>amount</dt>
        <dd>{formatMinor(transfer.amountMinor, transfer.currency)}</dd>
        <dt>reference</dt>
        <dd>{transfer.reference ?? '—'}</dd>
      </dl>
      <div className="result-actions">
        <button type="button" className="btn" onClick={onReplay} disabled={pending || !sent}>
          {pending ? 'Sending…' : 'Send the same request again'}
        </button>
        <span className="result-note-inline">
          Same key, same body: expect HTTP 200 with <span className="mono">replayed: true</span>.
        </span>
      </div>
    </section>
  );
}
