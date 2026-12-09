/**
 * Money formatting — FR-7.2. Integer path ONLY: no parseFloat, no toFixed,
 * no float math. Minor units (paise/cents) are formatted by quotient and
 * remainder with Indian-style grouping for INR and thousands grouping for USD.
 */

export type MoneyCurrency = "INR" | "USD";

const SYMBOL: Record<MoneyCurrency, string> = { INR: "₹", USD: "$" };

function groupThousands(digits: string, indian: boolean): string {
  if (digits.length <= 3) return digits;
  if (!indian) {
    const parts: string[] = [];
    let rest = digits;
    while (rest.length > 3) {
      parts.unshift(rest.slice(-3));
      rest = rest.slice(0, -3);
    }
    return `${rest},${parts.join(",")}`;
  }
  // Indian grouping: last 3, then groups of 2 (1,00,00,000)
  const last3 = digits.slice(-3);
  let rest = digits.slice(0, -3);
  const parts: string[] = [last3];
  while (rest.length > 2) {
    parts.unshift(rest.slice(-2));
    rest = rest.slice(0, -2);
  }
  if (rest) parts.unshift(rest);
  return parts.join(",");
}

export function formatMinorUnits(
  amount: number | bigint,
  currency: MoneyCurrency,
): string {
  const negative = amount < 0n;
  const abs = (negative ? -(amount as bigint) : (amount as bigint)).toString();
  const q = abs.length > 2 ? abs.slice(0, -2) : "0";
  const r = abs.length > 2 ? abs.slice(-2) : abs.padStart(2, "0");
  const grouped = groupThousands(q, currency === "INR");
  return `${negative ? "-" : ""}${SYMBOL[currency]}${grouped}.${r}`;
}

/** Parse a major-unit string ("1,234.50") into minor units using strings only. */
export function parseMajorToMinor(input: string): number | null {
  const cleaned = input.replace(/[,\s]/g, "");
  if (!/^\d+(\.\d{1,2})?$/.test(cleaned)) return null;
  const [major, minor = ""] = cleaned.split(".");
  if (major.length > 12) return null;
  const minorPadded = (minor + "00").slice(0, 2);
  const minorUnits = BigInt(major) * 100n + BigInt(minorPadded);
  if (minorUnits > 10_000_000_000n) return null;
  return Number(minorUnits);
}
