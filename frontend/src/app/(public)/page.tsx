import Link from "next/link";

/**
 * Welcome — `/` (public marketing landing, FRONTEND_PLAN §7.1).
 * Server component: no client-side data, LCP-friendly, emerald Aurora-ish
 * backdrop rendered as pure CSS.
 */
const PILLARS = [
  {
    title: "Double-entry ledger",
    body: "Every money movement posts balanced DEBIT/CREDIT groups. Zero-sum is enforced per transaction and proven nightly.",
  },
  {
    title: "Split routing",
    body: "Per-currency rule sets in basis points and fixed amounts — escrow, platform fee and sub-vendor legs computed once at capture.",
  },
  {
    title: "Signed webhooks",
    body: "HMAC-SHA256 signatures with timestamp tolerance, exponential retries and a dead-letter queue you can inspect and replay.",
  },
  {
    title: "Nightly reconciliation",
    body: "Every wallet re-derives its balance from the ledger at 02:00 IST. Anomalies become findings, findings become actions.",
  },
  {
    title: "Chaos-proven idempotency",
    body: "Duplicate clicks, 3-second timeouts and 500 storms are testable from the console. Same key, same response, byte for byte.",
  },
];

const PERSONAS = [
  {
    role: "Platform Admin",
    body: "Cross-tenant portfolio, read-only. Audits money, never moves it.",
  },
  {
    role: "Merchant Admin",
    body: "Owns the organization: users, API keys, split rules, webhooks.",
  },
  {
    role: "Finance Manager",
    body: "Releases escrow, refunds, withdraws — every action leaves a ledger trail.",
  },
  {
    role: "Developer",
    body: "Integrates: keys, webhooks, a test-payment playground and a Chaos Lab.",
  },
];

