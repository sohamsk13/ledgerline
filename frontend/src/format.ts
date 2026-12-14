/** Money lives in minor units everywhere in the API; the console only formats at the edge. */

const DECIMALS: Record<string, number> = { INR: 2, USD: 2, EUR: 2, GBP: 2, JPY: 0, KWD: 3 };

export function currencyDecimals(currency: string): number {
  const known = DECIMALS[currency.toUpperCase()];
  if (known !== undefined) {
    return known;
  }
  const resolved = new Intl.NumberFormat('en', {
    style: 'currency',
    currency: currency.toUpperCase(),
  }).resolvedOptions();
  return resolved.maximumFractionDigits ?? 2;
}

export function formatMinor(amountMinor: number, currency: string): string {
  const decimals = currencyDecimals(currency);
  return new Intl.NumberFormat('en-IN', {
    style: 'currency',
    currency: currency.toUpperCase(),
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  }).format(amountMinor / 10 ** decimals);
}

export function formatMinorPlain(amountMinor: number, currency: string): string {
  const decimals = currencyDecimals(currency);
  return new Intl.NumberFormat('en-IN', {
    minimumFractionDigits: decimals,
    maximumFractionDigits: decimals,
  }).format(amountMinor / 10 ** decimals);
}

/** "1,20,000.50" -> 12000050 minor units. Returns null when the input is not a usable amount. */
export function parseAmountToMinor(value: string, currency: string): number | null {
  const cleaned = value.replace(/[^0-9.]/g, '');
  if (!cleaned || cleaned === '.') {
    return null;
  }
  const amount = Number(cleaned);
  if (!Number.isFinite(amount) || amount <= 0) {
    return null;
  }
  return Math.round(amount * 10 ** currencyDecimals(currency));
}

export function shortId(id: string): string {
  return id.slice(0, 8);
}

const STAMP = new Intl.DateTimeFormat('en-GB', {
  day: '2-digit',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
});

export function formatStamp(iso: string): string {
  return STAMP.format(new Date(iso)).replace(',', '');
}

export function generateIdempotencyKey(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(8));
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `trf_${hex}`;
}

export function ownerNamesOf(accounts: { ownerName: string }[]): string[] {
  return [...new Set(accounts.map((account) => account.ownerName))].sort((a, b) =>
    a.localeCompare(b),
  );
}
