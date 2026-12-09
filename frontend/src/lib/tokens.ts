/**
 * PayFlow primitives — tokens (FRONTEND_PLAN §2.1) as code, so components
 * never hard-code colors.
 */
export const pfTokens = {
  canvas: "var(--pf-canvas)",
  surface: "var(--pf-surface)",
  card: "var(--pf-card)",
  cardHover: "var(--pf-card-hover)",
  hairline: "var(--pf-hairline)",
  text: "var(--pf-text)",
  text2: "var(--pf-text-2)",
  text3: "var(--pf-text-3)",
  green: "var(--pf-green)",
  glow: "var(--pf-glow)",
  deep: "var(--pf-deep)",
  warning: "var(--pf-warning)",
  danger: "var(--pf-danger)",
  violet: "var(--pf-violet)",
  chartDim: "var(--pf-chart-dim)",
} as const;

/** The reference's signature: a green gradient wash rising from the bottom edge. */
export const WASH_GRADIENT =
  "radial-gradient(120% 60% at 50% 100%, #1f5229 0%, rgba(31,82,41,0.35) 35%, transparent 68%)";

export const CHART_COLORS = {
  green: "#3ee163",
  dim: "#262a24",
  warning: "#f5d90a",
  violet: "#c084fc",
  danger: "#e5484d",
  mint: "#6ee7b7",
} as const;