export default function WelcomePage() {
  return (
    <div className="pf-wash relative min-h-screen overflow-hidden">
      {/* Aurora backdrop (CSS only, reduced-motion honored) */}
      <div aria-hidden className="absolute inset-0 overflow-hidden">
        <div className="absolute -top-40 left-1/2 h-[480px] w-[900px] -translate-x-1/2 rounded-full bg-[#1f5229]/50 blur-[140px]" />
        <div className="absolute top-40 right-0 h-[300px] w-[420px] rounded-full bg-[#3ee163]/10 blur-[120px]" />
      </div>

      <header className="relative z-10 mx-auto flex max-w-6xl items-center justify-between px-6 py-5">
        <div className="flex items-center gap-2.5">
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img src="/logo.svg" alt="PayFlow" width={26} height={26} />
          <span className="font-semibold tracking-tight text-ink">PayFlow</span>
        </div>
        <nav className="flex items-center gap-2">
          <Link
            href="/login"
            className="rounded-lg px-4 h-9 inline-flex items-center text-sm text-ink2 hover:text-ink transition-colors"
          >
            Sign in
          </Link>
          <Link
            href="/register"
            className="rounded-lg h-9 px-4 inline-flex items-center text-sm font-semibold bg-[#3ee163] text-[#08130a] shadow-[0_0_28px_rgba(62,225,99,0.3)] hover:bg-[#4bef72] transition-colors"
          >
            Create your organization
          </Link>
        </nav>
      </header>

      <main className="relative z-10 mx-auto max-w-6xl px-6 pb-24">
        <section className="pt-20 pb-16 text-center">
          <p className="text-xs font-medium tracking-[0.2em] text-green uppercase mb-4">
            Payment orchestration platform
          </p>
          <h1 className="text-5xl md:text-6xl font-semibold tracking-tight text-ink leading-[1.05]">
            Every paisa,{" "}
            <span className="bg-gradient-to-r from-[#3ee163] to-[#a8ffbc] bg-clip-text text-transparent">
              accounted for.
            </span>
          </h1>
          <p className="mt-5 text-lg text-ink2 max-w-2xl mx-auto">
            Multi-tenant escrow, split payments and a double-entry ledger you can
            prove — with signed webhooks, nightly reconciliation and chaos-proven
            idempotency.
          </p>
          <div className="mt-8 flex items-center justify-center gap-3">
            <Link
              href="/register"
              className="rounded-xl h-11 px-6 inline-flex items-center text-sm font-semibold bg-[#3ee163] text-[#08130a] shadow-[0_0_40px_rgba(62,225,99,0.35)] hover:bg-[#4bef72] transition-colors"
            >
              Create your organization
            </Link>
            <Link
              href="/login"
              className="rounded-xl h-11 px-6 inline-flex items-center text-sm border border-hairline text-ink hover:bg-card transition-colors"
            >
              Sign in
            </Link>
          </div>
          <div className="mt-10 grid grid-cols-3 gap-4 max-w-2xl mx-auto text-center">
            <div>
              <div className="text-2xl font-semibold text-ink tabular-nums">4</div>
              <div className="text-xs text-ink3 mt-1">RBAC personas</div>
            </div>
            <div>
              <div className="text-2xl font-semibold text-ink tabular-nums">20</div>
              <div className="text-xs text-ink3 mt-1">typed error codes</div>
            </div>
            <div>
              <div className="text-2xl font-semibold text-ink tabular-nums">100%</div>
              <div className="text-xs text-ink3 mt-1">zero-sum ledger groups</div>
            </div>
          </div>
        </section>

        <section className="grid md:grid-cols-2 lg:grid-cols-5 gap-4 py-8">
          {PILLARS.map((p) => (
            <div
              key={p.title}
              className="rounded-xl border border-hairline bg-card/80 p-5 hover:bg-card-hover transition-colors"
            >
              <div className="h-1 w-8 rounded-full bg-[#3ee163]/60 mb-3" />
              <h3 className="text-sm font-semibold text-ink">{p.title}</h3>
              <p className="text-xs text-ink2 mt-2 leading-relaxed">{p.body}</p>
            </div>
          ))}
        </section>

        <section className="py-10">
          <h2 className="text-lg font-semibold text-ink mb-1">
            Built for four kinds of operators
          </h2>
          <p className="text-sm text-ink2 mb-6">
            One console, role-adaptive. The ledger never lies about who may see it.
          </p>
          <div className="grid sm:grid-cols-2 lg:grid-cols-4 gap-4">
            {PERSONAS.map((p) => (
              <div
                key={p.role}
                className="rounded-xl border border-hairline bg-card/80 p-5"
              >
                <div className="text-xs font-medium tracking-wide text-green uppercase">
                  {p.role}
                </div>
                <p className="text-sm text-ink2 mt-2 leading-relaxed">{p.body}</p>
              </div>
            ))}
          </div>
        </section>

        <section className="py-10">
          <h2 className="text-lg font-semibold text-ink mb-1">One request, split perfectly</h2>
          <p className="text-sm text-ink2 mb-5">
            Financial POSTs are idempotent by contract — send the same key twice,
            get the same response once.
          </p>
          <pre className="rounded-xl border border-hairline bg-[#0d0f0c] p-5 overflow-x-auto text-xs leading-relaxed">
            <code>
              <span className="text-ink3"># Create a ₹1,000 payment intent</span>{"\n"}
              <span className="text-green">curl</span> -X POST https://api.payflow.dev/v1/payment-intents{" "}
              <span className="text-[#c084fc]">{"\\"}</span>{"\n"}
              {"  "}-H <span className="text-[#f5d90a]">&quot;Authorization: Bearer sk_test_…&quot;</span>{" "}
              <span className="text-[#c084fc]">{"\\"}</span>{"\n"}
              {"  "}-H <span className="text-[#f5d90a]">&quot;Idempotency-Key: idem-7f3c9…&quot;</span>{" "}
              <span className="text-[#c084fc]">{"\\"}</span>{"\n"}
              {"  "}-H <span className="text-[#f5d90a]">&quot;Content-Type: application/json&quot;</span>{" "}
              <span className="text-[#c084fc]">{"\\"}</span>{"\n"}
              {"  "}-d <span className="text-[#f5d90a]">&apos;{"{"}&quot;amount&quot;:100000,&quot;currency&quot;:&quot;INR&quot;,&quot;merchant_reference&quot;:&quot;order-1001&quot;{"}"}&apos;</span>
            </code>
          </pre>
        </section>
      </main>

      <footer className="relative z-10 border-t border-hairline">
        <div className="mx-auto max-w-6xl px-6 py-6 flex items-center justify-between text-xs text-ink3">
          <span>© {new Date().getFullYear()} PayFlow</span>
          <span className="font-mono">backend: Spring Boot 3 · ledger: PostgreSQL 16</span>
        </div>
      </footer>
    </div>
  );
}
