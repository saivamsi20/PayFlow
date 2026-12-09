import Link from "next/link";

export default function NotFound() {
  return (
    <div className="pf-wash relative min-h-screen grid place-items-center p-6">
      <div className="relative z-10 text-center">
        <div className="text-6xl font-semibold text-ink tracking-tight">404</div>
        <p className="text-ink2 mt-3 text-sm">
          Not found — the resource does not exist, or it belongs to another organization.
        </p>
        <Link href="/home" className="text-green hover:underline text-sm mt-4 inline-block">
          ← Back to Home
        </Link>
      </div>
    </div>
  );
}
